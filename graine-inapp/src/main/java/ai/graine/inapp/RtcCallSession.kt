@file:OptIn(GraineRtcInternal::class)

package ai.graine.inapp

import org.json.JSONObject

/** What a WebRTC call is for: who it reaches and what the agent is told — the mint's inputs. */
internal class RtcCallRequest(
    val baseUrl: String,
    val publishableKey: String,
    val variables: Map<String, String>,
    val identity: IdentityEnvelope?,
    /** The call's id, as the ticket carries it — for a call Graine rang, its graine_call_id. */
    val callId: String?,
    val wsHost: String?,
    /**
     * A call Graine rang — minted as it rings, answered by the person — not
     * one the app placed: its mint never waits for an identity token the user
     * was identified without (UserProof.askForMissingToken).
     */
    val rang: Boolean = false,
) {
    /**
     * The mint's body without its session id: a prepared call is used only if
     * this is unchanged — and without whose settings said which trait names the
     * user: a ring prepared on the kept ones and answered once this launch's
     * are here is the same user's.
     */
    val mintKey: String get() = RtcMint.body(publishableKey, "", variables, identity?.copy(keptField = null), callId).toString()

    companion object {
        fun of(config: CallSessionConfig) = RtcCallRequest(
            baseUrl = config.baseUrl,
            publishableKey = config.publishableKey,
            variables = RtcMint.variables(config.callVariables, config.sdkVariables),
            identity = config.identity,
            callId = config.callId,
            wsHost = config.wsHost,
            rang = config.rang,
        )
    }
}

/** Everything outside a WebRTC call, injected: the media, the network, the clocks. Fakes in the tests. */
internal class RtcEnv(
    val scheduler: CallScheduler,
    /** A peer connection for the call, from the WebRTC module. */
    val createPeer: (servers: List<GraineRtcIceServer>, listener: GraineRtcPeer.Listener) -> GraineRtcPeer,
    val http: HttpPost = PlatformHttp,
    /** Where blocking work (the mint) runs. */
    val io: (() -> Unit) -> Unit = { work -> Thread({ work() }, "graine-call-mint").apply { isDaemon = true }.start() },
    val openSip: (url: String, protocols: List<String>, listener: CallSocketListener) -> CallSocket =
        { url, protocols, listener -> WebSocketClient(url, protocols, listener).connect() },
    val openControl: (url: String, listener: CallSocketListener) -> CallSocket =
        { url, listener -> WebSocketClient(url, emptyList(), listener, openTimeoutMs = RtcControl.OPEN_TIMEOUT_MS).connect() },
    val sipRandom: SipRandom = SipRandom.SECURE,
    val newSessionId: () -> String = { RtcSessionId.next() },
    /** The wall clock, for the credential's expiry. */
    val wallClock: () -> Long = { System.currentTimeMillis() },
    /** Every SIP message both ways — the live test's trace. Never logged by the SDK. */
    val sipTrace: (direction: Char, text: String) -> Unit = { _, _ -> },
    /** Every step, from the first (the mint, before any dial) — the live test's timings. */
    val steps: (step: String, detail: String) -> Unit = { _, _ -> },
    /** The direct mint (RtcDirect.kt): the credential from the telephony gateway, with a grant. Null: the web route only. */
    val direct: RtcDirectMint? = null,
    /** The network the call is on (RtcNetwork.kt): its recovery never restarts or redials into none. NONE: always online. */
    val network: RtcNetwork = RtcNetwork.NONE,
    /** What this app learned about dialling ahead of the registration. */
    val dialMemory: RtcDialMemory = RtcDialMemory.SHARED,
    /** The call's agent's server tokens: the web route's mint carries one when they are in play (CLIENT-TOKENS.md); null sends none. */
    val tokens: ClientTokens? = null,
)

/** What the call needs from the app once it dials: its actions and its screen. */
internal class RtcDialDeps(
    val runAction: (name: String, args: JSONObject, answer: (ActionResult) -> Unit) -> Unit,
    val contextFrame: () -> JSONObject?,
    /** Where the agent's sockets live, as the session now says (a ring may have been prepared before it arrived). */
    val wsHost: String? = null,
    /**
     * When the customer tapped — placed the call, or answered its ring — on
     * the scheduler's clock: the analytics rows count from it. Null: from the
     * dial.
     */
    val tapAt: Long? = null,
    /** What the app asked for — "auto", "rtc" or "ws" — for the transport row. */
    val requested: String? = null,
)

/**
 * ONE NATIVE CALL ON WEBRTC — the voice bar's own sequence, done natively
 * (WEBRTC-CALLS.md §1; the bar's lib/webcall-rtc.ts).
 *
 *   prepare  the mint (credentials, ICE servers — at the telephony gateway with
 *            the call's grant, else through the web route: RtcDirect.kt) → a peer
 *            connection whose candidate pool gathers — no microphone track, no
 *            offer, so nothing can record — and the signalling socket
 *            registering, together
 *   dial     the control channel; the microphone's track and the offer, the
 *            pooled candidates in it at once; the microphone and speaker on, and
 *            an INVITE carrying the offer → 100 → 200 → ACK → the answer applied
 *            → ICE connected: the call is up
 *
 * [prepare] runs at the tap, or when a ring arrives; [dial] runs once the
 * phone may record — at the tap when it was made in the app in front, else
 * once the call's foreground service is up (GraineCalls, CallStart) — so the
 * INVITE never leaves before then. A dial that is not answered in time is
 * tried once more on a fresh connection when the failure was the network's;
 * anything else before media — the mint refused, no registration, no reply,
 * no answer, no media path, any error — is [Listener.onFallback]: the call
 * goes on, on the WebSocket, inside the same ring and screen. The attempt has
 * 12 s, which a fresh dial or a wait for the network extends (never past 30 s).
 * A dial that fails on the link earns a third; a 491 is dialled again.
 * Answered and no media path yet: the recovery (RtcRecovery) restarts ICE
 * inside the call before the WebSocket, never sooner than 8 s × the link's
 * pace after the answer, and 30 s after it the WebSocket takes the call.
 * After media nothing falls back: a lost path is restarted inside the call
 * (never into no network), and the call ends as dropped only once it stayed
 * lost for 15 s × pace with a network. From the drop until the path is back
 * (or the call ends) the call is reconnecting ([Listener.onReconnecting]),
 * which the call screen shows as its reconnecting moment.
 *
 * On its control channel the call says how it went, as analytics rows
 * (CallAnalytics): at media the transport and where the tap's wait went, then
 * the agent's voice first heard, each time the connection heals, and the
 * audio's quality at the end. What happened before a fallback — no audio path
 * after the answer, a socket replaced — goes with the call to the WebSocket.
 *
 * All state lives on the scheduler's thread.
 */
internal class RtcCallSession(private val request: RtcCallRequest, private val env: RtcEnv) {
    interface Listener {
        /** Media flows: ICE connected after the answer. */
        fun onMedia() {}
        /** An `avatar` frame on the control channel: the agent's face is ready, or there is none. */
        fun onAvatarFrame(frame: JSONObject) {}
        /** WebRTC cannot carry this call, and nothing was heard yet: carry it on the WebSocket. Everything here is released. */
        fun onFallback(reason: String, detail: String) {}
        /**
         * Refused by a gate the WebSocket would refuse too (no credit, the
         * agent switched off or deleted): the call ends now, with [message] —
         * the WebSocket's own words for that refusal. Everything here is released.
         */
        fun onRefused(message: String) {}
        /**
         * Refused for the server token or the publishable key
         * ([ClientTokenRules.REFUSALS]): the call cannot start on either
         * transport, and fails with [error] — the code, then Graine's
         * sentence. Everything here is released.
         */
        fun onDenied(error: String) {}
        /** A call that had media is over: the agent hung up (REMOTE), or the connection was lost (FAILED). */
        fun onEnded(reason: GraineCallOutcome.EndReason, error: String?) {}
        fun onCaption(role: Role, text: String, live: Boolean) {}
        fun onAgentSpeaking(speaking: Boolean) {}
        /** Each step and how long it took — the debug log and the live test. Never personal data. */
        fun onStep(step: String, detail: String) {}
        /** The control channel joined the call. */
        fun onControlJoined() {}
        /** The far side's audio, measured about five times a second while the call is up. */
        fun onAudioStats(stats: GraineRtcStats) {}
        /**
         * The call's media path dropped after the call was up and is being
         * recovered — ICE disconnected or failed, its restart under way (true)
         * — or it is back (false). Never before media; false again before
         * [onEnded] when the call ends while recovering. Not after [hangUp].
         */
        fun onReconnecting(reconnecting: Boolean) {}
        /**
         * Just before [onFallback]: the analytics rows (CallAnalytics frames)
         * of what happened on the way — the socket replaced, the answer with no
         * audio path — for the conversation that carries the call instead.
         */
        fun onRows(frames: List<String>) {}
        /**
         * An analytics row was made, with the input it was made from — for the
         * call's connection report — whether it goes out now or waits; or, as a
         * [CallAnalytics.QUALITY], the audio so far, once a second while LIVE.
         */
        fun onRow(name: String, data: Map<String, Any?>) {}
    }

    /**
     * A CALL PREPARED AHEAD OF THE TAP (GraineCalls.prepareCall), watched
     * until its dial: told once it is ready to dial — minted, its peer made,
     * registered — and once if it can no longer be: the mint failed
     * or was refused, the media could not start, the registration failed or
     * lapsed, or the socket dropped. Its owner lets it go then, silently; the
     * tap prepares as it always did. Nothing is said after the dial.
     */
    interface Preparation {
        fun onReady(ms: Long, direct: Boolean) {}
        fun onLost(why: String) {}
    }

    private enum class Phase { IDLE, PREPARING, DIALING, ANSWERED, LIVE, DONE }

    private val scheduler get() = env.scheduler
    private fun now(): Long = scheduler.now()

    /** The control channel's id, and the INVITE's join to it. */
    val sessionId: String = env.newSessionId()

    private var phase = Phase.IDLE
    private var listener: Listener = object : Listener {}
    private var deps: RtcDialDeps? = null
    /** The call is being dialled: read on the mint's thread too, so a mint under way stops waiting for the gateway's probe. */
    @Volatile private var dialWanted = false
    private var dialAt = 0L
    private var preparedBeforeDial = false

    // Prepared ahead of the tap: who watches it until the dial, and since when.
    private var preparation: Preparation? = null
    private var aheadOfTap = false
    private var preparedAt = 0L
    private var readyTold = false
    private var mintedDirect = false

    // The mint.
    private var creds: RtcCredentials? = null
    @Volatile private var minting = false
    /** Which of the call's mints is awaited: two roads may answer one ([mint]), and the first to answer is its answer. */
    @Volatile private var mintTurn = 0
    private var mintFailure: String? = null
    /** The mint was refused by a gate: the call cannot happen on either transport. */
    private var refusal: String? = null
    /** The mint was refused for the server token or the publishable key: the call cannot start on either transport. */
    private var denial: String? = null
    @Volatile private var released = false

    // The peer.
    private var peer: GraineRtcPeer? = null
    /** The ICE servers the peer was made with: whether its offer waits for a relay. */
    private var peerServers: List<GraineRtcIceServer> = emptyList()
    private var peerGen = 0
    private var offerReady = false
    private var mediaFailure: String? = null
    private var gathering: Gather? = null

    // Signalling.
    private var ua: SipUserAgent? = null
    private var uaGen = 0
    private var registered = false
    private var registerMs: Long? = null
    private var registerFailure: SipFailure? = null
    /** The SIP socket is open: a call the customer tapped can dial, with its registration beside it. */
    private var sipOpen = false
    /** When the SIP socket was asked for, and how long the first took to open: the link's only measure before a registration. */
    private var signallingAt = 0L
    private var socketOpenMs: Long? = null
    /** The dial in flight went ahead of its registration: failing, it is made once more, registered first. */
    private var dialledAhead = false
    /** A dial ahead of the registration failed in this call: it registers first from now on. */
    private var registerFirst = false
    /** A dial of this call missed [RtcDial.ANSWER_AFTER_HEARD_MS]: the server is slow, and every later dial waits [RtcDial.ANSWER_AFTER_SLOW_ANSWER_MS]. */
    private var slowAnswerSeen = false
    /** A fresh connection's REGISTER was refused for its retired credential and a new one minted: once a call. */
    private var remintedForRefusal = false
    private var registerTimer: (() -> Unit)? = null
    private var probing = false
    private var probed = false

    // The dial.
    private var call: SipUserAgent.Call? = null
    private var dialSeq = 0
    private var dials = 0
    /** The INVITE in flight has had a reply: a provisional one, or its answer. A challenge is not one — the INVITE it refuses is replaced. */
    private var heard = false
    private var inviteAt = 0L
    private var answeredAt = 0L
    private var heardTimer: (() -> Unit)? = null
    /** The ceiling: ANSWER_DEADLINE_MS from the INVITE, whatever it heard. */
    private var answerTimer: (() -> Unit)? = null
    /** ANSWER_AFTER_HEARD_MS from the first provisional reply to the INVITE in flight; stopped when that INVITE is challenged. */
    private var answerClock: (() -> Unit)? = null
    private var budgetTimer: (() -> Unit)? = null
    /** The dial's budget has started: it runs once per dial, whatever is minted again inside it. */
    private var budgetStarted = false
    /** When the budget started, and when it now runs out: a fresh dial or a wait for the network extends it, never past the attempt's cap. */
    private var budgetStartedAt = 0L
    private var budgetDeadline = 0L
    /** Answered, and no media this long after whatever the recovery does: the WebSocket takes the call. */
    private var setupCapTimer: (() -> Unit)? = null
    /** The answered dial's recovery (RtcRecovery): restarts inside the call before the WebSocket, never into no network. */
    private var recovery: RtcRecovery? = null
    /** The link's pace beyond the registration: the warm socket's probe, the call's own round trip. */
    private var probeMs: Long? = null
    private var mediaRttMs: Double? = null
    /** What the current dial's peer gathered, by kind: whether UDP gets through here. */
    private val gathered = RtcResilience.Gathered()
    /** A dial that gathered on every server found UDP blocked on this network: the next dials use only the relays over TCP and TLS. */
    private var udpBlockedHere = false
    /** The current dial gathers only those relays (so its own gathering says nothing about UDP). */
    private var dialRelayOnly = false
    /** Candidates in the dial's offer and in its answer: none in either, and no pair can form. -1: not known yet. */
    private var offerCandidates = -1
    private var answerCandidates = -1
    /** The network watch, from the dial to the end. */
    private var networkUnwatch: (() -> Unit)? = null
    /** A redial waiting for the network to come back: its deadline. */
    private var networkWait: (() -> Unit)? = null

    // The call.
    private var control: RtcControl? = null
    private var iceState = "new"
    private var muted = false
    private var onHold = false
    /** The peer's microphone and speaker were turned on, at its INVITE: until then a hold has nothing to turn off. */
    private var audioOn = false
    private var dropStartedAt: Long? = null
    /** The media path is being recovered (Listener.onReconnecting): only ever after media, from a drop until it is back. */
    private var reconnecting = false
    private var statsTimer: (() -> Unit)? = null
    private val speaking = SpeakingDetector()
    private var spokenTurn = ""
    private var firstAudioSeen = false
    private var firstVoiceSeen = false

    // The analytics rows (CallAnalytics): when each step happened, on the scheduler's clock.
    private var tapAt = 0L
    /** When the mint, the peer and the registration were all in: before the tap, the call was prepared. */
    private var readyAt: Long? = null
    private var mintMs: Long? = null
    private var gatherMs: Long? = null
    private var uaRegisterMs: Long? = null
    private var mediaAt = 0L
    private var firstAudioAt: Long? = null
    /** The INVITE of a dial that was given up and dialled again: the redial's trouble began there. */
    private var redialFrom: Long? = null
    /** A silent socket found before the dial, being replaced; and the socket lost under the answered call. */
    private var replacingSince: Long? = null
    private var sipLostAt: Long? = null
    /** Rows from before media: the control channel's at media, or, on a fallback, the WebSocket's. */
    private val early = ArrayList<String>()
    private val quality = QualitySamples()
    private var qualitySent = false
    /** How the call ended has been told ([endedRow]). */
    private var endedTold = false
    /** The readings taken since media: every [READINGS_PER_REPORT]th tells the connection report the audio so far. */
    private var readings = 0

    /** The credential is still good for a while (rtc-warm.ts): one about to expire is minted again. */
    private fun credsUsable(c: RtcCredentials): Boolean = c.expiresAtMs == null || c.expiresAtMs - env.wallClock() >= RtcMint.MIN_REMAINING_MS

    /** The link's pace (RtcPace): 1 on a good link, from what this call measured. */
    private fun pace(): Double {
        // A tapped call dialling ahead of its registration has measured only its socket, about half of what a registration
        // takes: a slow link must not read as a good one, or one delayed packet redials a healthy call.
        val register = registerMs ?: socketOpenMs?.takeIf { !request.rang }?.let { it * 2 }
        return RtcPace.of(register, probeMs, mediaRttMs)
    }

    /** A re-INVITE can go: a tapped call needs only its socket, as its registration may never have answered; a booked call as ever. */
    private fun canSignal(): Boolean = ua?.registered == true || (!request.rang && ua?.isConnected == true)

    private fun online(): Boolean = runCatching { env.network.online() }.getOrDefault(true)

    /** The servers a dial gathers on: every one, or — UDP blocked on this network — only the relays over TCP and TLS. */
    private fun dialServers(c: RtcCredentials): List<GraineRtcIceServer> {
        val relays = if (udpBlockedHere) RtcResilience.tcpTlsRelays(c.iceServers) else emptyList()
        dialRelayOnly = relays.isNotEmpty()
        if (dialRelayOnly) step("ice", "UDP looked blocked on this network: this dial gathers only the relays over TCP and TLS")
        return if (dialRelayOnly) relays else c.iceServers
    }

    // ── prepare ─────────────────────────────────────────────────────────────

    /**
     * Mint, then make the peer and register — everything a call needs before
     * its offer and its INVITE, which are the dial's. Safe to call once; later
     * calls do nothing. [watch]: the call is prepared ahead of the tap, and
     * told how that goes until its dial.
     */
    fun prepare(watch: Preparation? = null) = scheduler.post {
        if (phase != Phase.IDLE) return@post
        phase = Phase.PREPARING
        preparation = watch
        aheadOfTap = watch != null
        preparedAt = now()
        mint()
    }

    private fun mint() {
        minting = true
        val turn = ++mintTurn
        mintFailure = null
        val url = request.baseUrl.trimEnd('/') + RtcMint.PATH
        val body = RtcMint.body(request.publishableKey, sessionId, request.variables, request.identity, request.callId)
        val started = now()
        env.io {
            if (released) return@io
            /*
             * A CALL THE APP PLACES GOES WITH THE USER'S TOKEN. Identified without
             * one, with an agent that checks its users and an app that set a
             * refresher, the refresher is asked and waited for — at most 10 s —
             * before anything is minted (UserProof.askForMissingToken): a grant
             * fetched earlier carries the verdict it was signed under, and a token
             * that comes back lets go of it first (GraineInApp.identityTokenChanged),
             * so this call mints through the web route, with the token. Never for
             * a call Graine rang: the person is answering it.
             */
            if (!request.rang) runCatching { AppShared.proofsIfMade()?.awaitMissingToken(request.publishableKey, request.identity?.value) }
            if (released) return@io
            /*
             * THE GATEWAY FIRST, THE WEB ROUTE SECOND (RtcDirect.kt). With a grant
             * asked for exactly this call in hand, the credential — or a gate's
             * refusal — comes from the telephony gateway beside the SBC, in a
             * fraction of the web route's time. Anything else is null, and the
             * web route mints below exactly as it always has. A call tapped in
             * the first seconds after the app opened finds its grant still on its
             * way: both roads at once, and the first credential is the call's.
             */
            val awaited = { !released && minting && turn == mintTurn }
            val late = RtcDirectMint.LateMint(awaited) { reply -> scheduler.post { minted(turn, reply, null, now() - started, DIRECT) } }
            val direct = env.direct?.let { d -> runCatching { d.mint(request, sessionId, late) { dialWanted } }.getOrNull() }
            if (direct != null) {
                scheduler.post { minted(turn, direct, null, now() - started, DIRECT) }
                return@io
            }
            val again = scheduler.schedule(RtcMint.ASK_AGAIN_MS) { askOnceMore(turn, url, started) }
            var reply: HttpReply? = null
            var error: String? = null
            // A request the network lost is sent again (after 1 s, then 2 s); an answer, whatever its status, is final —
            // but for a refusal a fresh server token can lift, which is sent once more with one (ClientTokenWire).
            for (attempt in 0..RtcMint.RETRY_DELAYS_MS.size) {
                if (!awaited()) return@io
                try {
                    // Through the one door: the app's declaration and proofs, the user's token and pass — and inside it the
                    // agent's server token (EmbedRequest.kt, ClientTokenWire).
                    reply = EmbedRequest.send(url, body, tokens = env.tokens, newConnection = true, forARing = request.rang) { json -> if (attempt == 0) env.http.postAtTap(url, json) else env.http.post(url, json) }
                    error = null
                    break
                } catch (e: Exception) {
                    error = e.javaClass.simpleName
                    if (attempt < RtcMint.RETRY_DELAYS_MS.size) try { Thread.sleep(RtcMint.RETRY_DELAYS_MS[attempt]) } catch (_: InterruptedException) { break }
                }
            }
            again()
            // The grant that may ride in with the answer is this call's own: a redial's mint — a ring's at its answer — takes it to the gateway.
            env.direct?.let { d -> runCatching { d.webMinted(request, reply) } }
            scheduler.post { minted(turn, reply, error, now() - started) }
        }
    }

    /**
     * NO ANSWER FROM THE WEB ROUTE YET, [RtcMint.ASK_AGAIN_MS] after it was
     * asked: asked once more, on a connection of its own, and the first
     * credential is the call's. A request the network lost is not heard of for
     * eight seconds, and all that while the caller hears nothing. Only a
     * credential counts from this one: a refusal or a failure stays the first
     * request's to bring, and it is still on its way.
     */
    private fun askOnceMore(turn: Int, url: String, started: Long) {
        if (released || !minting || turn != mintTurn) return
        step("mint", "no answer from the web route after ${now() - started} ms: asked once more")
        env.io {
            val body = RtcMint.body(request.publishableKey, sessionId, request.variables, request.identity, request.callId)
            val reply = runCatching {
                EmbedRequest.send(url, body, tokens = env.tokens, newConnection = true, forARing = request.rang) { json -> env.http.postAfresh(url, json) }
            }.getOrNull()
            if (reply?.code != 200) return@io
            env.direct?.let { d -> runCatching { d.webMinted(request, reply) } }
            scheduler.post { minted(turn, reply, null, now() - started) }
        }
    }

    /** The answer to the mint of [turn] — the web route's, or the gateway's ([via] [DIRECT]), read alike. One mint, one answer: the other road's, later, is nobody's. */
    private fun minted(turn: Int, reply: HttpReply?, error: String?, ms: Long, via: String? = null) {
        if (turn != mintTurn || !minting) return
        minting = false
        if (phase == Phase.DONE) return
        // A dial that waited for this answer has its twelve seconds from now.
        startBudget()
        val at = via?.let { " ($it)" }.orEmpty()
        if (reply != null && reply.code != 200) RtcMint.refusal(reply.code, reply.body)?.let { message ->
            refusal = message
            step("mint", "refused after $ms ms$at: HTTP ${reply.code}${errorCode(reply.body)?.let { " $it" } ?: ""}")
            maybeProceed()
            return
        }
        // Refused for the server token or the key: the WebSocket's ticket would meet the same answer — no fallback.
        if (reply != null && reply.code != 200) ClientTokenRules.refusal(reply.code, reply.body)?.let { e ->
            denial = ClientTokenRules.callError(e)
            step("mint", "refused after $ms ms$at: HTTP ${reply.code} ${e.code.wire}")
            maybeProceed()
            return
        }
        val c = if (reply != null && reply.code == 200) RtcMint.parse(reply.body, env.wallClock()) else null
        if (c == null) {
            mintFailure = when {
                reply == null -> "the request failed ($error)"
                reply.code != 200 -> "HTTP ${reply.code}${errorCode(reply.body)?.let { " $it" } ?: ""}"
                else -> "the credentials could not be read (or name no agent)"
            }
            step("mint", "failed after $ms ms$at: $mintFailure")
            maybeProceed()
            return
        }
        creds = c
        mintedDirect = via == DIRECT
        mintMs = ms
        step("mint", "$ms ms$at, ${c.iceServers.size} ICE server(s)")
        startPeer(dialServers(c))
        startSignalling(c)
    }

    /** The mint's own error code (`key_unknown`, `origin_not_allowed`, `rate_limited`) — never its message, which may name the app. */
    private fun errorCode(body: String): String? =
        runCatching { JSONObject(body).optString("code").takeIf { it.isNotEmpty() && it.length <= 40 } }.getOrNull()

    // ── the peer and its candidates ─────────────────────────────────────────

    /** One gathering — the first offer's, or an ICE restart's: when it began, how long it may run, and what to do after. */
    private inner class Gather(val gen: Int, val wantRelay: Boolean, val restart: Boolean, val onError: () -> Unit, val after: () -> Unit) {
        val startedAt = now()
        /** Candidates that came during it: at the dial, the pool's, at once. */
        var candidates = 0
        /** The link's pace at its start: the relay wait grows on a slow link only while no server-reflexive candidate came (RtcIce.capFor). */
        val pace = this@RtcCallSession.pace()
        var sawSrflx = false
        var cap = RtcIce.capFor(wantRelay, pace, sawSrflx = false)
        var timer: (() -> Unit)? = null
        /** The offer is set and its cap is running. */
        var armed = false
        var done = false
    }

    private fun startPeer(servers: List<GraineRtcIceServer>) {
        val gen = ++peerGen
        offerReady = false
        mediaFailure = null
        // A new peer gathers afresh: what the last one gathered says nothing about this dial.
        gathered.forget()
        val p = try {
            env.createPeer(servers, PeerEvents(gen))
        } catch (e: Throwable) {
            mediaFailure = "the peer connection could not be made (${e.javaClass.simpleName})"
            step("peer", mediaFailure!!)
            maybeProceed()
            return
        }
        peer = p
        p.setMicrophoneEnabled(!muted)
        /*
         * NOTHING RECORDED, NOTHING PLAYED, UNTIL THE DIAL. The library starts
         * the microphone as soon as the offer is set — and a call prepared
         * ahead of the tap (prepareCall's, a ring's) sets its offer long before
         * anyone tapped: the phone would show its microphone in use, for a call
         * nobody placed. Both stay off until the INVITE ([invite]); a fresh
         * peer, a redial's, starts off too.
         */
        audioOn = false
        p.setAudioActive(recording = false, playout = false)
        peerServers = servers
        // A redial's fresh peer, or a cold call's, is made after the dial: its offer now. A prepared one waits for the dial.
        if (dialWanted) offer()
    }

    /**
     * THE OFFER, AT THE DIAL AND NEVER BEFORE — the voice bar's pooled peer.
     * Setting an offer is what starts the phone's microphone in the WebRTC
     * library (found on a device, 19 Oct: turning recording off does not hold
     * it back), so a call prepared ahead of the tap — prepareCall's, or a
     * ring's until its answer — has only its peer, whose candidate pool
     * gathers without one. Here, after the tap, the microphone's track joins
     * and the offer is set; the pooled candidates arrive at once, and the
     * gathering ends by the bar's rule. What it cost at the dial is logged.
     */
    private fun offer() {
        if (peer == null || offerReady || gathering != null) return
        val onError = {
            mediaFailure = "the offer failed"
            step("peer", mediaFailure!!)
            maybeProceed()
        }
        gather(peerGen, RtcIce.hasTurn(peerServers), iceRestart = false, onError = onError) {
            offerReady = true
            maybeProceed()
        }
    }

    private fun gather(gen: Int, wantRelay: Boolean, iceRestart: Boolean, onError: () -> Unit, after: () -> Unit) {
        val g = Gather(gen, wantRelay, iceRestart, onError, after)
        gathering = g
        val p = peer ?: return
        p.createOffer(iceRestart) { error ->
            scheduler.post {
                if (gen != peerGen || g.done) return@post
                if (error != null) {
                    gathering = null
                    g.done = true
                    g.onError()
                    return@post
                }
                g.armed = true
                armCap(g)
            }
        }
    }

    /** The gathering's cap, from its start: armed with the offer, moved when a server-reflexive candidate changes it. */
    private fun armCap(g: Gather) {
        g.timer?.invoke()
        g.timer = scheduler.schedule(Math.max(0L, g.cap - (now() - g.startedAt))) { gathered(g, "cap") }
    }

    private fun candidate(gen: Int, kind: RtcIce.Kind) {
        val g = gathering ?: return
        if (g.gen != gen || g.done) return
        if (kind != RtcIce.Kind.END) g.candidates++
        if (kind == RtcIce.Kind.SRFLX && !g.sawSrflx) {
            // UDP works: the relay is a spare, waited for no longer than on a good link.
            g.sawSrflx = true
            g.cap = RtcIce.capFor(g.wantRelay, g.pace, sawSrflx = true)
            if (g.armed) armCap(g)
        }
        if (RtcIce.stopNow(kind, now() - g.startedAt, g.cap, g.wantRelay)) gathered(g, kind.name.lowercase())
    }

    private fun gathered(g: Gather, why: String) {
        if (g.done) return
        g.done = true
        g.timer?.invoke()
        if (gathering === g) gathering = null
        if (!g.restart) gatherMs = now() - g.startedAt
        step("gather", "${now() - g.startedAt} ms ($why): ${RtcSdp.candidateTypes(peer?.localDescription())}")
        if (!g.restart) step("offer", "${now() - g.startedAt} ms at the dial (pooled candidates: ${g.candidates})")
        g.after()
    }

    private inner class PeerEvents(private val gen: Int) : GraineRtcPeer.Listener {
        override fun onCandidate(candidate: String) = scheduler.post {
            if (gen == peerGen) gathered.add(candidate)
            candidate(gen, RtcIce.kind(candidate))
        }
        override fun onGatheringComplete() = scheduler.post { candidate(gen, RtcIce.Kind.END) }
        override fun onIceState(state: String) = scheduler.post { if (gen == peerGen) iceChanged(state) }
        override fun onAudioError(message: String) = scheduler.post { if (gen == peerGen) audioFailed(message) }
        override fun onPlayoutStarted() = scheduler.post { if (gen == peerGen) playoutStarted() }
    }

    /** The speaker plays the call's audio: said once on the control channel, so the agent's greeting can go. */
    private var playing = false
    private var readySent = false
    /** How many times the control channel has joined its call: the first join, then each rejoin. */
    private var controlJoins = 0

    /**
     * A first join needs nothing: the queue drains. A REJOIN (the server closed the socket, or the network
     * dropped it) may have taken the audio-ready frame with it: written just before the close and never read.
     * While the agent has not been heard, it is said again; the agent's greeting waits for it, and a second
     * one is harmless there. Once the agent was heard, nothing more is said.
     */
    private fun controlJoined() {
        controlJoins++
        if (controlJoins <= 1 || !readySent || firstVoiceSeen || phase == Phase.DONE) return
        val channel = control ?: return
        step("audio", "said ready again on the rejoined channel: the agent's welcome waits for it")
        channel.sendHere("audio", RtcMint.AUDIO_READY)
    }

    private fun playoutStarted() {
        playing = true
        sayReady()
    }

    /**
     * {"type":"audio","state":"ready"} ([RtcMint.AUDIO_READY]), once per call,
     * once the speaker plays and the control channel exists — it waits there
     * until the channel joins, as every frame does.
     */
    private fun sayReady() {
        if (readySent || !playing || phase == Phase.DONE) return
        val channel = control ?: return
        readySent = true
        step("audio", "the speaker is playing: the channel told it is ready")
        channel.sendHere("audio", RtcMint.AUDIO_READY)
    }

    private fun closePeer() {
        peerGen++
        gathering?.let { it.done = true; it.timer?.invoke() }
        gathering = null
        val p = peer ?: return
        peer = null
        runCatching { p.close() }
    }

    // ── signalling ──────────────────────────────────────────────────────────

    private fun startSignalling(c: RtcCredentials) {
        val gen = ++uaGen
        registered = false
        sipOpen = false
        signallingAt = now()
        registerFailure = null
        val u = SipUserAgent(SipAccount(c.server, c.username, c.password, c.realm), scheduler, env.openSip, UaEvents(gen), random = env.sipRandom)
        ua = u
        registerTimer?.invoke()
        registerTimer = scheduler.schedule(RtcDial.REGISTER_DEADLINE_MS) {
            if (gen == uaGen && !registered) registrationFailed(SipFailure(null, SipFailure.REQUEST_TIMEOUT))
        }
        u.start()
    }

    private inner class UaEvents(private val gen: Int) : SipUserAgent.Listener {
        override fun onConnected() {
            if (gen != uaGen) return
            sipOpen = true
            if (socketOpenMs == null) socketOpenMs = now() - signallingAt
            maybeProceed()
        }
        override fun onRegistered(elapsedMs: Long) {
            if (gen != uaGen) return
            // The signalling socket lost under the answered call is back and registered again: healed.
            sipLostAt?.let { lost ->
                sipLostAt = null
                recovered(SOCKET_REPLACED, lost)
            }
            if (registered) return
            registered = true
            registerTimer?.invoke(); registerTimer = null
            if (registerMs == null) registerMs = elapsedMs
            uaRegisterMs = elapsedMs
            step("register", "$elapsedMs ms")
            // A silent socket, replaced before the INVITE, registered: healed.
            replacingSince?.let { since ->
                replacingSince = null
                recovered(SOCKET_REPLACED, since)
            }
            maybeProceed()
        }
        override fun onRegistrationFailed(failure: SipFailure) {
            if (gen != uaGen) return
            if (!registered) registrationFailed(failure)
            // A refresh refused while the call waits for its tap: its registration is gone.
            else lostPreparation("the registration lapsed")
        }
        override fun onConnectionLost(error: String) {
            if (gen != uaGen) return
            step("signalling", "connection lost${if (phase == Phase.LIVE) "; reconnecting" else ""}")
            // Answered, the user agent reopens it and registers again (keepConnected): the trouble starts now.
            if ((phase == Phase.ANSWERED || phase == Phase.LIVE) && sipLostAt == null) sipLostAt = now()
            lostPreparation("the signalling socket dropped")
        }
        override fun onMessage(direction: Char, text: String) = env.sipTrace(direction, text)
    }

    private fun registrationFailed(failure: SipFailure) {
        registerTimer?.invoke(); registerTimer = null
        // A dial already out decides for itself: the SBC challenges the INVITE on its own, and stopping here would cut it.
        if (call != null) {
            step("register", "failed with the dial already out: $failure")
            return
        }
        // A fresh connection's REGISTER refused for its credential: the server retired it when a dial of this call placed
        // with it completed (an answer that crossed the CANCEL is ACKed and BYEd). A new one, once, and the call goes on
        // inside WebRTC; a first registration refused still falls back — nothing of this call's ended that credential.
        val code = failure.code
        if (redialFrom != null && dialWanted && phase == Phase.DIALING && !remintedForRefusal && code != null && code in RtcDial.CREDENTIAL_REFUSALS) {
            remintedForRefusal = true
            step("register", "refused on a fresh connection ($failure): the credential ended with an earlier dial of this call; minting a new one")
            stopSignalling()
            closePeer()
            creds = null
            // The new credential's own time: the budget makes room for it, never past the attempt's cap.
            extendBudget(now() + (mintMs ?: 1_000L) + dialAllowanceMs())
            mint()
            return
        }
        registerFailure = failure
        step("register", "failed: $failure")
        ua?.stop()
        maybeProceed()
    }

    private fun stopSignalling() {
        registerTimer?.invoke(); registerTimer = null
        uaGen++
        call?.hangUp()
        call = null
        ua?.stop()
        ua = null
        registered = false
    }

    // ── dial ────────────────────────────────────────────────────────────────

    /**
     * The phone may record — the tap was made in the app in front, or the
     * call's foreground service is up: dial — at once when prepared, else as
     * soon as the mint and the candidates are in and the socket is open; the
     * registration goes on beside a tapped call's dial, and a call the person
     * answered waits for it, as it always has. Nothing comes here before a
     * rung call is picked up, however long it rang. The
     * 12-second budget starts now, or once the mint has answered when it is
     * still on its way ([startBudget]); the analytics rows count from the tap.
     */
    fun dial(deps: RtcDialDeps, listener: Listener) = scheduler.post {
        this.listener = listener
        this.deps = deps
        if (phase == Phase.DONE) return@post
        // An install whose session named no conversation host: no channel for the call, and never Graine's —
        // before anything more is minted or dialled, the call goes to the WebSocket, as any failure before media.
        if (controlUrl() == null) {
            CallLog.error(CallUrls.NO_SOCKET_HOST)
            fallback(RtcFallback.ERROR, CallUrls.NO_SOCKET_HOST)
            return@post
        }
        // Wanted before a cold call's mint begins: dialling, it never waits for the gateway's probe.
        dialWanted = true
        if (phase == Phase.IDLE) { phase = Phase.PREPARING; mint() }
        dialAt = now()
        tapAt = deps.tapAt?.takeIf { it <= dialAt } ?: dialAt
        preparedBeforeDial = registered && peer != null
        preparation = null
        if (aheadOfTap) step("dial", "prepared ${CallAnalytics.seconds(dialAt - preparedAt)} ago")
        watchNetwork()
        startBudget()
        openControl()
        runCatching { deps.contextFrame() }.getOrNull()?.let { control?.send("app_context", CallFrames.appContext(it)) }
        offer()
        maybeProceed()
    }

    /**
     * Before the dial, a call prepared ahead of the tap says how it stands:
     * lost — the mint failed or was refused, the media or the registration
     * failed — or ready to dial, once.
     */
    private fun watchPreparation() {
        val w = preparation ?: return
        if (dialWanted || phase != Phase.PREPARING) return
        val lost = when {
            refusal != null || denial != null -> "the mint was refused"
            mintFailure != null -> "the mint failed"
            mediaFailure != null -> mediaFailure
            registerFailure != null -> "the registration failed"
            else -> null
        }
        if (lost != null) {
            lostPreparation(lost)
            return
        }
        // Ready to dial: minted, registered, and its peer made — the offer is the dial's.
        if (readyTold || creds == null || !registered || peer == null) return
        readyTold = true
        val ms = now() - preparedAt
        step("prepared", "$ms ms (${if (mintedDirect) "direct" else "web"})")
        runCatching { w.onReady(ms, mintedDirect) }
    }

    /** A call prepared ahead of the tap can no longer be dialled: said once, before any dial. */
    private fun lostPreparation(why: String) {
        val w = preparation ?: return
        if (dialWanted || phase == Phase.DONE) return
        preparation = null
        step("prepared", "lost: $why")
        runCatching { w.onLost(why) }
    }

    /** Whatever the call is waiting for has come: fall back on a failure, else send the INVITE once everything is in. */
    private fun maybeProceed() {
        if (readyAt == null && creds != null && registered && peer != null) readyAt = now()
        watchPreparation()
        if (!dialWanted || phase != Phase.PREPARING && phase != Phase.DIALING || call != null || probing) return
        refusal?.let { refused(it); return }
        denial?.let { denied(it); return }
        mintFailure?.let { fallback(RtcFallback.MINT_FAILED, it); return }
        val c = creds ?: return
        mediaFailure?.let { fallback(RtcFallback.ERROR, it); return }
        registerFailure?.let { fallback(RtcFallback.REGISTER_FAILED, it.toString()); return }
        // A tapped call does not wait for its registration: it goes on beside the dial, and the SBC challenges the INVITE
        // itself. A call the person answered, a redial and an app refused ahead of its registration register first.
        val ahead = !registered && sipOpen && !request.rang && !registerFirst && !env.dialMemory.registrationFirst
        if (!registered && !ahead) return
        val u = ua ?: return
        // A registration made a while ago — a call prepared before the tap, a ring answered after twenty seconds —
        // is asked first, beside the offer the dial is making: the INVITE waits for the slower of the two, not both.
        if (registered && !probed && now() - u.heardAt > RtcDial.PROBE_SKIP_MS) { probe(u, c); return }
        if (!offerReady) return
        if (ahead) step("dial", "not waiting for the registration")
        dialledAhead = ahead
        invite(c)
    }

    private fun probe(u: SipUserAgent, c: RtcCredentials) {
        probing = true
        val gen = uaGen
        val began = now()
        u.probe(RtcDial.probeDeadlineMs(registerMs)) { alive ->
            probing = false
            if (gen != uaGen || phase == Phase.DONE) return@probe
            probed = true
            if (alive) {
                probeMs = now() - began
                step("probe", "the socket answered in ${now() - began} ms")
                maybeProceed()
            } else {
                // Silent: replaced at once on the credential it already has (or a fresh one near its expiry).
                step("probe", "the socket was silent for ${now() - began} ms; registering again")
                replacingSince = began
                stopSignalling()
                if (credsUsable(c)) startSignalling(c) else { creds = null; mint() }
            }
        }
    }

    private fun invite(c: RtcCredentials) {
        val p = peer ?: return
        val u = ua ?: return
        val offer = p.localDescription()
        if (offer.isNullOrEmpty()) { fallback(RtcFallback.ERROR, "no offer to send"); return }
        val sdp = RtcSdp.preferCodecs(offer)
        dials++
        val seq = ++dialSeq
        phase = Phase.DIALING
        heard = false
        offerCandidates = RtcSdp.candidateCount(sdp)
        answerCandidates = -1
        inviteAt = now()
        // The dial: the microphone and the speaker come on now — unless the phone has the audio (a hold keeps them off).
        audioOn = true
        p.setAudioActive(recording = !onHold, playout = !onHold)
        step("invite", "dial $dials, candidates: ${RtcSdp.candidateTypes(sdp)}")
        val headers = listOf(
            "X-Graine-Session-Id" to sessionId,
            // The header the server knows a WebRTC call and its agent by: never left out.
            "X-Graine-Agent-Id" to c.agentId,
            "X-Application-Sid" to c.applicationSid,
        )
        call = u.invite(c.target, headers, sdp, CallEvents(seq))
        // Silence is judged on the INVITE in flight when the deadline comes: after a challenge, the one with credentials.
        heardTimer = scheduler.schedule(RtcDial.heardDeadlineMs(registerMs)) {
            if (seq == dialSeq && phase == Phase.DIALING && !heard) dialFailed(null, "no_response")
        }
        answerTimer = scheduler.schedule(RtcDial.ANSWER_DEADLINE_MS) {
            if (seq == dialSeq && phase == Phase.DIALING) dialFailed(null, "no_answer")
        }
    }

    private inner class CallEvents(private val seq: Int) : SipCallListener {
        private val current: Boolean get() = seq == dialSeq && phase != Phase.DONE

        override fun onProvisional(code: Int) {
            if (!current || phase != Phase.DIALING) return
            if (!heard) step("provisional", "$code after ${now() - inviteAt} ms")
            heard = true
            // THE ANSWER CLOCK. The SBC has the INVITE in flight: still only "trying" ANSWER_AFTER_HEARD_MS after its
            // first provisional reply is a stuck dial, cancelled and dialled once more on a fresh connection while the
            // attempt's budget still has room. Started once per INVITE — onChallenged stops it, and the INVITE with
            // credentials starts it again from its own reply. An answer that has arrived is never stuck: onAnswered
            // runs as the 200 is read, before its SDP is applied, and stops it.
            // Once a dial of this call has missed it, ANSWER_AFTER_SLOW_ANSWER_MS: that server is slow, and a second half
            // second only cancels an answer on its way (whose BYE would end the credential with it).
            if (answerClock == null) {
                answerClock = scheduler.schedule(RtcDial.answerAfterHeardMs(pace(), slowAnswerSeen)) {
                    answerClock = null
                    if (seq == dialSeq && phase == Phase.DIALING) {
                        slowAnswerSeen = true
                        dialFailed(null, "no_answer")
                    }
                }
            }
        }

        override fun onChallenged(code: Int) {
            if (!current || phase != Phase.DIALING) return
            // Refused for its credentials and sent again with them: nothing heard so far was the INVITE now in flight.
            step("challenged", "$code after ${now() - inviteAt} ms; sent again with credentials, the answer timed from its own reply")
            heard = false
            answerClock?.invoke(); answerClock = null
        }

        override fun onAnswered(sdp: String) {
            if (!current || phase != Phase.DIALING) return
            heard = true
            heardTimer?.invoke(); heardTimer = null
            answerTimer?.invoke(); answerTimer = null
            answerClock?.invoke(); answerClock = null
            phase = Phase.ANSWERED
            answeredAt = now()
            step("answered", "${answeredAt - inviteAt} ms after the INVITE${call?.serverCallId?.let { " (call $it)" } ?: ""}")
            ua?.keepConnected = true
            answerCandidates = RtcSdp.candidateCount(sdp)
            // Whatever the recovery is doing, no media this long after the answer: the WebSocket.
            setupCapTimer = scheduler.schedule(RtcResilience.SETUP_HARD_CAP_MS) {
                if (seq == dialSeq && phase == Phase.ANSWERED) fallback(RtcFallback.ICE_TIMEOUT, "ICE still $iceState ${RtcResilience.SETUP_HARD_CAP_MS} ms after the answer")
            }
            // No media path yet: restarted inside the call before the WebSocket (RtcRecovery).
            recovery?.dispose()
            recovery = RtcRecovery(scheduler, RecoveryHost(seq)).also { it.answered() }
            val gen = peerGen
            peer?.setRemoteAnswer(sdp) { error ->
                scheduler.post {
                    if (gen != peerGen || seq != dialSeq || error == null) return@post
                    // The library's own words: a description problem, never anything personal.
                    val why = error.take(200)
                    step("answer", "could not be applied: $why")
                    if (phase == Phase.ANSWERED) fallback(RtcFallback.ERROR, "the answer could not be applied ($why)")
                }
            }
        }

        override fun onFailed(failure: SipFailure) {
            if (current) dialFailed(failure.code, failure.cause)
        }

        override fun onRemoteBye() {
            if (!current) return
            step("bye", "from the far side")
            if (phase == Phase.LIVE) end(GraineCallOutcome.EndReason.REMOTE, null, CallEnd.REMOTE_BYE)
            // Hung up before any audio flowed: nothing was said, so the WebSocket may still carry the call.
            else fallback(RtcFallback.ERROR, "the far side hung up before any audio")
        }

        override fun onDialogEnded(failure: SipFailure) {
            if (!current) return
            step("dialog", "ended: $failure")
            if (phase == Phase.LIVE) end(GraineCallOutcome.EndReason.FAILED, LOST, CallEnd.FAILED) else fallback(RtcFallback.ERROR, failure.toString())
        }

        override fun onOffer(sdp: String, answer: (String?) -> Unit) {
            val p = peer
            if (p == null || !current) { answer(null); return }
            // Answered with the media's own answer — or, if it has none within a moment, the SDP we last sent.
            var settled = false
            val timeout = scheduler.schedule(OFFER_ANSWER_WAIT_MS) { if (!settled) { settled = true; answer(null) } }
            p.answerOffer(sdp) { a, _ ->
                scheduler.post {
                    if (settled) return@post
                    settled = true
                    timeout()
                    answer(a?.let { RtcSdp.preferCodecs(it) })
                }
            }
        }
    }

    /**
     * A dial that was not answered: tried once more on a fresh connection when
     * it was the network's (rtc-dial.ts), else carried on the WebSocket.
     */
    private fun dialFailed(code: Int?, reason: String) {
        if (phase != Phase.DIALING && phase != Phase.ANSWERED) return
        val verdict = RtcDial.verdict(code, reason, dials)
        step("dial", "${RtcDial.describe(code, reason)}: ${verdict.name.lowercase()}")
        if (dialledAhead && verdict != RtcDial.Verdict.IGNORE) {
            // Sent ahead of its registration: once more the way it always went, and that dial is not counted. Refused by the
            // SBC itself, this app registers first from now on, so the wait is never paid twice.
            dialledAhead = false
            registerFirst = true
            if (code != null) env.dialMemory.registrationFirst = true
            step("dial", "ahead of the registration: once more, registered first")
            dials--
            redial()
            return
        }
        when (verdict) {
            RtcDial.Verdict.IGNORE -> Unit
            RtcDial.Verdict.REDIAL -> {
                // What this dial gathered says whether UDP gets through here — unless it gathered relays alone, which says nothing.
                creds?.let { c -> if (!dialRelayOnly) udpBlockedHere = RtcResilience.udpLooksBlocked(gathered, c.iceServers) && RtcResilience.tcpTlsRelays(c.iceServers).isNotEmpty() }
                redial()
            }
            RtcDial.Verdict.FALLBACK -> fallback(
                when (reason) {
                    "no_response" -> RtcFallback.NO_RESPONSE
                    "no_answer" -> RtcFallback.NO_ANSWER
                    else -> RtcFallback.ERROR
                },
                RtcDial.describe(code, reason),
            )
        }
    }

    /**
     * The second dial: a fresh socket and registration (the same credential while it is good), a fresh peer.
     * The dial given up on is CANCELled — an answer that crosses the CANCEL is ACKed and ended with a BYE — on its
     * own socket, which its user agent keeps until that dial has ended (SipUserAgent.stop): a leg left up on the
     * server would run a second agent beside this call's.
     */
    private fun redial() {
        dialSeq++
        cancelDialTimers()
        recovery?.dispose(); recovery = null
        phase = Phase.DIALING
        probed = true
        // Every redial registers first, as it always has: only a call's first dial goes ahead of its registration.
        registerFirst = true
        if (redialFrom == null) redialFrom = inviteAt
        stopSignalling()
        closePeer()
        // The fresh dial's own time: the budget makes room for it, never past the attempt's cap.
        extendBudget(now() + dialAllowanceMs())
        /*
         * NOT INTO NO NETWORK. A dial that failed because the phone lost its
         * network would fail again at once, spending the call's last dial. Wait
         * for it (REDIAL_OFFLINE_WAIT_MS); a hang-up meanwhile releases the
         * wait, and the network coming back after it dials nothing.
         */
        if (!online()) {
            step("dial", "no network: waiting for it before dialling again")
            extendBudget(now() + RtcResilience.REDIAL_OFFLINE_WAIT_MS + dialAllowanceMs())
            networkWait = scheduler.schedule(RtcResilience.REDIAL_OFFLINE_WAIT_MS) {
                networkWait = null
                if (phase == Phase.DIALING && call == null) fallback(RtcFallback.NO_RESPONSE, "the network did not come back")
            }
            return
        }
        redialNow()
    }

    private fun redialNow() {
        val c = creds
        if (c != null && credsUsable(c)) {
            startPeer(dialServers(c))
            startSignalling(c)
        } else {
            creds = null
            mint()
        }
    }

    /** What a fresh dial needs: a registration, its INVITE heard, its answer — on this link's pace — and a second to spare. */
    private fun dialAllowanceMs(): Long = (registerMs ?: 2_000L) + RtcDial.heardDeadlineMs(registerMs) + RtcDial.answerAfterHeardMs(pace(), slowAnswerSeen) + 1_000L

    private fun cancelDialTimers() {
        heardTimer?.invoke(); heardTimer = null
        answerTimer?.invoke(); answerTimer = null
        answerClock?.invoke(); answerClock = null
        setupCapTimer?.invoke(); setupCapTimer = null
    }

    /** One watch on the phone's network for the call, from its dial: changes reach the recovery and a redial waiting for the network. */
    private fun watchNetwork() {
        if (networkUnwatch != null) return
        networkUnwatch = runCatching { env.network.watch { online -> scheduler.post { networkChanged(online) } } }.getOrNull()
    }

    private fun networkChanged(online: Boolean) {
        if (phase == Phase.DONE) return
        // Another network: what the last one said about UDP no longer holds (TURN-only never sticks).
        udpBlockedHere = false
        gathered.forget()
        recovery?.networkChanged(online)
        if (online && networkWait != null && phase == Phase.DIALING) {
            networkWait?.invoke(); networkWait = null
            step("dial", "the network is back")
            redialNow()
        }
    }

    /**
     * THE 12-SECOND BUDGET, once per dial, from when it can be spent: the
     * dial, or — for a call whose mint was still on its way at the dial — the
     * mint's answer. What a slow mint takes is the mint's own (its timeouts and
     * retries bound it), never the time the call needs after it.
     */
    private fun startBudget() {
        if (budgetStarted || !dialWanted || minting || phase == Phase.DONE) return
        budgetStarted = true
        budgetStartedAt = now()
        armBudget(now() + RtcDial.ATTEMPT_BUDGET_MS)
    }

    private fun armBudget(at: Long) {
        budgetDeadline = at
        budgetTimer?.invoke()
        budgetTimer = scheduler.schedule(Math.max(0L, at - now())) { budgetSpent() }
    }

    /** A fresh dial or a wait for the network moves the budget's end to [at] at the latest — never past ATTEMPT_HARD_CAP_MS from its start. */
    private fun extendBudget(at: Long) {
        if (!budgetStarted || budgetTimer == null) return
        val capped = Math.min(at, budgetStartedAt + RtcResilience.ATTEMPT_HARD_CAP_MS)
        if (capped > budgetDeadline) armBudget(capped)
    }

    /** Twelve seconds (or the extension a redial earned) and no media: whatever step it is on, the WebSocket takes the call. */
    private fun budgetSpent() {
        budgetTimer = null
        if (phase == Phase.LIVE || phase == Phase.DONE) return
        // Answered: a restart in flight is never cut here — the recovery and the setup's own 30 s cap decide.
        if (phase == Phase.ANSWERED && recovery?.active == true) return
        val reason = when {
            creds == null -> if (mintFailure != null || minting) RtcFallback.MINT_FAILED else RtcFallback.ERROR
            !registered && call == null -> RtcFallback.REGISTER_FAILED
            phase == Phase.ANSWERED -> RtcFallback.ICE_TIMEOUT
            call == null || !heard -> RtcFallback.NO_RESPONSE
            else -> RtcFallback.NO_ANSWER
        }
        fallback(reason, "no media ${RtcDial.ATTEMPT_BUDGET_MS / 1000} s after the call could start")
    }

    // ── the call is up ──────────────────────────────────────────────────────

    private fun iceChanged(state: String) {
        if (state == iceState) return
        iceState = state
        when (phase) {
            Phase.ANSWERED -> when (state) {
                "connected", "completed" -> live()
                // A restart first (RtcRecovery), at once: ICE gave up on this gathering.
                "failed" -> recovery?.pathLost(true) ?: fallback(RtcFallback.ICE_TIMEOUT, "ICE failed before it connected")
            }
            Phase.LIVE -> watch(state)
            else -> Unit
        }
    }

    private fun live() {
        // Before the phase moves: a restart's rescue is a pre-media row, sent after the connect row.
        recovery?.pathUp()
        phase = Phase.LIVE
        cancelDialTimers()
        budgetTimer?.invoke(); budgetTimer = null
        mediaAt = now()
        step("media", "ICE connected ${mediaAt - answeredAt} ms after the answer")
        listener.onMedia()
        connectedRows()
        // A speaker that started before the control channel was there is said now.
        sayReady()
        statsTimer = scheduler.schedule(STATS_MS) { pollStats() }
    }

    // ── the analytics rows ──────────────────────────────────────────────────

    /**
     * ONE ANALYTICS ROW (CallAnalytics) ON THE CALL'S OWN CHANNEL. Once the
     * call is up it goes to the control channel at once — written before this
     * task's next line, so a quality row precedes the BYE that follows it —
     * where it waits until the channel joins, and is dropped if it never does.
     * Before media it waits here: for the control channel at media, or, if the
     * call falls back, for the WebSocket conversation that carries it
     * ([Listener.onRows]). Nothing ever waits for a row.
     */
    private fun row(name: String, data: Map<String, Any?>) {
        val frame = CallAnalytics.frame(name, data) ?: return
        if (phase == Phase.LIVE) control?.sendHere("app_event", frame)
        else if (early.size < EARLY_ROWS) early += frame
        listener.onRow(name, data)
    }

    /** The connection healed: [what] ended a trouble that began at [since]. */
    private fun recovered(what: String, since: Long) = row(CallAnalytics.RECOVERY, mapOf("what" to what, "after_ms" to now() - since))

    /**
     * AT MEDIA: the transport, then where the tap's wait went — tap → INVITE
     * (setup) → answer (dial) → ICE connected — then whatever healed on the
     * way. PREPARED is a call that was minted, registered and had its peer
     * before the tap (prepareCall's, or a ring's, ready by its answer); its
     * mint and registration are its preparation's own times, and its age at
     * the tap rides along. A cold call's are inside its setup. The gathering is
     * always the dial's: the offer is never made before it.
     */
    private fun connectedRows() {
        val prepared = preparedBeforeDial && readyAt.let { it != null && it <= tapAt }
        row(CallAnalytics.TRANSPORT, mapOf("transport" to "rtc", "requested" to deps?.requested))
        row(CallAnalytics.CONNECT, mapOf(
            "mode" to if (prepared) "prepared" else "cold",
            "warm" to prepared,
            "total_ms" to answeredAt - tapAt,
            "setup_ms" to inviteAt - tapAt,
            "dial_ms" to answeredAt - inviteAt,
            "mint_ms" to mintMs,
            "mint_route" to creds?.let { if (mintedDirect) "direct" else "web" },
            "gather_ms" to gatherMs,
            "register_ms" to uaRegisterMs,
            "redials" to Math.max(0, dials - 1),
            "prepared_age_s" to if (prepared) (tapAt - preparedAt) / 1000.0 else null,
            "ice_ms" to mediaAt - answeredAt,
        ))
        for (f in early) control?.sendHere("app_event", f)
        early.clear()
        // Dialled again on a fresh connection, and connected: the trouble lasted from the INVITE that went unanswered.
        redialFrom?.let { recovered(REDIAL, it) }
    }

    /** Once, at the end of a call that had media — before the BYE, or at the far side's: the audio, from the readings so far. */
    private fun qualityRow() {
        if (qualitySent || phase != Phase.LIVE) return
        qualitySent = true
        row(CallAnalytics.QUALITY, qualityData())
    }

    /**
     * HOW THE CALL ENDED ([CallAnalytics.ENDED]), once, for a call that was
     * dialled: before the BYE, or at the far side's, while the channel is still
     * open — and to the call's report either way.
     */
    private fun endedRow(cause: String) {
        if (endedTold || !dialWanted) return
        endedTold = true
        row(CallAnalytics.ENDED, mapOf(
            "cause" to cause,
            "transport" to "rtc",
            "after_ms" to if (phase == Phase.LIVE) now() - mediaAt else null,
            "voice_heard" to firstVoiceSeen,
        ))
    }

    /** The quality row's input from the readings so far. */
    private fun qualityData(): Map<String, Any?> = mapOf(
        "duration_s" to (now() - mediaAt) / 1000.0,
        "loss_pct" to quality.lossPct(),
        "jitter_avg_ms" to quality.jitterAvgMs(),
        "jitter_max_ms" to quality.jitterMaxMs(),
        "rtt_avg_ms" to quality.rttAvgMs(),
    )

    /**
     * The far side's audio across the call, from the readings taken five
     * times a second — for its quality row. The counters are the call's
     * running totals, so the latest reading is the whole call's; jitter and
     * the round trip are averaged over the readings that had one.
     */
    private class QualitySamples {
        private var lost = 0L
        private var received = 0L
        private var jitterSum = 0.0
        private var jitterMax = 0.0
        private var jitters = 0
        private var rttSum = 0.0
        private var rtts = 0

        fun add(s: GraineRtcStats) {
            lost = Math.max(lost, s.packetsLost)
            received = Math.max(received, s.packetsReceived)
            s.jitterSeconds?.takeIf { s.packetsReceived > 0 && it.isFinite() && it >= 0 }?.let {
                jitterSum += it
                jitterMax = Math.max(jitterMax, it)
                jitters++
            }
            s.roundTripSeconds?.takeIf { it.isFinite() && it >= 0 }?.let {
                rttSum += it
                rtts++
            }
        }

        /** Lost of all the far side sent, in percent; null before any packet. */
        fun lossPct(): Double? = (lost + received).takeIf { it > 0 }?.let { lost * 100.0 / it }
        fun jitterAvgMs(): Double? = if (jitters > 0) jitterSum / jitters * 1000 else null
        fun jitterMaxMs(): Double? = if (jitters > 0) jitterMax * 1000 else null
        fun rttAvgMs(): Double? = if (rtts > 0) rttSum / rtts * 1000 else null
    }

    /**
     * THE MEDIA WATCH, after media: the recovery's (RtcRecovery) — a restart
     * 3 s into a drop (at once on `failed`), never into no network; a refused
     * restart ends restarts, never the call; the call ends as dropped only
     * when its path stayed lost for 15 s × pace with a network (or 30 s
     * without one). Never the WebSocket: that would be a second conversation.
     */
    private fun watch(state: String) {
        val r = recovery
        when (state) {
            "connected", "completed" -> {
                dropStartedAt?.let { began -> step("media", "back after ${now() - began} ms") }
                dropStartedAt = null
                r?.pathUp()
            }
            "disconnected" -> {
                if (dropStartedAt == null) { dropStartedAt = now(); step("media", "ICE disconnected") }
                r?.pathLost(false)
            }
            "failed" -> {
                if (dropStartedAt == null) dropStartedAt = now()
                step("media", "ICE failed")
                r?.pathLost(true)
            }
        }
    }

    /**
     * ONE ICE RESTART for the recovery: a fresh offer on the same peer,
     * gathered by the same rule, in a re-INVITE inside the answered call — no
     * new call, no second conversation, nothing said again on the control
     * channel (the audio-ready frame stays said once). False when it cannot
     * be sent now: no call, no peer, or the socket not ready for it ([canSignal]).
     */
    private fun sendRestart(seq: Int, n: Int, on: RtcRecovery.Handlers): Boolean {
        val c = call ?: return false
        if (peer == null || !canSignal()) return false
        val gen = peerGen
        step("media", "restarting ICE ($n)")
        gather(gen, RtcIce.hasTurn(peerServers), iceRestart = true, onError = { on.refused("its offer failed") }) {
            val offer = peer?.localDescription()
            if (offer == null || gen != peerGen) { on.refused("its offer failed"); return@gather }
            on.offer(RtcSdp.candidateCount(offer))
            c.reoffer(RtcSdp.preferCodecs(offer)) { answer ->
                if (gen != peerGen || seq != dialSeq || phase == Phase.DONE) return@reoffer
                if (answer == null) { on.refused("refused"); return@reoffer }
                peer?.setRemoteAnswer(answer) { error ->
                    scheduler.post {
                        if (gen != peerGen || seq != dialSeq || phase == Phase.DONE) return@post
                        if (error != null) on.refused("its answer could not be applied") else on.answered()
                    }
                }
            }
        }
        return true
    }

    /** What the recovery needs from this dial — each answer only while the dial is current and answered. */
    private inner class RecoveryHost(private val seq: Int) : RtcRecovery.Host {
        private val current: Boolean get() = seq == dialSeq && (phase == Phase.ANSWERED || phase == Phase.LIVE)
        override fun pace(): Double = this@RtcCallSession.pace()
        override fun online(): Boolean = this@RtcCallSession.online()
        override fun canReoffer(): Boolean = current && call != null && peer != null && canSignal()
        override fun restart(n: Int, relayOnly: Boolean, on: RtcRecovery.Handlers): Boolean = current && sendRestart(seq, n, on)
        /** Before media the media layer's statistics carry no checks: nothing can tell, so a setup is never extended on a guess. */
        override fun progressing(): Boolean? = null
        override fun nothingInFlight(): Boolean = RtcResilience.nothingInFlight(offerCandidates, answerCandidates)
        /** A peer's servers are fixed when it is made: relay-only is the next dial's (redial), never a restart's. */
        override fun udpBlocked(): Boolean = false
        override fun mediaFailed(lost: Boolean, detail: String) {
            if (seq != dialSeq) return
            if (phase == Phase.LIVE) dropped(detail) else fallback(RtcFallback.ICE_TIMEOUT, detail)
        }
        override fun reconnecting(active: Boolean) {
            if (seq == dialSeq && phase == Phase.LIVE) setReconnecting(active)
        }
        override fun recovered(restarts: Int, afterMs: Long) {
            if (seq != dialSeq) return
            row(CallAnalytics.RECOVERY, mapOf("what" to ICE_RESTART, "after_ms" to afterMs))
        }
        override fun log(line: String) = step("media", line.removePrefix("media: "))
    }

    private fun dropped(why: String) {
        if (phase != Phase.LIVE) return
        step("media", "dropped: $why")
        end(GraineCallOutcome.EndReason.FAILED, LOST, CallEnd.MEDIA_DROP)
    }

    private fun audioFailed(message: String) {
        step("audio", "failed")
        CallLog.error("the call's audio failed: $message")
        when (phase) {
            Phase.LIVE -> end(GraineCallOutcome.EndReason.FAILED, "The microphone stopped working.", CallEnd.FAILED)
            Phase.DONE, Phase.IDLE -> Unit
            else -> if (dialWanted) fallback(RtcFallback.ERROR, "the audio could not start") else {
                mediaFailure = "the audio could not start"
                watchPreparation()
            }
        }
    }

    private fun pollStats() {
        statsTimer = null
        if (phase != Phase.LIVE) return
        statsTimer = scheduler.schedule(STATS_MS) { pollStats() }
        val gen = peerGen
        peer?.stats { s -> if (s != null) scheduler.post { if (gen == peerGen && phase == Phase.LIVE) onStats(s) } }
    }

    private fun onStats(s: GraineRtcStats) {
        quality.add(s)
        s.roundTripSeconds?.takeIf { it.isFinite() && it > 0 }?.let { mediaRttMs = it * 1000 }
        // The audio so far, for the call's connection report: once a second of the five readings, never a row.
        if (++readings % READINGS_PER_REPORT == 0) listener.onRow(CallAnalytics.QUALITY, qualityData())
        if (!firstAudioSeen && s.bytesReceived > 0) {
            firstAudioSeen = true
            firstAudioAt = now()
            step("audio", "first inbound audio ${now() - answeredAt} ms after the answer (${s.codec ?: "codec unknown"}, ${s.localCandidateType ?: "path unknown"})")
        }
        val level = speaking.level(s)
        if (!firstVoiceSeen && level != null && level > 0.01) {
            firstVoiceSeen = true
            step("audio", "the agent's voice ${now() - answeredAt} ms after the answer")
            row(CallAnalytics.VOICE, mapOf(
                "tap_to_voice_ms" to now() - tapAt,
                "answer_to_voice_ms" to now() - answeredAt,
                "first_audio_ms" to firstAudioAt?.let { it - answeredAt },
                // "audio/opus" and 48000 → "audio/opus/48000", which the row writes as "opus/48000".
                "codec" to s.codec?.let { c -> s.clockRate?.let { "$c/$it" } ?: c },
                "candidate" to s.localCandidateType,
            ))
        }
        speaking.update(level, now())?.let { listener.onAgentSpeaking(it) }
        listener.onAudioStats(s)
    }

    // ── the control channel ─────────────────────────────────────────────────

    /**
     * The control channel's address: the host the session names now, else the
     * one the call was prepared with ([RtcControl.url]). Null when an install's
     * session named none — [dial] then falls back before anything is dialled.
     */
    private fun controlUrl(): String? =
        RtcControl.url(deps?.wsHost?.takeIf { it.isNotBlank() } ?: request.wsHost, sessionId, request.baseUrl)

    private fun openControl() {
        if (control != null) return
        val url = controlUrl() ?: return
        val c = RtcControl(url, scheduler, env.openControl, object : RtcControl.Listener {
            override fun onJoined() {
                step("control", "joined${if (answeredAt > 0) " ${now() - answeredAt} ms after the answer" else ""}")
                controlJoined()
                listener.onControlJoined()
            }
            override fun onFrame(frame: ControlFrame) = onControl(frame)
        })
        control = c
        c.open()
    }

    /** The socket path's own frames, handled as it handles them: captions, the agent's actions. */
    private fun onControl(f: ControlFrame) {
        if (phase == Phase.DONE) return
        when (f) {
            is ControlFrame.CustomerCaption -> if (f.text.isNotEmpty()) listener.onCaption(Role.CUSTOMER, f.text, !f.final)
            is ControlFrame.AgentText -> {
                val chunk = CallText.readAgentChunk(f.data)
                var words = chunk.text
                if (words.isNotEmpty()) {
                    words = CallText.spokenJoinGap(spokenTurn, words) + words
                    spokenTurn += words
                    listener.onCaption(Role.AGENT, spokenTurn, true)
                }
                if (chunk.endsTurn) endCaptionTurn()
            }
            ControlFrame.EndOfLine -> endCaptionTurn()
            is ControlFrame.Action -> runAction(f)
            is ControlFrame.Widget -> CallLog.debug("a component arrived during a call; a call screen does not draw components")
            is ControlFrame.Avatar -> listener.onAvatarFrame(f.frame)
            else -> Unit
        }
    }

    private fun endCaptionTurn() {
        if (spokenTurn.isNotEmpty()) listener.onCaption(Role.AGENT, spokenTurn, false)
        spokenTurn = ""
    }

    /** Run it through the SDK's runner and answer within the runtime's deadline on every path — the agent waits on it. */
    private fun runAction(a: ControlFrame.Action) {
        val d = deps ?: return
        var answered = false
        var deadline: (() -> Unit)? = null
        fun answer(r: ActionResult) {
            if (answered) return
            answered = true
            deadline?.invoke()
            if (phase != Phase.DONE) control?.send("app_action_result", CallFrames.actionResult(a.actionId, r))
        }
        deadline = scheduler.schedule(CallFrames.ACTION_ANSWER_BY_MS) { answer(ActionResult.error("\"${a.name}\" did not finish in time.")) }
        try {
            d.runAction(a.name, a.arguments) { r -> scheduler.post { answer(r) } }
        } catch (e: Exception) {
            answer(ActionResult.error("\"${a.name}\" failed: ${e.message ?: e.javaClass.simpleName}"))
        }
    }

    // ── what the call screen does ───────────────────────────────────────────

    /** Muted: the microphone's track sends silence; nothing is torn down, so unmuting is instant. */
    // ── The agent's face (AvatarFace.kt) — on the scheduler's thread, as the call's own work ──

    /** A viewer for the agent's face on this call's media; null before media flows or when the module has none. */
    fun createAvatarViewer(listener: GraineAvatarViewer.Listener): GraineAvatarViewer? =
        if (phase != Phase.DONE) peer?.let { p -> runCatching { p.createAvatarViewer(listener) }.getOrNull() } else null

    /** The call's own copy of the agent's voice heard, or silenced while the face carries it. */
    fun setAgentAudible(audible: Boolean) { peer?.setAgentAudible(audible) }

    /** The agent's voice on the meter scale, before any silencing. */
    fun agentLevelBeforeMute(): Double? = peer?.agentLevelBeforeMute()

    fun setMuted(value: Boolean) = scheduler.post {
        muted = value
        peer?.setMicrophoneEnabled(!value)
    }

    /**
     * The phone took the call's audio (a phone call, another app): no
     * recording and no playout until it is back. Before the dial there is
     * nothing to stop — the audio is off until the INVITE, which keeps it off
     * if the phone still has it.
     */
    fun setOnHold(value: Boolean) = scheduler.post {
        if (onHold == value) return@post
        onHold = value
        if (audioOn) peer?.setAudioActive(recording = !value, playout = !value)
    }

    /** A newer screen: queued until the control channel joins, replacing any screen still waiting. */
    fun sendContext(frame: JSONObject) = scheduler.post {
        if (phase != Phase.DONE) control?.send("app_context", CallFrames.appContext(frame))
    }

    /**
     * Hang up from this side — BYE, or CANCEL before the answer — and release
     * everything. A call that had media writes its quality row first, from the
     * readings it already has, then how it ended ([cause]: the app or the user
     * ended it, unless the app says why else): nothing is waited for. No event follows.
     */
    fun hangUp(cause: String = CallEnd.LOCAL_END) {
        released = true
        scheduler.post {
            if (phase == Phase.DONE) return@post
            qualityRow()
            endedRow(cause)
            phase = Phase.DONE
            reconnecting = false
            release()
        }
    }

    // ── endings ─────────────────────────────────────────────────────────────

    private fun fallback(reason: String, detail: String) {
        if (phase == Phase.DONE || phase == Phase.LIVE) return
        // Answered, and no audio path opened: a media row, which the conversation carrying the call instead records.
        if (phase == Phase.ANSWERED && reason == RtcFallback.ICE_TIMEOUT) {
            row(CallAnalytics.MEDIA, mapOf("reason" to if (iceState == "failed") "ice_failed" else "ice_timeout", "transport" to "rtc"))
        }
        phase = Phase.DONE
        step("fallback", "$reason: $detail")
        release()
        if (early.isNotEmpty()) {
            val rows = early.toList()
            early.clear()
            listener.onRows(rows)
        }
        listener.onFallback(reason, detail)
    }

    /** A gate refused the call: no fallback — the WebSocket would refuse it the same way a second later. */
    private fun refused(message: String) {
        if (phase == Phase.DONE) return
        phase = Phase.DONE
        step("refused", message)
        release()
        listener.onRefused(message)
    }

    /** Refused for the server token or the publishable key: the call fails with [error], and nothing falls back. */
    private fun denied(error: String) {
        if (phase == Phase.DONE) return
        phase = Phase.DONE
        step("refused", "for its server token or key")
        release()
        listener.onDenied(error)
    }

    private fun end(reason: GraineCallOutcome.EndReason, error: String?, cause: String) {
        if (phase == Phase.DONE) return
        // The far side's BYE, or the path lost: the quality row at once, while the channel is still open — and why it ended.
        qualityRow()
        endedRow(cause)
        phase = Phase.DONE
        release()
        endCaptionTurn()
        if (speaking.reset()) listener.onAgentSpeaking(false)
        setReconnecting(false)
        listener.onEnded(reason, error)
    }

    /**
     * Recovering the media path after the call was up — the call screen's
     * reconnecting moment. Told only when it changes. Only the media watch
     * sets it, and the watch runs only once the call is LIVE: a call that never
     * had media never shows it.
     */
    private fun setReconnecting(on: Boolean) {
        if (reconnecting == on) return
        reconnecting = on
        listener.onReconnecting(on)
    }

    /** Timers, the call (BYE or CANCEL), the registration and its socket, the control channel right after the BYE, the media. */
    private fun release() {
        released = true
        cancelDialTimers()
        budgetTimer?.invoke(); budgetTimer = null
        recovery?.dispose(); recovery = null
        networkWait?.invoke(); networkWait = null
        networkUnwatch?.let { runCatching { it() } }; networkUnwatch = null
        statsTimer?.invoke(); statsTimer = null
        stopSignalling()
        control?.close()
        closePeer()
    }

    private fun step(step: String, detail: String) {
        CallLog.debug("webrtc $step: $detail")
        runCatching { env.steps(step, detail) }
        runCatching { listener.onStep(step, detail) }
    }

    companion object {
        /** How often the far side's audio is read: "agent speaking", and the first audio and voice for the log. */
        const val STATS_MS = 200L
        /** The connection report hears the audio so far every this many readings: once a second. */
        const val READINGS_PER_REPORT = 5
        /** How long an in-dialog offer waits for the media's answer before the last SDP is sent instead. */
        const val OFFER_ANSWER_WAIT_MS = 3_000L
        /** What the call says when the connection is lost after the call was up. */
        const val LOST = "The call's connection was lost."
        /** A mint answered by the telephony gateway itself, as the step log names it. */
        const val DIRECT = "direct"
        /** How the connection healed, in the analytics rows' words. */
        const val REDIAL = "redial"
        const val ICE_RESTART = "ice_restart"
        const val SOCKET_REPLACED = "socket_replaced"
        /** Rows kept from before media — far more than a call makes: a guard, not a budget. */
        const val EARLY_ROWS = 16
    }
}
