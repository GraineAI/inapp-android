@file:OptIn(GraineRtcInternal::class)

package ai.graine.inapp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A CONFIG POINTED AT ITS OWN INSTALL TAKES EVERY ADDRESS FROM IT (docs: "Use your own Graine
 * install"). `GraineConfig.baseUrl` is the one address an app gives; the session's answer names
 * the only other one, the install's socket host (`wsHost`). Every URL the SDK builds from them —
 * the logo, glyphs and typefaces, the engine page, the direct sockets and the call's control
 * channel, the calls host's agents — is pinned here for an install's addresses, and the hosted
 * defaults are pinned unchanged beside them.
 */
class OwnInstallTest {
    private val own = "https://agents.example.com"
    private val ownWs = "wss://api.agents.example.com"

    @Test
    fun theLogoGlyphsAndTypefacesComeFromTheInstall() {
        val logo = JSONObject("""{"logo":"org/wordmark.png"}""")
        assertEquals("$own/api/embed/logo?k=org%2Fwordmark.png",
            Appearance.resolve(logo, Appearance.DEFAULT_ACCENT, "Assistant", origin = "$own/").logoUrl)
        val glyph = Design.glyphUrl(own, "mic", "#FFFFFF", 96.0, 2.0)
        assertTrue(glyph, glyph.startsWith("$own/api/embed/glyph?id=mic&"))
        val face = Fonts.faceFor("Inter", 400, own)
        assertTrue("$face", face != null && face.url.startsWith("$own/api/embed/font?f=Inter&w=400"))
        // Hosted, as before.
        assertEquals("https://www.graine.ai/api/embed/logo?k=org%2Fwordmark.png",
            Appearance.resolve(logo, Appearance.DEFAULT_ACCENT, "Assistant").logoUrl)
    }

    @Test
    fun theEnginePageIsTheInstallsOwn() {
        val url = Protocol.engineUrl("$own/", "w", Transport.WEBSOCKET, "local", true, "pk_live_x", null)
        assertTrue(url, url.startsWith("$own/embed/w?mode=voice&"))
    }

    @Test
    fun theSocketsAreTheOnesTheInstallNames() {
        val session = SessionFetch.parse(JSONObject("""{"agentId":"a","webcallAgentId":"w","wsHost":"$ownWs/"}"""))
        assertEquals("$ownWs/", session.wsHost)
        assertEquals("$ownWs/chat/v1/w?webcall=1", CallUrls.direct(session.wsHost, own, "w"))
        assertEquals("$ownWs/chat/v1/w?text_chat=1", ChatUrls.direct(session.wsHost, own, "w"))
        assertEquals("$ownWs/control/v1/s1", RtcControl.url(session.wsHost, "s1", own))
    }

    // ── no host named: an error the app sees, never Graine's cloud ─────────

    @Test
    fun onlyGrainesOwnAddressesAreGrainesPlatform() {
        // Graine's own platform, exactly; its other names are built from that list, so the package spells out no host
        // but the ones it may name.
        assertEquals(setOf("graine.ai", "www.graine.ai", "app.graine.ai"), CallUrls.GRAINE_CLOUD_HOSTS)
        val platform = CallUrls.GRAINE_CLOUD_HOSTS.sorted().map { "https://" + it }
        for (hosted in platform + listOf("https://www.graine.ai/", "HTTPS://WWW.GRAINE.AI", " https://www.graine.ai ", "https://www.graine.ai:443")) {
            assertTrue(hosted, CallUrls.isGraineCloud(hosted))
        }
        for (other in listOf(own, "$own/", "http://www.graine.ai", "https://www.graine.ai:8443", "https://" + "acme.graine.ai",
                             "https://graine.ai.example.com", "https://www.graine.ai" + ".", "www.graine.ai", "", "not a url")) {
            assertFalse(other, CallUrls.isGraineCloud(other))
        }
    }

    @Test
    fun anInstallsConversationHostIsOnlyTheOneItsSessionNames() {
        assertEquals(ownWs, CallUrls.socketHost(ownWs, own))
        assertEquals("ws://install.example:8080/", CallUrls.socketHost(" ws://install.example:8080/ ", own))
        // Missing, or not a WebSocket address: none — the conversation is not opened, on Graine's host or any other.
        for (missing in listOf(null, "", "   ", "https://api.agents.example.com", "api.agents.example.com", "wss://", "not a url")) {
            assertNull("$missing", CallUrls.socketHost(missing, own))
            assertNull("$missing", CallUrls.direct(missing, own, "w"))
            assertNull("$missing", ChatUrls.direct(missing, own, "w"))
            assertNull("$missing", RtcControl.url(missing, "s1", own))
        }
        // A session's wsHost that is not a WebSocket address is not kept at all.
        assertNull(SessionFetch.parse(JSONObject("""{"agentId":"a","wsHost":"https://api.agents.example.com"}""")).wsHost)
        // Graine's own platform, exactly as before: the session's host as it came, else Graine's.
        val hosted = "https://www.graine.ai"
        assertEquals("wss://ws.graine.ai", CallUrls.socketHost(null, hosted))
        assertEquals("wss://ws.graine.ai", CallUrls.socketHost(" ", hosted))
        assertEquals("wss://ws.graine.ai/", CallUrls.socketHost("wss://ws.graine.ai/", hosted))
        assertEquals("wss://ws.graine.ai/control/v1/s1", RtcControl.url(null, "s1", hosted))
    }

    private val sched = ManualScheduler()
    private var opened: String? = null
    private val tickets = mutableListOf<String>()

    private object NoSocket : CallSocket {
        override fun send(text: String): Boolean = false
        override fun close(code: Int, reason: String) {}
    }

    private object SilentAudio : CallAudioIO {
        override fun startCapture(onFrame: (ShortArray) -> Unit, onFailed: () -> Unit) {}
        override fun play(pcm: ShortArray, sampleRate: Int) {}
        override fun clear() {}
        override fun bufferedSeconds(): Double = 0.0
        override fun stop() {}
    }

    /** What the install's ticket route answers: no gateway here (503), or the install's own socket. */
    private var ticket = HttpReply(503, """{"error":"Connection tickets aren't available on this deployment."}""")
    private val http = HttpPost { url, _ -> tickets += url; ticket }
    private val openSocket: (String, List<String>, CallSocketListener) -> CallSocket = { url, _, _ -> opened = url; NoSocket }

    private fun call(baseUrl: String, wsHost: String?, failures: MutableList<String>): VoiceCallSession =
        VoiceCallSession(
            CallSessionConfig(baseUrl, "pk_live_x", "agent_1", "web_1", wsHost, emptyMap(), emptyMap()),
            CallSessionDeps(scheduler = sched, audio = SilentAudio, http = http, openSocket = openSocket, io = { it() }),
            object : CallSessionEvents { override fun onFailed(error: String) { failures += error } },
        )

    @Test
    fun anInstallCallWithNoHostFailsWithTheReasonAndOpensNothing() {
        val failures = mutableListOf<String>()
        call(own, null, failures).start(); sched.drain()
        assertEquals(listOf("$own/api/embed/ticket"), tickets)
        assertNull("no socket: not on Graine's host, not on any other", opened)
        assertEquals(listOf(CallUrls.NO_SOCKET_HOST), failures)
    }

    @Test
    fun anInstallCallWithNoHostStillOpensOnTheInstallsTicket() {
        ticket = HttpReply(200, """{"ticket":"tkt_1","wsUrl":"wss://api.agents.example.com/embed/v1/web_1"}""")
        val failures = mutableListOf<String>()
        call(own, null, failures).start(); sched.drain()
        assertEquals("wss://api.agents.example.com/embed/v1/web_1", opened)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aHostedCallWithNoHostStillDialsGrainesOwnAsBefore() {
        val failures = mutableListOf<String>()
        call("https://www.graine.ai", null, failures).start(); sched.drain()
        assertTrue("$opened", opened!!.startsWith("wss://ws.graine.ai/chat/v1/web_1?webcall=1"))
        assertTrue(failures.isEmpty())
    }

    @Test
    fun anInstallChatWithNoHostFailsWithTheReasonAndOpensNothing() {
        val failures = mutableListOf<String>()
        TextChatSession(
            ChatSessionConfig(own, "pk_live_x", "agent_1", "web_1", null, emptyMap()),
            ChatSessionDeps(scheduler = sched, http = http, openSocket = openSocket, io = { it() }),
            object : ChatSessionEvents { override fun onFailed(error: String) { failures += error } },
        ).start(); sched.drain()
        assertNull("no socket: not on Graine's host, not on any other", opened)
        assertEquals(listOf(CallUrls.NO_SOCKET_HOST), failures)
        // Hosted, as before: the same answer opens Graine's own socket.
        TextChatSession(
            ChatSessionConfig("https://www.graine.ai", "pk_live_x", "agent_1", "web_1", null, emptyMap()),
            ChatSessionDeps(scheduler = sched, http = http, openSocket = openSocket, io = { it() }),
            object : ChatSessionEvents {},
        ).start(); sched.drain()
        assertTrue("$opened", opened!!.startsWith("wss://ws.graine.ai/chat/v1/web_1?text_chat=1"))
    }

    @Test
    fun anInstallWebRtcCallWithNoHostFallsBackBeforeAnythingIsMintedOrOpened() {
        val env = RtcEnv(
            scheduler = sched,
            createPeer = { _, _ -> throw AssertionError("no peer connection") },
            http = HttpPost { url, _ -> throw AssertionError("nothing minted: $url") },
            io = { it() },
            openSip = { url, _, _ -> throw AssertionError("no SIP socket: $url") },
            openControl = { url, _ -> throw AssertionError("no control channel: $url") },
        )
        val request = RtcCallRequest(own, "pk_live_x", emptyMap(), null, "call_1", wsHost = null)
        val fallbacks = mutableListOf<Pair<String, String>>()
        RtcCallSession(request, env).dial(RtcDialDeps({ _, _, answer -> answer(ActionResult.ok()) }, { null }, wsHost = null),
            object : RtcCallSession.Listener {
                override fun onFallback(reason: String, detail: String) { fallbacks += reason to detail }
            })
        sched.drain()
        assertEquals("to the WebSocket, as any failure before media", listOf(RtcFallback.ERROR to CallUrls.NO_SOCKET_HOST), fallbacks)
    }

    @Test
    fun theCallsHostGivesEveryAgentTheInstallsAddress() {
        val options = CallsHostOptions.parse(mapOf(
            "publishableKey" to "pk_live_a", "displayName" to "Acme Assistant", "baseUrl" to "$own/",
            "agents" to mapOf("support" to mapOf("publishableKey" to "pk_live_b")),
        ))
        assertEquals(own, options.baseUrl)
        assertEquals(own, options.agents.getValue("support").baseUrl)
        // Without one, the hosted platform, as before.
        assertEquals("https://www.graine.ai",
            CallsHostOptions.parse(mapOf("publishableKey" to "pk_live_a", "displayName" to "Acme Assistant")).baseUrl)
    }
}
