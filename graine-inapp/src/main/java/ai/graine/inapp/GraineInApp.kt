package ai.graine.inapp

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine

/** Everything the SDK needs to know up front. */
data class GraineConfig @JvmOverloads constructor(
    /** "https://www.graine.ai" unless self-hosted. */
    val baseUrl: String,
    /**
     * From Agent → Embed & Widgets. Selects the agent. It is not a secret and
     * cannot place a call on its own — add `app://` to that agent's Allowed
     * domains, or every request is refused.
     */
    val publishableKey: String,
    /** Prompt {variables} known at build time. identify() and setVariables() win over these. */
    val variables: Map<String, Any?> = emptyMap(),
    /** Force a transport. Null (the default) lets the dashboard's Call audio setting decide. */
    val transport: Transport? = null,
    /** Lands on the call record, to tell builds apart. */
    val appVersion: String? = null,
    /** End a live call when the app goes to the background. On by default; you want it on. */
    val endOnBackground: Boolean = true,
    /** Load timing, for a field app on a very slow network. */
    val timing: Timing = Timing(),
    /**
     * Log every message across the bridge, both ways, and the engine page's
     * own console, to logcat under the tag "Graine". Off by default; turn it
     * on in debug builds — "the agent did not speak" is answered in one read
     * of this log, and unanswerable without it. What was said is logged as its
     * length and an app's data as its field names: never a word or a value.
     */
    val debug: Boolean = false,
    /**
     * This app's friction rules, over the dashboard's (Embed & Widgets →
     * friction). Most apps set nothing here; pass it for the screens only the
     * app knows about — a terms page nobody is stuck on, an OTP step where
     * twenty seconds is already long. See [FrictionConfig].
     */
    val friction: FrictionConfig? = null,
    /**
     * Optional: fonts this app already bundles, by the family names the
     * dashboard offers — `mapOf("Inter" to Typeface.createFromAsset(assets,
     * "fonts/Inter.ttf"))`. A family mapped here is drawn from the app's file
     * and never downloaded. Every other family the design uses the SDK fetches
     * from Graine by itself, keeps on disk and draws once it arrives; until
     * then, and if it never does, the system font, silently.
     */
    val fonts: Map<String, Typeface> = emptyMap(),
    /**
     * Notice taps by itself: a tap on a labelled control (what TalkBack
     * reads, its view id, or a button's words) becomes `tap:<name>` in the
     * screen's recent events, at most twice a second and only while a screen
     * is reported — so the agent knows what the customer just pressed. Only
     * watches; every touch reaches the app as before. On by default.
     */
    val captureTaps: Boolean = true,
    /**
     * How big the chat window opens, over the dashboard's choice (Embed &
     * Widgets → Appearance → Chat window → Window size): COMPACT above the
     * bar, LARGE a sheet over most of a phone (a panel on a tablet), FULL the
     * whole screen. Null, the default, follows the dashboard; a size passed to
     * [GraineChat.open] wins for that open.
     */
    val chatSize: GraineChatSize? = null,
    /**
     * How long the chat stays connected once no window shows it, in seconds:
     * the conversation closes this long after the last window left it (or
     * after its last message, whichever is later), unless a window shows it
     * again first — long enough for a quick hop to the booking sheet or a
     * component. 15 by default; 0 closes it as soon as the last window leaves;
     * kept within 0–300 (a negative value is 0). [GraineChat.closeDelaySeconds]
     * changes it while the app runs. New in 0.14.3.
     */
    val chatCloseDelaySeconds: Int = 15,
    /**
     * Server tokens (optional — the strongest mode): fetches a fresh token from
     * YOUR server, which mints it with `POST /v2/client-tokens` and your secret
     * API key for the signed-in user ([GraineTokenProvider]). Asked at start,
     * again shortly before the token expires (in the background, with jitter,
     * and with backoff after a failure), when a call rings and when Graine
     * refuses a token; every request to Graine then carries the newest one. A
     * token that expires never ends a live chat or call — only new
     * conversations wait (at most 10 seconds) for a fresh one. Needed once the
     * agent's "Require server tokens" is enforced; null, the default, sends
     * none and changes nothing. New in 0.14.4.
     */
    val tokenProvider: GraineTokenProvider? = null,
    /**
     * The page guide in this app: on, the default, the guide works here once
     * the dashboard turns it on for apps (Embed & Widgets → Page guide → In
     * your apps) — it sees only what you mark ([GraineGuide.mark]) and acts
     * only as the dashboard and your veto allow. False keeps it off in this
     * build, whatever the dashboard says: nothing is offered, sent or drawn.
     * New in 0.16.0.
     */
    val pageGuide: Boolean = true,
) {
    data class Timing @JvmOverloads constructor(
        val stallMs: Long = 15_000,
        val bootMs: Long = 15_000,
        val hardCapMs: Long = 120_000,
        val retryDelaysMs: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 15_000, 15_000),
        val endWatchdogMs: Long = 4_000,
        /**
         * A connect the customer has waited on this long says "Still
         * connecting…" ([GraineVoice.slowConnect]). Past the point a healthy
         * connect finishes, well inside the ten seconds after which, without a
         * word, people decide it is broken.
         */
        val slowConnectMs: Long = 4_000,
    )
}

/** What the dashboard says about this agent, fetched once per launch. */
data class SessionConfig(
    val agentId: String,
    val webcallAgentId: String,
    val appearance: JSONObject,
    val variables: Map<String, Any?>,
    val pageVersion: String?,
    val declaredActions: Set<String>,
    /** The dashboard's friction rules for this agent, as served. Applied under [GraineConfig.friction]. */
    val friction: JSONObject? = null,
    /**
     * The design the brand chose, resolved by the server into light and dark
     * tokens. Null from a server that predates designs: [appearance] then
     * draws everything, as it always did.
     */
    val design: ResolvedDesign? = null,
    /**
     * Where this agent's voice socket lives (`wss://…`), when the server says;
     * null means Graine's default. A native call's direct socket uses it.
     */
    val wsHost: String? = null,
    /** Which trait names the user (the agent's Memory settings: Who is the user?); null from a server that predates it. */
    val identity: SessionIdentity? = null,
    /** Whether the agent remembers its users; null when the server does not say. */
    val memoryEnabled: Boolean? = null,
    /** The rules for booking calls, and for the calls Graine rings ([GraineSchedulingRules]); the defaults from an older server. */
    val schedulingRules: GraineSchedulingRules = GraineSchedulingRules(),
) {
    /** The dashboard's Call audio setting. */
    val preferredTransport: Transport
        get() = if (appearance.optString("audioTransport") == "rtc") Transport.WEBRTC else Transport.WEBSOCKET

    val accent: String? get() = appearance.optString("accent").ifEmpty { null }
}

/** Whether the page that carries the call is actually there. */
enum class Connectivity { LOADING, READY, RETRYING, FAILED }

/** Everything the SDK reports. Every method is optional; override what you draw. */
interface GraineListener {
    /**
     * The agent's settings arrived. What depends on them — which trait
     * identifies the user, so [GraineInApp.bookingAvailable],
     * [GraineInApp.bookingUnavailableReason] and [GraineInApp.memoryEnabled] —
     * is worth reading again now, rather than once at launch.
     */
    fun onSessionReady(session: SessionConfig) {}
    fun onCallState(connected: Boolean, connecting: Boolean) {}
    fun onCaption(role: Role, text: String, live: Boolean) {}
    /** The agent drew a component. Answer it with [GraineInApp.answerWidget] — the SDK's component views do. */
    fun onWidget(widget: JSONObject) {}
    /** A component is on its way; its content is loading. Draw your loader. */
    fun onWidgetPending(hint: JSONObject) {}
    fun onEnded() {}
    fun onMicDenied(reason: String) {}
    /** One word for the connection. Fires only when the word changes. */
    fun onQuality(quality: ConnectionQuality) {}
    fun onNetwork(online: Boolean) {}
    /** The network interrupted the call and it is being re-established. Not an end. */
    fun onReconnecting(active: Boolean) {}
    /**
     * The voice bar's levels moved ([GraineVoice.agentLevel],
     * [GraineVoice.micLevel]), each 0–1 — about five times a second while a
     * call is live, and once more to 0 when it ends. New in 0.14.1.
     */
    fun onLevels(agent: Float, mic: Float) {}
    /**
     * Where a call being placed is ([GraineVoice.connectStage]), whether the
     * customer has waited on it long enough to say so ([GraineVoice.slowConnect]),
     * and whether it could not be connected at all ([GraineVoice.callFailed]).
     * Fires when any of the three changes.
     */
    fun onConnectProgress(stage: ConnectStage?, slow: Boolean, failed: Boolean) {}
    fun onTransport(transport: Transport, requested: Transport, reason: String?, message: String?) {}
    fun onConnectivity(state: Connectivity, attempt: Int, reason: String?) {}
    fun onActionRequested(name: String) {}
    fun onActionCompleted(name: String, result: ActionResult) {}
    /**
     * The customer looks stuck (stalled_on_step): on one screen, with a field
     * outstanding, through a stretch of a live call. The agent has already
     * been told; this is for the app — badge a control, count it.
     */
    fun onFriction(signal: FrictionSignal) {}
    /** Loud for you, invisible to the customer: a misconfigured agent is never the customer's problem. */
    fun onError(message: String) {}
    /** The text conversation ([GraineChat]) connected, is (re)connecting, or is off. */
    fun onChatState(connected: Boolean, connecting: Boolean) {}
    /**
     * A line of the text conversation: the agent's turn as it streams in
     * (`live`, the words so far), then once more when it is complete; the
     * customer's line when they send it.
     */
    fun onChatMessage(role: Role, text: String, live: Boolean) {}
    /**
     * The voice bar's call muted or unmuted, or moved on or off the
     * loudspeaker ([GraineVoice.muted], [GraineVoice.speaker]). New in 0.15.4.
     */
    fun onVoiceControls(muted: Boolean, speaker: Boolean) {}
}

/**
 * THE GRAINE IN-APP AGENT, FOR NATIVE ANDROID.
 *
 *     val graine = GraineInApp.init(application, GraineConfig(
 *         baseUrl = "https://www.graine.ai",
 *         publishableKey = "pk_live_…",
 *     ))
 *     graine.identify(mapOf("name" to user.name))
 *     graine.setScreen(GraineScreen("kyc_documents", fields = listOf(…)))
 *     graine.registerAction("set_tenure") { args -> ActionResult.ok("Tenure set") }
 *     graine.voice.attach(activity)          // loads the engine, idle
 *     graine.voice.start()                   // places the call
 *
 * Several agents in one app — a support agent in Help, a sales agent on
 * Plans — each with its own publishable key: name the others.
 *
 *     GraineInApp.init(application, GraineConfig(baseUrl, "pk_live_sales…"), name = "sales")
 *     GraineInApp.get("sales").chat          // its own session, chat, voice, actions, scheduling and memory calls
 *
 * Shared by every agent: the install id, who the user is ([identify] on one
 * identifies them for all; null signs out everywhere), their memory choice,
 * the screen ([setScreen] on any, each agent hears it while it has a live
 * conversation) and the one native call engine ([calls]). One conversation at
 * a time across all of them. An app with one agent names none: init() makes
 * the default, and get() returns it.
 *
 * Everything that touches a view runs on the main thread; everything that
 * touches the network does not.
 */
class GraineInApp private constructor(
    internal val application: Application,
    val config: GraineConfig,
    /** This agent's name: [DEFAULT] unless init() was given another. */
    val name: String,
    internal val env: AgentEnv,
) {
    internal val main: MainThread = env.main
    private val io: Executor = env.io ?: Executors.newSingleThreadExecutor { r -> Thread(r, "graine-io").apply { isDaemon = true } }
    internal val listeners = CopyOnWriteArraySet<GraineListener>()

    internal val variables = VariableStore(config.variables)
    private val variableWatchers = CopyOnWriteArraySet<(Map<String, String>) -> Unit>()

    /** This install's own store, shared by every agent: the install id, the push token, memory choices. In the no-backup files directory. */
    internal val device: DeviceStore by lazy { env.device ?: DeviceStore.of(application) }
    /** Who the user is, as this agent's session names them (each agent's dashboard picks its own identifying trait). */
    private val identity = IdentityState { device }
    private val identityWatchers = CopyOnWriteArraySet<(IdentityEnvelope) -> Unit>()

    /**
     * This agent's server tokens (ClientTokens.kt): from [GraineConfig.tokenProvider],
     * or pushed by a calls host (React Native, Flutter); with neither, none are
     * in play and no request carries one. Every request this agent makes to
     * Graine asks it for the token it carries.
     */
    internal val clientTokens: ClientTokens = env.clientTokens?.invoke(config.tokenProvider) ?: ClientTokens(config.tokenProvider)

    internal val api by lazy { EmbedApi(config.baseUrl, config.publishableKey, env.http, clientTokens) }
    /** The last session, kept on the device: a push that wakes a closed app draws the call in the brand's design. */
    private val sessionCache by lazy { env.sessionCache ?: SessionCache(application) }
    /** This agent's key and base URL, fingerprinted: what its slots on the device are kept under. */
    internal val owner: String by lazy { SessionCache.owner(config.baseUrl, config.publishableKey) }

    private val actions = ActionRegistry(
        post = { task -> main.post { task() } },
        schedule = { delayMs, task -> val r = Runnable { task() }; main.postDelayed(r, delayMs); ({ main.removeCallbacks(r) }) },
        requested = { name -> listeners.forEach { it.onActionRequested(name) } },
        completed = { name, result -> listeners.forEach { it.onActionCompleted(name, result) } },
    )
    /** Read from the main thread and a native call's session thread alike. */
    private val contextSeq = java.util.concurrent.atomic.AtomicInteger()
    private val contextWatchers = CopyOnWriteArraySet<(JSONObject) -> Unit>()
    /** One frame at once, then at most one per 400 ms — the React Native client's pacing. Main thread. */
    private val contextThrottle = ContextThrottle(
        schedule = { delayMs, task -> val r = Runnable { task() }; main.postDelayed(r, delayMs); ({ main.removeCallbacks(r) }) },
        flush = { flushContext() },
    )
    /** Something the frame carries changed, and none has gone out since. */
    @Volatile private var contextDirty = false
    @Volatile var session: SessionConfig? = null
        private set

    /**
     * The session's answer as served — handed to the engine page inside this app
     * when it asks (`graine:need-session`, HostAsk.kt): the page's own request
     * carries Graine's Origin, which an agent that admits only its apps refuses.
     * Null until a session loads.
     */
    @Volatile internal var sessionServed: JSONObject? = null
        private set
    private val sessionWaiters = mutableListOf<(SessionConfig?) -> Unit>()
    private var sessionLoading = false

    // Declared before `voice`: a delegate is read when the property is initialised.
    private val voiceLazy = lazy { GraineVoice(this) }

    /** The voice call. Attach it once, from your first activity; it follows the customer from there. */
    val voice: GraineVoice by voiceLazy

    /**
     * Native calls, like WhatsApp: the agent rings the customer (a push → the
     * call notification), or the customer calls the agent — with the screen
     * off, from the lock screen, outcomes back to the app. See [GraineCalls].
     * The app's one call engine, whichever agent it is reached through: name
     * the agent a call is with in [GraineCalls.startCall].
     */
    val calls: GraineCalls get() = AppShared.calls(this)

    /** The voice call exists (it is made when first read): the face stage reads it only then. */
    internal val voiceMade: Boolean get() = voiceLazy.isInitialized()

    /**
     * THE FACE STAGE — everything [GraineAvatarStageView] draws over the
     * agent's face, and what its buttons do, for a screen of your own over a
     * [GraineAvatarView] (the face draws inside that view, beneath what you
     * lay over it). See [GraineStage]. New in 0.15.4.
     */
    val stage: GraineStage by lazy { GraineStage(this) }

    private val chatLazy = lazy { GraineChat(this) }

    /**
     * The text conversation with the agent — what the voice bar switches to
     * when the dashboard offers chat, and what [GraineChatView] draws. See [GraineChat].
     */
    val chat: GraineChat by chatLazy

    // ── one conversation at a time, across every agent ───────────────────────

    /** This agent's web view call, if one is live or connecting, ends. */
    private fun endWebViewCall() {
        if (voiceLazy.isInitialized() && (voice.connected || voice.connecting)) voice.end()
    }

    /** This agent's chat steps aside; its lines stay. */
    private fun endChat() {
        if (chatLazy.isInitialized()) chat.yieldToCall()
    }

    /** A voice call is starting on this agent: every chat, and every other agent's call, ends. */
    internal fun voiceStarting() {
        for (g in AppShared.all()) {
            if (g !== this) g.endWebViewCall()
            g.endChat()
        }
    }

    /** This agent's chat is opening: every web view call, and every other agent's chat, ends. */
    internal fun chatOpening() {
        for (g in AppShared.all()) g.endWebViewCall()
        otherChatsEnd()
    }

    /** The customer is in this agent's chat: every other agent's ends, one on hold for a call too. */
    internal fun otherChatsEnd() {
        for (g in AppShared.all()) if (g !== this) g.endChat()
    }

    /** True while a native call has the line ([GraineCalls.holdsTheLine]) — the web view engine must not start one too, and a chat waits for its end. */
    internal fun nativeCallLive(): Boolean = AppShared.callsIfMade()?.holdsTheLine ?: false

    /**
     * ANSWER A COMPONENT the agent drew, from a UI of your own — on whichever
     * conversation is live: the voice call's page, or the chat's socket (the
     * structured answer, then the sentence that is the customer's turn, as the
     * web chat sends them). [summary] is that sentence ("The Creta, please"):
     * without it the answer lands and the conversation does not move; [data]
     * goes to your webhook. The SDK's component views answer for themselves.
     * Main thread.
     */
    fun answerWidget(widgetId: String, data: Map<String, Any?>, summary: String) {
        clearPendingWidget()
        val onCall = voiceLazy.isInitialized() && voice.connected
        if (!onCall && chatLazy.isInitialized() && chat.connected) chat.submitWidget(widgetId, data, summary)
        else voice.answerWidget(widgetId, data, summary)
    }

    /**
     * Something happened that the agent may want to speak up about — on
     * whichever conversation is live (a voice call, or the chat). With none
     * live, nobody is listening and it is dropped. The current screen goes
     * first, so the agent reads the event against the right one. [name] and
     * [detail] are the event's own; in [data], `cooldown_seconds`,
     * `max_per_session` and `quiet` pace it, and everything else rides under
     * the event's `data` — a `name` or `detail` key there never replaces them.
     */
    @JvmOverloads
    fun reportEvent(name: String, detail: String? = null, data: Map<String, Any?> = emptyMap()) {
        if (voiceLazy.isInitialized() && voice.connected) { voice.reportEvent(name, detail, data); return }
        if (chatLazy.isInitialized() && chat.connected) {
            currentContextFrame()?.let { frame -> contextWatchers.forEach { it(frame) } }
            // The name and the detail are the call's own; the app's data rides under `data`.
            chat.reportEvent(name, ChatFrames.eventFields(detail, data))
        }
    }

    /** The live conversation is the typed chat, not a call: a component that arrives now is the chat's. */
    internal fun inTextChat(): Boolean = !(voiceLazy.isInitialized() && voice.connected) && chatLazy.isInitialized() && chat.connected

    /** A conversation (the voice call or the chat) came up or went down: the friction clock runs only while one is live. */
    internal fun conversationChanged() {
        val live = (voiceLazy.isInitialized() && voice.connected) || (chatLazy.isInitialized() && chat.connected)
        friction.onCall(live, android.os.SystemClock.uptimeMillis())
        armStall()
        // While a conversation is open, the page guide's snapshot follows the screen.
        guideRuntime?.let { r -> main.post { r.conversationChanged() } }
    }

    /**
     * The component the agent drew that is still waiting to be answered, as
     * the page sent it — retained because the view that draws it may not be
     * mounted when it arrives (a panel that is closed), and an event has no
     * replay. GraineWidgetView picks it up on attach. Cleared when it is
     * answered or dismissed, and when a new call starts.
     */
    @Volatile var pendingWidget: JSONObject? = null
        private set

    /** Forget the retained component — answered, dismissed, or from a call that is over. */
    fun clearPendingWidget() {
        val had = pendingWidget != null || loading != null
        pendingWidget = null
        loading = null
        if (had) componentChanged()
    }

    /**
     * A component the agent asked for whose content is still loading — its
     * hint as the agent sent it (`widget_id`, `kind`) — from
     * [GraineListener.onWidgetPending] until it arrives ([pendingWidget]), it
     * is answered or closed, or 12 seconds pass with nothing, as the SDK's
     * component view gives up. Null otherwise. Draw your loader while it is set.
     */
    val loadingWidget: JSONObject?
        get() = loading?.takeIf { widgetClock() - it.second < Widgets.PENDING_WIDGET_MS }?.first

    /** The hint of the component on its way, and when it came. */
    @Volatile private var loading: Pair<JSONObject, Long>? = null

    internal fun widgetOnItsWay(hint: JSONObject) { loading = hint to widgetClock(); componentChanged() }

    private val componentWatchers = CopyOnWriteArraySet<() -> Unit>()

    /** The face stage, told when the component on show (or on its way) changes. Returns what stops it. */
    internal fun onComponentChange(watch: () -> Unit): () -> Unit {
        componentWatchers.add(watch)
        return { componentWatchers.remove(watch) }
    }

    private fun componentChanged() = componentWatchers.forEach { runCatching { it() } }

    /** Something the app should hear about, through [GraineListener.onError]. */
    internal fun reportError(message: String) = listeners.forEach { runCatching { it.onError(message) } }

    /** The clock a loading component is timed on: the agent's scheduler's, else the uptime. */
    private fun widgetClock(): Long = env.scheduler?.now() ?: android.os.SystemClock.uptimeMillis()

    /**
     * CLOSE A COMPONENT the agent drew without answering it, from a UI of
     * your own — what the close of the SDK's component view does: the agent
     * is told quietly (`component_dismissed`, on whichever conversation is
     * live), so it does not go on about options nobody can see, and
     * [pendingWidget] is forgotten. [widgetId] is the component's
     * ([GraineWidget.id]). Main thread.
     */
    fun dismissWidget(widgetId: String) {
        if (widgetId.isBlank()) return
        val w = GraineWidget.adopt(pendingWidget, config.baseUrl)?.takeIf { it.id == widgetId }
        clearPendingWidget()
        val report = WidgetFlow.Dismissal(widgetId.split(":")[0], w?.kind.orEmpty(), w?.let { Js.strOrEmpty(it.data.opt("title")) }.orEmpty())
        reportEvent("component_dismissed", Widgets.DISMISSED_DETAIL, mapOf("quiet" to true, "data" to report.eventData()))
    }

    internal fun retainWidget(widget: JSONObject) {
        pendingWidget = widget
        loading = null
        componentChanged()
    }

    fun addListener(l: GraineListener) { listeners.add(l) }
    fun removeListener(l: GraineListener) { listeners.remove(l) }

    // ── who, and what they are called ───────────────────────────────────────

    /**
     * Who is signed in. Traits become prompt variables and land on the call
     * record, masked, as always. The trait the agent's Identity setting names
     * (`user_id` unless the dashboard chose `email`, `phone` or one of yours)
     * is also how Graine tells your users apart — what lets the agent
     * remember a user across conversations, and ring them — and it travels
     * only to Graine, never into the prompt's variables beyond the trait itself.
     *
     * `memory = false`: this user's conversations are neither remembered nor
     * recalled. The choice is kept on this install for this user, so it need
     * not be repeated; null leaves the last choice (on, by default).
     *
     * Null signs out: the identity is forgotten, this device is released for
     * that user (it stops being rung for them, and stops counting toward their
     * devices), and later conversations are anonymous.
     *
     * A chat belongs to whoever was identified when it connected. When the
     * identity changes while the chat is connected or connecting — signing in
     * after it opened, another user, or signing out — that conversation is
     * closed quietly, its messages are cleared (a message typed and not yet
     * sent stays, and is sent next), and the chat connects again at once as
     * the new identity: a user's conversation continues, or the agent greets
     * them. The same identity with other traits, or another memory choice,
     * changes nothing on the open chat. Identify before showing the chat where
     * you can: the reconnect costs the customer a moment. A voice call reads
     * who the user is when it starts.
     *
     * One user for the whole app: identifying on any agent identifies them for
     * every agent, and null signs them out of every one.
     *
     * `identityToken` (new in 0.14.4) proves the identity, for an agent with
     * "Verified users" on: the HMAC your server computes over the identity
     * value with the agent's user secret, or the ID token (JWT) of your own
     * sign-in. It travels only inside the request's identity, beside the value
     * it proves — never in variables, metadata, the screen's context or a log
     * line — and is held in memory only. Another user, or null, drops the token
     * (and the pass Graine gave for it) in the same step; the same user without
     * a token keeps the one they have. Replace it with [setIdentityToken]; let
     * the SDK ask for a fresh one with [identityTokenRefresher].
     *
     * Identified without a token, with an [identityTokenRefresher] set and an
     * agent that checks its users (Verified users on report or enforce), the
     * SDK asks your refresher before the user's first conversation and waits
     * up to 10 seconds for its answer, so the conversation goes out with the
     * token rather than anonymously (new in 0.14.6). Passing the token here,
     * when you have it, saves that wait.
     */
    @JvmOverloads
    fun identify(traits: Map<String, Any?>?, memory: Boolean? = null, identityToken: String? = null) {
        val next = traits?.let { LinkedHashMap(it) }
        // The token and the user pass belong to who they were given with: changed in the same step as the identity.
        val fields = AppShared.all().let { if (this in it) it else it + this }.map { it.identityField() }
        proofs.user.identify(next, identityToken, IdentityRules.sameUser(AppShared.traits, next, fields))
        AppShared.traits = next
        // The app has said who is signed in now — someone, or nobody (settleSignIn).
        AppShared.identifiedThisLaunch = true
        var anotherUser = false
        for (g in agentsWith(this)) anotherUser = g.applyIdentity(next, memory) || anotherUser
        // An agent made later starts with this user and the choice made for them; another user's is not theirs.
        if (memory != null || anotherUser || next == null) AppShared.memory = memory
        if (memory != null) AppShared.memoryFor = next
    }

    /** identify(), on this agent: true when it now names someone else (or nobody), whose conversations are not the last user's. */
    private fun applyIdentity(traits: Map<String, Any?>?, memory: Boolean?): Boolean {
        val before = identity.value()
        // The server token held now was minted for whoever was signed in before this.
        val tokenBefore = clientTokens.newest
        variables.setIdentity(traits)
        identity.set(traits, memory)
        warnIfTraitsLackField()
        val after = identity.value()
        // Someone else as Graine keys users: the same user written another way ("Asha@Example.com", then
        // "asha@example.com") is no switch — never signed out, the chat never started over.
        val another = !identity.sameUser(before, after)
        if (another) {
            // The last user's registration, waiting to be made again with their token, is theirs: never made for anyone else.
            registeredWithoutToken = null
            // Someone else, or nobody: the last user's device binding is theirs, not the next user's — released with
            // their own server token. One read by the settings an earlier launch kept ([standIn]) is signed out once this
            // launch's are here, as a user who left while the app was closed is ([sendOwedSignOut]).
            if (before != null) {
                if (identity.field() != null) signOut(before, tokenBefore) else runCatching { device.setSignOutOwed(owner, true) }
                missedCallGoes()
            }
            // That token speaks for the user before: let go of, and a fresh one asked for — before the chat connects again
            // for whoever is identified now, so its ticket waits for theirs (ClientTokens.renew).
            clientTokens.renew()
            // A chat belongs to whoever was identified when its ticket was made (contract/DESIGN.md) — nobody to a
            // user included: the conversation open now is closed, its turns go, a line not yet sent stays, and a
            // chat that is wanted connects again at once as the new identity.
            if (chatLazy.isInitialized()) chat.identityChanged()
        }
        // Who is signed in now, kept for the next launch — and a user signed in before a restart who is not the one now.
        settleSignIn()
        announceVariables()
        announceIdentity()
        scheduleContext()
        if (after != null && (after != before || memory != null)) registerDevice()
        return another
    }

    // ── who is signed in, across launches ───────────────────────────────────

    /** A sign-out of this install is on its way: this agent's device registration waits for it ([registerDevice]). Main thread. */
    private var signingOut = false

    /**
     * WHO IS SIGNED IN, KEPT ACROSS LAUNCHES ([DeviceStore.signedIn]). Once this launch's identify() has said who is
     * signed in — someone, or nobody — and the session has named the trait, a user this agent signed in on the install
     * before, in an earlier launch too, who is not the one identified now, is owed a sign-out; whoever is identified now
     * is kept. Without it, a user who left while the app was closed (it restarted between their sign-out and the next
     * sign-in), or whose sign-out never got through, stayed linked to the phone and kept being rung for their calls
     * (a client's app, 10 Dec 2026). A launch where the app has not identified anyone yet signs nobody out — unless
     * the launch before said nobody is signed in, and was closed before the session came ([DeviceStore.saidNobody]).
     * Main thread.
     */
    private fun settleSignIn() {
        val said = AppShared.identifiedThisLaunch
        val field = identity.field()
        if (field == null) {
            // The trait is the session's: who the traits name is settled when it arrives. Nobody needs no trait, and the
            // app may be closed before the session comes: kept for the launch that gets one.
            if (said) runCatching { device.setSaidNobody(owner, identity.traitsNow() == null) }
            return
        }
        if (!said && runCatching { device.saidNobody(owner) }.getOrNull() != true) return
        runCatching { device.setSaidNobody(owner, false) }
        val now = identity.value()?.let { IdentityRules.signedInKey(field, it) }
        val kept = runCatching { device.signedIn(owner) }.getOrNull()
        if (kept != null && kept != now) {
            if (!signingOut) runCatching { device.setSignOutOwed(owner, true) }
            missedCallGoes()
        }
        runCatching { device.setSignedIn(owner, now) }
        sendOwedSignOut()
    }

    /** The user who left takes the call they missed with them: its notification, and what the app shows of it. */
    private fun missedCallGoes() {
        AppShared.callsIfMade()?.userLeft(this) ?: GraineCalls.forgetMissed(application)
    }

    /**
     * The sign-out owed for this install, if any — for whoever was signed in on it, as the user who left is known only
     * one-way after a restart — unless one is on its way already. Owed until Graine answers ([signOutAnswered]).
     */
    private fun sendOwedSignOut() {
        if (signingOut || runCatching { device.signOutOwed(owner) }.getOrNull() != true) return
        signingOut = true
        // It takes every user's links off this phone, whichever agent made them.
        for (g in agentsWith(this)) g.forgetRegistration()
        val body = org.json.JSONObject()
        runCatching { device.installId() }.getOrNull()?.let { body.put("installId", it) }
        request(EmbedApi.SIGNOUT, body, retries = HostedOutcomes.RETRY_DELAYS_MS) { r -> signOutAnswered(r, wholeInstall = true) }
    }

    /**
     * A sign-out still owed, or one said before the settings ever came, while the app runs: sent now — the app came to
     * the front, or the wait after a try nobody answered is over ([OWED_AGAIN_MS]). Without it a user who signed out
     * with no network was rung for their calls until the app's next launch. Main thread.
     */
    private fun signOutStillOwed() {
        if (signingOut || runCatching { device.signOutOwed(owner) || device.saidNobody(owner) }.getOrNull() != true) return
        // With no settings yet they are asked for, and who left is settled as they come.
        if (session == null) loadSession { } else sendOwedSignOut()
    }

    /** How many tries in a row of an owed sign-out nobody answered, while the app runs. Main thread. */
    private var owedTries = 0

    /**
     * Graine answered a sign-out, or never did. Answered — taken, or refused for good — it is no longer owed; with no
     * answer it is sent again while the app runs ([signOutStillOwed]), and at its next launch. Whoever is signed in now
     * is registered, as their links may have gone with it ([forgetRegistration]): by this agent, and after one for the
     * whole install by every agent — one that registered while it was on its way, too. Main thread.
     */
    private fun signOutAnswered(r: EmbedReply, wholeInstall: Boolean) {
        signingOut = false
        val failed = r as? EmbedReply.Failed
        if (failed == null || !HostedOutcomes.retryable(failed)) {
            runCatching { device.setSignOutOwed(owner, false) }
            owedTries = 0
        } else OWED_AGAIN_MS.getOrNull(owedTries++)?.let { wait -> main.postDelayed({ signOutStillOwed() }, wait) }
        for (g in if (wholeInstall) agentsWith(this) else listOf(this)) {
            if (wholeInstall) g.forgetRegistration()
            if (g.identity.value() != null) g.registerDevice()
        }
    }

    /**
     * A sign-out is on its way, and takes this agent's links off the phone: the registration that made them is
     * remembered no more — nor is one still to be answered ([registrations]) — so the next one is made whoever signs
     * in. Without it the same user, signed out and back in within a day, was never linked again: their calls did not
     * ring on this phone until the next day's registration.
     */
    private fun forgetRegistration() {
        registrations++
        registering = null
        runCatching {
            device.registered(null, 0L, owner)
            if (name == DEFAULT) device.registered(null, 0L)
        }
    }

    /** Remember the current user's conversations, or stop — the same as identify(the same traits, memory = enabled). Every agent. */
    fun setMemory(enabled: Boolean) {
        AppShared.memory = enabled
        AppShared.memoryFor = AppShared.traits
        for (g in agentsWith(this)) {
            g.identity.setMemory(enabled)
            g.announceIdentity()
            g.registerDevice()
        }
    }

    // ── your app and your users: what Graine has proven (0.14.4) ────────────

    /** What proves this app and its user, for every agent of the process (EmbedRequest.kt): made by the first agent. */
    internal val proofs: Proofs get() = AppShared.proofs { env.proofs?.invoke() ?: Proofs.forApp(application, env) }

    /**
     * Replace the identity token for the user identified now, without
     * identifying anyone else — a fresh one your server minted, or your
     * sign-in's renewed ID token. Null clears it. For every agent, as
     * [identify] is. With nobody identified it is kept for nobody: identify
     * the user with their token instead.
     */
    fun setIdentityToken(token: String?) {
        proofs.user.setToken(token)
    }

    /**
     * How the SDK asks your app for a fresh identity token: when Graine says
     * the token expired, when a request is refused `identity_unverified`
     * (the request is then sent once more with the new token), before a
     * conversation whose JWT has less than a minute left, and when a call
     * rings. Called on the main thread, at most once every 30 seconds, never
     * twice at once; answering null — or throwing — keeps the token as it
     * was. One for the whole app, like [identify]. Null by default: the SDK
     * then only ever sends the token it was given.
     *
     * When the user was identified without a token and the agent checks its
     * users (Verified users on report or enforce), the SDK also asks it before
     * a conversation starts — the chat, the voice bar, a call your app places —
     * before the user's memories, past sessions, booked calls, workflows and a
     * new conversation, and before this device is registered for the calls
     * Graine rings, and waits up to 10 seconds for your answer: the token you
     * answer goes out with that request; null, a throw, or no answer within
     * 10 seconds lets it go without one, as before. A registration that went
     * without a token is made again once a token for the same user arrives, so
     * they are rung on this device (new in 0.14.6). With `inapp-android-rtc` in
     * the app, what calls fetch ahead of the tap — the next call's credential,
     * and the call [GraineCalls.prepareCall] gets ready — asks for it as well,
     * without holding anything up: fetched once your token arrives, or as it
     * is once your refresher answers null or 10 seconds pass (new in 0.14.7).
     * Answering a call that rings never waits for it.
     */
    var identityTokenRefresher: GraineIdentityTokenRefresher?
        get() = proofs.user.refresher
        set(value) {
            proofs.user.refresher = value
        }

    /**
     * [identityTokenRefresher] as a suspend function, for Kotlin — `{
     * api.graineToken() }` — started on the main thread when the SDK asks
     * (and waited for as [identityTokenRefresher] says);
     * its result is the fresh token, null (or a throw) keeps the current one.
     * Null removes the refresher.
     */
    @JvmSynthetic
    fun setIdentityTokenRefresher(refresher: (suspend () -> String?)?) {
        identityTokenRefresher = refresher?.let { block ->
            GraineIdentityTokenRefresher { done ->
                block.startCoroutine(Continuation(EmptyCoroutineContext) { result -> done.onToken(result.getOrNull()) })
            }
        }
    }

    /**
     * Prove this app now, for this agent — on first launch, say, so the first
     * conversation never waits for it — and hear the verdict on the main
     * thread. Waits for the agent's settings first. Nothing is sent when the
     * agent does not ask for a verified app ([GraineAppVerdict.OFF]), when a
     * pass with more than six hours left is held (its verdict), in a debug
     * build that uses a debug token, or while proofs are waiting after Google
     * could not be reached (the verdict as it stands). The SDK proves the app
     * by itself too — after the settings arrive, and when the pass is due —
     * so calling this is never required.
     */
    fun prepareAppVerification(done: GraineAppVerdictCallback) {
        loadSession { _ -> proofs.app.prepare(config.publishableKey) { verdict -> main.post { done.onVerdict(verdict) } } }
    }

    /** [prepareAppVerification], suspending until the verdict. */
    @JvmSynthetic
    suspend fun prepareAppVerification(): GraineAppVerdict = suspendCoroutine { c -> prepareAppVerification { v -> c.resume(v) } }

    /**
     * What Graine has proven, for this agent: the app ([GraineVerification.app])
     * and the signed-in user ([GraineVerification.user]), each with Graine's
     * reason when it is not proven. Both off until the agent's settings ask
     * for them. [addVerificationListener] hears it change; with coroutines,
     * [verificationFlow] is the same as a StateFlow.
     */
    val verification: GraineVerification get() = currentVerification()

    private fun currentVerification(): GraineVerification {
        val p = AppShared.proofsIfMade() ?: return GraineVerification()
        val key = config.publishableKey
        val (app, appReason) = p.app.verdict(key)
        val (user, userReason) = p.user.verdict(key, p.app.security(key)?.checksUsers == true)
        return GraineVerification(app, appReason, user, userReason)
    }

    private val verificationListeners = CopyOnWriteArraySet<GraineVerificationListener>()
    /** The verification last told, on the main thread: nothing proven, as every agent starts. */
    private var verificationTold = GraineVerification()

    /** Hear [verification] change, on the main thread. */
    fun addVerificationListener(listener: GraineVerificationListener) { verificationListeners.add(listener) }

    fun removeVerificationListener(listener: GraineVerificationListener) { verificationListeners.remove(listener) }

    /** What the coroutine flow ([verificationFlow]) keeps for this agent, made the first time it is read. Typed loosely: this class never names a coroutine type. */
    @Volatile internal var verificationFlowHolder: Any? = null

    /** What this agent shows may have changed: told on the main thread when it did. */
    internal fun verificationChanged() {
        main.post {
            val now = currentVerification()
            if (now == verificationTold) return@post
            verificationTold = now
            verificationListeners.forEach { runCatching { it.onVerification(now) } }
        }
    }

    /**
     * Development mode, for every agent of the app: whether this build uses a
     * debug token instead of proving itself with Play Integrity.
     * [GraineDebugTokenMode.AUTOMATIC] (the default) uses one in a debuggable
     * build and never in a release build; [GraineDebugTokenMode.ALWAYS] in any
     * build (an internal QA build); [GraineDebugTokenMode.NEVER] in none. Set
     * it before the first request — in Application.onCreate, right after init.
     */
    var debugTokenMode: GraineDebugTokenMode
        get() = proofs.app.debugTokenMode
        set(value) {
            proofs.app.debugTokenMode = value
        }

    /**
     * This install's debug token while the build uses one ([debugTokenMode]),
     * else null — a release build never makes one. Made once per install and
     * logged once, with where to register it on the agent: Agent → Embed &
     * Widgets → Install → Development → Debug tokens.
     */
    val debugToken: String? get() = proofs.app.debugToken()

    /** The trait this agent identifies users by, once its session said; null before. */
    internal fun identityField(): String? = if (session != null) identity.field() else null

    /** The trait the user is read by now: its session's, or while an earlier launch's settings stand in, theirs ([standIn]); null before either. */
    internal fun identityReadBy(): String? = identity.readBy()

    /** The identity token changed: a call prepared, or a grant kept, under the old token's verdict goes; the next one is kept ready with the new token. */
    internal fun identityTokenChanged() {
        runCatching { env.directMint.forgetGrants(config.publishableKey) }
        AppShared.callsIfMade()?.proofChanged(this)
        announceIdentity()
        // A registration of this install that went out without the token is made again with it ([registeredWithoutToken]).
        main.post { registerAgainWithToken() }
    }

    /** The token and pass that go beside [value] on this agent's requests, as the one door sends them — for the voice page, which sends its own. */
    internal fun identityProofFor(value: String?): UserProofs? {
        val v = value ?: return null
        return runCatching { proofs.user.proofFor(config.publishableKey, v, identityReadBy(), aboutACall = false) }.getOrNull()
    }

    /**
     * A call Graine rings has arrived for this agent (§6): the app proof is
     * refreshed and the app's refresher asked for a fresh token now, in the
     * background, before the person answers. A push that woke a closed app: the
     * settings kept from an earlier launch stand in until this launch's arrive,
     * so the call prepared while it rings is the user's.
     */
    internal fun ringArrived() {
        val p = proofs
        // Before this launch's settings, whether the agent checks its users is not known: the refresher is asked.
        val mayCheckUsers = session == null || p.app.security(config.publishableKey)?.checksUsers != false
        standIn()
        loadSession { _ -> p.app.ring(config.publishableKey) }
        if (identity.hasTraits() && mayCheckUsers) p.user.refreshInBackground()
    }

    /**
     * Whether a conversation this agent starts now would first wait for the
     * signed-in user's identity token — identified without one, an agent that
     * checks its users, a refresher the app set and may be asked
     * (UserProof.missingTokenDue): a call prepared ahead of the tap without it
     * is then set up again at the tap. Any thread.
     */
    internal fun missingTokenDue(): Boolean =
        runCatching { AppShared.proofsIfMade()?.missingTokenDue(config.publishableKey, identity.value()) }.getOrNull() == true

    /**
     * [then], on the main thread, once the signed-in user's identity token is
     * in — for the voice bar, whose page starts its conversation with requests
     * of its own: at once, unless the user was identified without a token, the
     * agent checks its users and the app set a refresher
     * (UserProof.askForMissingToken); then once the refresher answers, or after
     * at most [UserProof.NO_TOKEN_WAIT_MS]. A token that came back has reached
     * the page by then: the identity that carries it is posted to the main
     * thread before the refresh lets anyone go ([identityTokenChanged]). The
     * wait runs where a conversation's ticket does, never on the main thread.
     */
    internal fun afterMissingToken(then: () -> Unit) {
        val p = AppShared.proofsIfMade()
        val wait = p?.let { runCatching { it.askForMissingToken(config.publishableKey, identity.value()) }.getOrNull() }
        if (p == null || wait == null) {
            then()
            return
        }
        val off: (() -> Unit) -> Unit = env.ticketIo ?: { work -> Thread({ work() }, "graine-identity-token").apply { isDaemon = true }.start() }
        off {
            runCatching { p.awaitAsked(wait) }
            main.post { then() }
        }
    }

    /**
     * THE TOKEN NOT YET HELD, FOR WHAT NOBODY WAITS ON (0.14.7) — the next
     * call's grant, a call prepared ahead of the tap. Each carries the user;
     * sent while the user was identified without their identity token, the
     * agent checks its users and the app set a refresher that may be asked
     * (UserProof.askForMissingToken), it would go without it — a request the
     * agent's Security log notes as anonymous, made stale by the token moments
     * later. So it is held back: the refresher is asked, or the refresh on its
     * way joined, and nothing waits on it. [then] is told once, on the main
     * thread: when that refresh ends (true when it brought the token — held
     * by then, [identityTokenChanged] heard), or when the 10 seconds a
     * conversation would wait have gone by (false), whichever comes first. A
     * refresh that outlives them is not one that ran out a wait: a
     * conversation starting then still waits for it. False — and [then] is
     * never told — when nothing is worth holding back for. Never blocks; any
     * thread.
     */
    internal fun holdForMissingToken(then: (brought: Boolean) -> Unit): Boolean {
        val p = AppShared.proofsIfMade() ?: return false
        val told = AtomicBoolean(false)
        val window = Runnable { if (told.compareAndSet(false, true)) then(false) }
        val asked = runCatching {
            p.askForMissingToken(config.publishableKey, identity.value()) { brought ->
                main.post {
                    if (told.compareAndSet(false, true)) {
                        main.removeCallbacks(window)
                        then(brought)
                    }
                }
            }
        }.getOrDefault(false)
        if (asked) main.postDelayed(window, p.noTokenWaitMs)
        return asked
    }

    /**
     * Whether the current user's conversations are remembered: their last
     * choice on this install, else on. The choice is kept under the trait that
     * identifies the user, which this launch's session names: before it has
     * arrived only a choice made this launch is known — read it again in
     * [GraineListener.onSessionReady].
     */
    val memoryEnabled: Boolean get() = identity.memory()

    /**
     * Forget everything the agent remembers about the signed-in user —
     * allowed only from a device that user is using. It waits for the agent's
     * settings first (they name the trait that identifies the user), so it can
     * be called right after launch. [done] hears how many memories were
     * deleted, or why not: `identity_required` when nobody is identified by
     * the trait this agent identifies users by (the message names it), or
     * when someone else was identified while the settings were loading —
     * nothing is forgotten for anyone but the user who asked —
     * `device_limit` from a device the user is not using, `unavailable` /
     * `network` / `invalid_key` / `origin_refused` when the agent's settings
     * could not be loaded (the next call loads them again) or Graine could not
     * answer.
     */
    @JvmOverloads
    fun forgetMemory(done: GraineCallback<Int>? = null): Unit = afterSession({ e -> done?.onResult(null, e) }, forWhoAsked = true) { env ->
        if (env.value == null) {
            val why = identityRequired()
            main.post { done?.onResult(null, why) }
            return@afterSession
        }
        request(EmbedApi.FORGET, env.who(org.json.JSONObject())) { r ->
            when (r) {
                is EmbedReply.Ok -> {
                    // The conversation is part of what was forgotten: off the screen too — only once it is gone.
                    chat.memoryForgotten()
                    done?.onResult(Scheduling.deleted(r.body), null)
                }
                is EmbedReply.Failed -> done?.onResult(null, r.error)
            }
        }
    }

    /**
     * Graine lets go of the conversation it kept for this agent and the
     * signed-in user, so the next chat starts fresh ([GraineChat.newConversation]).
     * Nobody signed in: nothing was kept, nothing to ask. Someone identified:
     * who they are waits for the session (it names the trait), and a session
     * that could not be loaded is handed on — nothing was let go of. On the
     * main thread.
     */
    internal fun letGoOfConversation(done: GraineCallback<Unit>) {
        if (!identity.hasTraits()) {
            main.post { done.onResult(Unit, null) }
            return
        }
        afterSession({ e -> done.onResult(null, e) }, forWhoAsked = true) { env -> letGoOf(env, done) }
    }

    private fun letGoOf(env: IdentityEnvelope, done: GraineCallback<Unit>) {
        if (env.value == null) {
            main.post { done.onResult(Unit, null) }
            return
        }
        request(EmbedApi.NEW_CONVERSATION, env.who(org.json.JSONObject())) { r ->
            when (r) {
                is EmbedReply.Ok -> done.onResult(Unit, null)
                is EmbedReply.Failed -> done.onResult(null, r.error)
            }
        }
    }

    /**
     * What the agent remembers about the signed-in user, newest first —
     * for a privacy screen that shows it (and [forgetMemory] to clear it).
     * It waits for the agent's settings first (they name the trait that
     * identifies the user), so a screen opened right after launch gets the
     * answer, not "nobody is identified". Only from a device that user is
     * using: [done] hears `identity_required` when nobody is identified by the
     * trait this agent identifies users by (the message names it),
     * `device_limit` from a device the user is not using the agent on,
     * `unavailable` / `network` / `invalid_key` / `origin_refused` when the
     * agent's settings could not be loaded (the next call loads them again) or
     * Graine could not answer. `identity_required` too when someone else was
     * identified while the settings were loading: never another user's
     * memories. Whether the agent remembers anyone at all is
     * `session?.memoryEnabled`.
     */
    fun memories(done: GraineCallback<List<GraineMemory>>): Unit = afterSession({ e -> done.onResult(null, e) }, forWhoAsked = true) { env ->
        if (env.value == null) {
            val why = identityRequired()
            main.post { done.onResult(null, why) }
            return@afterSession
        }
        request(EmbedApi.MEMORIES, env.who(org.json.JSONObject())) { r ->
            when (r) {
                is EmbedReply.Ok -> done.onResult(Memories.list(r.body), null)
                is EmbedReply.Failed -> done.onResult(null, r.error)
            }
        }
    }

    /**
     * This install's id: a random UUID made on first launch and kept for as
     * long as the app is installed (never backed up, so a restored phone is a
     * new install). Graine sends it with its own requests; the agent never sees it.
     */
    val installId: String get() = device.installId()

    /** What Graine's requests say about who is using the app. Any thread. */
    internal fun identityEnvelope(): IdentityEnvelope = identity.envelope()

    /** Whether [value] is still the user identified now, as Graine keys users. */
    internal fun stillIdentified(value: String?): Boolean = identity.sameUser(value, identity.value())

    internal fun onIdentity(watch: (IdentityEnvelope) -> Unit): () -> Unit {
        identityWatchers.add(watch); return { identityWatchers.remove(watch) }
    }

    private fun announceIdentity() {
        val env = identity.envelope()
        main.post { identityWatchers.forEach { runCatching { it(env) } } }
        // A call prepared for anyone else — another user, another memory choice — is let go before anything else.
        AppShared.callsIfMade()?.whoChanged(this, env)
        warmCalls(env)
    }

    /**
     * THE FIRST TAP OF A WEBRTC CALL, FAST. With the WebRTC module in the app,
     * the grant this agent's next call needs to mint at the telephony gateway —
     * beside the SBC, not an ocean away (RtcDirect.kt) — is kept ready: checked
     * once the settings have said who the user is — this launch's, or before
     * them the ones an earlier launch kept ([warmOnKeptSettings]) — whenever
     * that changes (identify, sign-out, the memory choice) — it is what a grant
     * carries — and when the app comes back to the foreground. A check sends
     * nothing while the grant in hand holds. Here because every start and every
     * identify passes through: the session's arrival and identify() both
     * announce the identity, from an app's own code or a bridge's (Kotlin
     * Multiplatform, React Native, Flutter). A call ringing with this agent has
     * its own grant asked for again under the new identity. Never for calls
     * that go over the WebSocket. Nothing waits on it and nothing fails without
     * it: a call with no grant mints through the web route, as it always did.
     * Never the microphone. And not while the user's identity token is on its
     * way ([warmNextCall]); a ringing call's grant never waits for it.
     */
    private fun warmCalls(who: IdentityEnvelope) {
        if (session == null) return warmOnKeptSettings()
        if (!callsMayMintDirect()) return
        warmNextCall(who)
        runCatching { AppShared.callsIfMade()?.ringingCallOf(this) }.getOrNull()?.let { callId ->
            runCatching { env.directMint.warmCall(config.baseUrl, config.publishableKey, who, callId) }
        }
    }

    /**
     * RIGHT AFTER THE APP OPENS, the next call's grant is asked for on the
     * settings kept from an earlier launch, the moment the app says who the
     * user is: this launch's take a second or two, and a call tapped in them
     * went the long way round for its credential. Only where the kept ones can
     * vouch for what a grant carries: they name the trait that names the user,
     * and the agent asks no proof of the app or of its users — a request
     * without it would be refused, or signed under the wrong verdict, and this
     * launch's settings bring it. Those keep this grant while they say the same
     * ([letGoOfWhatTheKeptSettingsAsked]). Nothing before the app's identify().
     * Any thread.
     */
    private fun warmOnKeptSettings() {
        if (!AppShared.identifiedThisLaunch || !callsUseRtc()) return
        val kept = cachedSession ?: return
        val trait = kept.identity?.field ?: return
        if (kept.security.provesApp || kept.security.checksUsers) return
        usedKept = true
        runCatching { env.directMint.warm(config.baseUrl, config.publishableKey, identity.envelope(trait)) }
    }

    /** Something was asked for, or started, on the settings an earlier launch kept, before this launch's were here. */
    @Volatile private var usedKept = false

    /**
     * This launch's settings are here, and ask [now] of the app and its users:
     * what was asked for on the kept ones stands while they name the user by
     * the same trait and ask for no proof those did not. Else its grants go —
     * whatever the old trait read, even the same text — and the next warm-up
     * asks again ([announceIdentity], right behind). Main thread.
     */
    private fun letGoOfWhatTheKeptSettingsAsked(now: SecuritySettings) {
        if (!usedKept) return
        usedKept = false
        val kept = cachedSession
        val stands = kept != null && kept.identity?.field == identity.field() &&
            (kept.security.provesApp || !now.provesApp) && (kept.security.checksUsers || !now.checksUsers)
        if (!stands) env.directMint.forgetGrants(config.publishableKey)
    }

    /** The next call's grant held back for a user's token, while the ask for it is on its way ([warmNextCall]). */
    private class GrantHold(val value: String?)

    /** The hold the next call's grant is under, if any. Under [grantHoldLock]. */
    private var grantHold: GrantHold? = null
    private val grantHoldLock = Any()

    /**
     * THE NEXT CALL'S GRANT WAITS FOR THE TOKEN THE APP IS STILL FETCHING. With
     * the user's identity token on its way ([missingTokenDue]) and a grant
     * request about to go for them (RtcDirectMint.wouldAsk), nothing is sent
     * yet ([holdForMissingToken]): the token, when it comes, asks for the grant
     * with it ([identityTokenChanged] announces the identity again); a refresh
     * that ends without one, or the 10 seconds going by, asks for it as it is,
     * so the first tap stays fast. Asked again meanwhile for the same user (the
     * foreground, their memory choice), the hold on its way answers that too.
     * Nothing due, or nothing that would go: [RtcDirectMint.warm] now, as
     * always. Any thread.
     */
    private fun warmNextCall(who: IdentityEnvelope) {
        if (missingTokenDue() && runCatching { env.directMint.wouldAsk(config.publishableKey, who) }.getOrDefault(false)) {
            val mine = GrantHold(who.value)
            val joined = synchronized(grantHoldLock) {
                if (grantHold?.value == who.value) true else { grantHold = mine; false }
            }
            if (joined) return
            if (holdForMissingToken { brought -> grantHoldOver(mine, brought) }) return
        }
        synchronized(grantHoldLock) { grantHold = null }
        runCatching { env.directMint.warm(config.baseUrl, config.publishableKey, who) }
    }

    /** The hold [hold] ended — [brought] the token, or not, or its 10 seconds went by. Main thread. */
    private fun grantHoldOver(hold: GrantHold, brought: Boolean) {
        synchronized(grantHoldLock) {
            if (grantHold !== hold) return
            grantHold = null
        }
        // The token came: identityTokenChanged has asked for the grant with it. Someone else, or nobody, since: that change did.
        if (brought || !stillIdentified(hold.value) || identityProofFor(hold.value)?.token != null) return
        if (!callsMayMintDirect()) return
        runCatching { env.directMint.warm(config.baseUrl, config.publishableKey, identityEnvelope()) }
    }

    /**
     * A ring for this agent has arrived: its own grant is wanted, for exactly
     * its call id, so the mint at the answer can go to the gateway
     * (RtcDirect.kt). The ring's call, prepared now, brings it with its own
     * mint's answer; only an answer without one has it asked for apart. Before
     * the session there is nobody to want it for — the session's arrival asks,
     * for the ring still ringing.
     */
    internal fun warmRing(callId: String) {
        if (!callsMayMintDirect()) return
        val who = runCatching { identityEnvelope() }.getOrNull() ?: return
        runCatching { env.directMint.expectCall(config.publishableKey, who, callId) }
    }

    /** The session has said who the user is, the WebRTC module is here, and the app and the dashboard let calls use WebRTC. */
    private fun callsMayMintDirect(): Boolean = session != null && callsUseRtc()

    /** The WebRTC module is here, and the app and the dashboard — this launch's settings, or the kept ones before them — let calls use WebRTC. */
    private fun callsUseRtc(): Boolean {
        if (!RtcModule.added()) return false
        val app = AppShared.callsIfMade()?.config?.callTransport ?: GraineCallTransport.AUTO
        return CallTransportChoice.decide(app, schedulingRules.audioTransport, moduleAvailable = true, osSupported = RtcModule.runsHere()).webrtc
    }

    /**
     * The id the call about to be placed with this agent carries: the one its
     * warm grant was asked for (RtcDirect.kt), so it mints at the gateway and
     * names itself exactly as a call minted through the web route would — else
     * null, and the call takes an id of its own. The next call's grant follows
     * this call's mint.
     */
    internal fun nextCallId(): String? {
        if (!RtcModule.added()) return null
        val who = runCatching { identityEnvelope() }.getOrNull() ?: return null
        return runCatching { env.directMint.takeCallId(config.publishableKey, who) }.getOrNull()
    }

    /**
     * Release this device for a user who left it, by name: Graine takes only their links off the phone, never the next
     * user's. Owed until Graine answers ([signOutAnswered]); one that never got through goes later in this launch
     * ([signOutStillOwed]) or at the next, for the whole install ([sendOwedSignOut]). The server also releases a device
     * unused for 30 days.
     */
    private fun signOut(value: String, token: String?) {
        val env = IdentityEnvelope(value, runCatching { device.installId() }.getOrNull(), identity.memory(), IdentityRules.timezone())
        runCatching { device.setSignOutOwed(owner, true) }
        signingOut = true
        forgetRegistration()
        // This launch's departure, signed out by name: the record now says who is signed in, so settleSignIn owes
        // nothing more for them, whenever this answer comes.
        identity.field()?.let { field -> runCatching { device.setSignedIn(owner, identity.value()?.let { IdentityRules.signedInKey(field, it) }) } }
        request(EmbedApi.SIGNOUT, env.who(org.json.JSONObject()), retries = HostedOutcomes.RETRY_DELAYS_MS, pinned = Pinned(token)) { r ->
            signOutAnswered(r, wholeInstall = false)
        }
    }

    /** A request that carries exactly [token]: one made for a user who has left (EmbedApi.postPinned). */
    internal class Pinned(val token: String?)

    /**
     * Prompt variables from the app's own data, while it runs. Merged, not
     * replaced; null under a key removes it. Reaches the next call, and a
     * live engine page re-mints with it.
     */
    fun setVariables(values: Map<String, Any?>?) {
        variables.setRuntime(values)
        announceVariables()
    }

    /** Every variable the agent will receive, in precedence order. */
    fun currentVariables(): Map<String, String> = variables.merged()

    internal fun onVariables(watch: (Map<String, String>) -> Unit): () -> Unit {
        variableWatchers.add(watch); return { variableWatchers.remove(watch) }
    }

    private fun announceVariables() {
        val merged = variables.merged()
        main.post { variableWatchers.forEach { it(merged) } }
    }

    // ── what is on the screen ───────────────────────────────────────────────

    /**
     * What the customer is looking at. Call on every meaningful change; an
     * unchanged screen is not resent, and bursts are coalesced. The screen is
     * the app's, not an agent's: reported on any agent, every agent has it,
     * and each sends it on while it has a live conversation.
     */
    fun setScreen(next: GraineScreen?) {
        if (next == AppShared.screen) return
        if (next?.screen != AppShared.screen?.screen) AppShared.screenSince = System.currentTimeMillis()
        AppShared.screen = next
        val now = android.os.SystemClock.uptimeMillis()
        for (g in agentsWith(this)) g.screenChanged(next, now)
    }

    private fun screenChanged(next: GraineScreen?, now: Long) {
        scheduleContext()
        main.post { friction.onScreen(next, now); armStall() }
    }

    /** The screen as last reported, on any agent, or null. */
    val currentScreen: GraineScreen? get() = AppShared.screen

    /**
     * One field changed — report just that. Merged by name into the current
     * screen (added when it is new) and sent like any screen change, so a
     * screen described once need not be described again on every keystroke.
     * Nothing happens before a screen is reported.
     */
    fun updateField(field: GraineField) {
        val s = AppShared.screen ?: return
        val i = s.fields.indexOfFirst { it.name == field.name }
        val fields = if (i >= 0) s.fields.toMutableList().apply { set(i, field) } else s.fields + field
        setScreen(s.copy(fields = fields))
    }

    /** A field left the screen. Nothing happens when it was never reported. */
    fun removeField(name: String) {
        val s = AppShared.screen ?: return
        if (s.fields.none { it.name == name }) return
        setScreen(s.copy(fields = s.fields.filter { it.name != name }))
    }

    /**
     * The customer left a screen. With [screenId], only if it is still the
     * one reported — a screen closing late must not erase the one that
     * replaced it. Null clears whatever is there.
     */
    @JvmOverloads
    fun clearScreen(screenId: String? = null) {
        val s = AppShared.screen ?: return
        if (screenId != null && s.screen != screenId) return
        setScreen(null)
    }

    // ── friction: noticing the customer is stuck ────────────────────────────

    /**
     * Idle friction, the React Native SDK's `stalled_on_step`: the customer
     * has been on one screen, with a field outstanding, for the configured
     * time (45s by default) during a live call — once per screen visit. The
     * agent hears it with a sentence naming the field; the app hears
     * [GraineListener.onFriction]. Main-thread state; the clock is uptime.
     */
    private val friction = FrictionDetector(Friction.resolve(config.friction), gateOnCall = true)
    private val stallCheck = Runnable { onStall() }

    /** Replace the app's layer of friction rules. Safe at any time. */
    fun configureFriction(override: FrictionConfig?) {
        main.post {
            friction.configure(Friction.resolve(FrictionConfig.fromJson(session?.friction), override))
            armStall()
        }
    }

    /** The rules in force right now — defaults, the dashboard's, the app's. */
    val frictionRules: FrictionRules get() = friction.rules

    /**
     * The customer did something that is not a field edit — scrolled a list,
     * opened a picker, sent a message. The idle clock restarts. Field edits do
     * NOT count: a customer typing one character every forty seconds is
     * exactly who is stuck.
     */
    fun noteInteraction() {
        val now = android.os.SystemClock.uptimeMillis()
        for (g in agentsWith(this)) g.main.post { g.friction.onInteraction(now); g.armStall() }
    }

    /** The voice call's state changed ([GraineVoice]): it is one of the conversations friction waits on. */
    internal fun callStateChanged(@Suppress("UNUSED_PARAMETER") live: Boolean) = conversationChanged()

    private fun armStall() {
        main.removeCallbacks(stallCheck)
        val due = friction.idleDueIn(android.os.SystemClock.uptimeMillis()) ?: return
        main.postDelayed(stallCheck, due)
    }

    private fun onStall() {
        val signal = friction.onIdle(android.os.SystemClock.uptimeMillis()) ?: run { armStall(); return }
        listeners.forEach { l -> runCatching { l.onFriction(signal) } }
        reportEvent(signal.name, signal.detail, mapOf(
            "cooldown_seconds" to signal.cooldownSeconds,
            "max_per_session" to signal.maxPerSession,
        ))
    }

    /**
     * A product event that informs without interrupting. Rides the next
     * context frame. `coalesce`: context, not news — it goes out with the
     * frame at the end of the 400 ms window rather than one of its own (what
     * a tap is).
     */
    @JvmOverloads
    fun track(name: String, data: Map<String, Any?> = emptyMap(), coalesce: Boolean = false) {
        val e = JSONObject().put("name", name).put("at", System.currentTimeMillis())
        if (data.isNotEmpty()) e.put("data", Protocol.toJson(data))
        // The app's events, like its screen: every agent's next frame carries them.
        AppShared.record(e)
        for (g in agentsWith(this)) {
            if (coalesce) g.main.post { if (AppShared.screen != null) g.contextThrottle.changedTrailing() } else g.scheduleContext()
        }
    }

    /**
     * A tap on a labelled control, noticed by [TapCapture] (or reported by an
     * app for a control it names itself): `tap:<name>`, coalesced, at most
     * two a second, and only while a screen is reported — a tap means
     * something only against the screen it was on.
     */
    fun tap(name: String) {
        val label = Taps.label(name) ?: return
        main.post {
            if (AppShared.screen == null) return@post
            val now = android.os.SystemClock.uptimeMillis()
            if (now - AppShared.lastTapAt < Taps.MIN_GAP_MS) return@post
            AppShared.lastTapAt = now
            track(Taps.event(label), coalesce = true)
        }
    }

    internal fun onContext(watch: (JSONObject) -> Unit): () -> Unit {
        contextWatchers.add(watch); return { contextWatchers.remove(watch) }
    }

    /** The current frame, for a transport that has just come up. */
    internal fun currentContextFrame(): JSONObject? {
        // The app's screen and events; this agent's view of the user, and the actions registered on it.
        // The screen's own list narrowed to what this build registered; with none stated, everything registered.
        // While the page guide is on: what the app marked, beside the screen, and the guide's actions on every screen.
        val guide = guideRuntime
        val frame = ContextFrame.build(AppShared.screen, AppShared.screenSince, System.currentTimeMillis(),
            variables.identity(), config.appVersion, AppShared.events(), registered = actions.keys,
            page = guide?.pageForFrame(), guideActions = if (guide != null) actions.overlayKeys else emptySet()) ?: return null
        return frame.put("seq", contextSeq.incrementAndGet())
    }

    // ── the page guide in this app (contract page-guide/1 §10) ──────────────

    /** Made the first time a session turns the guide on; read from the main thread and a native call's thread. */
    @Volatile private var guideRuntime: GuideRuntime? = null

    internal val guide: GuideRuntime? get() = guideRuntime

    /** The session's `appGuide`, as served: the guide comes on, changes, or goes off. Off and never on, nothing is made. */
    private fun guideSession(raw: Any?) {
        val on = config.pageGuide && AppGuideSession.parse(raw) != null
        val r = guideRuntime ?: if (on) GuideRuntime(this).also { guideRuntime = it } else return
        r.onSession(raw)
    }

    /** The guide's handlers, over the app's of the same names; empty takes them away. */
    internal fun setGuideActions(set: Map<String, ActionHandler>) {
        actions.setOverlay(set)
        scheduleContext()
    }

    /** What the guide shows the agent changed: a frame carries it, at the context's pace. */
    internal fun guideChanged() = scheduleContext()

    /** A conversation is open: the voice call, the chat, or a native call. */
    internal fun conversationLive(): Boolean =
        (voiceLazy.isInitialized() && voice.connected) || (chatLazy.isInitialized() && chat.connected) || nativeCallLive()

    /** The chat exists (it is made when first read). */
    internal val chatMade: Boolean get() = chatLazy.isInitialized()

    /**
     * Paced as the React Native client paces it ([ContextThrottle]): the first
     * change goes out at once, later ones at most once per 400 ms, the latest
     * always last — a screen updating on every keystroke is neither flooded
     * nor stalled.
     */
    private fun scheduleContext() {
        contextDirty = true
        // Sent meanwhile ([sendScreenNow]): nothing left to carry.
        main.post { if (contextDirty) contextThrottle.changed() }
    }

    /**
     * The agent is about to hear what the page guide did: a screen it hasn't
     * been sent as it is now — [pageChanged], or a change still waiting — goes
     * before that, whatever the pace (page-guide/1 §10.3). Main thread.
     */
    internal fun sendScreenNow(pageChanged: Boolean) {
        if (pageChanged || contextDirty) contextThrottle.now()
    }

    /** Build the frame and hand it to every live transport. False when there is nothing to say. Main thread. */
    private fun flushContext(): Boolean {
        // Before it is built: what changes while it is, goes with the next one.
        contextDirty = false
        val frame = currentContextFrame() ?: run { contextDirty = true; return false }
        contextWatchers.forEach { runCatching { it(frame) } }
        return true
    }

    // ── what the agent may do ───────────────────────────────────────────────

    /**
     * Something the agent can do in your app. Declare it on the agent in the
     * dashboard too — a handler with no declaration is never offered, and a
     * declaration with no handler is refused mid-sentence.
     *
     * The handler runs on the main thread (it will usually touch UI) and must
     * answer within six seconds, or the agent is told it was not done.
     * Returns a function that unregisters it.
     */
    fun registerAction(name: String, handler: (JSONObject) -> ActionResult): () -> Unit =
        register(name, ActionHandler.Sync(handler))

    /**
     * [registerAction] for an answer that is not ready when the handler
     * returns: a network call, a confirmation the customer taps, code in
     * another runtime (the React Native and Flutter call packages answer from
     * JavaScript and Dart this way). The handler runs on the main thread and
     * calls `answer` once, from any thread. The same six seconds apply: after
     * them the agent has already been told it was not done, and a late answer
     * is dropped — as is every answer after the first.
     * Returns a function that unregisters it.
     */
    fun registerDeferredAction(name: String, handler: (args: JSONObject, answer: (ActionResult) -> Unit) -> Unit): () -> Unit =
        register(name, ActionHandler.Deferred(handler))

    private fun register(name: String, handler: ActionHandler): () -> Unit {
        val unregister = actions.register(name, handler)
        scheduleContext()
        return { unregister(); scheduleContext() }
    }

    /** Which registered actions the agent can call, and which it cannot. Log this once at startup. */
    fun checkActions(): Map<String, List<String>> {
        val registered = synchronized(actions) { actions.keys.toSet() }
        val declared = session?.declaredActions ?: emptySet()
        return mapOf(
            "usable" to registered.filter { it in declared },
            "undeclared" to registered.filter { it !in declared },
            "unhandled" to declared.filter { it !in registered },
        )
    }

    /**
     * Run one action for the agent, on the main thread, against the deadline.
     * Always answers — a handler that throws is `error`, a slow one is `error`
     * with a timeout message, an unknown one is `refused`. The agent is
     * blocked waiting, so silence is the one answer never given.
     */
    internal fun executeAction(name: String, args: JSONObject, answer: (ActionResult) -> Unit) =
        actions.execute(name, args, answer)

    /** A handler as registered: one that answers when it returns, or one that answers later. */
    internal sealed class ActionHandler {
        class Sync(val run: (JSONObject) -> ActionResult) : ActionHandler()
        class Deferred(val run: (JSONObject, (ActionResult) -> Unit) -> Unit) : ActionHandler()
    }

    /**
     * EVERY ACTION, AND THE ONE PATH THAT RUNS THEM. Both kinds of handler are
     * held to the same rules, and the rules are pure — the main thread and its
     * clock are handed in — so DeferredActionTest proves them on the JVM: the
     * handler runs on the main thread; the agent hears exactly one answer (the
     * handler's, the deadline's, or a refusal for a name nobody registered)
     * and whatever comes second is dropped, wherever it comes from; the
     * listeners hear the request and that one answer.
     */
    internal class ActionRegistry(
        /** Runs a task on the main thread, after whatever is running now. */
        private val post: (() -> Unit) -> Unit,
        /** Runs a task on the main thread after a delay; returns what cancels it. */
        private val schedule: (Long, () -> Unit) -> (() -> Unit),
        private val requested: (String) -> Unit,
        private val completed: (String, ActionResult) -> Unit,
        private val deadlineMs: Long = Protocol.ACTION_DEADLINE_MS,
    ) {
        private val handlers = LinkedHashMap<String, ActionHandler>()
        /** The page guide's own handlers while it is on: over the app's of the same names, which come back when it goes. */
        private val overlay = LinkedHashMap<String, ActionHandler>()

        /** The names registered now. */
        val keys: Set<String> get() = synchronized(handlers) { LinkedHashSet(handlers.keys).apply { addAll(overlay.keys) } }

        /** The page guide's names registered now. */
        val overlayKeys: Set<String> get() = synchronized(handlers) { LinkedHashSet(overlay.keys) }

        /** Registers [handler] under [name], replacing any other. What it returns unregisters this one only. */
        fun register(name: String, handler: ActionHandler): () -> Unit {
            synchronized(handlers) { handlers[name] = handler }
            return { synchronized(handlers) { if (handlers[name] === handler) handlers.remove(name) } }
        }

        /** The page guide's handlers, all at once (contract page-guide/1 §10.1); empty takes them away. */
        fun setOverlay(set: Map<String, ActionHandler>) {
            synchronized(handlers) {
                overlay.clear()
                overlay.putAll(set)
            }
        }

        /** Called on the main thread. Always answers, exactly once. */
        fun execute(name: String, args: JSONObject, answer: (ActionResult) -> Unit) {
            requested(name)
            val handler = synchronized(handlers) { overlay[name] ?: handlers[name] }
            var answered = false
            var cancelDeadline: () -> Unit = {}
            // Every answer arrives here on the main thread, so the flag needs no lock.
            fun once(r: ActionResult) {
                if (answered) return
                answered = true
                cancelDeadline()
                completed(name, r)
                answer(r)
            }
            if (handler == null) {
                once(ActionResult.refused("This app build does not implement \"$name\"."))
                return
            }
            cancelDeadline = schedule(deadlineMs) { once(ActionResult.error("The app did not answer within ${deadlineMs / 1000} seconds.")) }
            post {
                when (handler) {
                    is ActionHandler.Sync -> once(try { handler.run(args) } catch (e: Throwable) { failure(e) })
                    // A deferred answer is always posted, even from the main thread, and so is the
                    // handler's own failure: whichever came first is the one the agent hears.
                    is ActionHandler.Deferred -> try {
                        handler.run(args) { r -> post { once(r) } }
                    } catch (e: Throwable) {
                        post { once(failure(e)) }
                    }
                }
            }
        }

        private fun failure(e: Throwable) = ActionResult.error(e.message ?: e.javaClass.simpleName)
    }

    // ── the design: how the agent looks ─────────────────────────────────────

    @Volatile private var designPreview: ResolvedDesign? = null
    private val designWatchers = CopyOnWriteArraySet<() -> Unit>()

    /**
     * The design being drawn: a preview when one is set, else the session's —
     * and before this launch's session has arrived, the last session's, kept
     * on the device (so a call that rings a closed app is drawn in the brand's
     * design, not a default). Null when the server sent none — the views then
     * draw from the appearance, exactly as before designs existed.
     */
    val design: ResolvedDesign? get() = designPreview ?: session?.design ?: (if (session == null) cachedSession?.design else null)

    /** The last session's look, calls and user settings, as kept on the device for this agent; null before any session was ever fetched. */
    internal val cachedSession: SessionCache.Kept? by lazy { sessionCache.load(config.baseUrl, config.publishableKey) }

    /**
     * THE SETTINGS KEPT FROM AN EARLIER LAUNCH STAND IN for this launch's, for
     * a conversation that starts before those are here — a call tapped as the
     * app opened, a ring answered as a push woke it, settings that could not be
     * loaded. For all that a conversation takes from its settings, not only
     * where the agent is: the trait that names the user (with it their memory
     * choice and their identity token), the identifier kept out of the
     * variables, the agent's default variables, and what the agent checks.
     * Without that the conversation was nobody's: no memory, and "no user ID"
     * in Call History. This launch's settings replace all of it as they arrive
     * ([loadSession]); once they have, nothing. Kept by an SDK before 0.15.9,
     * they do not say who the user is, and nothing stands in. Main thread.
     */
    internal fun standIn() {
        if (session != null) return
        val kept = cachedSession ?: return
        val who = kept.identity ?: return
        usedKept = true
        identity.standIn(who.field)
        variables.setIdentityField(who.field)
        variables.setDashboardDefaults(kept.variables)
        runCatching { proofs.app.standIn(config.publishableKey, kept.security) }
    }

    /**
     * The app said who the user is, and nothing on the phone can read it: this
     * launch's settings are not here, and the copy kept from an earlier launch
     * is an SDK's before 0.15.9, which does not name the trait. Main thread.
     */
    internal fun userUnread(): Boolean = session == null && identity.hasTraits() && cachedSession?.let { it.identity == null } == true

    /**
     * The ids this agent answers to — its agent and its web-call twin, from
     * this launch's session, else the last one kept on the device: how a ring
     * Graine sends (its `agent_id`) finds the agent it is for, even on a cold start.
     */
    internal fun knownAgentIds(): Set<String> {
        val s = session
        val kept = if (s == null) cachedSession else null
        return setOfNotNull(s?.agentId, s?.webcallAgentId, kept?.agentId, kept?.webcallAgentId).filter { it.isNotBlank() }.toSet()
    }

    /** The appearance to draw with: this launch's session's, else the last one's. */
    internal val appearance: JSONObject? get() = session?.appearance ?: cachedSession?.appearance

    /**
     * The rules for booking calls — and for the calls Graine rings — from
     * this launch's session, else the last one kept on the device (a push
     * that woke the app), else the defaults: no booking, no hosted ringing.
     */
    val schedulingRules: GraineSchedulingRules get() = session?.schedulingRules ?: cachedSession?.rules ?: GraineSchedulingRules()

    /**
     * Whether this agent can be booked from the app now — what the SDK's own
     * "Book a call" follows, and what an app's own button should: Graine
     * rings this phone (`calls.hosted`, and `calls.platforms` empty or naming
     * Android), the agent lets users book, and the user is identified with
     * the trait the agent's Identity setting names (otherwise a booking is
     * refused with `identity_required`). Each agent answers for itself.
     *
     * False until this launch's session has arrived, since it names the trait
     * that identifies the user — so do not read it once at launch: read it
     * again in [GraineListener.onSessionReady] and after [identify].
     */
    val bookingAvailable: Boolean get() = Booking.available(schedulingRules, identifiedNow() == true)

    /** Why the booking sheet cannot book now, as its line; null when it can. Never "sign in" while the session that says so is still to come. */
    internal val bookingBlocked: String?
        get() = identifiedNow().let { who -> Booking.blocked(schedulingRules, who == true, identityKnown = who != null) }

    /**
     * Why this agent cannot be booked from the app now — the first part of
     * [bookingAvailable]'s rule that fails, as a word: `not_loaded` (its
     * settings have not loaded yet — this launch's session, which names the
     * trait that identifies the user, has not arrived, or could not be
     * loaded), `rings_not_set_up` (Graine does not ring this phone: the
     * workspace has no push credentials for this app's package name on
     * Android), `scheduling_off` (the agent
     * does not let users book), `not_identified` (nobody is identified with
     * the trait the agent's Identity setting names). Null when it can be
     * booked. For a button of your own that says why: `not_loaded` is "not
     * yet", never a final answer — read it again in
     * [GraineListener.onSessionReady] and after [identify].
     */
    val bookingUnavailableReason: String?
        get() = identifiedNow().let { who ->
            Booking.unavailableReason(schedulingRules, who == true, session != null || cachedSession != null, identityKnown = who != null)
        }

    /**
     * Whether the user is identified with the trait the agent's Identity
     * setting names: null while that cannot be told yet — identify() was given
     * someone, and this launch's session, which names the trait, has not
     * arrived (the one kept on the device does not say).
     */
    private fun identifiedNow(): Boolean? = when {
        session != null -> identity.value() != null
        identity.hasTraits() -> null
        else -> false
    }

    /**
     * The times the SDK's booking sheet would offer on the day [day] falls on,
     * in the phone's time zone — every 5 minutes from the soonest the agent's
     * rules allow ([GraineSchedulingRules.earliest], rounded up) to the
     * latest ([GraineSchedulingRules.latest]), oldest first — for a picker of
     * your own — and, when the agent has a calling window
     * ([GraineSchedulingRules.callingWindow]), only the times inside it, on
     * the phone's clock. Empty for a day outside the rules. Graine checks the
     * time again when it is booked, with what only it knows (the calls
     * already booked).
     */
    fun bookingSlots(day: java.util.Date): List<java.util.Date> =
        Booking.slots(schedulingRules, System.currentTimeMillis(), java.util.TimeZone.getDefault(), day.time).map { java.util.Date(it) }

    /**
     * The tokens to draw in `context` right now: the brand's fixed light or
     * dark, else whichever the phone is in (the context's own, so an activity
     * that forces night mode gets dark). `scheme` — "light", "dark" or "auto"
     * — is the host's own choice and wins, as the views' `scheme` does. Null
     * without a design. For an app drawing its own UI in the brand's design.
     */
    @JvmOverloads
    fun themeTokens(context: Context? = null, scheme: String? = null): ThemeTokens? =
        design?.pick(Ui.isDeviceDark(context ?: application), scheme)

    /**
     * Draw this design instead of the session's — a preview, a screenshot, a
     * test of how a design looks before the brand saves it. Null goes back to
     * the session's. Every SDK view redraws.
     */
    fun previewDesign(design: ResolvedDesign?) {
        designPreview = design
        main.post { loadFaces() }
        announceDesign()
    }

    /** A design family's font, if the app mapped one in [GraineConfig.fonts]; null means the system font. */
    internal fun typeface(family: String?): Typeface? = Design.fontFor(config.fonts, family)

    /**
     * The design's typefaces, fetched by the SDK itself (contract/DESIGN.md →
     * Fonts). Each face that arrives redraws every SDK view, exactly as a
     * design change does. Kept in the app's cache directory, by URL.
     */
    private val fontStore by lazy {
        FontStore(java.io.File(application.cacheDir, "graine-fonts"), config.debug) { announceDesign() }
    }

    /** The face the SDK loaded for a design family at a weight; null means the system font (for now, or for good). */
    internal fun loadedFace(family: String?, weight: Int): Typeface? = fontStore.face(family, weight)

    /** Fetch the faces the design being drawn uses — in light and in dark — except families the app bundles. Main thread. */
    private fun loadFaces() {
        if (!env.fonts) return
        val d = design ?: return
        fontStore.want(Fonts.facesForDesign(d, config.baseUrl).filter { typeface(it.family) == null })
    }

    /** Called on the main thread whenever what the views draw may have changed: a preview, the phone going dark. */
    internal fun onDesignChange(watch: () -> Unit): () -> Unit {
        designWatchers.add(watch); return { designWatchers.remove(watch) }
    }

    private fun announceDesign() {
        main.post { designWatchers.forEach { runCatching { it() } } }
    }

    // ── the session ─────────────────────────────────────────────────────────

    /** Why the last load of the session failed, as the refusal a request that needed it hands on; null once one succeeds. */
    @Volatile private var sessionFailure: GraineError? = null

    /**
     * [go] once this launch's session is here — it names the trait that
     * identifies the user, so who the user is is known only then — with who
     * the user is now. A session already here goes at once; one still loading
     * is waited for, bounded by its own timeouts. When it could not be loaded,
     * [failed] hears its own refusal on the main thread — `unavailable`,
     * `network`, `invalid_key`, `origin_refused`, the server's sentence kept —
     * never "nobody is identified": the app may well have identified someone.
     * The next call loads the session again.
     *
     * [forWhoAsked]: the request is for the user identified when it was made
     * (a memory, a booking, a transcript asked for them) — when the app
     * identified someone else (or no one) while the session was on its way,
     * [failed] hears IDENTITY_REQUIRED and nothing is asked: never an answer
     * about the next user, a booking in their name, or their memories
     * forgotten. The same user identified again is still them.
     */
    internal fun afterSession(failed: (GraineError) -> Unit, forWhoAsked: Boolean = false, go: (IdentityEnvelope) -> Unit) {
        val asked = identity.traitsNow()
        loadSession { s ->
            if (s == null) {
                val why = sessionRefusal()
                main.post { failed(why) }
                return@loadSession
            }
            val now = identityEnvelope()
            val wanted = if (forWhoAsked) identity.valueOf(asked) else null
            if (wanted != null && !identity.sameUser(wanted, now.value)) {
                val why = if (now.value == null) identityRequired() else GraineError(GraineErrorCode.IDENTITY_REQUIRED, SOMEONE_ELSE_IDENTIFIED)
                main.post { failed(why) }
                return@loadSession
            }
            go(now)
        }
    }

    /** Why this launch's session is not here: its last load's own refusal. */
    private fun sessionRefusal(): GraineError = sessionFailure
        ?: GraineError(GraineErrorCode.UNAVAILABLE, "The agent's settings could not be loaded. Try again in a moment.")

    /** IDENTITY_REQUIRED, in a sentence that names the trait this agent identifies users by. */
    internal fun identityRequired(): GraineError = GraineError(GraineErrorCode.IDENTITY_REQUIRED, identity.missingIdentityMessage())

    /** One line for the developer when identify() was given traits without the trait this agent identifies users by. */
    private fun warnIfTraitsLackField() {
        if (!identity.traitsLackField()) return
        val who = if (name == DEFAULT) "" else "Agent \"$name\": "
        android.util.Log.w(TAG, who + identity.missingIdentityMessage())
    }

    /** Fetch the agent's configuration once; later callers share the answer. */
    internal fun loadSession(done: (SessionConfig?) -> Unit) {
        session?.let { done(it); return }
        synchronized(sessionWaiters) {
            sessionWaiters.add(done)
            if (sessionLoading) return
            sessionLoading = true
        }
        io.execute {
            val result = runCatching {
                val raw = fetchSessionJson()
                // Kept for a cold start: the design a push-woken call screen draws, the ring's length.
                runCatching { sessionCache.save(config.baseUrl, config.publishableKey, raw) }
                raw to SessionFetch.parse(raw)
            }
            main.post {
                val s = result.getOrNull()?.second
                if (s != null) {
                    // Who the user is, as this agent decides: identify() may have come first, and resolves now —
                    // before the session is seen, so nothing reads a session whose trait is not known yet.
                    identity.onSession(s.identity)
                    val checks = runCatching { SecuritySettings.parse(result.getOrNull()?.first?.opt("security")) }.getOrDefault(SecuritySettings.NONE)
                    runCatching { letGoOfWhatTheKeptSettingsAsked(checks) }
                    sessionServed = result.getOrNull()?.first
                    session = s
                    sessionFailure = null
                    // Now the trait is known: who left since this agent last signed someone in, and a sign-out still
                    // owed from an earlier launch, go first.
                    settleSignIn()
                    sendOwedSignOut()
                    // What the agent asks of this app and its users: the app proven in the background when it asks (§2.1).
                    runCatching { proofs.app.onSession(config.publishableKey, checks) }
                    warnIfTraitsLackField()
                    // The trait that names the user goes only to Graine: out of the variables and the context's `user`.
                    variables.setIdentityField(identity.fieldOrDefault())
                    // The typefaces first: they take a round trip, and everything below draws.
                    loadFaces()
                    variables.setDashboardDefaults(s.variables)
                    // The dashboard's friction rules, under the app's own.
                    friction.configure(Friction.resolve(FrictionConfig.fromJson(s.friction), config.friction))
                    armStall()
                    announceVariables()
                    announceIdentity()
                    // The page guide, only while the dashboard turns it on for apps and this build allows it.
                    runCatching { guideSession(sessionServed?.opt("appGuide")) }
                    scheduleContext()
                    listeners.forEach { it.onSessionReady(s) }
                    // Graine rings this app's users itself: say where this install can be rung.
                    registerDevice()
                    val c = checkActions()
                    if (c.getValue("unhandled").isNotEmpty()) {
                        android.util.Log.w(TAG, "The agent declares actions this build does not implement: ${c["unhandled"]}. They will be refused mid-sentence.")
                    }
                } else {
                    val msg = result.exceptionOrNull()?.message ?: "Could not load the agent."
                    // What a request that needed the session hands on, before anyone waiting hears it.
                    sessionFailure = SessionFetch.refusal(result.exceptionOrNull())
                    android.util.Log.e(TAG, msg)
                    listeners.forEach { it.onError(msg) }
                }
                val waiting = synchronized(sessionWaiters) { sessionLoading = false; sessionWaiters.toList().also { sessionWaiters.clear() } }
                waiting.forEach { it(s) }
            }
        }
    }

    // ── what the engine page asks of this app (HostAsk.kt) ───────────────────

    /** The session as served, for the engine page inside this app; null when there is none. Main thread. */
    internal fun pageSession(done: (JSONObject?) -> Unit) = loadSession { s -> done(if (s != null) sessionServed else null) }

    /**
     * A ticket the engine page inside this app asked for (a vouch, or the call's
     * voice ticket), minted as THIS APP — no Origin, the app's declaration and
     * proofs, the user, the server token as a new connection waits for it —
     * through the one door, exactly as the chat's ticket ([Chat] fetchTicket).
     * `done` hears the `graine:ticket` answer on the main thread.
     */
    internal fun pageTicket(ask: HostAsk.Ask.Ticket, done: (JSONObject) -> Unit) {
        val body = HostAsk.ticketBody(config.publishableKey, ask, currentVariables(), identity.envelope())
        val url = "${config.baseUrl.trimEnd('/')}${EmbedRequest.TICKET_PATH}"
        val run: (() -> Unit) -> Unit = env.ticketIo ?: { work -> io.execute(work) }
        run {
            val twice = AskTwice(env.http)
            val reply = runCatching {
                EmbedRequest.send(url, body, tokens = clientTokens, newConnection = true) { json -> twice.post(url, json, tapped = true) }
            }.getOrNull()
            val answer = HostAsk.ticketAnswer(ask, reply)
            main.post { done(answer) }
        }
    }

    /**
     * The session's answer, as served — with the server token when tokens are in
     * play (CLIENT-TOKENS.md §2.3): a new connection, so it goes with a usable
     * token or waits at most 10 s for one; refused for the token, it asks for a
     * fresh one and is sent once more. On the background thread.
     */
    private fun fetchSessionJson(): JSONObject {
        val tokens = clientTokens
        val first = if (tokens.inPlay) tokens.forConnection() else null
        return try {
            sessionWith(first)
        } catch (e: SessionRefusedException) {
            if (ClientTokenRules.code(e.body.toString()) !in ClientTokenRules.REFRESHABLE) throw e
            val next = tokens.afterRefusal(first) ?: throw e
            sessionWith(next)
        }
    }

    /** One ask of the session route: the platform's with the token, or a test's own (which reads no token). */
    private fun sessionWith(token: String?): JSONObject {
        env.fetchSessionWithToken?.let { return it(config.baseUrl, config.publishableKey, token) }
        return if (env.fetchSession === PlatformSessionFetch) SessionFetch.fetchJson(config.baseUrl, config.publishableKey, token)
        else env.fetchSession(config.baseUrl, config.publishableKey)
    }

    // ── hosted ringing: where this install can be rung ──────────────────────

    /** A registration in flight, so two triggers in one moment send it once. */
    @Volatile private var registering: String? = null

    /** Moves on with every sign-out of this install: what a registration sent before one is answered after it is not kept. */
    @Volatile private var registrations = 0

    /**
     * The user whose registration of this install went out without their
     * identity token, to an agent that checks its users — which registers the
     * install alone, without its link to them, so they are not rung here —
     * until a token for that same user arrives ([registerAgainWithToken]).
     * Null otherwise; another user, or nobody, clears it. Main thread.
     */
    @Volatile private var registeredWithoutToken: String? = null

    /**
     * Register this install's push token with Graine, when the workspace has
     * Graine ring its users (`calls.hosted`) and a token reached the SDK (from
     * Firebase by itself, or [GraineCalls.onNewToken]): on every new token ([force]), whenever what
     * it says changes (another user, a new zone, a new app version), and
     * otherwise at most once a day ([DeviceRegistration]). Best effort: the
     * next launch tries again. Every agent registers the one install with its
     * own key, so each agent's workspace can ring it. Like a conversation, a
     * registration for a user identified without their identity token waits
     * for the app's refresher, at most 10 seconds (EmbedRequest.kt); one that
     * went out without the token is made again once it arrives.
     */
    internal fun registerDevice(force: Boolean = false) {
        // A sign-out on its way goes first: landing after this registration, a whole-install one would unlink the user
        // it registers. It registers again once answered (signOutAnswered).
        if (signingOut) return
        val token = runCatching { device.pushToken }.getOrNull() ?: return
        loadSession { s ->
            if (s?.schedulingRules?.ringsAndroid != true || signingOut) return@loadSession
            val who = identity.envelope()
            val version = appVersion()
            val fp = DeviceRegistration.fingerprint(token, application.packageName, version, GraineVersion.NAME, who)
            if (fp == registering) return@loadSession
            // This agent's own record; the default agent's is where one agent's was kept before agents had names.
            val last = runCatching { device.lastRegistration(owner) ?: if (name == DEFAULT) device.lastRegistration() else null }.getOrNull()
            if (!force && !DeviceRegistration.due(last, fp, System.currentTimeMillis())) return@loadSession
            registering = fp
            val made = registrations
            val body = DeviceRegistration.body(token, application.packageName, version, GraineVersion.NAME, who)
            request(EmbedApi.DEVICES, body) { r ->
                // Signed out since: the link it made has gone, and whoever is signed in now registers for themselves.
                if (made != registrations) return@request
                registering = null
                when (r) {
                    is EmbedReply.Ok -> {
                        runCatching { device.registered(fp, System.currentTimeMillis(), owner) }
                        if (DeviceRegistration.reason(r.body) == GraineErrorCode.DEVICE_LIMIT.wire) {
                            android.util.Log.w(TAG, "This user is already on as many devices as the agent allows: this one is registered, but not rung for them.")
                        }
                        registeredFor(who.value, body)
                    }
                    is EmbedReply.Failed ->
                        android.util.Log.w(TAG, "This device could not be registered for calls (${r.error.code}); it is tried again later.")
                }
            }
        }
    }

    /**
     * A registration for user [value] was taken. When it went out without
     * their identity token — [body] as the one door sent it, which puts the
     * token inside its identity when it has one (EmbedRequest.kt) — to an agent
     * that checks its users, it is made again once a token for that same user
     * arrives: at once, if one already has. A previous user's registration,
     * answered late, changes nothing. Main thread.
     */
    private fun registeredFor(value: String?, body: JSONObject) {
        if (value == null || !stillIdentified(value)) return
        val sentToken = body.optJSONObject("identity")?.has("token") == true
        val checksUsers = runCatching { proofs.app.security(config.publishableKey)?.checksUsers }.getOrNull() == true
        registeredWithoutToken = if (!sentToken && checksUsers) value else null
        registerAgainWithToken()
    }

    /**
     * The registration that went out without the identity token is made
     * again — once — when it was the user identified now, and a token is held
     * for them now. Never for a user who has left. Main thread.
     */
    private fun registerAgainWithToken() {
        val value = registeredWithoutToken ?: return
        if (!stillIdentified(value)) {
            registeredWithoutToken = null
            return
        }
        if (identityProofFor(identity.value())?.token == null) return
        registeredWithoutToken = null
        registerDevice(force = true)
    }

    /** A new push token (the SDK's messaging service, the app's, or the one read at start): kept, and registered when Graine rings this app. */
    internal fun pushTokenChanged(token: String) {
        runCatching { device.pushToken = token }
        registerDevice(force = true)
    }

    /** The build being run, for the call record and the device registry: the app's own word, else its version name. */
    internal fun appVersion(): String? = config.appVersion ?: runCatching {
        application.packageManager.getPackageInfo(application.packageName, 0).versionName
    }.getOrNull()

    // ── scheduled calls ─────────────────────────────────────────────────────

    /**
     * Book a call from the agent for the signed-in user (or, with nobody
     * signed in, this install) at [at] — "call me tomorrow at 6". The agent
     * must allow it (Calls & scheduling → users may book), and the time must
     * fall inside its calling hours and limits; [done] hears the booked call,
     * or why not (`scheduling_off`, `too_soon`, `too_far`, `outside_window`,
     * `too_many_pending`…). [reason] is kept with the call for the agent, never
     * put in the push that rings it. It waits for the agent's settings first —
     * its rules, and the trait that names the user, come with them — and when
     * they could not be loaded, [done] hears why (`unavailable`, `network`…),
     * not a rule that was never read; `identity_required` when someone else
     * was identified while they loaded — a call is never booked for a user
     * who did not ask for it.
     */
    @JvmOverloads
    fun scheduleCall(at: java.util.Date, reason: String? = null, done: GraineCallback<GraineScheduledCall>? = null) {
        val atMs = at.time
        afterSession({ e -> done?.onResult(null, e) }, forWhoAsked = true) { who ->
            // The agent's own rules first, before any booking request: scheduling_off, too_soon, too_far.
            Scheduling.check(atMs, System.currentTimeMillis(), schedulingRules)?.let { e -> done?.onResult(null, e); return@afterSession }
            request(EmbedApi.SCHEDULE, Scheduling.scheduleBody(atMs, reason, who, variables = currentVariables())) { r ->
                when (r) {
                    is EmbedReply.Ok -> {
                        // The chat's Upcoming calls card shows it at once.
                        if (chatLazy.isInitialized()) chat.refreshUpcomingCalls()
                        val call = Scheduling.scheduled(r.body)
                        if (call != null) done?.onResult(call, null)
                        else done?.onResult(null, GraineError(GraineErrorCode.UNAVAILABLE, "The booking was accepted but not described."))
                    }
                    is EmbedReply.Failed -> done?.onResult(null, r.error)
                }
            }
        }
    }

    /**
     * The calls booked for the signed-in user (or this install) that are
     * still to come, soonest first. Waits for the agent's settings (they name
     * the trait that identifies the user, so the list is the user's, not only
     * this install's); when they could not be loaded, [done] hears why.
     * Always the calls of whoever is signed in when [done] is called: when the
     * user changed while the list was on its way, it is asked for again.
     */
    fun scheduledCalls(done: GraineCallback<List<GraineScheduledCall>>): Unit = listScheduled(LIST_ASKED_AGAIN, done)

    /** [scheduledCalls], asked again at most [again] times because the user it was asked for has left: their calls are never the next user's to see. */
    private fun listScheduled(again: Int, done: GraineCallback<List<GraineScheduledCall>>): Unit = afterSession({ e -> done.onResult(null, e) }) { who ->
        request(EmbedApi.LIST, who.who(JSONObject())) { r ->
            when {
                !stillIdentified(who.value) ->
                    if (again > 0) listScheduled(again - 1, done)
                    else done.onResult(null, GraineError(GraineErrorCode.IDENTITY_REQUIRED, SOMEONE_ELSE_IDENTIFIED))
                r is EmbedReply.Ok -> done.onResult(Scheduling.list(r.body), null)
                r is EmbedReply.Failed -> done.onResult(null, r.error)
            }
        }
    }

    /**
     * Show the SDK's booking sheet over [activity] — a sheet up from the
     * bottom on a phone, a centred panel on a tablet — in the agent's design:
     * the day, the time (the platform's time picker), the phone's time zone,
     * "What's it about? (optional)" (which [reason] fills) and Book call.
     * [done] hears the booked call once the sheet closes, or null when the
     * user closed it without booking. A refusal stays in the sheet as one line.
     *
     * Check [bookingAvailable] before offering it: an agent that cannot be
     * booked now opens a sheet that says why and books nothing. One sheet at a
     * time. Main thread, or any: it is shown on the main thread.
     */
    @JvmOverloads
    fun presentBooking(activity: Activity, reason: String? = null, done: GraineCallback<GraineScheduledCall?>) {
        main.post {
            if (activity.isFinishing || activity.isDestroyed || bookingSheet?.isShowing == true) {
                done.onResult(null, null)
                return@post
            }
            // Not loaded yet is not "cannot be booked": the sheet asks for the session again and redraws when it arrives.
            bookingUnavailableReason?.takeIf { it != Booking.NOT_LOADED }?.let { why ->
                android.util.Log.w(TAG, "The booking sheet opened while this agent cannot be booked ($why); it says why. Check bookingAvailable before offering it.")
            }
            val sheet = GraineBookingDialog(activity, this, reason, GraineCallback { call, error ->
                bookingSheet = null
                done.onResult(call, error)
            })
            bookingSheet = sheet
            sheet.show()
        }
    }

    /** The booking sheet on screen, so a second tap does not stack another. Main thread. */
    private var bookingSheet: GraineBookingDialog? = null

    /**
     * Cancel a booked call — only one booked for this user or install. [done]
     * hears the call's status afterwards (cancelled). Waits for the agent's
     * settings, as [scheduledCalls] does.
     */
    @JvmOverloads
    fun cancelScheduledCall(id: String, done: GraineCallback<GraineCallStatus>? = null) {
        if (id.isBlank()) { main.post { done?.onResult(null, GraineError(GraineErrorCode.INVALID_REQUEST, "No call id.")) }; return }
        afterSession({ e -> done?.onResult(null, e) }) { who -> cancelBooked(id, who, done) }
    }

    private fun cancelBooked(id: String, who: IdentityEnvelope, done: GraineCallback<GraineCallStatus>?) {
        request(EmbedApi.CANCEL, who.who(JSONObject()).put("callId", id)) { r ->
            when (r) {
                is EmbedReply.Ok -> done?.onResult(Scheduling.cancelled(r.body), null)
                is EmbedReply.Failed -> done?.onResult(null, r.error)
            }
        }
    }

    // ── workflows the app starts (0.14.4) ───────────────────────────────────

    /**
     * Start one of your outreach workflows for the user this app signed in —
     * a welcome call after sign-up, a follow-up after an order — with no
     * server of your own. The workflow must have "Your app can start this" on
     * (its Connect tab); [workflow] is its exact name or its id (`owf_…`).
     *
     * The run is for the identified user — [identify] with the agent's
     * identity trait first — never for anyone [data] names. [data]: the
     * contact fields the workflow allows — text (200 characters), numbers,
     * yes/no; at most 12, the first 12 in the map's order. Anything else is
     * left out, never refused.
     *
     * [idempotencyKey]: two calls with the same key start one run. Without
     * one the SDK makes one for the call, and asks once more with it when a
     * request got no answer.
     *
     * [done] hears the run — `alreadyRunning` when the user already had one
     * of this workflow under way (that run, never a second) — or why not:
     * `invalid_request` (no workflow, a key that is not one) and
     * `identity_required` (nobody identified, or someone else identified
     * while the agent's settings loaded: nothing is asked) from the device; `not_allowed`, `not_verified`, `rate_limited`
     * ([GraineError.retryAfterSeconds]), `unavailable`, `invalid_request` (a
     * field the workflow needs that your app may not send) from Graine;
     * `network` when no answer came twice; the session's own refusal when it
     * could not be loaded. On the main thread.
     */
    @JvmOverloads
    fun startWorkflow(
        workflow: String,
        data: Map<String, Any?> = emptyMap(),
        idempotencyKey: String? = null,
        done: GraineCallback<GraineWorkflowRun>? = null,
    ) {
        val name = Workflows.name(workflow)
        if (name == null) {
            main.post { done?.onResult(null, GraineError(GraineErrorCode.INVALID_REQUEST, Workflows.NAME_MESSAGE)) }
            return
        }
        if (idempotencyKey != null && !Workflows.isIdempotencyKey(idempotencyKey)) {
            main.post { done?.onResult(null, GraineError(GraineErrorCode.INVALID_REQUEST, Workflows.KEY_MESSAGE)) }
            return
        }
        val key = idempotencyKey ?: Workflows.newKey()
        // Read once, now: a map the app changes afterwards changes nothing that is sent.
        val fields = Workflows.data(data)
        // For the user identified when it was asked: one replaced while the session loaded never has a run started for them.
        afterSession({ e -> done?.onResult(null, e) }, forWhoAsked = true) { env ->
            if (env.value == null) {
                val why = identityRequired()
                main.post { done?.onResult(null, why) }
                return@afterSession
            }
            val body = env.who(JSONObject()).put("workflow", name).put("data", fields).put("idempotencyKey", key)
            askToStart(body, retried = false, done = done)
        }
    }

    private fun askToStart(body: JSONObject, retried: Boolean, done: GraineCallback<GraineWorkflowRun>?) {
        request(EmbedApi.START_WORKFLOW, body) { r ->
            when (r) {
                is EmbedReply.Ok -> {
                    val run = Workflows.run(r.body)
                    if (run != null) done?.onResult(run, null)
                    else done?.onResult(null, GraineError(GraineErrorCode.Unknown("unreadable_answer"), "The workflow was started, but its run id did not come back."))
                }
                // No answer: the start may have been made or not. The same key again is answered with
                // the run it made, or makes it now — never two. A refusal is Graine's answer: never asked again.
                is EmbedReply.Failed ->
                    if (!retried && r.error.code == GraineErrorCode.NETWORK) main.postDelayed({ askToStart(body, true, done) }, Workflows.RETRY_MS)
                    else done?.onResult(null, r.error)
            }
        }
    }

    /**
     * One request to Graine, off the main thread; [done] on the main thread.
     * With [retries], a request that got no answer is tried again after each
     * wait — never one the server refused.
     */
    internal fun request(path: String, body: JSONObject, retries: List<Long> = emptyList(), pinned: Pinned? = null, done: (EmbedReply) -> Unit) {
        io.execute {
            val reply = if (pinned != null) api.postPinned(path, body, pinned.token) else api.post(path, body)
            val failed = reply as? EmbedReply.Failed
            if (failed != null && retries.isNotEmpty() && HostedOutcomes.retryable(failed)) {
                // A rate limit's Retry-After is honoured: never sooner than the server asked.
                val wait = maxOf(retries.first(), failed.retryAfterMs ?: 0L)
                main.postDelayed({ request(path, body, retries.drop(1), pinned, done) }, wait)
                return@execute
            }
            main.post { done(reply) }
        }
    }

    // ── the app's lifecycle ─────────────────────────────────────────────────

    /**
     * The app's activities that are up: started, not stopped. A set, not a
     * count: an agent is often made while a screen is already up — a second
     * agent when its feature is reached, a first one from Compose — and never
     * hears that screen start. One short for good, a count read the next screen
     * to open (the app's own, the call screen, the chat screen) as the app
     * leaving, and hung the agent's chat up in front of the customer. Such a
     * screen is taken in by whatever is heard of it first: resumed, or paused.
     */
    private val up: MutableSet<Activity> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())
    internal var foreground = true
        private set

    private fun cameUp(a: Activity) {
        up.add(a)
        if (!foreground) { foreground = true; foregroundWatchers.forEach { it(true) } }
    }
    internal val foregroundWatchers = CopyOnWriteArraySet<(Boolean) -> Unit>()

    /** Bars to tell when the full-screen chat one of them opened ([GraineChatActivity]) was closed. */
    internal val chatScreenWatchers = CopyOnWriteArraySet<() -> Unit>()

    internal fun chatScreenClosed() {
        chatScreenWatchers.forEach { it() }
    }

    /** Bars to tell when that full-screen chat asked for a call (its microphone or call button): the bar places it as its own switch does. */
    internal val chatScreenCallWatchers = CopyOnWriteArraySet<() -> Unit>()

    internal fun chatScreenCall() {
        chatScreenCallWatchers.forEach { it() }
    }

    private var nightMode = runCatching { application.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }.getOrDefault(0)

    private fun watchLifecycle() {
        // Light and dark are picked again when the phone switches, for views whose activity is not recreated.
        application.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(c: Configuration) {
                val night = c.uiMode and Configuration.UI_MODE_NIGHT_MASK
                if (night != nightMode) { nightMode = night; announceDesign() }
            }
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {}
        })
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) = cameUp(a)
            override fun onActivityStopped(a: Activity) {
                up.remove(a)
                if (up.isEmpty() && foreground) { foreground = false; foregroundWatchers.forEach { it(false) } }
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            // The engine goes where the customer goes; a call carries on across activities.
            override fun onActivityResumed(a: Activity) {
                cameUp(a)
                if (voiceLazy.isInitialized()) voice.follow(a)
                // The app's own screens: the SDK's call and chat screens are not what the customer is doing in the app.
                if (config.captureTaps && a !is GraineCallActivity && a !is GraineChatActivity) runCatching { TapCapture.install(a) { name -> tap(name) } }
                // Which screen the person is on, for the page guide (held weakly; nothing more).
                GuideScreens.resumed(a)
            }
            override fun onActivityPaused(a: Activity) {
                cameUp(a)
                GuideScreens.paused(a)
            }
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {
                if (voiceLazy.isInitialized()) voice.release(a)
                GuideScreens.destroyed(a)
            }
        })
    }

    companion object {
        internal const val TAG = "Graine"

        /** IDENTITY_REQUIRED's sentence for a request whose user was replaced while the session loaded. The same words as the iOS SDK's. */
        internal const val SOMEONE_ELSE_IDENTIFIED = "Someone else was identified while the agent's settings were loading, so nothing was asked " +
            "for the customer identified before. Ask again for the customer identified now."

        /** The waits before an owed sign-out is sent again while the app runs, each after a try nobody answered. */
        private val OWED_AGAIN_MS = listOf(30_000L, 120_000L, 600_000L, 1_800_000L)

        /** How often a list of booked calls is asked for again because the user changed while it was on its way. */
        private const val LIST_ASKED_AGAIN = 3

        /** The name of the agent init() makes when it is given none, and get() returns. */
        const val DEFAULT = "default"

        /**
         * Make the agent [name] — the default one unless named. Call once per
         * agent, in Application.onCreate; a second call with the same name
         * returns the agent already made, unchanged.
         */
        @JvmStatic
        @JvmOverloads
        fun init(application: Application, config: GraineConfig, name: String = DEFAULT): GraineInApp =
            make(application, config, name) { AgentEnv() }

        /** init(), on what [env] makes: Android's own in an app, fakes in a test. */
        internal fun make(application: Application, config: GraineConfig, name: String, env: () -> AgentEnv): GraineInApp {
            val (g, made) = AppShared.agent(name) { key -> GraineInApp(application, config, key, env()) }
            if (made) g.started()
            return g
        }

        /** The agent init() made under [name] — the default one unless named. Throws if there is none. */
        @JvmStatic
        @JvmOverloads
        fun get(name: String = DEFAULT): GraineInApp = AppShared.find(name) ?: error(
            if (AppShared.key(name) == DEFAULT) "GraineInApp.init(application, config) has not been called"
            else "No agent is named \"${name.trim()}\": GraineInApp.init(application, config, name = \"${name.trim()}\") first",
        )

        /** The agent init() made under [name], or null. */
        @JvmStatic
        fun find(name: String): GraineInApp? = AppShared.find(name)

        /** Every agent init() made, by name, in the order they were made. */
        @JvmStatic
        val all: Map<String, GraineInApp> get() = AppShared.named()

        /** The default agent, else the first one made, or null before init() — for the SDK's own service, receiver and screens. */
        internal fun peek(): GraineInApp? = AppShared.primary()

        /** The agent a view draws when the app names none: the default, else the first one made. Throws before init(). */
        internal fun primary(): GraineInApp = AppShared.primary() ?: error("GraineInApp.init(application, config) has not been called")

        /** Every agent, [g] among them: a change made on one reaches all of them. */
        private fun agentsWith(g: GraineInApp): List<GraineInApp> = AppShared.all().let { if (g in it) it else it + g }

        /** A native call takes the line: every agent's web view call ends first. */
        internal fun endWebViewCalls() = AppShared.all().forEach { it.endWebViewCall() }

        /** Some agent's web view call still holds the phone's audio (GraineVoice.holdsAudio): a native call's audio waits for it. */
        internal fun webViewCallHoldsAudio(): Boolean = AppShared.all().any { it.voiceLazy.isInitialized() && it.voice.holdsAudio }

        /** FCM's new token: kept, and registered by every agent with its own key, so each agent's workspace can ring this install. */
        internal fun tokenChanged(token: String) = AppShared.all().forEach { it.pushTokenChanged(token) }

        /** The SDK's log lines go to logcat from now on: the first agent, or the call engine, was made. */
        internal fun logToLogcat() {
            if (CallLog.sink == null) CallLog.sink = { message, t -> if (t != null) Log.e(TAG, message, t) else Log.d(TAG, message) }
        }

        /** A native call took the line (it holds every chat) or let go of it (each chat the customer is in comes back). */
        internal fun nativeCallChanged(live: Boolean) = AppShared.all().forEach { g ->
            if (g.chatLazy.isInitialized()) g.chat.nativeCall(live)
            // A native call is a conversation too: the page guide's snapshot follows the screen while it is on.
            g.guideRuntime?.let { r -> g.main.post { r.conversationChanged() } }
        }

        /**
         * THE CALLS HOST'S TOKEN (CLIENT-TOKENS.md §2.4): React Native's or
         * Flutter's own token manager pushed its newest (null: none). Every agent
         * sends it from now on — and every agent made later — except one the app
         * configured with a provider of its own, which keeps its own tokens.
         */
        internal fun pushClientToken(token: String?) {
            AppShared.pushedToken = AppShared.Pushed(token)
            AppShared.all().forEach { it.clientTokens.push(token) }
        }

        /**
         * How a calls host asks its JavaScript or Dart manager for a token — its
         * `needClientToken` event — when one of an agent's requests was refused
         * for its token: every agent, and every agent made later. Any thread.
         */
        internal fun askHostForTokens(ask: (() -> Unit)?) {
            AppShared.tokenAsk = ask
            AppShared.all().forEach { it.clientTokens.onNeed = ask }
        }
    }

    /** Just made: who the user already is, as the other agents know it; the app's lifecycle; the session; the push token. */
    private fun started() {
        AppShared.traits?.let { t ->
            variables.setIdentity(t)
            // The choice is the user's it was made for: before a session names the trait, a switch could not be seen.
            identity.set(t, AppShared.memory, madeFor = AppShared.memoryFor)
        }
        // The SDK's log follows the agents: any one of them in debug turns it on — for a chat too, in an app that never calls.
        logToLogcat()
        if (config.debug) CallLog.enabled = true
        watchLifecycle()
        // Back in the foreground: the next call's grant is checked — nothing is sent while it holds (RtcDirect.kt).
        foregroundWatchers.add { inFront -> if (inFront) warmCalls(identityEnvelope()) }
        // And a sign-out that never got through goes now, not only at the next launch.
        foregroundWatchers.add { inFront -> if (inFront) { owedTries = 0; signOutStillOwed() } }
        // This app's proofs: this agent's key, the pass kept for it read back, and renewed when the app comes back.
        val p = proofs
        p.app.register(config.publishableKey, config.baseUrl, env.http)
        foregroundWatchers.add { inFront -> if (inFront) p.app.foreground() }
        // Server tokens: a calls host's, when it bridges one; then the first token is asked for, before the session —
        // a new connection, which waits for it. Nothing is asked while the app is in the background.
        AppShared.tokenAsk?.let { clientTokens.onNeed = it }
        AppShared.pushedToken?.let { clientTokens.push(it.token) }
        clientTokens.start()
        foregroundWatchers.add { inFront -> clientTokens.setForeground(inFront) }
        loadSession { }
        // With Firebase in the app, this install's push token reaches the SDK by itself — once a process.
        FirebasePush.start(application, config.debug)
    }
}

/**
 * The session route refused: its status and body, with the sentence the app
 * has always been told (the message, as before). An IllegalStateException, as
 * the refusal always was.
 */
internal class SessionRefusedException(val status: Int, val body: JSONObject, message: String) : IllegalStateException(message)

/**
 * `POST {baseUrl}/api/embed/session` — the agent's configuration, as every
 * Graine SDK reads it. Plain JVM (HttpURLConnection, org.json), so the live
 * end-to-end test reads it exactly as the app does.
 */
internal object SessionFetch {
    fun fetch(baseUrl: String, publishableKey: String): SessionConfig = parse(fetchJson(baseUrl, publishableKey))

    /**
     * Why the session could not be loaded, as the refusal a request that
     * needed it hands the app: the route's own code — or its status read as
     * every request's is ([EmbedApi.errorFor]), Graine's `reason` with it —
     * with the sentence the app was told; [GraineErrorCode.NETWORK] when no
     * answer came back.
     */
    fun refusal(e: Throwable?): GraineError = when (e) {
        is SessionRefusedException -> EmbedApi.errorFor(e.status, e.body).copy(message = e.message ?: "Could not load the agent.")
        is java.io.IOException -> GraineError(GraineErrorCode.NETWORK, "Graine could not be reached. Check the connection and try again.")
        else -> GraineError(GraineErrorCode.UNAVAILABLE, e?.message?.takeIf { it.isNotBlank() } ?: "Could not load the agent.")
    }

    /**
     * The session's request: the key, and the server token when one is given —
     * and, added by the one door every request goes through, the app's declaration.
     */
    fun body(publishableKey: String, clientToken: String? = null): JSONObject =
        JSONObject().put("publishableKey", publishableKey).also { b -> clientToken?.let { b.put(ClientTokenRules.FIELD, it) } }

    /**
     * The session's answer as served, for [parse] and for the copy kept on the
     * device. [clientToken]: the server token the request carries
     * (CLIENT-TOKENS.md §2.2 — the agent waits for it and asks again when it is
     * refused); null sends none. [post] sends it: the platform's HTTP.
     */
    @JvmOverloads
    fun fetchJson(
        baseUrl: String,
        publishableKey: String,
        clientToken: String? = null,
        post: (url: String, json: String) -> HttpReply = ::postSession,
    ): JSONObject {
        val url = "${baseUrl.trimEnd('/')}/api/embed/session"
        // Through the one door: the app's declaration (EmbedRequest.kt).
        val reply = EmbedRequest.send(url, body(publishableKey, clientToken)) { json -> post(url, json) }
        val code = reply.code
        val data = runCatching { JSONObject(reply.body) }.getOrElse { JSONObject() }
        // Refused for the server token or the publishable key: Graine's own sentence, never the allowed-domains one.
        ClientTokenRules.refusal(code, reply.body)?.let { throw SessionRefusedException(code, data, it.message) }
        when {
            code in 200..299 -> Unit
            code == 403 && data.optString("code") == GraineErrorCode.APP_NOT_ALLOWED.wire ->
                throw SessionRefusedException(code, data,
                    "This agent accepts only the apps listed under its Your apps settings, and this app is not one of them. " +
                        "(server said: ${data.optString("error", "app not allowed")})")
            code == 403 -> throw SessionRefusedException(code, data,
                "This agent does not accept connections from a mobile app yet. Add \"app://\" to its " +
                    "Allowed domains in the dashboard, under Embed & Widgets. (server said: ${data.optString("error", "forbidden")})")
            code == 401 -> throw SessionRefusedException(code, data, "Publishable key was rejected. Check it against Embed & Widgets in the dashboard.")
            else -> throw SessionRefusedException(code, data, data.optString("error").ifEmpty { "Embed rejected ($code)" })
        }
        return data
    }

    /** The session's POST: no Origin header, the session's own timeouts. Throws on a network error. */
    private fun postSession(url: String, json: String): HttpReply = Connections.shared.send("POST", url, json, 10_000, 15_000)

    /** The agent's default variables, as the session served them or the device kept them. */
    fun variables(raw: Any?): Map<String, Any?> {
        val o = raw as? JSONObject ?: return emptyMap()
        return LinkedHashMap<String, Any?>().apply { o.keys().forEach { k -> put(k, o.opt(k)) } }
    }

    fun parse(data: JSONObject): SessionConfig {
        val agentId = data.optString("agentId")
        val declared = mutableSetOf<String>()
        data.optJSONArray("appActions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val n = a.optString("tool_name").ifEmpty { a.optString("toolName") }.ifEmpty { a.optString("name") }
                if (n.isNotEmpty()) declared.add(n)
            }
        }
        return SessionConfig(
            agentId = agentId,
            webcallAgentId = data.optString("webcallAgentId").ifEmpty { agentId },
            appearance = data.optJSONObject("appearance") ?: JSONObject(),
            variables = variables(data.opt("variables")),
            pageVersion = data.optString("pageVersion").ifEmpty { null },
            declaredActions = declared,
            friction = data.opt("friction") as? JSONObject,
            design = ResolvedDesign.parse(data.opt("design")),
            wsHost = data.optString("wsHost").takeIf { it.startsWith("wss://") || it.startsWith("ws://") },
            identity = IdentityRules.parse(data.opt("identity")),
            memoryEnabled = (data.opt("memory") as? JSONObject)?.opt("enabled") as? Boolean,
            schedulingRules = GraineSchedulingRules.parse(data.opt("calls")),
        )
    }
}

/**
 * THE LAST SESSION, KEPT ON THE DEVICE — what a push that wakes a closed app
 * needs before this launch's session has been fetched: the design (the call
 * screen is drawn in it), the appearance's accent, heading and logo, the calls
 * block (how long Graine's ring rings), the agent's ids (which agent a ring is
 * for), and what makes a conversation that starts on it the user's
 * ([GraineInApp.standIn]): the trait that names them, the agent's default
 * variables, and what it checks. Nothing secret, and nothing about a user: what
 * the session serves anyone holding the publishable key. Kept per key and base
 * URL — each agent of an app in a slot of its own — so a build pointed at
 * another agent never draws the last one's look.
 */
internal class SessionCache(private val slotRead: (slot: String) -> String?, private val slotWrite: (slot: String, text: String) -> Unit) {
    constructor(context: Context) : this(
        slotRead = { slot -> context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(slot, null) },
        slotWrite = { slot, text -> context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(slot, text).apply() },
    )

    /** One place for every agent: the owner check alone keeps them apart. */
    constructor(read: () -> String?, write: (String) -> Unit) : this(slotRead = { _ -> read() }, slotWrite = { _, text -> write(text) })

    /** What was kept: the design, the appearance's look, the calls block, the agent's ids, and who its users are to it. */
    class Kept(
        val design: ResolvedDesign?,
        val appearance: JSONObject?,
        val rules: GraineSchedulingRules,
        val agentId: String? = null,
        val webcallAgentId: String? = null,
        /** Where the agent's socket lives — what lets a call start on the kept session (GraineCalls). */
        val wsHost: String? = null,
        /** The trait that names the user; null when an SDK before 0.15.9 kept it, which did not say. */
        val identity: SessionIdentity? = null,
        /** The agent's default variables, as the dashboard had them. */
        val variables: Map<String, Any?> = emptyMap(),
        /** What the agent checks of the app and its users. */
        val security: SecuritySettings = SecuritySettings.NONE,
    )

    fun save(baseUrl: String, publishableKey: String, session: JSONObject) {
        val who = owner(baseUrl, publishableKey)
        val o = JSONObject().put("owner", who)
        session.opt("design")?.takeIf { it is JSONObject }?.let { o.put("design", it) }
        (session.opt("appearance") as? JSONObject)?.let { a ->
            val look = JSONObject()
            for (k in APPEARANCE_KEYS) if (a.has(k)) look.put(k, a.opt(k))
            o.put("appearance", look)
        }
        (session.opt("calls") as? JSONObject)?.let { o.put("calls", it) }
        // Always: a server that names no trait means the default one, where an older SDK's copy does not say.
        o.put("identity", session.opt("identity") as? JSONObject ?: JSONObject())
        for (k in listOf("variables", "security")) (session.opt(k) as? JSONObject)?.let { o.put(k, it) }
        for (k in listOf("agentId", "webcallAgentId", "wsHost")) (session.opt(k) as? String)?.takeIf { it.isNotBlank() }?.let { o.put(k, it) }
        slotWrite(SLOT + "." + who, o.toString())
    }

    fun load(baseUrl: String, publishableKey: String): Kept? {
        val who = owner(baseUrl, publishableKey)
        // This agent's slot; before agents had slots, the one agent's session was kept under the plain key.
        val o = listOf(SLOT + "." + who, SLOT).firstNotNullOfOrNull { slot ->
            runCatching { slotRead(slot)?.let { JSONObject(it) } }.getOrNull()?.takeIf { it.optString("owner") == who }
        } ?: return null
        return Kept(
            ResolvedDesign.parse(o.opt("design")),
            o.opt("appearance") as? JSONObject,
            GraineSchedulingRules.parse(o.opt("calls")),
            o.optString("agentId").ifBlank { null },
            o.optString("webcallAgentId").ifBlank { null },
            o.optString("wsHost").ifBlank { null },
            IdentityRules.parse(o.opt("identity")),
            SessionFetch.variables(o.opt("variables")),
            SecuritySettings.parse(o.opt("security")),
        )
    }

    companion object {
        private const val PREFS = "ai.graine.inapp.session"
        private const val SLOT = "last"
        /** The appearance a call screen draws from; the rest of it is not needed before the session arrives. */
        private val APPEARANCE_KEYS = listOf("accent", "title", "logo", "logoPlate", "theme", "radius")

        /** A key and base URL as one fingerprint: what an agent's slots on the device are kept under. */
        fun owner(baseUrl: String, publishableKey: String): String = IdentityRules.fingerprint(baseUrl.trimEnd('/') + "\n" + publishableKey)
    }
}
