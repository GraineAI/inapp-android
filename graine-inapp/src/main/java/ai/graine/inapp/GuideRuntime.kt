package ai.graine.inapp

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.AbsListView
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/*
 * THE PAGE GUIDE, ON THIS AGENT (contract page-guide/1 §10). Comes on only
 * when the agent's session carries `appGuide` and this build allows it
 * (GraineConfig.pageGuide): then the guide's actions are registered over the
 * app's of the same names, the snapshot of what is marked rides the context
 * frame as `page`, and what the guide does is shown (GuideStage). Off, nothing of
 * this runs: no action, no `page`, nothing drawn.
 */
internal class GuideRuntime(private val graine: GraineInApp) : GuideHost {
    @Volatile override var session: AppGuideSession? = null
        private set
    private val engine = GuideEngine(this)
    private var stage: GuideStage? = null
    override val buddy: GuideBuddy get() = stageNow()

    /** The snapshot the frame carries (§10.3), as last made on the main thread; read from any thread. */
    @Volatile private var page: JSONObject? = null
    private var pageText: String? = null
    /** It says something no frame has carried yet. Main thread. */
    private var pageUnsent = false
    private var unwatchMarks: (() -> Unit)? = null
    private var polling = false
    private val poll = Runnable { pollPage() }
    private val marksChanged = Runnable { refreshPage(notify = true) }

    /** The guide folded a chat away (§10.4) and holds its connection. */
    private var folded = false
    /** The person brought it back during this answer: it stays until they say something new. */
    private var keptOpen = false
    /** The app's own chat was asked to step aside during this answer. */
    private var hookCalled = false
    private val listener = object : GraineListener {
        override fun onChatMessage(role: Role, text: String, live: Boolean) { if (role == Role.CUSTOMER && !live) saidSomethingNew() }
        override fun onCaption(role: Role, text: String, live: Boolean) { if (role == Role.CUSTOMER && !live) saidSomethingNew() }
    }

    private fun stageNow(): GuideStage = stage ?: GuideStage(this).also { stage = it }

    /** The session's `appGuide` as served, or none: the guide comes on, changes, or goes off. Main thread. */
    fun onSession(raw: Any?) {
        val s = if (graine.config.pageGuide) AppGuideSession.parse(raw) else null
        if (s == session) return
        val was = session
        session = s
        if (s == null) { off(); return }
        if (was == null) on()
        graine.setGuideActions(AppGuide.appActionsFor(s.allow).associateWith { name -> handlerFor(name) })
        stage?.repaint()
        refreshPage(notify = true)
    }

    /** The guide's own handler for one of its actions: answered by the engine, through the SDK's six-second rule. */
    private fun handlerFor(name: String): GraineInApp.ActionHandler = GraineInApp.ActionHandler.Deferred { args, answer ->
        engine.run(name, args) { a -> answer(a.toResult()) }
    }

    private fun on() {
        unwatchMarks = GuideMarks.watch {
            graine.main.removeCallbacks(marksChanged)
            graine.main.post(marksChanged)
        }
        graine.listeners.add(listener)
        conversationChanged()
    }

    private fun off() {
        engine.stop()
        graine.setGuideActions(emptyMap())
        unwatchMarks?.invoke()
        unwatchMarks = null
        graine.main.removeCallbacks(marksChanged)
        graine.listeners.remove(listener)
        stopPolling()
        page = null
        pageText = null
        pageUnsent = false
        stage?.dispose()
        stage = null
        folded = false
        keptOpen = false
        hookCalled = false
        graine.guideChanged()
    }

    // ── what the agent sees (§10.3) ────────────────────────────────────────

    /** The snapshot for the frame: made now on the main thread, else the last one made there. */
    fun pageForFrame(): JSONObject? {
        if (session == null) return null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            refreshPage(notify = false)
            pageUnsent = false
        }
        return page
    }

    /** The snapshot made again; when it says something no frame has carried and [notify], one will (the context's own 400 ms pace). */
    private fun refreshPage(notify: Boolean) {
        val s = session ?: return
        val snap = runCatching {
            AppGuide.appSnapshot(screen(), GuideMarks.entries().mapNotNull { it.target() }, s.allow, scrolled())
        }.getOrNull() ?: return
        val json = snap.toJson()
        val text = json.toString()
        if (text != pageText) {
            pageText = text
            page = json
            pageUnsent = true
        }
        if (notify && pageUnsent) graine.guideChanged()
    }

    /** A conversation came up or went down: while one is open the snapshot follows the screen, no more often than every 400 ms. */
    fun conversationChanged() {
        val live = session != null && graine.conversationLive()
        if (live && !polling) {
            polling = true
            refreshPage(notify = true)
            graine.main.postDelayed(poll, ContextThrottle.WINDOW_MS)
        } else if (!live && polling) {
            stopPolling()
        }
        // What stayed to be read beside a typed answer goes with that conversation; a call has the agent's voice.
        if (!typed()) stage?.letGo()
        // The conversation is over: whatever the guide folded away, and what the person kept open, went with it.
        if (!live) {
            folded = false
            keptOpen = false
            hookCalled = false
        }
    }

    private fun pollPage() {
        if (!polling) return
        refreshPage(notify = true)
        graine.main.postDelayed(poll, ContextThrottle.WINDOW_MS)
    }

    private fun stopPolling() {
        polling = false
        graine.main.removeCallbacks(poll)
    }

    // ── GuideHost ──────────────────────────────────────────────────────────

    override fun pieces(): List<GuidePiece> = GuideMarks.entries()
    override fun lastId(): Int = GuideMarks.lastId()
    override fun screen(): GuideRect = GuideScreens.screenRect()
    override fun screenNow(): AppScreenName? = AppShared.screen?.let { AppScreenName(it.screen, it.title) }
    override fun sees(): String {
        refreshPage(notify = false)
        return "${AppShared.screen} $pageText"
    }
    override fun arriving(): Boolean = GuideScreens.arriving()
    override fun sendScreen() {
        refreshPage(notify = false)
        graine.sendScreenNow(pageUnsent)
    }
    override fun typed(): Boolean = graine.inTextChat()
    override fun scrolled(): Double? = GuideScroll.scrolled()
    override fun reducedMotion(): Boolean = GuideScreens.reducedMotion(graine.application)
    override fun veto(): GuideVeto? = GuideMarks.veto
    override fun router(): ((String) -> Boolean)? = GuideMarks.router
    override fun list(): GuideRect? = runCatching { GuideScroll.frame() }.getOrNull()
    override fun scrollList(direction: String, done: (Boolean) -> Unit) {
        if (!runCatching { GuideScroll.scroll(direction, reducedMotion()) }.getOrDefault(false)) return done(false)
        schedule(GuideScroll.SETTLE_MS) { done(true) }
    }
    override fun now(): Long = SystemClock.uptimeMillis()

    override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
        val r = Runnable { task() }
        graine.main.postDelayed(r, delayMs)
        return { graine.main.removeCallbacks(r) }
    }

    /** The person's own touch, seen by the guide's layer. */
    fun personTouched() = engine.personTouched()

    /** The guide's name on its tag, and its colour: the dashboard's, else the app's accent (Appearance). */
    val guideName: String get() = session?.name ?: "Guide"

    fun color(context: Context?): Int {
        session?.color?.takeIf { it.isNotEmpty() }?.let { Appearance.argb(it) }?.let { return it }
        val hex = runCatching { graine.themeTokens(context)?.colors?.accent }.getOrNull()
            ?: Appearance.resolve(graine.session?.appearance, Appearance.DEFAULT_ACCENT, "Assistant", origin = graine.config.baseUrl).accent
        return Appearance.argb(hex) ?: Color.parseColor(Appearance.DEFAULT_ACCENT)
    }

    // ── the chat steps aside (§10.4) ───────────────────────────────────────

    override fun stepAside(name: String) {
        val bars = GuideBars.of(graine)
        val covering = bars.filter { it.guideCovers() }
        // The app's own chat: the SDK's chat screen the app opened itself, or a chat it draws (GraineChatView, its own UI).
        val appScreen = GuideScreens.chatScreen()?.let { it.guideAgent === graine && !it.guideFromBar } == true
        val appChat = GuideMarks.onStepAside != null && !hookCalled &&
            (appScreen || (graine.inTextChat() && bars.none { it.guideShowsChat() }))
        when (GuideAside.decide(name, keptOpen, covering.isNotEmpty(), appChat)) {
            GuideAside.Way.NONE -> {}
            // Held first: a chat whose close delay is 0 would otherwise close the moment no window shows it.
            GuideAside.Way.BAR -> { fold(); covering.forEach { it.guideStepAside() } }
            // Once for this answer: a chat the person opens again stays, until they say something new.
            GuideAside.Way.APP -> {
                hookCalled = true
                runCatching { GuideMarks.onStepAside?.invoke() }
                hold()
            }
        }
    }

    /** The element is in its place now, and a chat beside the app stands on it, or has its keyboard there: it folds away as a phone's does. True when one did. */
    fun uncover(f: GuideRect): Boolean {
        if (keptOpen) return false
        val window = GuideScreens.windowRect()
        val on = GuideBars.of(graine).filter { b -> listOfNotNull(b.guideChat(), b.guideKeyboard()).any { AppGuide.chatCovers(f, window, it) } }
        if (on.isEmpty()) return false
        fold()
        on.forEach { it.guideStepAside() }
        return true
    }

    private fun fold() {
        folded = true
        hold()
    }

    /** The conversation stays connected until 30 seconds after the guide's last action, past the chat's close delay. */
    private fun hold() {
        if (graine.chatMade) graine.chat.holdOpen(GuideAside.HOLD_MS)
    }

    override fun acted() {
        if (folded || hookCalled) hold()
    }

    /** The person brought the folded chat back while the guide is on this answer: it stays open until they say something new. */
    fun personReopened() {
        stage?.letGo()
        if (!folded) return
        folded = false
        keptOpen = true
    }

    private fun saidSomethingNew() {
        keptOpen = false
        hookCalled = false
        stage?.letGo()
    }

    // ── the bar's card of the agent's words, beside what the guide shows (§10.4) ──

    /** Where the ring is in [root]'s window (its pixels): null while none shows there. */
    fun ringIn(root: View): Rect? = stage?.ringIn(root)

    /** The ring came, went or moved: the card with the agent's words never stands on what it shows. */
    fun ringMoved() {
        for (b in GuideBars.of(graine)) b.guideMakeWay()
    }

    /** A bar took another size or place: the tag and a note look whether their side is still free. */
    fun barMoved() {
        stage?.chooseAgain()
    }
}

/**
 * Another of the app's screens on its way in: the last one went to the back and
 * none has come up, or the one that came up hasn't had the focus yet — its marks
 * count from then on ([GuideScreens.inFront]), and it has been laid out by then.
 * One that doesn't get it (the phone's shade has it) is waited for a second at
 * most. Pure.
 */
internal class ScreenComing {
    private var between = false
    private var cameAt: Long? = null

    fun left() { between = true }
    fun came(now: Long) { between = false; cameAt = now }
    /** One of the SDK's own is up: the marks under it count as they are. */
    fun cameOverTheApp() { between = false; cameAt = null }

    fun look(now: Long, focused: Boolean): Boolean {
        if (between) return true
        val at = cameAt ?: return false
        if (focused || now - at >= AppGuide.SCREEN_MOST_MS) cameAt = null
        return cameAt != null
    }
}

/**
 * The SDK's own chat over the app's screen — a sheet, or a screen of its own.
 * The marks under it count: the person knows what is there. They go on counting
 * as the chat leaves, until a window of the app's has the focus again: in
 * between none has it, and what the guide folded the chat away for would be
 * gone. A slow phone takes its time over that; three seconds at most. Pure.
 */
internal class ChatOver {
    private var at: Long? = null

    fun look(now: Long, over: Boolean, focused: () -> Boolean): Boolean {
        if (over) { at = now; return true }
        val t = at ?: return false
        if (now - t >= LEAVES_MS || focused()) at = null
        return at != null
    }

    /** One of the app's windows was seen with the focus: what opens over it from now on is another screen. */
    fun focusIsBack() { at = null }

    companion object { const val LEAVES_MS = 3_000L }
}

/** The screens the person is on: the app's own, and the SDK's chat screen over it. Fed by every agent's activity callbacks. */
internal object GuideScreens {
    private var app: WeakReference<Activity>? = null
    private var chat: WeakReference<GraineChatActivity>? = null
    private val coming = ScreenComing()
    private val chatOver = ChatOver()

    /** The app is in front, whichever of its windows has the focus. */
    private fun appInFront(): Boolean = AppShared.all().any { it.foreground }

    /** One of the app's own windows has the focus: its screen's, or one with a mark that it opened over it. */
    private fun appFocused(): Boolean = appWindowView()?.hasWindowFocus() == true || GuideMarks.frontRoot() != null

    /** Another screen is on its way in, and the app is still the one in front. */
    fun arriving(): Boolean = appInFront() && coming.look(SystemClock.uptimeMillis(), appFocused())

    fun resumed(a: Activity) {
        coming.cameOverTheApp()
        when (a) {
            is GraineChatActivity -> {
                val was = chat?.get()
                chat = WeakReference(a)
                // Opened again while the guide had folded it away: the person wants it.
                if (was !== a) AppShared.all().forEach { g -> g.guide?.personReopened() }
            }
            is GraineCallActivity, is GraineCallPermissionActivity -> {}
            else -> {
                app = WeakReference(a)
                coming.came(SystemClock.uptimeMillis())
            }
        }
    }

    fun paused(a: Activity) {
        coming.left()
        if (chat?.get() === a) chat = null
    }

    fun destroyed(a: Activity) {
        if (app?.get() === a) app = null
        if (chat?.get() === a) chat = null
    }

    fun appActivity(): Activity? = app?.get()?.takeIf { !it.isFinishing }
    fun chatScreen(): GraineChatActivity? = chat?.get()?.takeIf { !it.isFinishing }
    fun appWindowView(): View? = appActivity()?.window?.peekDecorView()

    /**
     * The window the person is on: the app's screen, or the one it opened over it — a dialog, a sheet — which the
     * marks in front ([inFront]) are in. Null when it has no mark, or neither is in front.
     */
    fun frontWindowView(): View? {
        val app = appWindowView()
        return if (app != null && (app.hasWindowFocus() || underOwnChat())) app else GuideMarks.frontRoot()
    }

    /**
     * The SDK's own chat is over the app's screen — a bar's sheet, or the chat
     * screen — or is leaving it ([ChatOver]). Not while the app is out of sight —
     * the phone locked, another app in front — however long the sheet stays open
     * under it.
     */
    private fun underOwnChat(): Boolean = appInFront() &&
        chatOver.look(SystemClock.uptimeMillis(), chatScreen() != null || GuideBars.all().any { it.guideSheetShowing() }) { appFocused() }

    /**
     * Not behind another screen: its window has the focus — or the SDK's own
     * chat is over the app's screen it is on, which the person still knows.
     */
    fun inFront(host: View?): Boolean {
        val v = host ?: return false
        if (!v.isAttachedToWindow) return false
        if (v.hasWindowFocus()) { chatOver.focusIsBack(); return true }
        if (!underOwnChat()) return false
        val a = Ui.activity(v.context) ?: return false
        return a === appActivity()
    }

    /** The screen, in dp: the part of the person's window the system's bars and keyboard leave; all but its bars where the keyboard is [leaving]. */
    fun screenRect(leaving: Boolean = false): GuideRect {
        val decor = appWindowView()
        if (decor != null && decor.isAttachedToWindow) {
            val r = Rect()
            decor.getWindowVisibleDisplayFrame(r)
            if (leaving) {
                val at = IntArray(2)
                decor.getLocationOnScreen(at)
                r.bottom = maxOf(r.bottom, at[1] + decor.height - barBelow(decor))
            }
            val d = decor.resources.displayMetrics.density.toDouble()
            if (r.width() > 0 && r.height() > 0) return GuideRect(r.left / d, r.top / d, r.width() / d, r.height() / d)
        }
        val m = Resources.getSystem()?.displayMetrics ?: return GuideRect(0.0, 0.0, 0.0, 0.0)
        val d = m.density.toDouble()
        return GuideRect(0.0, 0.0, m.widthPixels / d, m.heightPixels / d)
    }

    /** What the system's navigation bar takes of a window's lower edge, in px, whatever the keyboard does. */
    @Suppress("DEPRECATION")
    private fun barBelow(decor: View): Int {
        val insets = decor.rootWindowInsets ?: return 0
        return if (Build.VERSION.SDK_INT >= 30) insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom else insets.stableInsetBottom
    }

    /** All of the person's window on the screen, in dp: what the system's bars and the keyboard cover too. */
    fun windowRect(): GuideRect {
        val decor = appWindowView()?.takeIf { it.isAttachedToWindow && it.width > 0 && it.height > 0 } ?: return screenRect()
        val at = IntArray(2)
        decor.getLocationOnScreen(at)
        val d = decor.resources.displayMetrics.density.toDouble()
        return GuideRect(at[0] / d, at[1] / d, decor.width / d, decor.height / d)
    }

    /** Remove animations (or a zero animator scale): the ring and its tag at once, no tap to see, typing at once. */
    fun reducedMotion(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 26) !ValueAnimator.areAnimatorsEnabled() else Themed.animatorScale(ctx) == 0f
}

/** The voice bars on screen, each with the agent it is drawn for: the guide's own controls (§10.4). */
internal object GuideBars {
    private val bars: MutableSet<GraineAgentBarView> = Collections.newSetFromMap(WeakHashMap())

    fun add(b: GraineAgentBarView) = synchronized(bars) { bars.add(b) }
    fun remove(b: GraineAgentBarView) = synchronized(bars) { bars.remove(b) }
    fun all(): List<GraineAgentBarView> = synchronized(bars) { bars.toList() }
    fun of(g: GraineInApp): List<GraineAgentBarView> = all().filter { it.graine === g }

    /**
     * What of them stands over the app in [root]'s window while the guide shows
     * something, on the screen, in dp, with the keyboard of a chat beside the
     * app. Not asked of the window's own root: a screen the SDK's chat screen
     * covers is stopped, which makes it invisible, and its bar is there again
     * with it.
     */
    fun standing(root: View): List<GuideRect> =
        all().filter { it.rootView === root && standsIn(root, it) }.flatMap { listOfNotNull(it.guideStands(), it.guideKeyboard()) }

    /** A chat is folding away in [root]'s window. */
    fun folding(root: View?): Boolean = root != null && all().any { it.rootView === root && it.guideFolds() }

    /** And its keyboard is leaving with it. */
    fun comingDown(root: View?): Boolean = root != null && all().any { it.rootView === root && it.guideComesDown() }

    private fun standsIn(root: View, bar: View): Boolean {
        var v = bar
        while (v !== root) {
            if (v.visibility != View.VISIBLE) return false
            v = v.parent as? View ?: return false
        }
        return true
    }
}

/**
 * The screen's main list (`page_scroll` up / down / top / bottom, and how far
 * down it is): the biggest view on the person's screen that scrolls
 * vertically — never one of the SDK's own. Moved through its own scrolling.
 * A Compose screen has none: its lists are moved through the marks in them
 * ([GraineGuideTarget.scrollBy]).
 */
internal object GuideScroll {
    /** A list that moved is answered for once it has had time to come to rest. */
    const val SETTLE_MS = 400L
    private var cached: WeakReference<View>? = null
    private var cachedAt = 0L

    /**
     * It scrolls by itself. One that says so by a rule of its own answers for
     * something inside it — Compose's view for the list under the last touch, a
     * ViewPager2 for its pages: moving that view slides everything it draws off
     * the screen. What such a view holds is looked at next.
     */
    fun scrollsItself(v: View): Boolean = runCatching {
        v.javaClass.getMethod("canScrollVertically", Int::class.javaPrimitiveType).declaringClass == View::class.java ||
            v.javaClass.getMethod("scrollBy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).declaringClass != View::class.java ||
            v.javaClass.getMethod("scrollTo", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).declaringClass != View::class.java
    }.getOrDefault(false)

    fun mainList(): View? {
        val now = SystemClock.uptimeMillis()
        val root = GuideScreens.frontWindowView() ?: return null
        cached?.get()?.let { v -> if (now - cachedAt < 2_000 && v.isAttachedToWindow && v.isShown && v.rootView === root) return v }
        var best: View? = null
        var bestArea = 0L
        var seen = 0
        fun walk(v: View) {
            if (seen++ > 2_000 || v.visibility != View.VISIBLE || GuideStage.isSdkView(v)) return
            if ((v.canScrollVertically(1) || v.canScrollVertically(-1)) && scrollsItself(v)) {
                val area = v.width.toLong() * v.height
                if (area > bestArea) { best = v; bestArea = area }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        // The window's own root is left out: a screen the SDK's chat screen covers is stopped, which makes its root invisible.
        if (root is ViewGroup) for (i in 0 until root.childCount) walk(root.getChildAt(i)) else walk(root)
        cached = best?.let { WeakReference(it) }
        cachedAt = now
        return best
    }

    /** The main list, where it shows on the screen now. */
    fun frame(): GuideRect? = mainList()?.let { shown(it) }

    /** Where a list shows on the screen now, in dp. */
    fun shown(v: View): GuideRect? {
        val r = Rect()
        if (!v.getGlobalVisibleRect(r)) return null
        val origin = IntArray(2)
        v.rootView.getLocationOnScreen(origin)
        val d = v.resources.displayMetrics.density.toDouble()
        return GuideRect((origin[0] + r.left) / d, (origin[1] + r.top) / d, r.width() / d, r.height() / d)
    }

    /** How far down the main list is, 0–100, when it says (a scroll view holding one child). */
    fun scrolled(): Double? {
        val v = mainList() as? ViewGroup ?: return null
        if (v is AbsListView || v.childCount != 1) return null
        val content = v.getChildAt(0).height
        return AppGuide.scrolledPercent(v.scrollY.toDouble(), content.toDouble(), v.height.toDouble())?.toDouble()
    }

    /** Most of its height up or down — a pager by a whole page — or to an end: false when the list cannot go that way. */
    fun scroll(direction: String, reduced: Boolean): Boolean {
        val v = mainList() ?: return false
        val dir = if (direction == "up" || direction == "top") -1 else 1
        if (!v.canScrollVertically(dir)) return false
        cached = null
        if (direction == "up" || direction == "down") {
            val pages = (v.parent as? View)?.let { !scrollsItself(it) } ?: false
            by(v, dir * (if (pages) v.height else (v.height * 0.8).toInt()), reduced)
            return true
        }
        if (v is AbsListView) {
            val n = v.adapter?.count ?: 0
            if (n > 0) v.setSelection(if (dir < 0) 0 else n - 1)
            return true
        }
        // To an end: a screen at a time, at most twenty.
        var i = 0
        while (i < 20 && v.canScrollVertically(dir)) {
            v.scrollBy(0, dir * v.height)
            i++
        }
        return true
    }

    /** A list moved by [dy] pixels, as far as it can go. */
    fun by(v: View, dy: Int, reduced: Boolean) {
        if (reduced) { step(v, dy); return }
        var done = 0
        ValueAnimator.ofInt(0, dy).apply {
            duration = 300
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val to = a.animatedValue as Int
                step(v, to - done)
                done = to
            }
            start()
        }
    }

    private fun step(v: View, dy: Int) {
        if (dy == 0) return
        if (v is AbsListView) v.scrollListBy(dy) else v.scrollBy(0, dy)
    }
}
