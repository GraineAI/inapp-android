@file:OptIn(GraineRtcInternal::class)

package ai.graine.inapp

import android.app.Activity
import android.app.Application
import org.json.JSONArray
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
 * A CONVERSATION THAT STARTS BEFORE THE AGENT'S SETTINGS ARE HERE IS STILL THE
 * USER'S (0.15.9). The settings name the trait that identifies them, so a call
 * tapped as the app opened — or answered as a push woke it — went out as
 * nobody's: Call History said the app sent no user ID, nothing was remembered,
 * and the identifier sat among the prompt's variables. Either call starts at
 * once, as it always did, on the settings kept from an earlier launch — and
 * those now stand in for everything it takes from them. Only a phone that has
 * none waits for the network, and one whose copy an older SDK kept, which does
 * not say who the user is, gives them a second.
 *
 * Real agents and real calls (GraineCalls), one phone across two launches: the
 * settings answer when the test says so, the SBC, the peer and the web routes
 * are faked, and nothing reaches a host. The iOS SDK's CallBeforeSettingsTests.
 */
class CallBeforeSettingsTest {
    /** What carries the call: the WebRTC module in the app, or the voice socket without it. */
    private enum class Road { WEBRTC, SOCKET }

    private class TestApp : Application() {
        var lifecycle: ActivityLifecycleCallbacks? = null
        override fun getPackageName(): String = "com.acme.app"
        override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) { lifecycle = callback }
    }

    /** The phone under the call: unlocked, and audio that does nothing. */
    private class FakePhone : CallPhone {
        override fun locked(): Boolean = false
        override fun route(onInterruption: (CallInterruption) -> Unit, onSpeaker: (Boolean) -> Unit): CallRoute = object : CallRoute {
            override fun acquire(speaker: Boolean, byDefault: Boolean): Boolean { onSpeaker(speaker); return true }
            override fun setSpeaker(on: Boolean) = onSpeaker(on)
            override fun refresh() {}
            override fun reapply(): Boolean = true
            override fun release() {}
        }
        override fun audio(): CallAudioIO = object : CallAudioIO {
            override fun startCapture(onFrame: (ShortArray) -> Unit, onFailed: () -> Unit) {}
            override fun play(pcm: ShortArray, sampleRate: Int) {}
            override fun clear() {}
            override fun bufferedSeconds(): Double = 0.0
            override fun stop() {}
        }
    }

    /** The main thread on the test's clock: posts run when the test lets time pass. */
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

    /** One phone: what the launch before kept, and this launch, whose settings answer when the test says so. */
    private inner class Phone(val road: Road, before: JSONObject? = settings(), keptByAnOlderSdk: Boolean = false) {
        private val clock = ManualScheduler()
        private val main = TestMain(clock)
        private val app = TestApp()
        private val activity = object : Activity() {}
        private val device = DeviceStore(File(dir, "device-${++phones}.json"))
        private val slots = HashMap<String, String>()
        private val sbc = FakeSbc(password = "pw")
        private val sipSockets = mutableListOf<FakeSipSocket>()
        private val links = HashMap<FakeSipSocket, SbcLink>()
        private val peers = mutableListOf<FakePeer>()
        private var sessionIds = 0

        /** This launch's settings: the answer once there is one, and the work held until then. */
        private var answer: JSONObject? = null
        private var holding = false
        private val held = ArrayDeque<Runnable>()
        var asked = 0
            private set

        /** What the calls asked Graine for: the WebRTC mints, the voice socket's tickets, and everything else by its route. */
        val mints = mutableListOf<JSONObject>()
        val tickets: MutableList<JSONObject> = java.util.Collections.synchronizedList(mutableListOf())
        private val others: MutableList<Pair<String, JSONObject>> = java.util.Collections.synchronizedList(mutableListOf())

        private val http = HttpPost { url, json ->
            when {
                url.endsWith("/api/embed/rtc-session") -> { mints += JSONObject(json); HttpReply(200, credential().toString()) }
                // Refused, so the call ends there: what it asked with is what the test reads, and no socket is opened.
                url.endsWith("/api/embed/ticket") -> { tickets += JSONObject(json); HttpReply(403, "{\"code\":\"app_not_allowed\",\"error\":\"not here\"}") }
                else -> { others += url.substringAfter("/embed/") to JSONObject(json); HttpReply(200, "{\"ok\":true}") }
            }
        }

        val g: GraineInApp
        val outcomes = mutableListOf<GraineCallOutcome>()

        init {
            AppShared.reset()
            RtcModule.override = if (road == Road.SOCKET) null else object : GraineRtcMedia {
                override fun createPeer(context: android.content.Context, iceServers: List<GraineRtcIceServer>, listener: GraineRtcPeer.Listener): GraineRtcPeer =
                    error("the calls' world is the test's own (AgentEnv.rtcEnv)")
            }
            RtcModule.runsHereOverride = true
            if (before != null) {
                // The launch before: its settings are kept on the device.
                answer = before
                launch()
                assertTrue("kept", slots.isNotEmpty())
                // What 0.15.8 wrote: where the agent is, and nothing of who its users are to it.
                if (keptByAnOlderSdk) for ((slot, text) in slots.toMap()) {
                    slots[slot] = JSONObject(text).apply { for (k in listOf("identity", "variables", "security")) remove(k) }.toString()
                }
                AppShared.reset()
                asked = 0
            }
            answer = null
            holding = true
            g = launch()
            assertNull("this launch's settings are still on their way", g.session)
            g.calls.addListener(object : GraineCallListener {
                override fun onCallOutcome(callId: String, outcome: GraineCallOutcome) { outcomes += outcome }
            })
        }

        private fun launch(): GraineInApp {
            val made = GraineInApp.make(app, GraineConfig(WEB, "pk_a"), GraineInApp.DEFAULT) {
                AgentEnv(
                    main = main,
                    io = Executor { if (holding) held += it else it.run() },
                    http = http,
                    fetchSession = { _, _ -> asked++; answer ?: throw IllegalStateException("offline") },
                    scheduler = clock,
                    ticketIo = { it() },
                    device = device,
                    sessionCache = SessionCache(slotRead = { slots[it] }, slotWrite = { slot, text -> slots[slot] = text }),
                    fonts = false,
                    directMint = RtcDirectMint(http = object : RtcDirectHttp {
                        override fun get(url: String, timeoutMs: Int): HttpReply = HttpReply(404, "")
                        override fun post(url: String, json: String, timeoutMs: Int): HttpReply = HttpReply(200, "{\"direct\":null}")
                    }, clock = { 1_800_000_000_000L }, background = { it() }, timers = ManualScheduler()),
                    rtcEnv = { agent -> rtcEnv(agent) },
                    callPhone = FakePhone(),
                )
            }
            pump()
            return made
        }

        private fun rtcEnv(agent: GraineInApp) = RtcEnv(
            scheduler = clock,
            createPeer = { _, l -> FakePeer().also { it.listener = l; peers += it } },
            http = http,
            io = { it() },
            openSip = { url, protocols, l ->
                FakeSipSocket().also { s -> s.url = url; s.protocols = protocols; s.listener = l; sipSockets += s; clock.post { s.open() } }
            },
            openControl = { url, l -> FakeSipSocket().also { it.url = url; it.listener = l } },
            sipRandom = FixedSipRandom(),
            newSessionId = { String.format("%032x", ++sessionIds) },
            wallClock = { 1_800_000_000_000L },
            direct = agent.env.directMint,
        )

        /** Let the main thread, the calls' threads and the SBC run until nothing moves. */
        fun pump() {
            repeat(10) {
                clock.advance(0)
                for (s in sipSockets.toList()) links.getOrPut(s) { SbcLink(s, sbc, clock) }.pump()
                // The voice socket's ticket is asked for on a thread of its own.
                Thread.getAllStackTraces().keys.filter { it.name == "graine-call-ticket" }.forEach { it.join(5_000) }
            }
            clock.advance(0)
        }

        fun pass(ms: Long) { clock.advance(ms); pump() }

        /** This launch's settings arrive. */
        fun arrive(now: JSONObject = settings()) { answer = now; release() }

        /** They cannot be loaded. */
        fun refuse() { answer = null; release() }

        private fun release() {
            holding = false
            while (held.isNotEmpty()) held.removeFirst().run()
            pump()
        }

        /** The user taps Call, in the app in front: the conversation may start at once, as it does beside its service. */
        fun tap(reason: String = "refill"): String {
            inFront()
            return g.calls.startCall(activity, reason)!!.also { pump() }
        }

        fun inFront() { assertNotNull(g.calls); app.lifecycle!!.onActivityResumed(activity) }

        /** A call Graine rings, prepared as it rings. */
        fun ring(id: String) {
            assertTrue(g.calls.handlePush(mapOf("type" to "agent_call", "call_id" to id, "hosted" to "1", "reason" to "refill")))
            pump()
            assertEquals(GraineCallState.RINGING, g.calls.state)
        }

        fun answer() { inFront(); g.calls.answer(); pump() }

        /** The WebRTC calls dialled: the INVITEs sent, one for each Call-ID (the SBC asks for the password, so each is sent twice). */
        fun invites(): Int {
            peers.lastOrNull()?.candidate("srflx"); pump()
            return sipSockets.flatMap { it.requests("INVITE") }.map { it.header("Call-ID") }.distinct().size
        }

        /** What the call's conversation was asked for with, on either road. */
        val asks: List<JSONObject> get() = if (road == Road.WEBRTC) mints else tickets.toList()

        fun bodies(route: String): List<JSONObject> = others.toList().filter { it.first == route }.map { it.second }
    }

    private var phones = 0
    private val dir = java.nio.file.Files.createTempDirectory("graine-before-settings").toFile()
    private val asha = mapOf("patient_id" to "MRN-000982", "name" to "Asha")

    private fun settings(field: String? = "patient_id", clinic: String = "Graine Care", security: String? = null) = JSONObject(
        """{"agentId":"agent-a","webcallAgentId":"web-a","wsHost":"wss://ws.example.invalid","appearance":{"title":"A"},
            ${field?.let { "\"identity\":{\"field\":\"$it\",\"devicesPerUser\":2}," } ?: ""}"variables":{"clinic":"$clinic"},
            "calls":{"hosted":true,"platforms":["android"]}${security?.let { ",\"security\":$it" } ?: ""}}""",
    )

    private fun credential() = JSONObject()
        .put("server", Trace.SERVER).put("username", "web-XXXX").put("password", "pw").put("realm", Trace.REALM)
        .put("application_sid", Trace.APP_SID).put("agent_id", "agent-web-1").put("expires_at", "2099-01-01T00:00:00+00:00")
        .put("ice_servers", JSONArray().put(JSONObject().put("urls", "stun:stun.example.invalid:80")))

    private fun who(body: JSONObject): JSONObject? = body.optJSONObject("identity")

    /** What the agent is told: the mint's `variables`, the ticket's `metadata`. */
    private fun told(body: JSONObject): JSONObject = body.optJSONObject("variables") ?: body.optJSONObject("metadata") ?: JSONObject()

    /** The call is Asha's: named, the identifier in the identity alone, the agent's own defaults with it. */
    private fun isAshas(body: JSONObject, what: String, keptField: String? = null) {
        assertEquals("$what: the user", "MRN-000982", who(body)?.opt("value"))
        assertEquals("$what: the trait, only when an earlier launch's settings named it", keptField, who(body)?.opt("field"))
        assertFalse("$what: the identifier is never a variable", told(body).has("patient_id"))
        assertEquals("$what: the user's other traits are", "Asha", told(body).opt("name"))
        assertEquals("$what: the agent's own defaults are", "Graine Care", told(body).opt("clinic"))
        assertEquals("$what: the reason is", "refill", told(body).opt("call_reason"))
    }

    @Before fun fresh() = AppShared.reset()

    @After fun done() {
        AppShared.reset()
        RtcModule.override = null
        RtcModule.runsHereOverride = null
        dir.deleteRecursively()
    }

    // ── a call the user places ──────────────────────────────────────────────

    /** Tapped as the app opened, its settings still on their way: the call starts there and then, and is the user's. */
    @Test fun aCallPlacedAsTheAppOpensStartsAtOnceAndIsTheUsers() {
        for (road in Road.entries) {
            val phone = Phone(road)
            phone.g.identify(asha)
            val id = phone.tap()
            // Not a millisecond went by.
            assertNull("$road: this launch's settings are still on their way", phone.g.session)
            val ask = phone.asks.single()
            isAshas(ask, "$road", keptField = "patient_id")
            assertEquals("$road: the call", id, ask.getString("callId"))
            assertEquals("customer", told(ask).opt("who_called"))
            if (road == Road.WEBRTC) assertEquals("dialled at the tap", 1, phone.invites())
            // They arrive behind the call: it is not started twice, and from now on they say who the user is.
            phone.arrive()
            assertEquals("$road: one call", 1, phone.asks.size)
            assertEquals("$road: the settings the app asked for as it opened, asked for once", 1, phone.asked)
            assertEquals("MRN-000982", phone.g.identityEnvelope().value)
            assertNull(phone.g.identityEnvelope().keptField)
        }
    }

    /** The app's very first launch: nothing is kept, so the call waits for its settings — and is the user's too. */
    @Test fun aCallOnTheFirstLaunchIsTheUsers() {
        for (road in Road.entries) for (answering in listOf(false, true)) {
            val phone = Phone(road, before = null)
            phone.g.identify(asha)
            if (answering) { phone.ring("sc_first_$road"); phone.answer() } else phone.tap()
            phone.pass(4_000)
            assertEquals(GraineCallState.CONNECTING, phone.g.calls.state)
            assertEquals("$road: nothing is dialled for nobody", 0, if (road == Road.WEBRTC) phone.invites() else phone.asks.size)
            phone.arrive()
            isAshas(phone.asks.last(), "$road, answering $answering")
            if (road == Road.WEBRTC) assertEquals(1, phone.invites())
        }
    }

    /** Offline as the app opened: the call has started on the kept settings, and the failure behind it changes nothing. */
    @Test fun settingsThatCannotBeLoadedNeverMakeACallNobodys() {
        for (road in Road.entries) {
            val phone = Phone(road)
            phone.g.identify(asha)
            phone.tap()
            phone.refuse()
            isAshas(phone.asks.single(), "$road, offline a moment ago", keptField = "patient_id")
        }
    }

    /** With nothing kept either, the call says so, as it always did. */
    @Test fun withNoSettingsAtAllTheCallFails() {
        val phone = Phone(Road.SOCKET, before = null)
        phone.tap()
        phone.refuse()
        assertEquals(GraineCallOutcome.Kind.FAILED, phone.outcomes.single().kind)
        assertEquals("The agent could not be loaded.", phone.outcomes.single().error)
        assertTrue(phone.asks.isEmpty())
    }

    /** The first launch's call, hung up while it waited for the settings. */
    @Test fun aCallEndedWhileItWaitsNeverStarts() {
        for (road in Road.entries) {
            val phone = Phone(road, before = null)
            phone.g.identify(asha)
            phone.tap()
            phone.g.calls.end(); phone.pump()
            phone.arrive()
            assertEquals("$road", 0, if (road == Road.WEBRTC) phone.invites() else phone.asks.size)
            assertEquals(GraineCallState.IDLE, phone.g.calls.state)
        }
    }

    /** The call's foreground service comes up under a call that has started, or beside one that waits for the settings: one start either way. */
    @Test fun itsServiceComingUpStartsItOnce() {
        val started = Phone(Road.WEBRTC)
        started.g.identify(asha)
        started.tap()
        started.g.calls.serviceStarted(GraineCallService()); started.pump()
        assertEquals(1, started.mints.size)
        assertEquals(1, started.invites())

        val waiting = Phone(Road.WEBRTC, before = null)
        waiting.g.identify(asha)
        waiting.tap()
        waiting.g.calls.serviceStarted(GraineCallService()); waiting.pump()
        assertEquals("its service says nothing about who the user is", 0, waiting.invites())
        waiting.arrive()
        isAshas(waiting.mints.last(), "the first launch")
        assertEquals(1, waiting.invites())
    }

    // ── the first launch after the update ───────────────────────────────────

    /** The copy an SDK before 0.15.9 kept does not say who the user is: this launch's settings, a moment away, do. */
    @Test fun onAnOlderSdksCopyACallGivesTheSettingsAMomentToSayWhoTheUserIs() {
        for (road in Road.entries) {
            val phone = Phone(road, keptByAnOlderSdk = true)
            phone.g.identify(asha)
            phone.tap()
            phone.pass(300)
            assertEquals("$road", 0, if (road == Road.WEBRTC) phone.invites() else phone.asks.size)
            phone.arrive()
            isAshas(phone.asks.last(), "$road, the first launch after the update")
            if (road == Road.WEBRTC) assertEquals(1, phone.invites())
            val asked = phone.asks.size
            phone.pass(GraineCalls.OLD_COPY_WAIT_MS)
            assertEquals("$road: the end of the wait starts nothing more", asked, phone.asks.size)
        }
    }

    /** A second at most, and not at all when they cannot be loaded: then it starts as it did before the update. */
    @Test fun onAnOlderSdksCopyACallWaitsASecondAtMost() {
        assertEquals(1_000L, GraineCalls.OLD_COPY_WAIT_MS)
        for (offline in listOf(false, true)) {
            val phone = Phone(Road.SOCKET, keptByAnOlderSdk = true)
            phone.g.identify(asha)
            phone.tap()
            phone.pass(999)
            assertTrue(phone.asks.isEmpty())
            if (offline) phone.refuse() else phone.pass(1)
            assertNull("nothing on the phone says who the user is, so nobody is guessed", who(phone.asks.single()))
            if (!offline) phone.arrive()
            assertEquals(1, phone.asks.size)
        }
    }

    /** Nothing to wait for: a ring they answered, and a call with nobody signed in, start at once on it, as they did. */
    @Test fun onAnOlderSdksCopyAnAnswerAndANobodysCallStartAtOnce() {
        for (road in Road.entries) {
            val ring = Phone(road, keptByAnOlderSdk = true)
            ring.g.identify(asha)
            ring.ring("sc_old_$road")
            ring.answer()
            assertEquals(1, if (road == Road.WEBRTC) ring.invites() else ring.asks.size)
            val nobody = Phone(road, keptByAnOlderSdk = true)
            nobody.tap()
            assertEquals(1, if (road == Road.WEBRTC) nobody.invites() else nobody.asks.size)
        }
    }

    // ── a call Graine rings ─────────────────────────────────────────────────

    /** A booked call that woke a closed app: answered, it starts at once — and it is the user's, read by what the last launch kept. */
    @Test fun anAnsweredRingStartsAtOnceAndIsTheUsers() {
        for (road in Road.entries) {
            val phone = Phone(road)
            phone.g.identify(asha)
            phone.ring("sc_woke_$road")
            phone.answer()
            // Not a millisecond went by, and this launch's settings are still on their way.
            assertNull(phone.g.session)
            val ask = phone.asks.single()
            isAshas(ask, "$road", keptField = "patient_id")
            assertEquals("sc_woke_$road", ask.getString("callId"))
            assertEquals("scheduled", told(ask).opt("who_called"))
            if (road == Road.WEBRTC) assertTrue("dialled as it was answered", phone.invites() > 0)
            phone.arrive()
            assertEquals("$road: the settings arriving behind it change nothing", 1, phone.asks.size)
        }
    }

    /** The call prepared while it rang is the one the answer dials, though the settings came in between: nothing is asked for twice. */
    @Test fun theCallPreparedOnTheKeptSettingsIsTheAnswers() {
        val phone = Phone(Road.WEBRTC)
        phone.g.identify(asha)
        phone.ring("sc_between")
        isAshas(phone.mints.single(), "while it rings", keptField = "patient_id")
        phone.arrive()
        phone.answer()
        assertTrue(phone.invites() > 0)
        assertEquals("one call", 1, phone.mints.size)
    }

    /** The ring came before the app had said who is signed in (an app whose own code starts after the push): known by the time they answer, they are named. */
    @Test fun aUserIdentifiedWhileItRingsIsNamedInTheAnswer() {
        for (road in Road.entries) {
            val phone = Phone(road)
            phone.ring("sc_late_$road")
            phone.g.identify(asha); phone.pump()
            phone.answer()
            isAshas(phone.asks.last(), "$road", keptField = "patient_id")
        }
    }

    /** Nobody is identified: the call is nobody's, as ever, and waits for nothing. */
    @Test fun nobodySignedInIsStillNobody() {
        for (road in Road.entries) {
            val phone = Phone(road)
            phone.ring("sc_nobody_$road")
            phone.answer()
            assertNull(who(phone.asks.single()))
            assertEquals("Graine Care", told(phone.asks.single()).opt("clinic"))
        }
    }

    /** What an SDK before 0.15.9 kept has no `identity`, and is never read as the default trait; a server that names none is kept as that. */
    @Test fun settingsKeptByAnOlderSdkNameNoTrait() {
        var slot: String? = null
        val cache = SessionCache(read = { slot }, write = { slot = it })
        cache.save(WEB, "pk_a", settings(field = null))
        assertEquals(SessionIdentity("user_id", 2), cache.load(WEB, "pk_a")!!.identity)
        slot = JSONObject(slot!!).apply { remove("identity") }.toString()
        assertNull(cache.load(WEB, "pk_a")!!.identity)
    }

    // ── what else is theirs ─────────────────────────────────────────────────

    /** "Do not remember me", said in this launch before its settings, is the user's it was said for — and goes with the call. */
    @Test fun theMemoryChoiceHoldsOnTheKeptSettings() {
        val phone = Phone(Road.WEBRTC)
        phone.g.identify(asha, memory = false)
        phone.ring("sc_memory")
        assertEquals(false, phone.mints.single().get("memory"))
        phone.g.identify(mapOf("patient_id" to "MRN-000111"))
        assertTrue("another user's choice is their own", phone.g.identityEnvelope().memory)
        phone.g.identify(asha)
        assertFalse("still hers", phone.g.identityEnvelope().memory)
    }

    /** An agent that verifies its users: the kept settings say so too, and the token goes with the value they read. */
    @Test fun theIdentityTokenGoesWithTheUserOnTheKeptSettings() {
        val verified = settings(security = """{"app":{"verify":"off"},"user":{"verify":"enforce","method":"hmac"}}""")
        for (road in Road.entries) {
            val phone = Phone(road, before = verified)
            phone.g.identify(asha, identityToken = "tok-asha")
            phone.ring("sc_token_$road")
            phone.answer()
            assertEquals("$road", "tok-asha", who(phone.asks.last())?.opt("token"))
            isAshas(phone.asks.last(), "$road", keptField = "patient_id")
        }
    }

    // ── never anyone else ───────────────────────────────────────────────────

    /** "Who is the user?" was changed in the dashboard since the last launch: this launch's settings read the user anew, and nobody is signed out for it. */
    @Test fun settingsThatNameAnotherTraitReadTheUserAnew() {
        val phone = Phone(Road.WEBRTC, before = settings(field = "user_id"))
        phone.g.identify(mapOf("user_id" to "1001", "patient_id" to "MRN-000982", "name" to "Asha"))
        phone.ring("sc_changed")
        assertEquals("1001", who(phone.mints.single())?.opt("value"))
        assertEquals("said, so Graine keys nobody on it under the trait it has now", "user_id", who(phone.mints.single())?.opt("field"))
        phone.arrive()
        assertEquals("MRN-000982", phone.g.identityEnvelope().value)
        assertNull(phone.g.identityEnvelope().keptField)
        phone.answer()
        assertEquals("the answer is read by this launch's", 2, phone.mints.size)
        isAshas(phone.mints.last(), "answered")
        assertTrue(phone.bodies("identity/signout").isEmpty())
    }

    /**
     * Another user signed in on the phone while the kept settings stood in: this
     * install's links go once this launch's settings are here, never before, and
     * the user signed in now is registered after.
     */
    @Test fun aUserReplacedWhileTheKeptSettingsStoodInIsSignedOut() {
        val phone = Phone(Road.WEBRTC)
        phone.g.device.pushToken = "push-token"
        phone.g.identify(asha)
        phone.ring("sc_replaced")
        phone.g.identify(mapOf("patient_id" to "MRN-000111")); phone.pump()
        assertEquals("MRN-000111", phone.g.identityEnvelope().value)
        assertTrue("with this launch's settings, never before", phone.bodies("identity/signout").isEmpty())
        phone.arrive()
        val out = phone.bodies("identity/signout").single()
        assertEquals("every link of this install", phone.g.installId, out.getString("installId"))
        assertNull("by the install: never a value read by another launch's settings", who(out))
        assertEquals("MRN-000111", who(phone.bodies("devices").last())?.opt("value"))
        assertFalse("answered: no longer owed", phone.g.device.signOutOwed(phone.g.owner))
    }

    /** Signed out while the kept settings stood in: the next call is nobody's, and the sign-out goes as this launch's settings come. */
    @Test fun aUserWhoSignedOutIsNeverNamedAgain() {
        val phone = Phone(Road.WEBRTC)
        phone.g.identify(asha)
        phone.ring("sc_left")
        phone.g.identify(null); phone.pump()
        phone.answer()
        assertNull(who(phone.mints.last()))
        assertFalse(told(phone.mints.last()).has("name"))
        phone.arrive()
        assertEquals(1, phone.bodies("identity/signout").size)
    }

    /** Once this launch's settings are here, nothing kept ever stands in. */
    @Test fun theKeptSettingsNeverReplaceThisLaunchs() {
        val phone = Phone(Road.WEBRTC)
        phone.g.identify(asha)
        phone.arrive(settings(clinic = "Graine Care, Pune"))
        phone.ring("sc_now")
        assertEquals("Graine Care, Pune", told(phone.mints.single()).opt("clinic"))
        assertEquals("MRN-000982", who(phone.mints.single())?.opt("value"))
        assertNull(who(phone.mints.single())?.opt("field"))
    }

    private companion object {
        const val WEB = "https://www.graine.ai"
    }
}
