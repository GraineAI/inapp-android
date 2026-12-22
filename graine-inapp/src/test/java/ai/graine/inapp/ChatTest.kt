package ai.graine.inapp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * THE TEXT CONVERSATION — the React Native SDK's text path on the native
 * builders, with the socket, the clock and the network faked: the text ticket
 * (or `?text_chat=1`), the frames on open, lines held while connecting and
 * sent in order, the turn markers read, components and actions, every frame
 * the app sends, and every way a conversation ends.
 */
class ChatTest {
    private val sched = ManualScheduler()

    private class FakeSocket : CallSocket {
        val sent = mutableListOf<String>()
        var closed: Int? = null
        override fun send(text: String): Boolean { if (closed != null) return false; sent += text; return true }
        override fun close(code: Int, reason: String) { if (closed == null) closed = code }
        fun frames(): List<JSONObject> = sent.map { JSONObject(it) }
        fun types(): List<String> = frames().map { it.optString("type") }
    }

    private class Events : ChatSessionEvents {
        val log = mutableListOf<String>()
        val widgets = mutableListOf<JSONObject>()
        var unsent: List<String> = emptyList()
        var unheard: List<String> = emptyList()
        override fun onOpen() { log += "open" }
        override fun onFailed(error: String) { log += "failed" }
        override fun onClosed(code: Int, error: String?, unsent: List<String>) { log += "closed:$code"; this.unsent = unsent }
        override fun onUnheard(lines: List<String>) { unheard = lines }
        override fun onAgentWords(text: String) { log += "words:$text" }
        override fun onAgentTurnStart(opening: Boolean) { log += if (opening) "opening" else "start" }
        override fun onAgentTurnEnd() { log += "end" }
        override fun onWidget(widget: JSONObject) { widgets += widget; log += "widget" }
        override fun onWidgetPending(hint: JSONObject) { log += "pending" }
    }

    private val socket = FakeSocket()
    private val events = Events()
    private var listener: CallSocketListener? = null
    private var openedUrl: String? = null
    private var openedProtocols: List<String>? = null
    private val requests = mutableListOf<Pair<String, JSONObject>>()
    private var ticketReply: () -> HttpReply = { HttpReply(200, """{"ticket":"tkt_text","wsUrl":"wss://ws.graine.ai/v1/s"}""") }
    private var runner: (String, JSONObject, (ActionResult) -> Unit) -> Unit = { _, _, answer -> answer(ActionResult.ok("Done.")) }
    private var screen: JSONObject? = JSONObject().put("context", JSONObject().put("screen", "orders")).put("seq", 4)

    private fun session(
        outbox: List<String> = emptyList(),
        identity: IdentityEnvelope? = null,
        http: HttpPost = HttpPost { url, json -> requests += url to JSONObject(json); ticketReply() },
        ticketAgainMs: Long = AskTwice.AFTER_MS,
        log: (String) -> Unit = {},
    ): TextChatSession {
        val deps = ChatSessionDeps(
            scheduler = sched,
            http = http,
            openSocket = { url, protocols, l -> openedUrl = url; openedProtocols = protocols; listener = l; socket },
            runAction = { name, args, answer -> runner(name, args, answer) },
            contextFrame = { screen },
            io = { it() },
            ticketAgainMs = ticketAgainMs,
            log = log,
        )
        val config = ChatSessionConfig(
            baseUrl = "https://www.graine.ai",
            publishableKey = "pk_test_key",
            agentId = "agent_1",
            webcallAgentId = "web_1",
            wsHost = "wss://ws.graine.ai",
            variables = mapOf("name" to "Asha", "plan" to "gold"),
            identity = identity,
        )
        return TextChatSession(config, deps, events, outbox)
    }

    /** Connected, the agent's opening still to come. */
    private fun connect(s: TextChatSession = session()): TextChatSession {
        s.start(); sched.drain()
        listener!!.onOpen("graine.embed.v1"); sched.drain()
        return s
    }

    /** Connected to an agent that opens with nothing, so its opening is over. */
    private fun open(s: TextChatSession = session()): TextChatSession = connect(s).also { text("<end_of_stream>") }

    private fun frame(o: JSONObject) { listener!!.onText(o.toString()); sched.drain() }
    private fun text(data: String) = frame(JSONObject().put("type", "text").put("data", data))

    private fun token(url: String): JSONObject {
        val t = java.net.URLDecoder.decode(url.substringAfter("context_token="), "UTF-8")
        return JSONObject(String(java.util.Base64.getDecoder().decode(t), Charsets.UTF_8))
    }

    @Test fun aTextTicketIsMintedWithWhoTheUserIs() {
        val id = IdentityEnvelope("P-1234", "3f2504e0-4f89-11d3-9a0c-0305e82c3301", false, "Asia/Kolkata")
        open(session(identity = id))
        val (url, body) = requests.single()
        assertEquals("https://www.graine.ai/api/embed/ticket", url)
        assertEquals("text", body.getString("mode"))
        assertEquals("pk_test_key", body.getString("publishableKey"))
        assertEquals("Asha", body.getJSONObject("metadata").getString("name"))
        // Beside the metadata, never inside it.
        assertEquals("P-1234", body.getJSONObject("identity").getString("value"))
        assertFalse(body.getJSONObject("metadata").has("identity"))
        assertEquals("3f2504e0-4f89-11d3-9a0c-0305e82c3301", body.getString("installId"))
        assertFalse(body.getBoolean("memory"))
        assertEquals("Asia/Kolkata", body.getString("timezone"))
        // The ticket rides the subprotocol, and the variables ride the ticket: the gateway reads nothing
        // off its URL, so a query there would only reach the access logs.
        assertEquals(listOf(CallFrames.SUBPROTOCOL, "tkt_text"), openedProtocols)
        assertEquals("wss://ws.graine.ai/v1/s", openedUrl)
    }

    @Test fun withNoTicketTheDirectSocketIsATextChat() {
        ticketReply = { HttpReply(503, """{"error":"Gateway not configured on this deployment."}""") }
        open(session(identity = IdentityEnvelope("P-1234", "3f2504e0-4f89-11d3-9a0c-0305e82c3301", false, "Asia/Kolkata")))
        assertTrue(openedUrl!!.startsWith("wss://ws.graine.ai/chat/v1/web_1?text_chat=1&context_token="))
        // The direct socket reads the variables off its URL, as a text chat.
        val t = token(openedUrl!!)
        assertEquals("text_chat", t.getString("call_type"))
        assertEquals("gold", t.getJSONObject("recipient_data").getString("plan"))
        assertFalse("the identity never becomes a variable", t.toString().contains("P-1234"))
        assertEquals(emptyList<String>(), openedProtocols)
        // An older deployment has no such route.
        val other = ChatTest()
        other.ticketReply = { HttpReply(404, "<html>Not found</html>") }
        other.open()
        assertTrue(other.openedUrl!!.contains("?text_chat=1"))
    }

    @Test fun noAnswerOrAServerInTroubleFailsTheTryAndNeverOpensTheDirectSocket() {
        // 22 December 2026: a ticket request nobody answered was followed by the direct socket, which Graine refuses
        // without a ticket's proof — a wait for a certain no before the next try.
        val offline: () -> HttpReply = { throw java.io.IOException("offline") }
        for (reply in listOf(offline, { HttpReply(500, "") }, { HttpReply(502, "<html>Bad gateway</html>") }, { HttpReply(504, "") })) {
            val t = ChatTest()
            t.ticketReply = reply
            val s = t.session(outbox = listOf("hello"))
            s.start(); t.sched.drain()
            assertNull("no direct socket", t.openedUrl)
            assertEquals(listOf("failed"), t.events.log)
            assertEquals("asked once: it failed, it was not lost", 1, t.requests.size)
        }
    }

    @Test fun aTicketRequestNobodyAnswersIsAskedAgainOnAConnectionOfItsOwn() {
        // The connection the first request went on was dead: nothing comes back until its time is out, eight seconds on.
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val never = java.util.concurrent.CountDownLatch(1)
        val http = object : HttpPost {
            override fun post(url: String, json: String): HttpReply { asked += "kept"; never.await(); throw java.net.SocketTimeoutException() }
            override fun postAfresh(url: String, json: String): HttpReply { asked += "new"; return ticketReply() }
        }
        val lines = mutableListOf<String>()
        val s = session(http = http, ticketAgainMs = 50, log = { lines += it })
        s.start(); sched.drain()
        assertEquals(listOf("kept", "new"), asked.toList())
        assertEquals("the second's ticket opens the chat", listOf(CallFrames.SUBPROTOCOL, "tkt_text"), openedProtocols)
        listener!!.onOpen("graine.embed.v1"); sched.drain()
        assertEquals(listOf("open"), events.log)
        assertEquals("said for the app's developer", listOf("no answer yet: asked once more, on a new connection"), lines)
        // The first's end, whenever it comes, is nobody's.
        never.countDown(); sched.drain()
        assertEquals(listOf("open"), events.log)
        assertNull(socket.closed)
    }

    @Test fun aBusyTicketRouteFailsTheTryAndNeverOpensTheDirectSocket() {
        // Capacity review, 10 Dec 2026: a 429 from the ticket route fell back to the direct socket, which a deployment
        // requiring the ticket's proof refuses too — one more connection per try, exactly under load.
        ticketReply = { HttpReply(429, """{"error":"Too many requests.","code":"rate_limited"}""") }
        val s = session()
        s.start(); sched.drain()
        assertNull("no direct socket", openedUrl)
        assertEquals(listOf("failed"), events.log)
    }

    @Test fun onOpenTheInitTheScreenThenTheHeldLinesInOrder() {
        val s = session(outbox = listOf("left over from the last drop"))
        s.start(); sched.drain()
        s.say("Where is my order?")
        s.say("It was due Monday.")
        sched.drain()
        assertTrue("nothing goes out before the socket opens", socket.sent.isEmpty())
        listener!!.onOpen(null); sched.drain()
        assertEquals("the waiting lines wait for the agent's opening", listOf("init", "app_context"), socket.types())
        // The welcome, said before Graine has them: they go once it is over, in order.
        text("<beginning_of_stream>Hi! I'm Asha.<end_of_stream>")
        assertEquals(listOf("init", "app_context", "text", "text", "text"), socket.types())
        events.log.retainAll { it == "open" }
        val init = socket.frames()[0]
        assertEquals("start", init.getString("event"))
        assertEquals("graine-android-sdk", init.getJSONObject("meta_data").getString("client"))
        assertEquals("orders", socket.frames()[1].getJSONObject("context").getString("screen"))
        assertEquals(listOf("left over from the last drop", "Where is my order?", "It was due Monday."), socket.frames().drop(2).map { it.getString("data") })
        assertEquals(listOf("open"), events.log)
    }

    @Test fun aPingEveryTwentyFiveSeconds() {
        open()
        val before = socket.sent.size
        sched.advance(24_999)
        assertEquals(before, socket.sent.size)
        sched.advance(1)
        assertEquals("ping", socket.types().last())
        frame(JSONObject().put("type", "pong"))
        sched.advance(25_000)
        assertEquals(2, socket.types().count { it == "ping" })
    }

    @Test fun theTurnMarkersAreReadAndRemoved() {
        open()
        text("<beginning_of_stream>")
        text("Your order ")
        text("ships today.<end_of_stream>")
        text("Anything else?")
        text("<end_of_stream>")
        assertEquals(listOf("open", "start", "words:Your order ", "words:ships today.", "end", "start", "words:Anything else?", "end"), events.log)
    }

    @Test fun explicitStreamFramesBoundATurnToo() {
        open()
        frame(JSONObject().put("type", "beginning_of_stream"))
        text("Hello")
        frame(JSONObject().put("type", "end_of_stream"))
        frame(JSONObject().put("type", "end_of_stream"))
        assertEquals(listOf("open", "start", "words:Hello", "end"), events.log)
    }

    @Test fun componentsReachTheApp() {
        open()
        frame(JSONObject().put("type", "widget_pending").put("widget", JSONObject().put("widget_id", "w1")))
        frame(JSONObject().put("type", "widget").put("widget", JSONObject().put("widget_id", "w1").put("kind", "choices")))
        frame(JSONObject().put("type", "widget"))
        assertEquals(listOf("open", "pending", "widget"), events.log)
        assertEquals("choices", events.widgets.single().getString("kind"))
    }

    @Test fun actionsAreAnsweredOnEveryPath() {
        open()
        frame(JSONObject().put("type", "app_action").put("action", JSONObject().put("action_id", "a1").put("name", "track_order").put("arguments", JSONObject())))
        var result = socket.frames().last()
        assertEquals("app_action_result", result.getString("type"))
        assertEquals("a1", result.getString("action_id"))
        assertEquals("ok", result.getString("status"))
        assertEquals("Done.", result.getString("message"))
        // A handler that never answers is answered for, before the runtime's six seconds.
        runner = { _, _, _ -> }
        frame(JSONObject().put("type", "app_action").put("action", JSONObject().put("action_id", "a2").put("name", "slow")))
        sched.advance(CallFrames.ACTION_ANSWER_BY_MS)
        result = socket.frames().last()
        assertEquals("a2", result.getString("action_id"))
        assertEquals("error", result.getString("status"))
        runner = { _, _, _ -> throw IllegalStateException("boom") }
        frame(JSONObject().put("type", "app_action").put("action", JSONObject().put("action_id", "a3").put("name", "broken")))
        assertEquals("error", socket.frames().last().getString("status"))
    }

    @Test fun whatTheAppSendsIsTheRuntimesShape() {
        val s = open()
        s.reportEvent("component_dismissed", mapOf("detail" to "closed", "quiet" to true))
        sched.drain()
        val ev = socket.frames().last()
        assertEquals("app_event", ev.getString("type"))
        assertEquals("component_dismissed", ev.getJSONObject("event").getString("name"))
        assertEquals("closed", ev.getJSONObject("event").getString("detail"))
        assertTrue(ev.getJSONObject("event").getBoolean("quiet"))
        s.submitWidget("w1", mapOf("chosen" to "gold", "label" to "Gold"), "I'll go with Gold.")
        sched.drain()
        val two = socket.frames().takeLast(2)
        assertEquals("widget_result", two[0].getString("type"))
        assertEquals("w1", two[0].getString("widget_id"))
        assertEquals("gold", two[0].getJSONObject("data").getString("chosen"))
        assertEquals("the sentence that moves the conversation", "I'll go with Gold.", two[1].getString("data"))
        s.sendContext(JSONObject().put("context", JSONObject().put("screen", "checkout")).put("seq", 9))
        sched.drain()
        assertEquals("checkout", socket.frames().last().getJSONObject("context").getString("screen"))
    }

    @Test fun anEventCarryingANumberJsonCannotHoldStillReachesTheAgent() {
        val s = open()
        s.reportEvent("weighed", mapOf("detail" to "Weighed in", "bmi" to Double.NaN, "cooldown_seconds" to 0))
        sched.drain()
        val ev = socket.frames().last()
        assertEquals("app_event", ev.getString("type"))
        assertEquals("weighed", ev.getJSONObject("event").getString("name"))
        assertTrue("null, as JSON has no NaN — not an event lost on the session's thread", ev.getJSONObject("event").isNull("bmi"))
        assertEquals(0, ev.getJSONObject("event").getInt("cooldown_seconds"))
    }

    @Test fun closingSaysStopThenCloses() {
        val s = open()
        s.close(); sched.drain()
        assertEquals("stop", socket.types().last())
        assertNull(socket.closed)
        sched.advance(CallFrames.CLOSE_AFTER_STOP_MS)
        assertEquals(1000, socket.closed)
        listener!!.onClosed(1000, ""); sched.drain()
        assertEquals("closing is not reported as a drop", listOf("open"), events.log)
    }

    @Test fun aDropHandsBackWhatNeverWentOut() {
        val s = open()
        text("Let me check")
        listener!!.onFailure(java.io.IOException("reset")); sched.drain()
        // The live turn ends with the connection.
        assertEquals(listOf("open", "start", "words:Let me check", "end", "closed:1006"), events.log)
        s.say("are you there?"); sched.drain()
        assertTrue("a closed session sends nothing", socket.types().none { it == "text" })
        val fresh = ChatTest()
        val held = fresh.session(outbox = listOf("are you there?"))
        held.start(); fresh.sched.drain()
        fresh.listener!!.onClosed(1001, "going away"); fresh.sched.drain()
        assertEquals("refused before it opened", listOf("failed"), fresh.events.log)
    }

    @Test fun theServerClosingCleanlyIsReportedWithItsCode() {
        val s = session()
        s.start(); sched.drain()
        s.say("held")
        listener!!.onOpen(null); sched.drain()
        sched.advance(TextChatSession.OPENING_WAIT_MS) // no opening came: what waited went out
        socket.closed = 0 // the socket is gone: the next line cannot be written
        s.say("never written"); sched.drain()
        listener!!.onClosed(1000, ""); sched.drain()
        assertEquals("closed:1000", events.log.last())
        assertEquals(listOf("never written"), events.unsent)
    }

    // ── a line that says nothing (as on a call: CallEngineFixesTest) ──

    @Test fun nothingArrivingForTwoPingPeriodsIsADropAndWhatWasSaidSinceGoesAgain() {
        val s = open()
        s.say("Where is my order?"); sched.drain()
        text("It is due Monday.<end_of_stream>") // so that line arrived
        sched.advance(10_000)
        s.say("And the refund?"); sched.drain()
        s.submitWidget("w1", mapOf("ok" to true), "Yes, please"); sched.drain()
        sched.advance(39_999)
        assertNull("49.999 s of quiet", socket.closed)
        sched.advance(1)
        assertEquals("closed:1006", events.log.last())
        assertEquals(listOf("And the refund?", "Yes, please"), events.unsent)
        assertEquals("they are shown as sent, and are not", events.unsent, events.unheard)
        assertEquals("closed for good", 1000, socket.closed)
        sched.advance(120_000)
        assertEquals("decided once", 1, events.log.count { it.startsWith("closed") })
    }

    @Test fun aPongKeepsTheChatAndSaysThatTheLineArrived() {
        val s = open()
        s.say("hello"); sched.drain()
        sched.advance(25_000)
        frame(JSONObject().put("type", "pong")) // t = 25 s
        sched.advance(49_999)
        assertNull(socket.closed)
        sched.advance(1)
        assertEquals("closed:1006", events.log.last())
        assertEquals("Graine had it: it does not go twice", emptyList<String>(), events.unsent)
        assertEquals(emptyList<String>(), events.unheard)
    }

    @Test fun theQuietOfAPhoneThatHadTheAppAsleepIsNotADropUntilAPingGoesUnanswered() {
        val s = open()
        s.say("hello"); sched.drain()
        sched.sleep(100_000) // no ping went out, so nothing answered
        sched.advance(200) // the app is back: the late timers run, and the ping goes
        assertEquals(1, socket.sent.count { it == CallFrames.PING })
        frame(JSONObject().put("type", "pong"))
        sched.advance(25_000)
        assertNull("the line was good all along", socket.closed)
        // Asleep up to just before the check itself, on a line that is gone: the ping it sent first has its own period.
        val other = ChatTest()
        val o = other.open()
        o.say("are you there?"); other.sched.drain()
        other.sched.sleep(49_900)
        other.sched.advance(24_999)
        assertNull("asked 24.999 s ago", other.socket.closed)
        other.sched.advance(1)
        assertEquals("closed:1006", other.events.log.last())
        assertEquals(listOf("are you there?"), other.events.unsent)
    }

    @Test fun aQuietLineHandsBackWhatWaitedForTheOpeningAfterWhatWentOut() {
        val s = open()
        s.say("first"); sched.drain()
        socket.closed = 0 // nothing more can be written on it
        s.say("second"); sched.drain()
        sched.advance(CallFrames.LIVENESS_MS)
        assertEquals(listOf("first", "second"), events.unsent)
        assertEquals(listOf("first"), events.unheard)
    }

    @Test fun aChatThatIsOverNeverTripsTheCheckAndWhatWasForgottenNeverGoesAgain() {
        open().close(); sched.drain()
        sched.advance(200_000)
        assertEquals(listOf("open"), events.log)
        val other = ChatTest()
        val s = other.open()
        s.say("forget this"); other.sched.drain()
        s.forgetSaid(); other.sched.drain()
        other.sched.advance(CallFrames.LIVENESS_MS)
        assertEquals("closed:1006", other.events.log.last())
        assertEquals(emptyList<String>(), other.events.unsent)
    }

    @Test fun linesThatGoAgainAreTheLastOnesSaidAndNoOther() {
        val t = ChatTranscript()
        t.customer("yes", 0)
        t.agentWords("Shall I?", 0); t.agentTurnEnd()
        t.customer("yes", 0)
        t.customer("now", 0)
        t.customer("yes", 0)
        t.waitAgain(listOf("now", "a component's answer, never drawn", "yes"))
        val sending = GraineChatTurn.Delivery.SENDING
        val sent = GraineChatTurn.Delivery.SENT
        assertEquals(listOf(sent, sent, sending, sending), t.lines.filter { it.role == Role.CUSTOMER }.map { it.delivery })
        assertEquals(listOf("now", "yes"), t.waiting())
        t.waitAgain(listOf("Shall I?", "yes")) // nothing above the agent's last turn
        assertEquals(sent, t.lines.first().delivery)
    }

    // ── the agent's opening first (contract/DESIGN.md) ──
    // A client's app, 10 Dec 2026: "hello" typed as the chat opened came back with the welcome under it, as if the
    // welcome answered it, then the reply.

    @Test fun withNoOpeningTheWaitingLinesGoAfterTwoSeconds() {
        val s = session(outbox = listOf("hello"))
        s.start(); sched.drain()
        listener!!.onOpen(null); sched.drain()
        sched.advance(TextChatSession.OPENING_WAIT_MS - 1)
        assertEquals(listOf("init", "app_context"), socket.types())
        sched.advance(1)
        assertEquals(listOf("init", "app_context", "text"), socket.types())
        s.say("are you there?"); sched.drain()
        assertEquals("then lines go as they are typed", listOf("init", "app_context", "text", "text"), socket.types())
    }

    @Test fun aHistoryStandsInForTheWelcomeAndTheWaitingLinesGoAtOnce() {
        val s = session(outbox = listOf("hello"))
        s.start(); sched.drain()
        listener!!.onOpen(null); sched.drain()
        frame(JSONObject().put("type", "history").put("turns", org.json.JSONArray()).put("continued", true))
        assertEquals(listOf("init", "app_context", "text"), socket.types())
    }

    @Test fun aLineTypedWhileTheyWaitGoesAfterThemAndAnOpeningStillBeingWrittenWaitsTwoSeconds() {
        val s = session(outbox = listOf("hello"))
        s.start(); sched.drain()
        listener!!.onOpen(null); sched.drain()
        text("<beginning_of_stream>Hi! I'm ")
        s.say("anyone?"); sched.drain()
        assertEquals(listOf("init", "app_context"), socket.types())
        sched.advance(TextChatSession.OPENING_WAIT_MS)
        assertEquals(listOf("hello", "anyone?"), socket.frames().drop(2).map { it.getString("data") })
    }

    @Test fun aLineTypedJustAfterItConnectedWaitsForTheWelcomeToo() {
        val s = connect()
        s.say("hello"); sched.drain()
        assertEquals("the welcome is still to come", listOf("init", "app_context"), socket.types())
        text("<beginning_of_stream>")
        text("Hi! I'm Asha.")
        assertEquals("and is still being said", listOf("init", "app_context"), socket.types())
        text("<end_of_stream>")
        assertEquals(listOf("init", "app_context", "text"), socket.types())
        s.say("where is my order?"); sched.drain()
        assertEquals("then lines go as they are typed", listOf("hello", "where is my order?"), socket.frames().drop(2).map { it.getString("data") })
    }

    @Test fun anEndMarkerOnItsOwnSaysTheAgentOpensWithNothing() {
        val s = connect(session(outbox = listOf("hello")))
        s.say("anyone?"); sched.drain()
        frame(JSONObject().put("type", "end_of_stream"))
        assertEquals(listOf("hello", "anyone?"), socket.frames().drop(2).map { it.getString("data") })
        assertEquals("not a turn of the agent's", listOf("open"), events.log)
    }

    @Test fun onlyATurnMarkedBeforeItIsOverIsTheOpening() {
        connect()
        text("Hi!"); text("<end_of_stream>")
        assertEquals("words with no start marker promise no end: the customer's next line ends them", listOf("open", "start", "words:Hi!", "end"), events.log)
        events.log.clear()
        connect()
        text("<beginning_of_stream>Hi!<end_of_stream>")
        text("<beginning_of_stream>And another thing.")
        assertEquals(listOf("open", "opening", "words:Hi!", "end", "start", "words:And another thing."), events.log)
    }

    @Test fun aComponentsSentenceWaitsItsTurnAndItsAnswerGoesAtOnce() {
        val s = connect()
        s.say("hello")
        s.submitWidget("w1", mapOf("chosen" to "gold"), "I'll go with Gold."); sched.drain()
        assertEquals(listOf("init", "app_context", "widget_result"), socket.types())
        text("<end_of_stream>")
        assertEquals(listOf("hello", "I'll go with Gold."), socket.frames().drop(3).map { it.getString("data") })
    }

    @Test fun withNothingTypedNothingGoesWhenTheOpeningIsOver() {
        connect()
        text("<beginning_of_stream>Hi!<end_of_stream>")
        sched.advance(TextChatSession.OPENING_WAIT_MS)
        assertEquals(listOf("init", "app_context"), socket.types())
    }

    @Test fun aLineStillWaitingWhenTheConnectionDropsIsHandedBack() {
        val s = connect()
        s.say("hello"); sched.drain()
        listener!!.onClosed(1006, ""); sched.drain()
        assertEquals(listOf("hello"), events.unsent)
        sched.advance(TextChatSession.OPENING_WAIT_MS)
        assertTrue("and never goes out on the connection that dropped", socket.types().none { it == "text" })
    }

    @Test fun anOpeningSaidBeforeTheWaitingLinesWentIsDrawnAboveThem() {
        val t = ChatTranscript()
        t.customer("hello", 0, delivery = GraineChatTurn.Delivery.SENDING)
        t.opened()
        assertTrue("the opening is the agent's own, not an answer", t.agentTurnStart(1))
        t.agentWords("Hi! I'm Asha.", 1)
        t.agentTurnEnd()
        assertEquals(listOf("Hi! I'm Asha.", "hello"), t.lines.map { it.text })
        t.deliver(GraineChatTurn.Delivery.SENDING, GraineChatTurn.Delivery.SENT)
        assertFalse("the reply answers the line", t.agentTurnStart(2))
        t.agentWords("How can I help with your order?", 2)
        t.agentTurnEnd()
        assertEquals(listOf("Hi! I'm Asha.", "hello", "How can I help with your order?"), t.lines.map { it.text })
    }

    @Test fun aLineTypedWhileTheOpeningIsWrittenLeavesItWhole() {
        val t = ChatTranscript()
        t.customer("hello", 0, delivery = GraineChatTurn.Delivery.SENDING)
        t.opened()
        t.agentTurnStart(1)
        t.agentWords("Hi! ", 1)
        t.customer("anyone there?", 2, delivery = GraineChatTurn.Delivery.SENDING)
        assertTrue("the opening is still being written", t.agentLive)
        t.agentWords("I'm Asha.", 3)
        t.agentTurnEnd()
        assertEquals(listOf("Hi! I'm Asha.", "hello", "anyone there?"), t.lines.map { it.text })
    }

    @Test fun aLineTypedWhileTheWelcomeIsTheLastThingOnScreenLeavesItWhole() {
        val t = ChatTranscript()
        t.opened()
        t.agentTurnStart(1)
        t.agentWords("Hi! ", 1)
        t.customer("hello", 2, delivery = GraineChatTurn.Delivery.SENDING)
        t.agentWords("I'm Asha.", 3)
        t.agentTurnEnd()
        assertEquals("one welcome, not two halves", listOf("Hi! I'm Asha.", "hello"), t.lines.map { it.text })
        // Sent, a line still ends what the agent was writing: the customer moved on.
        t.deliver(GraineChatTurn.Delivery.SENDING, GraineChatTurn.Delivery.SENT)
        t.agentTurnStart(4)
        t.agentWords("Let me check", 4)
        t.customer("never mind", 5)
        assertFalse(t.agentLive)
    }

    @Test fun anOpeningThatIsAComponentIsDrawnAboveTheWaitingLinesToo() {
        val t = ChatTranscript()
        t.customer("hello", 0, delivery = GraineChatTurn.Delivery.SENDING)
        t.opened()
        t.component(GraineWidget.adopt(JSONObject().put("widget_id", "plans:1").put("kind", "choices"), "https://www.graine.ai")!!, 1)
        assertEquals(listOf(Role.AGENT, Role.CUSTOMER), t.lines.map { it.role })
        assertTrue(t.lines.first().proactive)
    }

    @Test fun aTurnAfterTheLinesWentIsTheirAnswerAndStaysUnderThem() {
        val t = ChatTranscript()
        t.customer("hello", 0, delivery = GraineChatTurn.Delivery.SENDING)
        t.opened()
        t.deliver(GraineChatTurn.Delivery.SENDING, GraineChatTurn.Delivery.SENT)
        assertFalse(t.agentTurnStart(1))
        t.agentWords("Hi! How can I help?", 1)
        assertEquals(listOf("hello", "Hi! How can I help?"), t.lines.map { it.text })
    }

    @Test fun aSocketThatNeverOpensFailsInFifteenSeconds() {
        val s = session()
        s.start(); sched.drain()
        sched.advance(CallFrames.OPEN_TIMEOUT_MS)
        assertEquals(listOf("failed"), events.log)
        assertEquals(1000, socket.closed)
    }

    // ── one bubble per turn ────────────────────────────────────────────────

    @Test fun eachAgentTurnIsItsOwnBubble() {
        val t = ChatTranscript()
        t.customer("Where is my order?", 0)
        assertTrue("the typing indicator, from the moment they send", t.awaitingReply)
        assertFalse("an answer is not volunteered", t.agentTurnStart(1))
        assertTrue("a turn with no words yet is still the typing indicator", t.typing)
        assertTrue("and is not a line", t.lines.none { it.role == Role.AGENT })
        t.agentWords("It ships ", 1)
        assertFalse("words stop the typing indicator", t.awaitingReply)
        assertFalse(t.typing)
        t.agentWords("today.", 1)
        val turn = t.lines.last()
        assertEquals(Role.AGENT, turn.role)
        assertEquals("It ships today.", turn.text)
        assertTrue(turn.live)
        assertEquals(java.util.Date(1), turn.at)
        assertFalse("an answer is not proactive", turn.proactive)
        assertEquals("t2", turn.id)
        t.agentTurnEnd()
        assertEquals("solid once its turn ends", false, t.lines.last().live)
        // A second reply, with nothing typed between: a second bubble, never merged into the first.
        assertTrue("the agent speaking first is volunteering", t.agentTurnStart(2))
        t.agentWords("Anything else?", 2)
        t.agentTurnEnd()
        assertEquals(listOf("Where is my order?", "It ships today.", "Anything else?"), t.lines.map { it.text })
        assertTrue(t.lines.none { it.live })
        assertTrue("the second reply was volunteered", t.lines.last().proactive)
        assertEquals("ids are stable and distinct", t.lines.map { it.id }.toSet().size, t.lines.size)
    }

    @Test fun aCustomersMessageSaysWhereItIs() {
        val t = ChatTranscript()
        t.customer("typed offline", 0, delivery = GraineChatTurn.Delivery.SENDING)
        t.customer("typed offline too", 1, delivery = GraineChatTurn.Delivery.SENDING)
        assertTrue(t.deliver(GraineChatTurn.Delivery.SENDING, GraineChatTurn.Delivery.FAILED))
        assertEquals(listOf(GraineChatTurn.Delivery.FAILED, GraineChatTurn.Delivery.FAILED), t.lines.map { it.delivery })
        t.deliver(GraineChatTurn.Delivery.FAILED, GraineChatTurn.Delivery.SENDING)
        t.deliver(GraineChatTurn.Delivery.SENDING, GraineChatTurn.Delivery.SENT)
        assertTrue(t.lines.all { it.delivery == GraineChatTurn.Delivery.SENT })
        assertFalse("nothing left to move", t.deliver(GraineChatTurn.Delivery.SENDING, GraineChatTurn.Delivery.SENT))
    }

    @Test fun aComponentBelongsToTheTurnThatDrewIt() {
        val widget = GraineWidget.adopt(JSONObject().put("widget_id", "plans:1").put("kind", "choices"), "https://www.graine.ai")!!
        val t = ChatTranscript()
        t.customer("Which plan?", 0)
        t.agentTurnStart(1)
        t.agentWords("Here are your options.", 1)
        t.component(widget, 2)
        assertEquals(widget, t.lines.last().component)
        assertEquals(2, t.lines.size)
        // The agent drew one with nothing said since the customer spoke: a turn of its own, words or not.
        t.customer("And the cheapest?", 3)
        t.component(widget, 4)
        assertEquals(4, t.lines.size)
        assertEquals("", t.lines.last().text)
        assertEquals(widget, t.lines.last().component)
        assertFalse("a component is not the typing indicator", t.typing)
    }

    @Test fun aTurnOfMarkersAloneLeavesNoEmptyBubble() {
        val t = ChatTranscript()
        t.agentTurnStart(0)
        t.agentTurnEnd()
        assertTrue(t.lines.isEmpty())
        t.agentWords("no start marker came", 0)
        assertEquals(1, t.lines.size)
        assertTrue(t.lines[0].live)
        // The customer typing closes whatever the agent was writing.
        t.customer("ok", 5)
        assertEquals(listOf(false, false), t.lines.map { it.live })
    }

    @Test fun theTypingIndicatorGivesUpAfterTwelveSeconds() {
        val t = ChatTranscript()
        t.customer("hello?", 1_000)
        assertEquals(1_000 + Widgets.AWAITING_REPLY_MS, t.nextDeadline())
        assertFalse(t.tick(1_000 + Widgets.AWAITING_REPLY_MS - 1))
        assertTrue(t.tick(1_000 + Widgets.AWAITING_REPLY_MS))
        assertFalse(t.awaitingReply)
        assertNull(t.nextDeadline())
        t.customer("hello again", 20_000)
        t.disconnected()
        assertFalse("a dropped chat is not typing", t.awaitingReply)
    }

    @Test fun theTranscriptIsBounded() {
        val t = ChatTranscript(cap = 3)
        for (i in 1..5) t.customer("line $i", i.toLong())
        assertEquals(listOf("line 3", "line 4", "line 5"), t.lines.map { it.text })
        t.clear()
        assertTrue(t.lines.isEmpty())
    }

    @Test fun aDroppedChatComesBackOnALadderAndStops() {
        val r = ChatReconnect(random = { 0.5 })
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 15_000L), List(6) { r.next()!! })
        assertNull(r.next())
        assertTrue(r.exhausted)
        r.reset()
        assertEquals(1_000L, r.next())
        r.next()
        r.worked()
        assertEquals("a reply came: a later drop starts over", 1_000L, r.next())
        // Jittered: a thousand phones back from one outage do not reconnect in the same second.
        assertEquals(750L, ChatReconnect(random = { 0.0 }).next())
        assertEquals(1_250L, ChatReconnect(random = { 1.0 }).next())
    }

    @Test fun inboundFramesAreTyped() {
        assertTrue(ChatInbound.parse("not json") == null)
        assertEquals(ChatInbound.Ignored, ChatInbound.parse("""{"type":"pong"}"""))
        assertEquals(ChatInbound.Ignored, ChatInbound.parse("""{"type":"app_action"}"""))
        assertEquals(ChatInbound.TurnStart, ChatInbound.parse("""{"type":"beginning_of_stream"}"""))
        assertTrue(ChatInbound.parse("""{"type":"widget_pending"}""") is ChatInbound.WidgetPending)
        assertEquals("wss://ws.graine.ai/chat/v1/a%20b?text_chat=1", ChatUrls.direct(null, "https://www.graine.ai", "a b"))
    }
}
