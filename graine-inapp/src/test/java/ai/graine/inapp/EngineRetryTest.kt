package ai.graine.inapp

import android.app.Activity
import android.app.Application
import android.webkit.WebView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.Executor

/**
 * "COULDN’T LOAD · TAP TO RETRY", on an app opened with no network. The voice
 * bar's page comes from the agent's settings, so when they did not come there
 * is no page to reload: the tap asks for them again and loads it. So does a new
 * tap on Talk, which an app that draws its own button has nothing else for.
 */
class EngineRetryTest {
    private class TestApp : Application() {
        override fun getPackageName(): String = "com.acme.app"
    }

    private class TestMain(private val clock: ManualScheduler) : MainThread {
        override fun post(r: Runnable): Boolean = postDelayed(r, 0)
        override fun postDelayed(r: Runnable, delayMs: Long): Boolean { clock.schedule(delayMs) { r.run() }; return true }
        override fun removeCallbacks(r: Runnable) {}
    }

    /** The engine's web view: what it was asked to load, and how often to reload. */
    private class Page : WebView(TestApp()) {
        val loaded = ArrayList<String>()
        var reloads = 0
        override fun loadUrl(url: String) { loaded += url }
        override fun reload() { reloads++ }
    }

    private val clock = ManualScheduler()
    private val dir = java.nio.file.Files.createTempDirectory("graine-retry").toFile()
    private val kept = HashMap<String, String>()
    private var network = false
    private var asked = 0

    @Before fun fresh() = AppShared.reset()

    @After fun done() {
        AppShared.reset()
        dir.deleteRecursively()
    }

    private fun voiceOn(page: Page): GraineVoice {
        val env = AgentEnv(
            main = TestMain(clock),
            io = Executor { it.run() },
            http = HttpPost { _, _ -> HttpReply(200, """{"ok":true}""") },
            fetchSession = { _, _ ->
                asked++
                if (!network) throw IOException("no network")
                JSONObject("""{"agentId":"agent-1","webcallAgentId":"web-1"}""")
            },
            openSocket = { _, _, _ -> error("no sockets here") },
            scheduler = clock,
            ticketIo = { it() },
            device = DeviceStore(File(dir, "device.json")),
            sessionCache = SessionCache(slotRead = { kept[it] }, slotWrite = { slot, text -> kept[slot] = text }),
            fonts = false,
        )
        val voice = GraineInApp.make(TestApp(), GraineConfig("https://www.graine.ai", "pk_retry"), GraineInApp.DEFAULT) { env }.voice
        // attach() needs an activity's window, which the JVM has none of: the engine's view is put where it puts it.
        put(voice, "webView", page)
        put(voice, "activityRef", WeakReference(activity))
        clock.advance(0)
        return voice
    }

    private val activity = Activity()

    private fun put(voice: GraineVoice, field: String, value: Any) =
        GraineVoice::class.java.getDeclaredField(field).apply { isAccessible = true }.set(voice, value)

    private fun tapRetry(voice: GraineVoice) {
        voice.retry()
        clock.advance(0)
    }

    @Test fun theTapLoadsThePageThatNeverCame() {
        val page = Page()
        val voice = voiceOn(page)
        tapRetry(voice)
        assertEquals("still no network: it says so again", Connectivity.FAILED, voice.connectivity)
        assertEquals("there is no page yet, and nothing to reload", 0, page.loaded.size + page.reloads)

        network = true
        val before = asked
        tapRetry(voice)
        assertEquals("the settings are asked for again", before + 1, asked)
        assertEquals("and the agent's page is loaded", 1, page.loaded.size)
        assertTrue(page.loaded[0], page.loaded[0].contains("web-1"))
        assertEquals(Connectivity.LOADING, voice.connectivity)
    }

    @Test fun aNewTapOnTalkStartsAFailedLoadOver() {
        val page = Page()
        val voice = voiceOn(page)
        tapRetry(voice)
        assertEquals(Connectivity.FAILED, voice.connectivity)
        assertEquals("a bar of the app's own says it too, as on the iPhone", GraineVoiceStatus.FAILED, voice.status)

        voice.start()
        clock.advance(0)
        assertEquals("still no network: it failed again, and is not left connecting", GraineVoiceStatus.FAILED, voice.status)

        network = true
        val before = asked
        voice.start()
        clock.advance(0)
        assertEquals("the settings are asked for again", before + 1, asked)
        assertEquals("and the agent's page is loaded", 1, page.loaded.size)
        assertTrue("the call waits for the page, and goes as it is ready", voice.connecting)
        assertEquals(GraineVoiceStatus.CONNECTING, voice.status)
    }

    @Test fun aTapOnTalkWhileThePageLoadsOnlyWaitsForIt() {
        network = true
        val page = Page()
        val voice = voiceOn(page)
        tapRetry(voice)
        val before = asked
        voice.start()
        clock.advance(0)
        assertEquals("nothing is loaded twice", 1, page.loaded.size)
        assertEquals(0, page.reloads)
        assertEquals(before, asked)
        assertTrue(voice.connecting)
    }

    @Test fun aPageThatIsThereIsReloaded() {
        network = true
        val page = Page()
        val voice = voiceOn(page)
        tapRetry(voice)
        assertEquals(1, page.loaded.size)
        val before = asked
        tapRetry(voice)
        assertEquals("the same page, from the top", 1, page.reloads)
        assertEquals(1, page.loaded.size)
        assertEquals("its settings are here already", before, asked)
    }
}
