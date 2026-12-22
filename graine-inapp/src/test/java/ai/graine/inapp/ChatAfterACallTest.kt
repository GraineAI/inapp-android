package ai.graine.inapp

import android.app.Activity
import android.app.Application
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.Executor

/**
 * A CHAT AND A CALL TAKE TURNS — "a native call holds the chat until it is
 * over", through real agents and the real call engine on the JVM (the main
 * thread, the network and the sockets faked).
 *
 * A client's app, 22 Dec 2026: a call with one agent, then a chat with a second
 * one. The chat stayed idle and no welcome came: chats were told the call was
 * over at ENDED, while a call still counted as live until IDLE, so the chat was
 * refused at the one moment it was asked to come back — and never asked again.
 */
class ChatAfterACallTest {

    private class TestApp : Application() {
        /** Everyone who asked to hear the app's activities: each agent, and the call engine. */
        val lifecycle = mutableListOf<ActivityLifecycleCallbacks>()
        override fun getPackageName(): String = "com.acme.app"
        override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) { lifecycle += callback }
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

    private class FakeSocket(val listener: CallSocketListener) : CallSocket {
        val sent = mutableListOf<String>()
        var closed: Int? = null
        override fun send(text: String): Boolean {
            if (closed != null) return false
            sent += text
            // As Graine answers every ping.
            if (text == CallFrames.PING) listener.onText("""{"type":"pong"}""")
            return true
        }
        override fun close(code: Int, reason: String) { if (closed == null) closed = code }
    }

    private val clock = ManualScheduler()
    private val main = TestMain(clock)
    private val app = TestApp()
    private val activity = object : Activity() {}
    private val dir = java.nio.file.Files.createTempDirectory("graine-chat-after-call").toFile()
    private val device = DeviceStore(File(dir, "device.json"))
    private val kept = HashMap<String, String>()
    private val cache = SessionCache(slotRead = { kept[it] }, slotWrite = { slot, text -> kept[slot] = text })

    /** Where the agents' requests run: at once, unless a test keeps them. */
    private var io = Executor { it.run() }

    /** The key each chat ticket was asked with, in order: which agent's chat connected, and how often. */
    private val chats = mutableListOf<String>()
    private val sockets = mutableListOf<FakeSocket>()
    private var ticket = HttpReply(200, """{"ticket":"tkt_1","wsUrl":"wss://ws.graine.ai/v1/s"}""")

    @Before fun fresh() { AppShared.reset(); CallLog.sink = null; CallLog.enabled = false }

    @After fun done() {
        AppShared.reset()
        CallLog.sink = null; CallLog.enabled = false
        dir.deleteRecursively()
    }

    private fun env() = AgentEnv(
        main = main,
        io = Executor { io.execute(it) },
        http = HttpPost { url, json ->
            val body = JSONObject(json)
            if (url.endsWith("/api/embed/ticket")) {
                if (body.optString("mode") == CHAT_MODE) chats += body.getString("publishableKey")
                ticket
            } else HttpReply(200, """{"ok":true}""")
        },
        fetchSession = { _, key -> JSONObject("""{"agentId":"agent-$key","webcallAgentId":"web-$key","appearance":{"title":"$key"}}""") },
        openSocket = { _, _, listener -> FakeSocket(listener).also { sockets += it } },
        scheduler = clock,
        ticketIo = { it() },
        device = device,
        sessionCache = cache,
        fonts = false,
    )

    private fun agent(name: String, key: String, config: GraineConfig = GraineConfig("https://www.graine.ai", key)): GraineInApp =
        GraineInApp.make(app, config, name) { env() }

    private lateinit var onboarding: GraineInApp
    private lateinit var continued: GraineInApp

    /** The client's two agents: the default one takes the onboarding call, a named one the chat after it. */
    private fun twoAgents() {
        onboarding = agent(GraineInApp.DEFAULT, ONBOARDING)
        continued = agent("continued", CONTINUED)
        settle()
    }

    /** The app started again: none of the agents before hears anything any more. */
    private fun startOver() { AppShared.reset(); app.lifecycle.clear(); chats.clear(); sockets.clear() }

    private fun settle() = clock.advance(0)

    /** The app's one activity stops, or starts, as Android says it: every agent hears the app leave, and come back. */
    private fun background() { app.lifecycle.forEach { it.onActivityStopped(activity) }; settle(); assertFalse(continued.foreground) }
    private fun foreground() { app.lifecycle.forEach { it.onActivityStarted(activity) }; settle(); assertTrue(continued.foreground) }

    private fun startCall() {
        assertNotNull("the onboarding call starts", onboarding.calls.startCall(activity, "onboarding"))
        settle()
    }

    private fun hangUp() {
        onboarding.calls.end(); settle()
        assertEquals(GraineCallState.IDLE, onboarding.calls.state)
    }

    /** The chat's newest socket opens and the agent says its welcome. */
    private fun welcomed(g: GraineInApp) {
        assertTrue("the chat is connecting", g.chat.connecting)
        val s = sockets.last()
        s.listener.onOpen("graine.embed.v1"); settle()
        s.listener.onText(JSONObject().put("type", "text").put("data", "<beginning_of_stream>Welcome back.<end_of_stream>").toString()); settle()
        assertTrue(g.chat.connected)
        assertEquals("Welcome back.", g.chat.messages.last { it.role == Role.AGENT }.text)
    }

    // ── the client's report ──────────────────────────────────────────────────

    @Test fun aChatScreenOpenedDuringACallConnectsWhenTheCallIsOver() {
        twoAgents()
        startCall()
        continued.chat.shown(true); settle()
        assertEquals("one conversation at a time: the call holds the chat", emptyList<String>(), chats)
        hangUp()
        assertEquals(listOf(CONTINUED), chats)
        welcomed(continued)
    }

    @Test fun aChatOpenedFromTheAppsOwnScreenConnectsWhenTheCallIsOver() {
        // open() and nothing else: an app that draws its own chat need not report a window.
        twoAgents()
        startCall()
        continued.chat.open(); settle()
        assertEquals(emptyList<String>(), chats)
        hangUp()
        assertEquals(listOf(CONTINUED), chats)
        welcomed(continued)
    }

    @Test fun aChatOpenedAsTheAppHearsTheCallEndConnects() {
        // The onboarding call's end is what takes the user to the chat, so the app opens it from the call's own callbacks.
        for (moment in listOf("outcome", "ended", "idle")) {
            startOver()
            twoAgents()
            onboarding.calls.addListener(object : GraineCallListener {
                override fun onCallOutcome(callId: String, outcome: GraineCallOutcome) { if (moment == "outcome") continued.chat.open() }
                override fun onCallState(state: GraineCallState, call: GraineCall?) {
                    if (moment == "ended" && state == GraineCallState.ENDED) continued.chat.open()
                    if (moment == "idle" && state == GraineCallState.IDLE) continued.chat.open()
                }
            })
            startCall()
            hangUp()
            assertEquals("opened at $moment: connected, once", listOf(CONTINUED), chats)
            welcomed(continued)
        }
    }

    @Test fun aMessageTypedDuringTheCallGoesWhenItIsOver() {
        twoAgents()
        startCall()
        continued.chat.send("Where were we?"); settle()
        assertEquals(emptyList<String>(), chats)
        assertEquals(listOf("Where were we?"), continued.chat.messages.map { it.text })
        hangUp()
        assertEquals(listOf(CONTINUED), chats)
        welcomed(continued)
        assertEquals("sent once, after the welcome", 1, sockets.last().sent.count { it.contains("Where were we?") })
    }

    @Test fun aMessageTypedJustBeforeTheCallGoesAfterIt() {
        // Typed as the chat connected, still waiting for the agent's welcome when the call took the line.
        twoAgents()
        continued.chat.shown(true); settle()
        continued.chat.send("Where were we?"); settle()
        val first = sockets.last()
        first.listener.onOpen("graine.embed.v1"); settle()
        startCall()
        assertFalse("not out yet", first.sent.any { it.contains("Where were we?") })
        hangUp()
        welcomed(continued)
        assertEquals("once, on the connection after the call", 1, sockets.last().sent.count { it.contains("Where were we?") })
        assertEquals("and once on screen", 1, continued.chat.messages.count { it.text == "Where were we?" })
    }

    @Test fun aMessageAlreadySentIsNotSentAgainAfterTheCall() {
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        val first = sockets.last()
        continued.chat.send("Where were we?"); settle()
        assertEquals(1, first.sent.count { it.contains("Where were we?") })
        startCall(); hangUp()
        welcomed(continued)
        assertEquals(0, sockets.last().sent.count { it.contains("Where were we?") })
    }

    // ── a chat the call interrupted ──────────────────────────────────────────

    @Test fun aChatTheCallInterruptedComesBackOnce() {
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        val first = sockets.last()
        startCall()
        assertFalse("held", continued.chat.connected)
        assertFalse(continued.chat.connecting)
        assertTrue("hung up properly: the agent is told", first.sent.any { JSONObject(it).optString("type") == "stop" })
        clock.advance(60_000)
        assertEquals("nothing during the call", 1, chats.size)
        hangUp()
        assertEquals("back, once", listOf(CONTINUED, CONTINUED), chats)
        clock.advance(1_000)
        assertEquals(2, chats.size)
        welcomed(continued)
    }

    @Test fun aRingNobodyAnsweredLetsTheChatComeBack() {
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        onboarding.calls.handlePush(mapOf("type" to "agent_call", "call_id" to "c-1", "agent_id" to "web-$ONBOARDING")); settle()
        assertEquals(GraineCallState.RINGING, onboarding.calls.state)
        assertFalse(continued.chat.connected)
        var rang = 0
        while (onboarding.calls.state == GraineCallState.RINGING && rang < 120) { clock.advance(1_000); rang++ }
        assertEquals("rung out", GraineCallState.IDLE, onboarding.calls.state)
        assertEquals(listOf(CONTINUED, CONTINUED), chats)
        welcomed(continued)
    }

    // ── what must not come back ──────────────────────────────────────────────

    @Test fun aChatClosedDuringTheCallStaysClosed() {
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        startCall()
        continued.chat.close(); settle()
        hangUp()
        clock.advance(60_000)
        assertEquals("the app closed it: nothing comes back", 1, chats.size)
    }

    @Test fun aChatNoScreenShowsAnyMoreStaysClosed() {
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        startCall()
        // The user left the chat for the call's screen, and the call outlasted the close delay.
        continued.chat.shown(false); settle()
        clock.advance(15_000)
        hangUp()
        clock.advance(60_000)
        assertEquals(1, chats.size)
    }

    @Test fun aChatWhoseScreenWentDuringTheCallConnectsWhenItIsShownAgain() {
        // The call's own screen covered the chat's: nobody sees it until the user is back on it.
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        startCall()
        continued.chat.shown(false); settle()
        clock.advance(5_000)
        hangUp()
        assertEquals("no conversation nobody sees", 1, chats.size)
        continued.chat.shown(true); settle()
        assertEquals(2, chats.size)
        welcomed(continued)
    }

    @Test fun ofTwoChatsTheOneAskedForDuringTheCallComesBack() {
        // Both ways round: the order the agents were made in decides nothing.
        for ((first, second) in listOf(ONBOARDING to CONTINUED, CONTINUED to ONBOARDING)) {
            startOver()
            twoAgents()
            val of = mapOf(ONBOARDING to onboarding, CONTINUED to continued)
            of.getValue(first).chat.shown(true); settle()
            welcomed(of.getValue(first))
            startCall()
            of.getValue(second).chat.open(); settle()
            hangUp()
            assertEquals("$second, and only it", listOf(first, second), chats)
            welcomed(of.getValue(second))
            background(); foreground()
            assertEquals("and with the app, too", listOf(first, second, second), chats)
        }
    }

    @Test fun aCallThatStartsWhileTheSettingsLoadHoldsTheChat() {
        // The first agent's settings are here; the second's are still on their way as the call starts.
        val asked = mutableListOf<Runnable>()
        onboarding = agent(GraineInApp.DEFAULT, ONBOARDING); settle()
        io = Executor { asked += it }
        continued = agent("continued", CONTINUED); settle()
        continued.chat.open(); settle()
        assertTrue(continued.chat.connecting)
        startCall()
        assertFalse(continued.chat.connecting)
        io = Executor { it.run() }
        asked.toList().forEach { it.run() }; settle()
        assertEquals("the settings arrive during the call: nothing opens under it", emptyList<String>(), chats)
        hangUp()
        assertEquals(listOf(CONTINUED), chats)
        welcomed(continued)
    }

    @Test fun aChatTheAgentJustEndedIsNotStartedAgainByACall() {
        // Its connection stays up a little for the rating: over all the same.
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        sockets.last().listener.onText("""{"type":"conversation_end"}"""); settle()
        assertTrue(continued.chat.connected)
        startCall(); hangUp()
        assertEquals(1, chats.size)
        assertTrue("and its rating can still be asked", continued.chat.ended)
    }

    @Test fun aChatTheAgentEndedStaysEnded() {
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        sockets.last().listener.onText("""{"type":"conversation_end"}"""); settle()
        sockets.last().listener.onClosed(1000, ""); settle()
        assertTrue(continued.chat.ended)
        startCall(); hangUp()
        assertEquals("over: a new conversation is the customer's to start", 1, chats.size)
        background(); foreground()
        assertEquals("nor does coming back to the app start one", 1, chats.size)
        continued.chat.open(); settle()
        assertEquals("opening it does", 2, chats.size)
    }

    @Test fun aChatGraineEndedStaysEndedUntilItIsOpenedAgain() {
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        sockets.last().listener.onClosed(TextChatSession.CLOSE_IDLE, "idle_timeout"); settle()
        assertTrue(continued.chat.disconnected)
        startCall(); hangUp()
        assertEquals("nothing comes back by itself", 1, chats.size)
        // Opened again while a call is on: that is the customer asking, and it connects when the call is over.
        startCall()
        continued.chat.open(); settle()
        assertEquals(1, chats.size)
        hangUp()
        assertEquals(2, chats.size)
        welcomed(continued)
    }

    @Test fun aChatThatGaveUpIsNotTriedAgainByACall() {
        twoAgents()
        continued.chat.shown(true); settle()
        repeat(7) {
            val before = sockets.size
            sockets.last().listener.onFailure(RuntimeException("offline")); settle()
            var waited = 0
            while (!continued.chat.failed && sockets.size == before && waited < 20_000) { clock.advance(100); waited += 100 }
        }
        assertTrue(continued.chat.failed)
        val tried = chats.size
        startCall(); hangUp()
        assertEquals("a tap or a message tries again, never a call that ended", tried, chats.size)
    }

    // ── the app in the background ────────────────────────────────────────────

    @Test fun aCallThatEndsWithTheAppAwayLeavesTheChatForWhenItIsBack() {
        twoAgents()
        startCall()
        continued.chat.open(); settle()
        background()
        hangUp()
        assertEquals("a conversation does not go on in the pocket", emptyList<String>(), chats)
        foreground()
        assertEquals("back with the app", listOf(CONTINUED), chats)
        welcomed(continued)
    }

    @Test fun anAppsOwnChatComesBackWithTheApp() {
        // open() and nothing else, as on iPhone: the app put it on screen, and did not close it.
        twoAgents()
        continued.chat.open(); settle()
        welcomed(continued)
        background()
        assertFalse(continued.chat.connected)
        foreground()
        assertEquals(2, chats.size)
        welcomed(continued)
    }

    @Test fun aChatNoScreenShowedForItsCloseDelayDoesNotComeBackWithTheApp() {
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        continued.chat.shown(false); settle()
        background()
        // A phone asleep runs no timer: the close is late, and the app is back before it.
        clock.advance(20_000)
        foreground()
        assertEquals("nobody shows it: let go, not dialled again", 1, chats.size)
    }

    @Test fun anAppsOwnChatOpenedAfterAScreenLeftItStays() {
        // As on iPhone: open() says the customer is in it, so a close still waiting from the screen before is called off.
        twoAgents()
        continued.chat.shown(true); settle()
        welcomed(continued)
        continued.chat.shown(false); settle()
        clock.advance(5_000)
        continued.chat.open(); settle()
        clock.advance(60_000)
        assertTrue("the app opened it: it stays until the app closes it", continued.chat.connected)
        assertEquals("on the same connection", 1, chats.size)
        continued.chat.close(); settle()
        assertFalse(continued.chat.connected)
    }

    @Test fun anAppThatKeepsItsConversationsInTheBackgroundConnectsAsTheCallEnds() {
        val keep = { key: String -> GraineConfig("https://www.graine.ai", key, endOnBackground = false) }
        onboarding = agent(GraineInApp.DEFAULT, ONBOARDING, keep(ONBOARDING))
        continued = agent("continued", CONTINUED, keep(CONTINUED))
        settle()
        startCall()
        continued.chat.open(); settle()
        background()
        hangUp()
        assertEquals(listOf(CONTINUED), chats)
    }

    @Test fun aChatDroppedWhileTheAppIsAwayIsMadeAgainWhenItIsBack() {
        val keep = { key: String -> GraineConfig("https://www.graine.ai", key, endOnBackground = false) }
        onboarding = agent(GraineInApp.DEFAULT, ONBOARDING, keep(ONBOARDING))
        continued = agent("continued", CONTINUED, keep(CONTINUED))
        settle()
        continued.chat.open(); settle()
        welcomed(continued)
        background()
        assertTrue("this app's conversations go on in the background", continued.chat.connected)
        sockets.last().listener.onClosed(1006, ""); settle()
        clock.advance(60_000)
        assertEquals("not tried from the background", 1, chats.size)
        foreground()
        assertEquals(2, chats.size)
        welcomed(continued)
    }

    // ── what the log says ────────────────────────────────────────────────────

    /** The SDK's own log lines, taken down in place of logcat. */
    private fun logged(): List<String> = ArrayList<String>().also { lines -> CallLog.sink = { m, _ -> lines += m } }

    @Test fun debugLogsWithoutTheCallEngine() {
        assertNull(CallLog.sink)
        agent(GraineInApp.DEFAULT, ONBOARDING, GraineConfig("https://www.graine.ai", ONBOARDING, debug = true)); settle()
        assertNull("no call was made or set up", AppShared.callsIfMade())
        assertNotNull("a chat's log reaches logcat all the same", CallLog.sink)
        assertTrue(CallLog.enabled)
    }

    @Test fun withDebugTheLogSaysWhyAChatIsIdleAndWhatBecameOfIt() {
        onboarding = agent(GraineInApp.DEFAULT, ONBOARDING, GraineConfig("https://www.graine.ai", ONBOARDING, debug = true))
        continued = agent("continued", CONTINUED, GraineConfig("https://www.graine.ai", CONTINUED, debug = true))
        settle()
        onboarding.calls
        val lines = logged()
        startCall()
        continued.chat.open(); settle()
        assertTrue("says what it waits for: $lines", lines.any { it.contains("chat \"continued\": waiting for the call to end") })
        hangUp()
        assertTrue("$lines", lines.any { it.contains("chat \"continued\": opening") })
        welcomed(continued)
        assertTrue("$lines", lines.any { it.contains("chat \"continued\": connected") })
        assertTrue("$lines", lines.any { it.contains("chat \"continued\": the agent's first message arrived") })
        onboarding.chat.open(); settle()
        assertTrue("another agent's chat took its place: $lines", lines.any { it.contains("chat \"continued\": closed: another agent's chat") })
        assertTrue("the default agent is named too: $lines", lines.any { it.contains("chat \"default\": opening") })
        // Facts, never words, names or keys.
        for (l in lines) for (secret in listOf("Welcome back", ONBOARDING, CONTINUED, "tkt_1")) assertFalse(l, l.contains(secret))
    }

    @Test fun aRefusalIsLoggedWhateverDebugSays() {
        // A key or an app Graine refuses is the developer's to put right, and nothing else says so in the log.
        ticket = HttpReply(403, """{"error":"origin_refused","message":"This app is not allowed."}""")
        twoAgents()
        val lines = logged()
        continued.chat.open(); settle()
        assertEquals(continued.chat.failed, lines.any { it.contains("chat \"continued\": refused") })
    }

    @Test fun withoutDebugAChatLogsNothing() {
        twoAgents()
        onboarding.calls
        val lines = logged()
        startCall()
        continued.chat.open(); settle()
        hangUp()
        welcomed(continued)
        assertEquals(emptyList<String>(), lines.filter { it.contains("chat") })
    }

    private companion object {
        const val ONBOARDING = "pk_onboarding"
        const val CONTINUED = "pk_continued"
        /** What a chat's ticket says it is for; a call's says something else. */
        const val CHAT_MODE = "text"
    }
}
