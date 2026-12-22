package ai.graine.inapp

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.util.Log
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

/**
 * CALLS LIKE WHATSAPP — the agent rings the customer, or the customer calls the agent.
 *
 *     // Application.onCreate, after GraineInApp.init:
 *     GraineInApp.get().calls.configure(GraineCallsConfig(displayName = "Acme", smallIcon = R.drawable.ic_call))
 *
 *     // Calls Graine rings: add Firebase to the app (google-services.json, the Google services
 *     // plugin, firebase-messaging). The SDK registers for pushes itself: its own messaging
 *     // service receives the calls, and it reads the push token when it starts.
 *
 *     // Only an app with a FirebaseMessagingService of its own, which outranks the SDK's — one line each:
 *     override fun onNewToken(token: String) = GraineCalls.onNewToken(this, token)
 *     override fun onMessageReceived(message: RemoteMessage) { if (GraineCalls.handlePush(this, message.data)) return }
 *
 *     // A "Call support" button:
 *     GraineInApp.get().calls.startCall(activity, reason = "kyc_help")
 *     // With an app's other agent (GraineInApp.init(…, name = "sales")):
 *     GraineInApp.get().calls.startCall(activity, reason = "upgrade", agent = "sales")
 *
 * The call's audio runs natively, in the app's own process, over the voice
 * socket — the platform's microphone and echo canceller, not a web view — so
 * it rings (a call notification with a full-screen intent), it is answered
 * or declined, it keeps going with the screen off (a microphone foreground
 * service), and its outcome comes back through [GraineCallListener] with the
 * call's id for the app's server. One call at a time, and never alongside a
 * web view call: starting one ends the other.
 *
 * One engine for the whole app, whichever agent it is reached through: a call
 * is placed with the agent [startCall] names (the default one unless named),
 * and a ring Graine sends rings with the agent it is for (the push's
 * `agent_id`): its key reports the outcome, its design draws the screen.
 *
 * PERMISSIONS AND SETUP: [requestCallPermissions] asks for the microphone and
 * (Android 13+) notifications at a moment the app chooses — never on its own
 * at launch; a call that starts without the microphone still asks on the
 * call screen. [callPermissions] reads them, the full-screen ring (Android
 * 14+) included, and [openCallSettings] opens the page that changes each.
 * [callSetupProblems] says what the app's setup still lacks — a manifest
 * entry, the push token, a permission, Graine's ringing — and each one is
 * logged once, with its fix.
 *
 * Public methods are main-thread, except [handlePush], which is safe from the
 * messaging service's thread. Listeners are called on the main thread.
 */
class GraineCalls internal constructor(
    /** The agent that made the engine: its application and main thread are the app's. */
    private val home: GraineInApp,
) {

    /** How calls look and ring. */
    @Volatile var config: GraineCallsConfig = GraineCallsConfig()
        private set

    private val app: Application get() = home.application
    private val main get() = home.main
    private val listeners = CopyOnWriteArraySet<GraineCallListener>()
    private val machine = CallMachine(
        schedule = { delayMs, task -> val r = Runnable { task() }; main.postDelayed(r, delayMs); ({ main.removeCallbacks(r) }) },
        ringTimeoutMs = { config.ringTimeoutMs },
        onState = { s, c -> onState(s, c) },
        onOutcome = { id, o -> val full = enrich(id, o); hostedOutcome(id, full); missed(id, full); report { it.onCallOutcome(id, full) } },
    )

    /** Calls Graine itself rang (`hosted: "1"`): what became of each is reported to Graine too. Main thread. */
    private val hostedIds = HashSet<String>()
    /** Which agent each recent call is with, by id: whose key reports it and whose design draws it. Main thread. */
    private val callAgents = object : LinkedHashMap<String, GraineInApp>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, GraineInApp>?): Boolean = size > RECENT_CALLS
    }
    /** A native call is ringing, connecting or live — what the chat steps aside for. */
    private var nativeLive = false

    /**
     * A call has the line: it rings, connects, is on, or has just ended and is
     * letting go of what it held (ENDED, a moment before IDLE). The one answer
     * for everything that waits for a call to be over — every chat, the voice
     * bar — and the moment they are told.
     */
    internal val holdsTheLine: Boolean get() = state != GraineCallState.IDLE
    /** The ring rung again only to be answered at once ([ringAgain]): its notification is the one already there. Main thread. */
    private var quietRing: String? = null
    /** When the ringing call stops ringing, by its id, on the wall clock: what its notification carries ([ringOutlived]). Main thread. */
    private var ringEnds: Pair<String, Long>? = null
    /** The brand's ring (`call.ringtone` graine or soft) while one is ringing. */
    private val tone = TonePlayer()

    /** Where the call is. Changes reach [GraineCallListener.onCallState]. */
    @Volatile var state: GraineCallState = GraineCallState.IDLE
        private set

    /** The call in progress, or null. */
    @Volatile var call: GraineCall? = null
        private set

    /** The customer's microphone is muted (the call goes on; nothing they say is sent). */
    @Volatile var muted = false
        private set

    /**
     * The call is heard on the loudspeaker — the route as the phone has it,
     * whoever chose it (else a headset, if one is connected, or the earpiece).
     * Before a call's audio starts, what it will start on.
     */
    @Volatile var speaker = false
        private set

    /**
     * Calls start on the loudspeaker — an agent's voice is heard with the phone
     * in the hand, not at the ear — unless a headset is connected (Bluetooth or
     * plugged in), which takes the call; one connected during the call takes it
     * too. Calls the user places and calls Graine rings alike. [setSpeaker]
     * still moves it: false is the headset or the earpiece. Set it to false
     * for the earpiece first, as before 0.14.0. Read when a call's audio
     * starts: set it before the call.
     */
    @Volatile var speakerByDefault: Boolean = true

    /**
     * THE AGENT'S FACE ON THE SDK'S CALL SCREEN ([GraineCallActivity]): off by
     * default. On, and with the agent's face switched on in the dashboard, the
     * call screen draws the face where the agent's picture goes, and the face
     * carries the voice ([GraineAvatar]). Needs the WebRTC module
     * (`ai.graine:inapp-android-rtc`) and a call on WebRTC; otherwise the call is
     * voice-only, as it is with this off. Your own call screen: place a
     * [GraineAvatarView].
     */
    @Volatile var showsAvatar: Boolean = AvatarRequests.showsAvatar

    /** The call's face (AvatarFace.kt), run on the call's scheduler. */
    @Volatile private var avatarFace: AvatarFace? = null
    private val avatarSurface = object : AvatarSurfaceListener {
        override fun avatarSurfaceChanged() {
            val face = avatarFace ?: return
            val shown = GraineAvatar.isShown
            scheduler.post { face.surface(shown) }
        }
    }

    /** What the customer chose with [setSpeaker] for this call; null: [speakerByDefault] decides. Main thread. */
    private var speakerChoice: Boolean? = null

    /** Why the call in progress is ending, by its id, once something has said ([GraineCallOutcome.endCause]). Main thread. */
    private var endCause: Pair<String, String>? = null

    /** The agent's audio has reached the phone on this call, by its id. Main thread. */
    private var voiceHeard: String? = null

    /**
     * AUDIO_CHECK_MS after the call is up with none of the agent's audio heard:
     * the route and the focus applied again, once, and said in the log. It
     * never ends the call — a call that waits a moment for its first words is
     * not a broken one. Main thread.
     */
    private val audioCheck = Runnable {
        val c = machine.call ?: return@Runnable
        if (machine.state != GraineCallState.ACTIVE || voiceHeard == c.callId) return@Runnable
        val granted = route?.reapply()
        CallLog.debug("no audio from the agent ${AUDIO_CHECK_MS / 1000} s after the call was answered: " +
            "the audio route and focus applied again (focus ${if (granted == true) "granted" else "not granted"})")
    }

    /** The agent's voice is being heard. */
    @Volatile var agentSpeaking = false
        private set

    /**
     * The agent's voice level, 0–1, as it is heard — on WebRTC from the
     * received audio, on the WebSocket from the audio decoded for the player;
     * 0 with no call. Changes reach [GraineCallListener.onAgentLevel].
     */
    @Volatile var agentLevel = 0f
        private set

    /**
     * The call's connection dropped after the call was up and is being
     * recovered (a call carried over WebRTC); false again once its audio is
     * back, or when the call ends. Changes reach [GraineCallListener.onCallReconnecting].
     */
    @Volatile var reconnecting = false
        private set

    /** The last line on the call, for a screen that opens mid-call: role, words, still arriving. */
    @Volatile var caption: Triple<Role, String, Boolean>? = null
        private set

    /**
     * What has been said on this call, oldest first — the agent's lines as
     * they are spoken and the customer's as they are heard, a live line
     * replaced as its words arrive; the last 12. Kept until the call is over
     * (its ENDED state still carries it), empty with no call. Each change
     * reaches [GraineCallListener.onCallCaption]. New in 0.14.1.
     */
    @Volatile var captions: List<GraineCaption> = emptyList()
        private set

    /** When the call connected (SystemClock.elapsedRealtime millis, which keep counting in deep sleep), for a duration display; 0 before. */
    @Volatile var connectedAt = 0L
        private set

    /** How the call in progress carries its audio: "webrtc" or "websocket"; null with no call. */
    val transport: String? get() = transports.transport

    /**
     * Why a call that would have used WebRTC is on the WebSocket instead —
     * mint_failed, register_failed, no_response, no_answer, ice_timeout, error,
     * dashboard (the agent's Call audio setting) or unavailable (no WebRTC in
     * this build); null otherwise. Final once the call is ACTIVE.
     */
    val transportFallbackReason: String? get() = transports.fallbackReason

    /** The agent the call in progress is with — for an app's own call screen to draw in its design. Null with no call. */
    val callAgent: GraineInApp? get() = call?.let { agentFor(it.callId) }

    /**
     * How the call in progress connected ([GraineCallConnection]) — the same
     * facts as its Connection in Execution Logs, growing as the call goes:
     * the transport and the tap's wait once it connects, the agent's first
     * words, each recovery, the audio. Null with no call, and before its
     * first fact. Changes reach [GraineCallListener.onCallConnection]; the
     * call's outcome carries the last of it ([GraineCallOutcome.connection]).
     */
    @Volatile var connection: GraineCallConnection? = null
        private set
    /** The report of the call in progress, by its id: rows arrive on the main thread. */
    private var connectionReport: Pair<String, CallConnectionReport>? = null

    private val scheduler by lazy { home.env.scheduler ?: ExecutorScheduler("graine-call") }
    /** The phone under the call: its lock screen, the call's place in its audio, its microphone and speaker. */
    private val phone: CallPhone by lazy { home.env.callPhone ?: AndroidCallPhone(app) }
    /** WebRTC or the WebSocket, per call: decided and prepared at the tap or the ring — or before the tap, when asked (CallTransport.kt). */
    private val transports by lazy {
        CallTransports(
            app, { config }, ::agentFor, { scheduler },
            mainAfter = { delayMs, task -> val r = Runnable { task() }; main.postDelayed(r, delayMs); ({ main.removeCallbacks(r) }) },
            clock = { android.os.SystemClock.elapsedRealtime() },
        )
    }
    /** The phone's time zone changing, watched from the first prepareCall: a call prepared under the old one goes. */
    private var zoneWatch: BroadcastReceiver? = null
    private var session: CallTransportSession? = null
    private var route: CallRoute? = null
    private var unwatchContext: (() -> Unit)? = null
    private var service = WeakReference<GraineCallService>(null)
    private var resumed = WeakReference<Activity>(null)

    /** The app's screen in front now, for a native call the face stage places (GraineStage.call). */
    internal val inFront: Activity? get() = resumed.get()
    /** The app's screen in front now, as the activities themselves say: the one resumed, if any. */
    private var front = WeakReference<Activity>(null)
    /** The call in progress was placed or answered from a notification's button: it waits for its service. */
    private var tapFromNotification = false
    /** The tap — the call placed, or its ring answered — by call id, on the calls' clock: its analytics rows count from it. */
    private var tap: Pair<String, Long>? = null
    private var micPending = false
    private var micAsked = false
    private val micGiveUp = Runnable {
        if (micPending) { micPending = false; ending(CallEnd.FAILED); machine.fail("The microphone permission was not granted.") }
    }
    /**
     * TALK, THEN CALL: the call in progress ended a web view call (the voice
     * bar's) that holds the phone's audio until its page says it is over — its
     * microphone, and the audio mode the web view set and puts back as it
     * closes. This call's route and its dial wait for that ([connect]), at most
     * [WEB_CALL_RELEASE_MS]. Main thread.
     */
    private var webCallWaiting = false
    /** The call in progress waited for a web view call and is done waiting: it connects whatever the web view says now. Main thread. */
    private var webCallWaited = false
    private val webCallGiveUp = Runnable {
        if (webCallWaiting) CallLog.error("the voice bar's call still held the audio ${WEB_CALL_RELEASE_MS / 1000} s after it was ended: the call starts anyway")
        webCallDone()
    }
    /** When [configure] first ran (elapsedRealtime): the setup self-check's clock. 0 before. */
    @Volatile private var configuredAt = 0L
    /** Each setup problem is logged once a launch. */
    private val setupLog = CallSetupLog()

    init {
        CallLog.enabled = home.config.debug || AppShared.all().any { it.config.debug }
        GraineInApp.logToLogcat()
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { front = WeakReference(a); onResumed(a) }
            override fun onActivityPaused(a: Activity) {
                if (resumed.get() === a) resumed = WeakReference(null)
                if (front.get() === a) front = WeakReference(null)
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        // In the background, a call prepared ahead of the tap is let go: nobody is about to tap.
        home.foregroundWatchers.add { inFront -> if (!inFront) onMain { transports.releasePrepared() } }
    }

    fun addListener(l: GraineCallListener) { listeners.add(l) }
    fun removeListener(l: GraineCallListener) { listeners.remove(l) }

    /** Set how calls look and ring. Call once, in Application.onCreate. Creates the notification channels. */
    fun configure(config: GraineCallsConfig) {
        this.config = config
        runCatching { ensureChannels() }
        startSetupCheck()
        // Calls moved off WebRTC: what was prepared for them goes.
        onMain { transports.transportChanged() }
    }

    // ── permissions and setup ───────────────────────────────────────────────

    /**
     * The call permissions as the phone holds them now: the microphone, the
     * ring's notifications (Android 13+ asks; before, they are on unless
     * turned off in Settings) and the full-screen ring (Android 14+: Settings
     * only). Each `GRANTED`, `DENIED` (not yet — asking may change it),
     * `BLOCKED` (only Settings can change it) or `NOT_NEEDED`. Read it again
     * when the app returns to the foreground: the customer may have changed
     * Settings. Any thread.
     */
    val callPermissions: GraineCallPermissions get() = CallPermissions.read(app)

    /**
     * Ask for the call permissions the system's dialog can still ask for — the
     * microphone, and notifications on Android 13+ — at a moment the app
     * chooses (onboarding, a "Call me" screen). The SDK never asks on its own
     * at launch. It asks from a transparent screen of its own over [activity]
     * (by default the app's screen in front), so nothing has to forward a
     * permission result. [done] gets the permissions as they stand after, on
     * the main thread — at once when there is nothing to ask or no screen in
     * front. The full-screen ring is not a dialog: [openCallSettings] opens
     * its page.
     */
    @JvmOverloads
    fun requestCallPermissions(activity: Activity? = null, done: GraineCallPermissionsCallback) =
        CallPermissions.request(app, activity ?: resumed.get(), done)

    /**
     * Open the Settings page that changes [item]: the full-screen ring's own
     * page on Android 14+, the app's notification settings, or the app's page
     * for the microphone. From [activity] (by default the screen in front).
     * True when a page opened.
     */
    @JvmOverloads
    fun openCallSettings(item: GraineCallPermission, activity: Activity? = null): Boolean =
        CallPermissions.openSettings(app, activity ?: resumed.get(), item)

    /**
     * What the app's setup still lacks for calls, read now: each a stable
     * `code` and a sentence with the exact fix — a manifest entry the merge
     * dropped, no push token 15 seconds after [configure], notifications or
     * the full-screen ring not allowed, the microphone blocked, or Graine not
     * ringing this phone. Empty when nothing is missing. Calls still work
     * where they can. Any thread.
     */
    val callSetupProblems: List<GraineCallSetupProblem> get() = CallSetup.problems(setupFacts())

    /** The first [configure] starts the self-check: what is missing now is logged now, and what is still missing once a push token has had its time. */
    private fun startSetupCheck() {
        if (configuredAt != 0L) return
        configuredAt = android.os.SystemClock.elapsedRealtime()
        main.post { logSetupProblems() }
        main.postDelayed({ logSetupProblems() }, CallSetup.SETTLE_MS + 500)
    }

    /** Each problem not yet said this launch, as a warning with its fix. */
    private fun logSetupProblems() {
        if (configuredAt == 0L) return
        val fresh = runCatching { setupLog.fresh(callSetupProblems) }.getOrElse { emptyList() }
        fresh.forEach { Log.w(GraineInApp.TAG, "Calls setup (${it.code}): ${it.message}") }
    }

    private fun setupFacts(): CallSetupFacts = CallSetupFacts(
        missingManifest = runCatching { CallPermissions.missingManifest(app, config.callActivity) }.getOrElse { emptyList() },
        hasPushToken = runCatching { DeviceStore.of(app).pushToken }.getOrNull() != null,
        pushSetup = FirebasePush.setup,
        pushFailure = FirebasePush.failure,
        msSinceConfigure = configuredAt.takeIf { it != 0L }?.let { android.os.SystemClock.elapsedRealtime() - it },
        permissions = callPermissions,
        hostedRinging = CallSetup.hostedRinging(AppShared.all().mapNotNull { it.session?.schedulingRules ?: it.cachedSession?.rules }),
    )

    // ── an agent calls the customer ─────────────────────────────────────────

    /**
     * Hand every FCM data message here first. True when it was a Graine call
     * (`type: "agent_call"`) — ringing, refused as busy, a repeat of the call
     * in progress, or malformed — and the app should do nothing more with it;
     * false when it is the app's own.
     * Safe on the messaging service's thread.
     */
    fun handlePush(data: Map<String, String>): Boolean {
        return when (val push = AgentCallPush.parse(data)) {
            AgentCallPush.NotOurs -> false
            is AgentCallPush.Malformed -> {
                Log.w(GraineInApp.TAG, "An agent_call push was ignored: ${push.reason}.")
                true
            }
            is AgentCallPush.Call -> {
                onMain { incoming(push) }
                true
            }
        }
    }

    /** A ring: [agent] the one it is for, [quiet] for a ring rung again only to be answered at once ([ringAgain]). */
    private fun incoming(push: AgentCallPush.Call, agent: GraineInApp = route(push), quiet: Boolean = false) {
        // The ring wins: a call prepared ahead of a tap goes.
        transports.releasePrepared()
        // The agent it is for: its rules ring it, its key reports it, its design draws it.
        callAgents[push.callId] = agent
        // Before the person answers: the app proof refreshed and a fresh identity token asked for, in the background (APP-IDENTITY.md §6).
        runCatching { agent.ringArrived() }
        // A fresh server token, in the background, before anyone answers (CLIENT-TOKENS.md §2.3): the answer finds one.
        runCatching { agent.clientTokens.ring() }
        // Masked like every variable the app hands over: nothing leaves the device unmasked. A call Graine
        // rang rings for as long as Graine waits for it (the agent's ring timeout), so both call it missed together.
        val hosted = if (push.hosted) agent.schedulingRules else null
        val masked = push.copy(
            variables = push.variables.mapValues { Masking.mask(it.value) },
            // A ring rung again ([ringAgain]) rings for what is left of it; a push carries no time of its own.
            ringTimeoutMs = push.ringTimeoutMs ?: hosted?.ringTimeoutSeconds?.let { it * 1000L },
            // Graine's ring names the agent's call name when the push itself names nobody.
            callerName = push.callerName ?: hosted?.callName,
        )
        if (push.hosted) hostedIds.add(push.callId)
        quietRing = if (quiet) push.callId else null
        // Busy: reported missed (or ignored, when it is the live call pushed again), the live call untouched.
        val c = machine.incoming(masked) ?: return
        report { it.onIncomingCall(c) }
    }

    /**
     * THE RING OUTLIVED ITS PROCESS. The system ended the app while it rang (a
     * phone that clears apps in the background, low memory): its notification
     * stays, and its Answer — or its screen — opens the app afresh, with no
     * call at all. The call rings again here, as its notification carried it
     * ([push], [agent]), for what is left of its ring; [quiet] for its Answer,
     * which answers it at once — the notification already there rings on
     * until then, with no second alert. Nothing for a call this launch has
     * already had, or beside a live one. Main thread.
     */
    internal fun ringAgain(push: AgentCallPush.Call, agent: GraineInApp?, quiet: Boolean) {
        if (machine.live || push.callId in callAgents) return
        incoming(push, agent ?: AppShared.primary() ?: home, quiet)
    }

    /** The call screen opened from a ring's notification in a launch with no call: the ring read back from it, while it would still ring. */
    private fun ringOutlived(intent: Intent?) {
        val i = intent ?: return
        val action = i.action
        if (action != ACTION_ANSWER && action != ACTION_SHOW) return
        val id = i.getStringExtra(EXTRA_CALL_ID) ?: return
        val left = RingRevival.left(i.getLongExtra(EXTRA_RING_UNTIL, 0L), System.currentTimeMillis()) ?: return
        val push = AgentCallPush.Call(
            id, i.getStringExtra(EXTRA_REASON), i.getStringExtra(EXTRA_CALLER_NAME), RingRevival.variables(i.getStringExtra(EXTRA_VARIABLES)),
            hosted = i.getBooleanExtra(EXTRA_HOSTED, false), ringTimeoutMs = left,
        )
        CallLog.debug("a ring outlived its process: rung again for ${left / 1000} s more")
        ringAgain(push, i.getStringExtra(EXTRA_AGENT)?.let { AppShared.find(it) }, quiet = action == ACTION_ANSWER)
    }

    /**
     * The agent a ring is for: the configured agent whose session (this
     * launch's, or the last one kept) has the push's `agent_id` as its agent
     * or its web-call twin. With one agent there is nothing to choose; with
     * several, a push naming none of them rings with the default agent, and
     * says so in the log.
     */
    private fun route(push: AgentCallPush.Call): GraineInApp {
        val agents = AppShared.all()
        if (agents.size <= 1) return agents.firstOrNull() ?: home
        AppShared.agentFor(push.agentId)?.let { return it }
        val fallback = AppShared.primary() ?: home
        if (push.agentId != null) {
            Log.w(GraineInApp.TAG, "A call push names an agent none of this app's agents is (agent_id ${push.agentId}); it rings with the \"${fallback.name}\" agent.")
        }
        return fallback
    }

    /** The agent a call is with: the one it was placed or rung with, else the default. */
    internal fun agentFor(callId: String?): GraineInApp = callId?.let { callAgents[it] } ?: AppShared.primary() ?: home

    /** The id of a call ringing with [agent] now, or null — its grant follows who the user is (RtcDirect.kt). A read: any thread. */
    internal fun ringingCallOf(agent: GraineInApp): String? =
        call?.takeIf { state == GraineCallState.RINGING && it.direction == GraineCall.Direction.INCOMING && agentFor(it.callId) === agent }?.callId

    /**
     * The outcome with what the app and Graine are told about it: the call's
     * id, whether Graine rang it, how long a call that connected lasted, and
     * whether a miss was a ring refused because another call was live.
     */
    private fun enrich(callId: String, o: GraineCallOutcome): GraineCallOutcome {
        // MISSED for a call that is not the one in progress is a ring refused because another call was live.
        val busy = o.kind == GraineCallOutcome.Kind.MISSED && machine.call?.callId != callId
        val seconds = if (o.kind == GraineCallOutcome.Kind.ENDED && connectedAt > 0)
            ((android.os.SystemClock.elapsedRealtime() - connectedAt + 500) / 1000).toInt().coerceAtLeast(0) else null
        // How it connected, as it stood: on the end of a call that was placed or answered.
        val ends = o.kind == GraineCallOutcome.Kind.ENDED || o.kind == GraineCallOutcome.Kind.FAILED
        val connected = if (ends) connectionReport?.takeIf { it.first == callId }?.second?.value else null
        // Why it ended: as whoever ended it said, else as its reason has it.
        val cause = if (!ends) null else endCause?.takeIf { it.first == callId }?.second ?: CallEnd.of(o)
        return o.copy(callId = callId, hosted = callId in hostedIds, durationSeconds = seconds, busy = busy, connection = connected, endCause = cause)
    }

    /** [cause] is why the call in progress is ending — the first to say wins. Main thread. */
    private fun ending(cause: String) {
        val id = machine.call?.callId ?: return
        if (endCause?.first != id) endCause = id to cause
    }

    /**
     * What became of a call Graine rang, for Graine (contract §3.6): its
     * outcome, why, and for a call that connected how long it lasted. Sent
     * again after a few seconds when there is no network — the server ignores
     * a repeat. Never for a call the app's own server rang.
     */
    private fun hostedOutcome(callId: String, outcome: GraineCallOutcome) {
        if (!outcome.hosted) return
        reportHosted(HostedOutcomes.of(callId, outcome, outcome.busy, outcome.durationSeconds?.let { it * 1000L }))
        // Answered is followed by how it ended; anything else is the last word on that call.
        if (outcome.kind != GraineCallOutcome.Kind.ANSWERED) hostedIds.remove(callId)
    }

    /**
     * The call screen's tokens: the design of the call's agent (this launch's
     * session, else the last one kept), else Graine Classic's.
     */
    internal fun callLook(callId: String? = machine.call?.callId): CallTokens =
        agentFor(callId).themeTokens(app)?.let { Surfaces.callOf(it) } ?: Surfaces.CLASSIC_CALL

    /** The design's words for the call screen and its notifications. */
    private fun statusText(callId: String? = machine.call?.callId): CallStatusText = callLook(callId).statusText

    /**
     * The brand's ring pattern (`graine`, `soft`), or null for the phone's own
     * ringtone — `system`, or a ringtone the app chose in [GraineCallsConfig],
     * which is the app's explicit word and wins.
     */
    private fun brandTone(): String? = if (config.ringtone != null) null else callLook().ringtone.takeIf { Ringtones.pattern(it) != null }

    /**
     * A ring nobody answered — it timed out — leaves a missed-call
     * notification, in the design's words ("Missed call"), with Call back. A
     * ring refused because another call was live never rang, and a declined
     * one was a choice: neither leaves one.
     */
    private fun missed(callId: String, outcome: GraineCallOutcome) {
        if (outcome.kind != GraineCallOutcome.Kind.MISSED || outcome.busy) return
        val c = machine.call?.takeIf { it.callId == callId } ?: return
        missedRing = callId to agentFor(callId)
        runCatching { postMissed(c) }.onFailure { CallLog.error("could not post the missed call", it) }
    }

    private fun postMissed(c: GraineCall) {
        val nm = notifications() ?: return
        runCatching { ensureChannels() }
        val name = callerName(c)
        val callBack = missedIntent(c, ACTION_CALL_BACK, REQUEST_CALL_BACK)
        val b = builder(MISSED_CHANNEL)
            .setSmallIcon(smallIcon())
            .setContentTitle(name)
            .setContentText(statusText(c.callId).missedText)
            .setCategory(Notification.CATEGORY_MISSED_CALL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())
            .setContentIntent(missedIntent(c, ACTION_MISSED, REQUEST_MISSED))
            .addAction(Notification.Action.Builder(Icon.createWithResource(app, android.R.drawable.ic_menu_call), "Call back", callBack).build())
        runCatching { nm.notify(MISSED_ID, b.build()) }
    }

    /** The call screen, opened on the missed call — to show it, or to call back at once. */
    private fun missedIntent(c: GraineCall, action: String, requestCode: Int): PendingIntent {
        val i = Intent(app, callScreenClass()).setAction(action)
            .putExtra(EXTRA_CALL_ID, c.callId)
            .putExtra(EXTRA_AGENT, agentFor(c.callId).name)
            .putExtra(EXTRA_CALLER_NAME, callerName(c))
            .putExtra(EXTRA_REASON, c.reason)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(app, requestCode, i, flags())
    }

    /**
     * Call the agent back after a missed call — from the missed screen's Call
     * back, or the notification's. The missed call's reason goes with it (a
     * call Graine rang keeps its reason on the server, so the agent hears
     * "missed_call"), and so does its agent. Null when another call is live.
     * Main thread, from an activity in front.
     */
    @JvmOverloads
    fun callBack(activity: Activity, missedCallId: String?, reason: String? = null): String? =
        callBack(activity, missedCallId, reason, null)

    /** callBack(), with the missed call's agent by name when the screen was opened for it (a launch later). */
    internal fun callBack(activity: Activity, missedCallId: String?, reason: String?, agent: String?, fromNotification: Boolean = false): String? {
        notifications()?.cancel(MISSED_ID)
        CallLog.debug("calling back after a missed call${if (missedCallId != null) "" else " (no id)"}")
        val with = agent?.takeIf { AppShared.find(it) != null } ?: missedCallId?.let { callAgents[it]?.name } ?: GraineInApp.DEFAULT
        return place(activity, reason?.takeIf { it.isNotBlank() } ?: MISSED_REASON, emptyMap(), with, fromNotification)
    }

    /** The missed-call notification has been seen (its screen opened). */
    internal fun missedSeen() { notifications()?.cancel(MISSED_ID) }

    /** The last ring nobody answered in this launch, and the agent it was from. Main thread. */
    private var missedRing: Pair<String, GraineInApp>? = null

    /**
     * The user [agent] had signed in left: they signed out, or someone else signed in. The call they missed is not the
     * next user's to see or to call back: its notification goes — one an earlier launch left, too — and whoever shows
     * it hears so ([GraineCallListener.onMissedCallCleared]). Another agent's missed call stays.
     */
    internal fun userLeft(agent: GraineInApp) = onMain {
        val ring = missedRing
        if (ring != null && ring.second !== agent) return@onMain
        missedRing = null
        missedSeen()
        if (ring != null) report { it.onMissedCallCleared(ring.first) }
    }

    /** To the agent Graine rang the call for: its key is the one the call was booked under. */
    private fun reportHosted(r: HostedOutcomes.Report) {
        val agent = agentFor(r.callId)
        agent.request(EmbedApi.OUTCOME, r.body(runCatching { agent.installId }.getOrNull()), retries = HostedOutcomes.RETRY_DELAYS_MS) { reply ->
            if (reply is EmbedReply.Failed) CallLog.error("the call's outcome (${r.outcome}) could not be reported: ${reply.error.code}")
        }
    }

    /** Pick up the ringing call. The SDK's call screen does this; an app's own screen calls it. */
    fun answer() = answer(fromNotification = false)

    /** answer() — [fromNotification]: the ring notification's Answer button, so the call waits for its foreground service. */
    internal fun answer(fromNotification: Boolean) = onMain {
        if (!machine.answer()) return@onMain
        GraineInApp.endWebViewCalls()
        begin(fromNotification)
    }

    /** Decline the ringing call. */
    fun decline() = onMain { machine.decline() }

    internal fun decline(callId: String?) = onMain {
        if (callId == null || callId == machine.call?.callId) machine.decline()
        if (state != GraineCallState.RINGING) cancelRing()
    }

    // ── the customer calls the agent ────────────────────────────────────────

    /**
     * Call the agent: the call screen opens and the call connects. `reason`
     * becomes the prompt's `call_reason` (and `who_called` is "customer");
     * `variables` are this call's own prompt variables, over the SDK's.
     * [agent] names the agent the call is with, for an app that runs several
     * (GraineInApp.init's name) — the default one unless named.
     * Returns the call's id — every outcome carries it — or null when a call
     * is already live, or no agent has that name. Main thread; [activity] must
     * be in the foreground (the microphone service may only start from there).
     */
    @JvmOverloads
    fun startCall(activity: Activity, reason: String? = null, variables: Map<String, Any?> = emptyMap(), agent: String = GraineInApp.DEFAULT): String? =
        place(activity, reason, variables, agent, fromNotification = false)

    /** startCall() — [fromNotification]: placed from a notification (the missed call's Call back), so it waits for its service. */
    private fun place(activity: Activity, reason: String?, variables: Map<String, Any?>, agent: String, fromNotification: Boolean): String? {
        check(Looper.myLooper() == Looper.getMainLooper()) { "GraineCalls.startCall must be called on the main thread" }
        val with = AppShared.find(agent) ?: (if (AppShared.key(agent) == GraineInApp.DEFAULT) AppShared.primary() else null) ?: run {
            Log.e(GraineInApp.TAG, "No agent is named \"$agent\", so no call was placed: GraineInApp.init(application, config, name = \"$agent\") first.")
            return null
        }
        if (machine.live) return null
        GraineInApp.endWebViewCalls()
        val vars = VariableStore.flatten(variables).mapValues { Masking.mask(it.value) }
        val callReason = reason?.takeIf { it.isNotBlank() }
        // Tapped before this launch's settings are here: the ones kept on the device say who the user is, from now — in
        // the id this call takes and what is minted at the tap as in the call itself ([connect]).
        with.standIn()
        // Prepared for exactly this call (prepareCall): it dials at once, under the id it was prepared with. Else the id
        // its warm grant was asked for, when the agent holds one: the call mints at the telephony gateway (RtcDirect.kt).
        val id = transports.takePrepared(with, callReason, vars) ?: with.nextCallId() ?: CallIds.next()
        callAgents[id] = with
        val c = machine.outgoing(id, callReason, vars) ?: run {
            transports.dropTaken(id)
            return null
        }
        resumed = WeakReference(activity)
        openCallScreen(activity, c, ACTION_SHOW)
        begin(fromNotification)
        return id
    }

    /**
     * Get the customer's next call to [agent] ready before they tap, so that
     * when they do, [startCall] connects almost at once. Call it when the
     * screen with your call button appears; calling it again is cheap — while
     * a call prepared for the same agent, customer, [reason] and [variables]
     * is ready, nothing more happens. A [startCall] with the same reason and
     * variables within four minutes uses it; any other call is prepared at the
     * tap, as without this.
     *
     * Nothing is dialled and no conversation starts — nothing is billed —
     * until [startCall], and the microphone is not touched. What was prepared
     * is let go when the app goes to the background, when the signed-in
     * customer changes ([GraineInApp.identify], sign-out, their memory choice,
     * the phone's time zone), after four minutes, when calls stop using WebRTC,
     * or when a call rings in. While the customer's identity token is on its
     * way ([GraineInApp.identityTokenRefresher], for an agent that checks its
     * users), the call is prepared once the token arrives, with it — or once
     * the refresher answers null or 10 seconds pass.
     *
     * For calls over WebRTC (with `ai.graine:inapp-android-rtc`); otherwise,
     * before the agent's settings have loaded, or while a call is ringing or
     * live, it does nothing. Any thread.
     */
    @JvmOverloads
    fun prepareCall(reason: String? = null, variables: Map<String, Any?> = emptyMap(), agent: String = GraineInApp.DEFAULT) = onMain {
        val with = AppShared.find(agent) ?: (if (AppShared.key(agent) == GraineInApp.DEFAULT) AppShared.primary() else null) ?: run {
            Log.w(GraineInApp.TAG, "No agent is named \"$agent\", so no call was prepared: GraineInApp.init(application, config, name = \"$agent\") first.")
            return@onMain
        }
        // A call or a ring holds the line: nothing is prepared beside it.
        if (machine.live) return@onMain
        watchTimeZone()
        transports.prepare(with, reason?.takeIf { it.isNotBlank() }, VariableStore.flatten(variables).mapValues { Masking.mask(it.value) })
    }

    /** Who the user is changed for [agent] — identify, sign-out, the memory choice: a call prepared for anyone else goes. */
    internal fun whoChanged(agent: GraineInApp, who: IdentityEnvelope) = onMain { transports.whoChanged(agent, who) }

    /** The identity token changed: a call prepared for [agent] with the old one goes — the tap prepares again, with the new one. */
    internal fun proofChanged(agent: GraineInApp) = onMain { transports.releasePrepared { it.key.agent === agent } }

    /** The phone's time zone changed: it is part of who every call is minted for, so a call prepared under the old one goes. */
    internal fun timeZoneChanged() = onMain {
        val zone = IdentityRules.timezone()
        transports.releasePrepared { it.key.identity?.timezone != zone }
    }

    /** From the first prepareCall: the time zone's changes, as the system broadcasts them. */
    private fun watchTimeZone() {
        if (zoneWatch != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = timeZoneChanged()
        }
        zoneWatch = r
        runCatching {
            val filter = IntentFilter(Intent.ACTION_TIMEZONE_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED) else app.registerReceiver(r, filter)
        }
    }

    /** [agent]'s call prepared ahead of the tap, if any — for the tests. Main thread. */
    internal fun preparedFor(agent: GraineInApp): PreparedCall? = transports.preparedFor(agent)

    /** Hang up — or, while ringing, decline. */
    /** The phone took the call's audio, gave it back, or the customer answered a phone call during the hold. */
    private fun interrupted(callId: String, i: CallInterruption) {
        if (machine.call?.callId != callId) return
        when (i) {
            CallInterruption.HELD -> { CallLog.debug("on hold: the phone took the call's audio"); session?.setOnHold(true) }
            CallInterruption.RESUMED -> { CallLog.debug("the call's audio is back"); session?.setOnHold(false) }
            CallInterruption.PHONE_CALL -> { CallLog.error("a phone call was answered during the hold; the agent's call ends"); end() }
        }
    }

    fun end() = onMain {
        when (machine.state) {
            GraineCallState.RINGING -> machine.decline()
            GraineCallState.CONNECTING, GraineCallState.ACTIVE -> { ending(CallEnd.LOCAL_END); machine.end(GraineCallOutcome.EndReason.LOCAL) }
            else -> Unit
        }
    }

    /** Stop sending the customer's voice without ending the call. */
    fun setMuted(value: Boolean) = onMain {
        if (muted == value) return@onMain
        muted = value
        session?.setMuted(value)
        report { it.onCallControls(muted, speaker) }
    }

    /**
     * The loudspeaker on or off — the customer's choice for this call, over
     * [speakerByDefault]. Off, the call goes back to a headset if one is
     * connected (Bluetooth first), else the earpiece. [speaker] says where it went.
     */
    fun setSpeaker(on: Boolean) = onMain {
        speakerChoice = on
        // With the call's audio held, the route says where it went; before, this is what the call will start on.
        val r = route
        if (r != null) r.setSpeaker(on) else routed(on)
    }

    /** The call is on the loudspeaker, or not — as its route says; the controls hear it when it moves. Main thread. */
    private fun routed(on: Boolean) {
        if (speaker == on) return
        speaker = on
        report { it.onCallControls(muted, speaker) }
    }

    /**
     * Forward from an activity of your own that shows the call: the SDK asks
     * for the microphone from the call screen when it does not have it. The
     * SDK's GraineCallActivity forwards by itself. True when the request was
     * the SDK's.
     */
    fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray): Boolean {
        if (requestCode != MIC_REQUEST) return false
        onMain {
            if (!micPending) return@onMain
            micPending = false
            main.removeCallbacks(micGiveUp)
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            val screen = resumed.get()
            CallPermissions.record(app, Manifest.permission.RECORD_AUDIO, granted) { screen != null && !screen.shouldShowRequestPermissionRationale(it) }
            if (!granted) { ending(CallEnd.FAILED); machine.fail("The microphone permission was denied.") }
            else if (machine.state == GraineCallState.CONNECTING) startCallAudio()
        }
        return true
    }

    // ── connecting ──────────────────────────────────────────────────────────

    /** The call is CONNECTING: microphone permission, then the foreground service and the session ([startCallAudio]). */
    private fun begin(fromNotification: Boolean) {
        tapFromNotification = fromNotification
        if (hasMic()) { startCallAudio(); return }
        micPending = true
        micAsked = false
        main.removeCallbacks(micGiveUp)
        main.postDelayed(micGiveUp, MIC_WAIT_MS)
        resumed.get()?.takeIf { isCallScreen(it) }?.let { askForMic(it) }
    }

    private fun askForMic(a: Activity) {
        if (!micPending || micAsked || a.isFinishing) return
        micAsked = true
        a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
    }

    private fun hasMic(): Boolean =
        app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * THE MICROPHONE IS THE CALL'S: its foreground service starts, and its
     * conversation with the service or after it. A tap made in the app in
     * front — one of its screens resumed, the phone unlocked, not a
     * notification's button — may record already (Android lets an app in front
     * use the microphone), so the conversation starts now, beside the service:
     * the INVITE no longer waits for the service on a busy main thread (0.44 s
     * measured). Anything else — the lock screen, a notification's Answer or
     * Call back, nothing of the app in front — waits for the service
     * ([serviceStarted]), as every call did before ([CallStart]).
     */
    private fun startCallAudio() {
        startService()
        if (machine.state != GraineCallState.CONNECTING || session != null) return
        if (CallStart.atOnce(appInFront = front.get() != null, locked = phone.locked(), fromNotification = tapFromNotification)) connect()
    }

    private fun startService() {
        val intent = Intent(app, GraineCallService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
        } catch (e: Exception) {
            // Android forbids a microphone service started from the background; the call screen starts it.
            ending(CallEnd.FAILED)
            machine.fail("The call could not start: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** GraineCallService is in the foreground: a call that waited for it starts now; one begun at the tap goes on under it. */
    internal fun serviceStarted(s: GraineCallService) {
        service = WeakReference(s)
        if (!machine.live || machine.state == GraineCallState.RINGING) { s.stopNow(); return }
        if (session == null) connect()
    }

    internal fun serviceFailed(e: Exception) = onMain {
        serviceLost("could not start (${e.message ?: e.javaClass.simpleName})")
    }

    /**
     * The system stopped the service under a live call. Only the call's own: the
     * last call's, stopped as that call ended, can go away after the next call
     * began — no loss to that one, which waits for its own.
     */
    internal fun serviceStopped(s: GraineCallService) = onMain {
        if (service.get() !== s) return@onMain
        service = WeakReference(null)
        if (machine.state == GraineCallState.CONNECTING || machine.state == GraineCallState.ACTIVE) serviceLost("was stopped")
    }

    /**
     * THE CALL'S FOREGROUND SERVICE IS GONE — it could not start, or the system
     * stopped it ([CallServiceLoss]). A call already dialled goes on: its audio
     * is never cut for the service's sake, only its ongoing notification is
     * gone, and the phone may silence the microphone while the app is in the
     * background. One still waiting for the service starts now if the app is in
     * front (Android lets it record), else it cannot record at all and fails.
     */
    private fun serviceLost(what: String) {
        when (CallServiceLoss.act(dialled = session != null, inFront = front.get() != null, locked = phone.locked())) {
            CallServiceLoss.Act.CARRY_ON -> {
                CallLog.error("the call's foreground service $what: the call goes on without its ongoing notification")
                notifications()?.cancel(ONGOING_ID)
            }
            CallServiceLoss.Act.START_NOW -> {
                CallLog.error("the call's foreground service $what: the app is in front, so the call starts without it")
                connect()
            }
            CallServiceLoss.Act.FAIL -> {
                ending(CallEnd.FAILED)
                machine.fail("The call's foreground service $what.")
            }
        }
    }

    /** The call waiting for this launch's settings, by its id ([connect]): one wait a call. Main thread. */
    private var settingsWait: String? = null

    /**
     * WHAT THE CALL STARTS ON: this launch's settings, or until they are here
     * the ones kept on the device, standing in for them in full
     * ([GraineInApp.standIn]). At once, and the user's, whether the customer
     * placed the call or answered a ring: the network refreshes the settings
     * behind it, and no call waits for settings the phone has a copy of. With
     * none kept (the app's first launch), the call waits for the network.
     *
     * One copy cannot say who the user is: the one an SDK before 0.15.9 kept.
     * On the first launch after that update, a call placed for a user the app
     * has named gives this launch's settings — on their way since the app
     * opened — [OLD_COPY_WAIT_MS] to say it, then starts on the copy.
     */
    private fun connect() {
        val c = machine.call ?: return
        // Talk, then call: the web view's call lets go of the phone's audio before this call takes it.
        if (!webCallWaited && GraineInApp.webViewCallHoldsAudio()) {
            if (!webCallWaiting) {
                webCallWaiting = true
                CallLog.debug("waiting for the voice bar's call to let go of the audio")
                main.postDelayed(webCallGiveUp, WEB_CALL_RELEASE_MS)
            }
            return
        }
        // The call's own agent: its session, its key, who it knows the user as, its actions and its view of the screen.
        val graine = agentFor(c.callId)
        val answered = c.direction == GraineCall.Direction.INCOMING
        if ((answered || !graine.userUnread()) && startOnWhatIsHere(c, graine)) {
            graine.loadSession { }
            return
        }
        // Asked again as it waits (its service is up): the wait is the one begun at the tap.
        if (settingsWait == c.callId) return
        settingsWait = c.callId
        if (CallAgentIds.now(graine.session, graine.cachedSession) != null) {
            main.postDelayed({ if (toStart(c)) startOnWhatIsHere(c, graine) }, OLD_COPY_WAIT_MS)
        }
        graine.loadSession { s ->
            if (!toStart(c)) return@loadSession
            if (s != null) open(c, graine, CallAgentIds.of(s))
            else if (!startOnWhatIsHere(c, graine)) { ending(CallEnd.FAILED); machine.fail("The agent could not be loaded.") }
        }
    }

    /** [c] is the call in progress, and its conversation has not started. */
    private fun toStart(c: GraineCall): Boolean =
        machine.call?.callId == c.callId && machine.state == GraineCallState.CONNECTING && session == null

    /** [c] started on this launch's settings, or on the ones kept on the device, standing in for them; false when neither can start a call. */
    private fun startOnWhatIsHere(c: GraineCall, graine: GraineInApp): Boolean {
        val ids = CallAgentIds.now(graine.session, graine.cachedSession) ?: return false
        graine.standIn()
        open(c, graine, ids)
        return true
    }

    /** A web view call let go of the phone's audio: a call that waited for it ([connect]) goes on, once none holds it. */
    internal fun webCallReleased() = onMain {
        if (webCallWaiting && !GraineInApp.webViewCallHoldsAudio()) webCallDone()
    }

    private fun webCallDone() {
        if (!webCallWaiting) return
        webCallWaiting = false
        webCallWaited = true
        main.removeCallbacks(webCallGiveUp)
        if (machine.state == GraineCallState.CONNECTING && session == null) connect()
    }

    /** Call [c]'s conversation with [graine]'s agent, at [ids]. Main thread. */
    private fun open(c: GraineCall, graine: GraineInApp, ids: CallAgentIds) {
        if (!toStart(c)) return
        // The loudspeaker unless the customer chose otherwise or a headset is there ([speakerByDefault]); the route says where it went.
        route = phone.route(
            { i -> onMain { interrupted(c.callId, i) } },
            { on -> onMain { if (machine.call?.callId == c.callId) routed(on) } },
        ).also { r ->
            // Mode, focus and device, before any of the agent's audio can play. A focus the phone denies is said, and
            // the call plays anyway: nothing waits on it, and a call that stays silent is the one thing worse.
            if (!r.acquire(speakerChoice ?: speakerByDefault, byDefault = speakerChoice == null)) {
                CallLog.error("audio focus was not granted at the call's start: the call plays anyway")
            }
        }
        val events = object : CallSessionEvents {
            override fun onOpen() = onMain {
                if (machine.call?.callId == c.callId && machine.connected()) {
                    connectedAt = android.os.SystemClock.elapsedRealtime()
                    // The call's audio starts: its route chosen again, where a phone may have moved it as the audio began.
                    route?.refresh()
                    // And if none of the agent's audio is heard in a few seconds, the route and the focus once more.
                    main.removeCallbacks(audioCheck)
                    main.postDelayed(audioCheck, AUDIO_CHECK_MS)
                    updateOngoing()
                }
            }
            override fun onFailed(error: String) = onMain { if (machine.call?.callId == c.callId) machine.fail(error) }
            override fun onEnded(reason: GraineCallOutcome.EndReason, error: String?) = onMain {
                if (machine.call?.callId == c.callId) machine.end(reason, error)
            }
            override fun onCaption(role: Role, text: String, live: Boolean) = onMain {
                if (machine.call?.callId != c.callId) return@onMain
                caption = Triple(role, text, live)
                captions = CaptionLog.fold(captions, GraineCaption(role, text, live))
                report { it.onCallCaption(role, text, live) }
            }
            override fun onAgentSpeaking(speaking: Boolean) = onMain {
                if (machine.call?.callId != c.callId) return@onMain
                agentSpeaking = speaking
                report { it.onAgentSpeaking(speaking) }
            }
            private val meter = AgentLevelMeter()
            override fun onAgentAudio(level: Double?, energy: Double?, seconds: Double?) {
                val v = meter.read(level, energy, seconds) ?: return
                onMain {
                    if (machine.call?.callId != c.callId) return@onMain
                    agentLevel = v
                    report { it.onAgentLevel(v) }
                }
            }
            override fun onReconnecting(reconnecting: Boolean) = onMain {
                if (machine.call?.callId != c.callId) return@onMain
                setReconnecting(reconnecting)
            }
            // On the scheduler's thread, where the call's face runs.
            override fun onAvatarFrame(frame: org.json.JSONObject) { avatarFace?.frame(frame) }
            override fun onAnalytics(name: String, data: Map<String, Any?>) = onMain {
                if (machine.call?.callId != c.callId) return@onMain
                // The session ending the call itself says why first.
                if (name == CallAnalytics.ENDED) (data["cause"] as? String)?.let { ending(it) }
                // The agent's audio reached the phone: said once in the log, and the audio check has nothing to do.
                if (name == CallAnalytics.VOICE && voiceHeard != c.callId) {
                    voiceHeard = c.callId
                    main.removeCallbacks(audioCheck)
                    CallLog.debug("the agent's audio was first heard ${data["answer_to_voice_ms"] ?: "?"} ms after the answer " +
                        "(${data["tap_to_voice_ms"] ?: "?"} ms after the tap)")
                }
                val r = connectionReport?.takeIf { it.first == c.callId }?.second ?: CallConnectionReport().also { connectionReport = c.callId to it }
                val before = r.value
                r.fold(name, data)
                val now = r.value ?: return@onMain
                if (now == before) return@onMain
                connection = now
                report { it.onCallConnection(now) }
            }
        }
        val sess = CallTransportSession(
            CallSessionConfig(
                baseUrl = graine.config.baseUrl,
                publishableKey = graine.config.publishableKey,
                agentId = ids.agentId,
                webcallAgentId = ids.webcallAgentId,
                wsHost = ids.wsHost,
                callVariables = c.variables,
                sdkVariables = graine.currentVariables(),
                // Who the user is and which call this is, so the call record carries the user and memory works.
                identity = graine.identityEnvelope(),
                callId = c.callId,
                // The tap, on the session's own clock: where the analytics rows' setup and total begin.
                tapAt = tap?.takeIf { it.first == c.callId }?.second,
                // A ring the person answered never waits for an identity token; a call the app placed does.
                rang = c.direction == GraineCall.Direction.INCOMING,
            ),
            CallSessionDeps(
                scheduler = scheduler,
                audio = phone.audio(),
                http = graine.env.http,
                // The SDK's own runner, on the main thread as every handler expects; it always answers.
                runAction = { name, args, answer -> main.post { graine.executeAction(name, args, answer) } },
                contextFrame = { graine.currentContextFrame() },
                // The ticket carries the agent's server token; checked only here, never once the call is up.
                tokens = graine.clientTokens,
            ),
            events,
        )
        session = sess
        startAvatar(sess)
        sess.setMuted(muted)
        unwatchContext = graine.onContext { frame -> session?.sendContext(frame) }
        sess.start()
    }

    // ── state ───────────────────────────────────────────────────────────────

    private fun onState(s: GraineCallState, c: GraineCall?) {
        state = s
        call = c
        if (s == GraineCallState.CONNECTING && c != null && tap?.first != c.callId) tap = c.callId to scheduler.now()
        // Told as [holdsTheLine] turns, never at ENDED: a chat asked to come back while the call still held the line was
        // refused, and nothing asked it again (a client's app, 22 Dec 2026: a call with one agent, then an idle chat).
        val live = holdsTheLine
        if (live != nativeLive) { nativeLive = live; GraineInApp.nativeCallChanged(live) }
        transports.onState(s, c)
        when (s) {
            GraineCallState.RINGING -> c?.let {
                if (it.callId in hostedIds) reportHosted(HostedOutcomes.Report(it.callId, HostedOutcomes.RINGING))
                ringEnds = it.callId to (System.currentTimeMillis() + machine.ringingMs)
                ring(it)
            }
            GraineCallState.CONNECTING -> cancelRing()
            GraineCallState.ACTIVE -> Unit
            GraineCallState.ENDED -> teardown()
            // The outcome has carried the report and the cause; the next call starts its own, and its own words.
            GraineCallState.IDLE -> { connection = null; connectionReport = null; endCause = null; captions = emptyList() }
        }
        report { it.onCallState(s, c) }
    }

    /** The call's face: frames from its channel, the avatar views on screen, the viewer from its WebRTC leg. Main thread. */
    @OptIn(GraineRtcInternal::class)
    private fun startAvatar(sess: CallTransportSession) {
        val face = AvatarFace(scheduler, AvatarFace.Hooks(
            makeViewer = { listener -> sess.createAvatarViewer(listener) },
            agentLevel = { sess.agentLevelBeforeMute() },
            setAgentAudible = { audible -> sess.setAgentAudible(audible) },
            onState = { state -> GraineAvatar.nativeState(state) },
            onViewer = { viewer -> GraineAvatar.nativeViewer(viewer) },
            log = { line -> CallLog.debug(line) },
        ))
        avatarFace = face
        GraineAvatar.listen(avatarSurface)
        val shown = GraineAvatar.isShown
        scheduler.post { face.surface(shown) }
    }

    /** Everything the call held, released; the hang-up frames go out if the line was up, with why it ended. */
    private fun teardown() {
        cancelRing()
        quietRing = null
        ringEnds = null
        main.removeCallbacks(micGiveUp)
        main.removeCallbacks(audioCheck)
        main.removeCallbacks(webCallGiveUp)
        webCallWaiting = false
        webCallWaited = false
        voiceHeard = null
        micPending = false
        // The face first: its viewer rides the call's media, which the hang-up releases.
        avatarFace?.let { face -> scheduler.post { face.callEnded() } }
        avatarFace = null
        session?.hangUp(endCause?.takeIf { it.first == call?.callId }?.second ?: CallEnd.LOCAL_END)
        session = null
        unwatchContext?.invoke(); unwatchContext = null
        route?.release(); route = null
        // Never stopService() here: a service started with startForegroundService() that is stopped
        // before it calls startForeground() crashes the app. One still starting stops itself in
        // serviceStarted(), finding no live call.
        service.get()?.stopNow()
        service = WeakReference(null)
        notifications()?.cancel(ONGOING_ID)
        muted = false
        speaker = false
        speakerChoice = null
        agentSpeaking = false
        agentLevel = 0f
        // A call that ends while recovering is no longer recovering: said once, so no screen stays on the moment.
        setReconnecting(false)
        caption = null
        connectedAt = 0L
    }

    /** Recovering the call's connection, or not: set on the main thread, told only when it changes. */
    private fun setReconnecting(value: Boolean) {
        if (reconnecting == value) return
        reconnecting = value
        report { it.onCallReconnecting(value) }
    }

    private fun onResumed(a: Activity) {
        resumed = WeakReference(a)
        if (!isCallScreen(a)) return
        val intent = a.intent
        // Call back, from the missed-call notification: the screen opened to place the call.
        if (intent?.action == ACTION_CALL_BACK) {
            a.intent = Intent(intent).setAction(ACTION_MISSED)
            if (!machine.live) callBack(a, intent.getStringExtra(EXTRA_CALL_ID), intent.getStringExtra(EXTRA_REASON), intent.getStringExtra(EXTRA_AGENT), fromNotification = true)
            return
        }
        // A ring whose process the system ended while it rang: rung again from what its notification carried, while it would still ring.
        if (!machine.live) ringOutlived(intent)
        val c = machine.call
        // Answer from the notification: the call screen opened with ACTION_ANSWER for this call.
        if (intent?.action == ACTION_ANSWER && c != null && intent.getStringExtra(EXTRA_CALL_ID) == c.callId) {
            a.intent = Intent(intent).setAction(ACTION_SHOW).apply { removeExtra(EXTRA_RING_UNTIL) }
            if (machine.state == GraineCallState.RINGING) answer(fromNotification = true)
        } else if (c != null && intent?.hasExtra(EXTRA_RING_UNTIL) == true) {
            // The ring it carried is this launch's now: a later launch restoring this screen never rings it again.
            a.intent = Intent(intent).apply { removeExtra(EXTRA_RING_UNTIL) }
        }
        if (micPending) askForMic(a)
    }

    private fun isCallScreen(a: Activity): Boolean = a.javaClass == callScreenClass()

    private fun callScreenClass(): Class<out Activity> = config.callActivity ?: GraineCallActivity::class.java

    private fun openCallScreen(from: Context, c: GraineCall, action: String) {
        runCatching {
            val i = Intent(from, callScreenClass()).setAction(action).putExtra(EXTRA_CALL_ID, c.callId).putExtra(EXTRA_AGENT, agentFor(c.callId).name)
            if (from !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            from.startActivity(i)
        }.onFailure { CallLog.error("could not open the call screen", it) }
    }

    // ── notifications ───────────────────────────────────────────────────────

    private fun notifications(): NotificationManager? = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private fun ringtone(): Uri =
        config.ringtone ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE) ?: Settings.System.DEFAULT_RINGTONE_URI

    /** A channel's sound is fixed once created, so a different ringtone is a different channel. */
    private fun ringChannelId(): String = RING_CHANNEL + "." + Integer.toHexString(ringtone().toString().hashCode())

    /** The ring's channel when the SDK plays the brand's pattern itself: silent, vibrating as a ring does. */
    private fun toneChannelId(): String = RING_CHANNEL + ".tone"

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = notifications() ?: return
        val id = ringChannelId()
        if (nm.getNotificationChannel(id) == null) {
            nm.notificationChannels.filter { it.id.startsWith("$RING_CHANNEL.") && it.id != id }.forEach { nm.deleteNotificationChannel(it.id) }
            nm.createNotificationChannel(NotificationChannel(id, "Incoming calls", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Calls from the assistant"
                setSound(ringtone(), AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build())
                enableVibration(true)
                vibrationPattern = VIBRATION
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
        }
        if (nm.getNotificationChannel(toneChannelId()) == null) {
            nm.createNotificationChannel(NotificationChannel(toneChannelId(), "Incoming calls (app ringtone)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Calls from the assistant, ringing with the brand's ringtone"
                setSound(null, null)
                enableVibration(true)
                vibrationPattern = VIBRATION
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
        }
        if (nm.getNotificationChannel(MISSED_CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(MISSED_CHANNEL, "Missed calls", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Calls from the assistant nobody answered"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
        }
        if (nm.getNotificationChannel(ONGOING_CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(ONGOING_CHANNEL, "Ongoing calls", NotificationManager.IMPORTANCE_LOW).apply {
                description = "A call with the assistant in progress"
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
        }
    }

    private fun builder(channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(app, channel) else @Suppress("DEPRECATION") Notification.Builder(app)

    private fun smallIcon(): Int = config.smallIcon.takeIf { it != 0 } ?: android.R.drawable.sym_call_incoming

    private fun flags(): Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun screenIntent(c: GraineCall, action: String, requestCode: Int): PendingIntent {
        val i = Intent(app, callScreenClass()).setAction(action).putExtra(EXTRA_CALL_ID, c.callId)
            .putExtra(EXTRA_AGENT, agentFor(c.callId).name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // While it rings, the ring itself — so a launch that finds no call (its process ended as it rang) rings it again (ringOutlived).
        ringEnds?.takeIf { it.first == c.callId && machine.state == GraineCallState.RINGING }?.let { (_, until) ->
            i.putExtra(EXTRA_RING_UNTIL, until).putExtra(EXTRA_HOSTED, c.hosted)
                .putExtra(EXTRA_CALLER_NAME, c.callerName).putExtra(EXTRA_REASON, c.reason)
                .putExtra(EXTRA_VARIABLES, org.json.JSONObject(c.variables as Map<*, *>).toString())
        }
        return PendingIntent.getActivity(app, requestCode, i, flags())
    }

    private fun receiverIntent(c: GraineCall?, action: String, requestCode: Int): PendingIntent {
        val i = Intent(app, GraineCallReceiver::class.java).setAction(action)
        c?.let { i.putExtra(EXTRA_CALL_ID, it.callId) }
        return PendingIntent.getBroadcast(app, requestCode, i, flags())
    }

    private fun callerName(c: GraineCall): String = c.callerName ?: config.displayName

    /** The ring: a call notification that rings until answered, declined or missed, over the lock screen. */
    private fun ring(c: GraineCall) {
        // Rung again only to be answered now ([ringAgain]): its notification, from the launch that ended, is still there.
        if (quietRing == c.callId) return
        val nm = notifications() ?: return
        runCatching { ensureChannels() }
        val name = callerName(c)
        val answer = screenIntent(c, ACTION_ANSWER, REQUEST_ANSWER)
        val decline = receiverIntent(c, ACTION_DECLINE, REQUEST_DECLINE)
        // The brand's ring is played by the SDK on the ringtone stream; the notification then only vibrates.
        val pattern = brandTone()
        val playing = pattern != null && tone.start(pattern, ringingTimeoutMs())
        val b = builder(if (playing) toneChannelId() else ringChannelId())
            .setSmallIcon(smallIcon())
            .setContentTitle(name)
            // The design's words: "Scheduled call" for a call Graine rang at a booked time, else "Incoming call".
            .setContentText(statusText(c.callId).let { if (c.hosted) it.scheduledText else it.ringing })
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(screenIntent(c, ACTION_SHOW, REQUEST_SHOW))
            .setFullScreenIntent(screenIntent(c, ACTION_SHOW, REQUEST_FULL_SCREEN), true)
        if (Build.VERSION.SDK_INT >= 26) b.setTimeoutAfter(ringingTimeoutMs())
        if (Build.VERSION.SDK_INT >= 31) {
            val person = Person.Builder().setName(name).setImportant(true).build()
            b.setStyle(Notification.CallStyle.forIncomingCall(person, decline, answer))
        } else {
            @Suppress("DEPRECATION")
            b.setPriority(Notification.PRIORITY_MAX)
            if (Build.VERSION.SDK_INT < 26) {
                // Before channels the sound is the notification's: none while the SDK plays the brand's ring.
                @Suppress("DEPRECATION")
                if (!playing) b.setSound(ringtone(), AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build())
                @Suppress("DEPRECATION")
                b.setVibrate(VIBRATION)
            }
            b.addAction(Notification.Action.Builder(Icon.createWithResource(app, android.R.drawable.ic_menu_close_clear_cancel), "Decline", decline).build())
            b.addAction(Notification.Action.Builder(Icon.createWithResource(app, android.R.drawable.ic_menu_call), "Answer", answer).build())
        }
        val n = b.build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        runCatching { nm.notify(RING_ID, n) }.onFailure { CallLog.error("could not post the ring", it) }
        // In front already: show the call screen itself, as a call app does.
        resumed.get()?.let { openCallScreen(it, c, ACTION_SHOW) }
    }

    /**
     * How long the ring's notification rings before the system takes it down:
     * as long as the call rings — a ring Graine sends rings for the agent's
     * ring time, not the app's — so it never goes while the call can still be
     * answered. Main thread.
     */
    internal fun ringingTimeoutMs(): Long = machine.ringingMs.takeIf { it > 0 } ?: config.ringTimeoutMs

    private fun cancelRing() {
        tone.stop()
        notifications()?.cancel(RING_ID)
    }


    /** The foreground service's notification: who, how long, and Hang up. */
    internal fun ongoingNotification(context: Context): Notification {
        runCatching { ensureChannels() }
        val c = machine.call
        val name = c?.let { callerName(it) } ?: config.displayName
        val hangUp = receiverIntent(c, ACTION_HANGUP, REQUEST_HANGUP)
        val b = builder(ONGOING_CHANNEL)
            .setSmallIcon(smallIcon())
            .setContentTitle(name)
            .setContentText(if (state == GraineCallState.ACTIVE) "On a call" else "Connecting…")
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (c != null) b.setContentIntent(screenIntent(c, ACTION_SHOW, REQUEST_SHOW))
        if (connectedAt > 0) {
            b.setUsesChronometer(true)
            b.setWhen(System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - connectedAt))
        }
        if (Build.VERSION.SDK_INT >= 31) {
            b.setStyle(Notification.CallStyle.forOngoingCall(Person.Builder().setName(name).setImportant(true).build(), hangUp))
        } else {
            b.addAction(Notification.Action.Builder(Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel), "Hang up", hangUp).build())
        }
        return b.build()
    }

    private fun updateOngoing() {
        if (service.get() == null) return
        runCatching { notifications()?.notify(ONGOING_ID, ongoingNotification(app)) }
    }

    // ── plumbing ────────────────────────────────────────────────────────────

    private inline fun report(crossinline f: (GraineCallListener) -> Unit) {
        listeners.forEach { l -> runCatching { f(l) }.onFailure { CallLog.error("a call listener threw", it) } }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    companion object {
        /**
         * FCM's new token for this install, from a `FirebaseMessagingService`
         * of the app's own — one line:
         *
         *     override fun onNewToken(token: String) = GraineCalls.onNewToken(this, token)
         *
         * Only an app with its own messaging service needs it: that service
         * outranks the SDK's and receives every token. Otherwise, with Firebase
         * in the app, the SDK's own service receives each new token and the SDK
         * reads the current one when it starts.
         *
         * Kept on the device and registered with Graine when the workspace has
         * Graine ring its users (Workspace settings → In-app calling), so the
         * agent can call this user back, or at a time they booked — by every
         * agent the app runs, each with its own key. With no credentials
         * uploaded there, nothing is sent.
         */
        @JvmStatic
        fun onNewToken(context: Context, token: String) {
            if (token.isBlank()) return
            runCatching { DeviceStore.of(context).pushToken = token }
            if (GraineInApp.peek() == null) restored(context)
            GraineInApp.tokenChanged(token)
        }

        /**
         * Hand every FCM data message here first, from a
         * `FirebaseMessagingService` of the app's own — one line:
         *
         *     override fun onMessageReceived(message: RemoteMessage) { if (GraineCalls.handlePush(this, message.data)) return }
         *
         * Only an app with its own messaging service needs it: that service
         * outranks the SDK's and receives every message. Otherwise, with
         * Firebase in the app, the SDK's own service hands each message here.
         *
         * True when it was a call (Graine's own ring, or one the app's server
         * sent) — ringing, refused as busy, or malformed — and the app should do
         * nothing more with it; false when it is the app's own message. Safe on
         * the messaging service's thread.
         */
        @JvmStatic
        fun handlePush(context: Context, data: Map<String, String>): Boolean {
            val g = GraineInApp.peek() ?: restored(context)
            if (g != null) return g.calls.handlePush(data)
            if (AgentCallPush.parse(data) == AgentCallPush.NotOurs) return false
            Log.w(GraineInApp.TAG, "A call push arrived before GraineInApp.init, so it cannot ring. Initialise the SDK in Application.onCreate.")
            return true
        }

        /**
         * The SDK as this launch has it, for a call screen a notification opened:
         * made from the kept options of an app whose calls React Native or
         * Flutter drive, when nothing made it yet — as a push makes it. A ring
         * whose process ended is then rung again by its notification
         * (ringOutlived), and a missed call's screen opens, in those apps too.
         */
        internal fun launched(context: Context): GraineInApp? = GraineInApp.peek() ?: restored(context)

        /** An app whose calls are driven from React Native or Flutter: its kept options make the instance. */
        private fun restored(context: Context): GraineInApp? {
            runCatching { GraineCallsHost.restore(context) }
            return GraineInApp.peek()
        }

        /** The call screen was opened to answer (from the notification's Answer). */
        const val ACTION_ANSWER = "ai.graine.inapp.action.ANSWER_CALL"
        /** The call screen was opened to show the call. */
        const val ACTION_SHOW = "ai.graine.inapp.action.SHOW_CALL"
        const val ACTION_DECLINE = "ai.graine.inapp.action.DECLINE_CALL"
        const val ACTION_HANGUP = "ai.graine.inapp.action.HANG_UP"
        /** Which call an intent is about. */
        const val EXTRA_CALL_ID = "ai.graine.inapp.extra.CALL_ID"
        /** Which agent (its GraineInApp name) the call an intent is about is with. */
        const val EXTRA_AGENT = "ai.graine.inapp.extra.AGENT"
        /** The call screen was opened on a missed call (the missed-call notification). */
        const val ACTION_MISSED = "ai.graine.inapp.action.SHOW_MISSED_CALL"
        /** The call screen was opened to call the agent back after a missed call. */
        const val ACTION_CALL_BACK = "ai.graine.inapp.action.CALL_BACK"
        /** Who a missed call was from, for the missed screen. */
        const val EXTRA_CALLER_NAME = "ai.graine.inapp.extra.CALLER_NAME"
        /** Why a missed call was placed, carried into the call back. */
        const val EXTRA_REASON = "ai.graine.inapp.extra.REASON"
        /** A ring's own, on its notification's screen: whether Graine rang it, its variables, and when it stops ringing (ringOutlived). */
        internal const val EXTRA_HOSTED = "ai.graine.inapp.extra.HOSTED"
        internal const val EXTRA_VARIABLES = "ai.graine.inapp.extra.VARIABLES"
        internal const val EXTRA_RING_UNTIL = "ai.graine.inapp.extra.RING_UNTIL"
        /** What a call back to a missed call tells the agent when the missed call had no reason of its own. */
        const val MISSED_REASON = "missed_call"
        /** The request code the SDK uses for the call's microphone prompt. */
        const val MIC_REQUEST = 0x6E7B

        internal const val RING_ID = 0x67726E67
        internal const val ONGOING_ID = 0x67726E68
        internal const val RING_CHANNEL = "graine.calls.ring"
        internal const val ONGOING_CHANNEL = "graine.calls.ongoing"
        internal const val MISSED_CHANNEL = "graine.calls.missed"
        internal const val MISSED_ID = 0x67726E69

        /** [userLeft], in a launch where no call engine was made: the notification an earlier launch left still goes. */
        internal fun forgetMissed(context: Context) {
            runCatching { (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(MISSED_ID) }
        }
        private const val REQUEST_SHOW = 0x6E70
        private const val REQUEST_FULL_SCREEN = 0x6E71
        private const val REQUEST_ANSWER = 0x6E72
        private const val REQUEST_DECLINE = 0x6E73
        private const val REQUEST_HANGUP = 0x6E74
        private const val REQUEST_MISSED = 0x6E75
        private const val REQUEST_CALL_BACK = 0x6E76
        private const val MIC_WAIT_MS = 60_000L
        /**
         * The longest a call waits for a web view call it ended to let go of the
         * audio: just past the voice bar's own end watchdog (4 s), which ends a
         * page that never confirms. A page confirms in a fraction of a second.
         */
        internal const val WEB_CALL_RELEASE_MS = 5_000L
        /** How long a call placed on the first launch after the update waits for settings that say who the user is, when an older SDK's copy could start it ([connect]). */
        internal const val OLD_COPY_WAIT_MS = 1_000L
        /** How long after the call is up the route and focus are applied again if none of the agent's audio was heard. */
        internal const val AUDIO_CHECK_MS = 3_000L
        /** How many calls' agents are remembered: the one in progress, and the few before it whose outcomes may still be reported. */
        private const val RECENT_CALLS = 16
        private val VIBRATION = longArrayOf(0, 900, 700)
    }
}

/**
 * WHEN A CALL'S CONVERSATION STARTS AT THE TAP, before its foreground service
 * is up — the rule, pure. Android lets an app use the microphone while one of
 * its screens is in front; the foreground service is what keeps a call
 * recording once none is. So a tap in the app in front, with the phone
 * unlocked, starts the conversation at once, and anything else — the lock
 * screen, a notification's button, the app not in front — waits for the
 * service.
 */
internal object CallStart {
    fun atOnce(appInFront: Boolean, locked: Boolean, fromNotification: Boolean): Boolean = appInFront && !locked && !fromNotification
}

/**
 * A RING THAT OUTLIVED ITS PROCESS — the rule, pure (GraineCalls.ringAgain):
 * what is left of it, from the end its notification carried on the wall
 * clock — nothing, and it is not rung again — and its own variables, as the
 * notification carried them.
 */
internal object RingRevival {
    /** What is left of a ring that stops at [untilMs], or null: it has stopped, or its notification never said. */
    fun left(untilMs: Long, nowMs: Long): Long? = if (untilMs > 0 && untilMs > nowMs) untilMs - nowMs else null

    /** The variables a notification carried (a JSON object of strings); none when they cannot be read. */
    fun variables(json: String?): Map<String, String> {
        val o = runCatching { org.json.JSONObject(json ?: return emptyMap()) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        o.keys().forEach { k -> (o.opt(k) as? String)?.let { out[k] = it } }
        return out
    }
}

/** The id of a call this app places, as every outcome carries it: `call_` and a random UUID. */
internal object CallIds {
    fun next(): String = "call_" + UUID.randomUUID().toString()
}
