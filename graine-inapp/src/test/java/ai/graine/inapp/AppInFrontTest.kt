package ai.graine.inapp

import android.app.Activity
import android.app.Application
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.Executor

/**
 * IS THE APP IN FRONT — each agent's own answer, from the app's activities as
 * Android reports them. An agent is often made while a screen is already up (a
 * second agent, configured when its feature is reached; a first one, from
 * Compose): it never heard that screen start. Counting starts and stops, it was
 * then one short for good: the next screen to open — the app's own, the SDK's
 * call screen, its chat screen — read as the app leaving, and the agent's chat
 * was hung up in front of the customer, idle, before its welcome.
 */
class AppInFrontTest {

    private class TestApp : Application() {
        val lifecycle = mutableListOf<ActivityLifecycleCallbacks>()
        override fun getPackageName(): String = "com.acme.app"
        override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) { lifecycle += callback }
    }

    private class FakeSocket(val listener: CallSocketListener) : CallSocket {
        var closed: Int? = null
        override fun send(text: String): Boolean = closed == null
        override fun close(code: Int, reason: String) { if (closed == null) closed = code }
    }

    private class TestMain(private val clock: ManualScheduler) : MainThread {
        private val pending = HashMap<Runnable, MutableList<() -> Unit>>()
        override fun post(r: Runnable): Boolean = postDelayed(r, 0)
        override fun postDelayed(r: Runnable, delayMs: Long): Boolean {
            val mine = pending.getOrPut(r) { ArrayList() }
            lateinit var cancel: () -> Unit
            cancel = clock.schedule(delayMs) { mine.remove(cancel); r.run() }
            mine += cancel
            return true
        }
        override fun removeCallbacks(r: Runnable) { pending.remove(r)?.forEach { it() } }
    }

    private val clock = ManualScheduler()
    private val main = TestMain(clock)
    private val app = TestApp()
    private val dir = java.nio.file.Files.createTempDirectory("graine-in-front").toFile()
    private val sockets = mutableListOf<FakeSocket>()
    private val home = object : Activity() {}
    private val next = object : Activity() {}

    @Before fun fresh() = AppShared.reset()

    @After fun done() {
        AppShared.reset()
        dir.deleteRecursively()
    }

    private fun agent(name: String = GraineInApp.DEFAULT): GraineInApp = GraineInApp.make(app, GraineConfig("https://www.graine.ai", "pk_$name"), name) {
        AgentEnv(
            main = main,
            io = Executor { it.run() },
            http = HttpPost { url, _ ->
                HttpReply(200, if (url.endsWith("/api/embed/ticket")) """{"ticket":"tkt_1","wsUrl":"wss://ws.graine.ai/v1/s"}""" else """{"ok":true}""")
            },
            fetchSession = { _, _ -> JSONObject("""{"agentId":"agent-1","webcallAgentId":"web-1","appearance":{}}""") },
            openSocket = { _, _, listener -> FakeSocket(listener).also { sockets += it } },
            scheduler = clock,
            ticketIo = { it() },
            device = DeviceStore(File(dir, "device.json")),
            sessionCache = SessionCache(slotRead = { null }, slotWrite = { _, _ -> }),
            fonts = false,
        )
    }.also { settle() }

    private fun settle() = clock.advance(0)

    // ── the activities, as Android reports them ──────────────────────────────

    private fun hear(what: (Application.ActivityLifecycleCallbacks) -> Unit) { app.lifecycle.toList().forEach(what); settle() }
    private fun start(a: Activity) = hear { it.onActivityStarted(a) }
    private fun resume(a: Activity) = hear { it.onActivityResumed(a) }
    private fun pause(a: Activity) = hear { it.onActivityPaused(a) }
    private fun stop(a: Activity) = hear { it.onActivityStopped(a) }

    /** [to] opens over [from], or [from] finishes back to it: pause, start, resume, then — last — the stop. */
    private fun move(from: Activity, to: Activity) { pause(from); start(to); resume(to); stop(from) }

    private fun online(g: GraineInApp) {
        g.chat.open(); settle()
        sockets.last().listener.onOpen("graine.embed.v1"); settle()
        assertTrue(g.chat.connected)
    }

    // ── an agent made while a screen is up ───────────────────────────────────

    @Test fun anAgentMadeOnAScreenAlreadyUpKeepsItsChatWhenAnotherScreenOpens() {
        val g = agent("continued")
        online(g)
        move(home, next)
        assertTrue("a screen of the app is in front", g.foreground)
        assertTrue("the chat goes on", g.chat.connected)
        assertEquals(1, sockets.size)
        move(next, home)
        assertTrue("and back", g.foreground)
        assertTrue(g.chat.connected)
        assertEquals("on the same connection", 1, sockets.size)
    }

    @Test fun aChatOpenedByTheScreenThatIsOpeningStaysOpen() {
        // The chat is a screen of its own: it opens the chat as it is created, and the screen before it stops a moment later.
        val g = agent("continued")
        pause(home)
        g.chat.shown(true); settle()
        start(next); resume(next)
        sockets.last().listener.onOpen("graine.embed.v1"); settle()
        stop(home)
        assertTrue(g.chat.connected)
        assertEquals(1, sockets.size)
    }

    @Test fun itHearsTheAppLeaveAndComeBackAllTheSame() {
        val g = agent("continued")
        online(g)
        pause(home); stop(home)
        assertFalse("nothing of the app is in front", g.foreground)
        assertFalse("a conversation does not go on in the pocket", g.chat.connected)
        start(home); resume(home)
        assertTrue(g.foreground)
        assertEquals("the chat is back with the app", 2, sockets.size)
        move(home, next)
        assertTrue(g.foreground)
        pause(next); stop(next)
        assertFalse(g.foreground)
    }

    @Test fun aSeeThroughScreenOverOneItNeverHeardStartIsNotTheAppLeaving() {
        // A dialog-like activity: the screen under it is paused, never stopped.
        val g = agent("continued")
        online(g)
        pause(home); start(next); resume(next)
        pause(next); resume(home); stop(next)
        assertTrue("the first screen is still up", g.foreground)
        assertTrue(g.chat.connected)
    }

    // ── an agent made before any screen: as it always was ────────────────────

    @Test fun anAgentMadeAtLaunchHearsTheSame() {
        val g = agent()
        start(home); resume(home)
        online(g)
        move(home, next)
        assertTrue(g.foreground)
        move(next, home)
        assertTrue(g.foreground)
        assertTrue(g.chat.connected)
        pause(home); stop(home)
        assertFalse(g.foreground)
        assertFalse(g.chat.connected)
    }

    @Test fun aScreenStartedAgainIsOneScreen() {
        // Turning the phone makes the activity again: the new one starts after the old one stopped, or before.
        val g = agent()
        start(home); resume(home)
        pause(home); stop(home)
        assertFalse(g.foreground)
        start(next); resume(next)
        assertTrue(g.foreground)
        start(home); stop(home)
        assertTrue("one of two is still up", g.foreground)
        stop(next)
        assertFalse(g.foreground)
    }
}
