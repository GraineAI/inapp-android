package ai.graine.inapp

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * WHAT THE PERSON SEES OF THE GUIDE (contract page-guide/1 §10.4): a ring in
 * the guide's colour around the element, a small tag beside it that says what
 * the guide is doing, a spot where it taps, and a note's card. Nobody has a
 * pointer on a phone, so the guide shows none either. Drawn in its own layer
 * over the window of the element it shows — a view added to that window's root
 * that takes no room there and never takes a touch: it only notices the
 * person's own (a press anywhere but the guide's own controls), which stops
 * what the guide was about to do. Removed once everything on it has faded.
 * Every number is AppGuide's / GuideMotion's, in dp.
 */
internal class GuideStage(private val runtime: GuideRuntime) : GuideBuddy {
    private var layer: GuideLayer? = null
    /** Drawn over a window that takes no view of ours, the layer keeps to its size. */
    private val resized = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layer?.cover() }
    /** Moves on with every cancel: a move started before it never finishes. */
    private var gen = 0
    private val timers = ArrayList<() -> Unit>()

    private fun later(ms: Long, task: () -> Unit) {
        lateinit var cancel: () -> Unit
        cancel = runtime.schedule(ms) { timers.remove(cancel); task() }
        timers.add(cancel)
    }

    private fun cancelTimers() {
        val all = timers.toList()
        timers.clear()
        all.forEach { it() }
    }

    // ── the layer ──────────────────────────────────────────────────────────

    /** The layer over [host]'s window: made there, or moved there (the ring then closes in afresh). */
    private fun layerFor(host: View): GuideLayer? {
        val root = host.rootView as? ViewGroup ?: return null
        layer?.let { l -> if (l.root === root) return l }
        takeAway()
        val l = GuideLayer(root.context, this, root)
        try {
            root.addView(l, ViewGroup.LayoutParams(0, 0))
        } catch (e: UnsupportedOperationException) {
            // A Compose menu is a window of Compose's own, which takes no view: the layer is drawn over it. A touch
            // there isn't noticed; it closes the menu, or chooses from it.
            root.overlay.add(l)
            root.addOnLayoutChangeListener(resized)
        }
        l.cover()
        layer = l
        repaint()
        return l
    }

    private fun takeAway() {
        val l = layer ?: return
        layer = null
        l.gone = true
        l.root.removeOnLayoutChangeListener(resized)
        if (l.parent === l.root) l.root.removeView(l) else l.root.overlay.remove(l)
        runtime.ringMoved()
    }

    /** Nothing on this layer shows any more. */
    fun leave(l: GuideLayer) {
        if (layer === l) takeAway()
    }

    fun repaint() {
        val l = layer ?: return
        l.color = runtime.color(l.context)
        l.invalidate()
    }

    /** The guide went off: nothing is drawn any more. */
    fun dispose() {
        cancel()
        takeAway()
    }

    private fun density(v: View): Double = v.resources.displayMetrics.density.toDouble()

    /** The window's size, in dp. */
    private fun windowSize(root: View): GuideSize {
        val d = density(root)
        return GuideSize(root.width / d, root.height / d)
    }

    /** Where the element is in its window, in dp; null when it is not laid out there. */
    private fun frameInWindow(e: GuideEntry): GuideRect? {
        val host = e.host() ?: return null
        val b = GuideMarks.safe(null) { e.spec.bounds() } ?: return null
        if (b.width() <= 0 || b.height() <= 0) return null
        val d = density(host)
        return GuideRect(b.left / d, b.top / d, b.width() / d, b.height() / d)
    }

    /** Where the element is in [l]'s window, asked every frame; null once it is gone, hidden or behind another screen. */
    private fun place(e: GuideEntry, l: GuideLayer): GuideRect? =
        if (GuideMarks.shows(e) && e.host()?.rootView === l.root) frameInWindow(e) else null

    // ── GuideBuddy ─────────────────────────────────────────────────────────

    override fun show(piece: GuidePiece, doing: String?, then: (GuideOutcome) -> Unit) {
        val e = piece as? GuideEntry ?: return then(GuideOutcome.GONE)
        val g = gen
        // What it reads it never folds a chat for.
        inSight(e, folds = doing != "read") { ok ->
            if (g != gen) return@inSight
            val host = e.host()
            if (!ok || host == null || frameInWindow(e) == null) return@inSight then(GuideOutcome.GONE)
            val l = layerFor(host) ?: return@inSight then(GuideOutcome.GONE)
            val reduced = runtime.reducedMotion()
            l.hold(e, AppGuide.labelText(runtime.guideName, doing, e.spec.name), reduced) { place(e, l) }
            say(host, AppGuide.spokenText(runtime.guideName, doing, e.spec.name))
            later(if (reduced) 0L else GuideMotion.REACH_MS) {
                // Gone from the screen on the way: nothing is done to it.
                if (g == gen) then(if (GuideMarks.shows(e)) GuideOutcome.DONE else GuideOutcome.GONE)
            }
        }
    }

    override fun press(piece: GuidePiece, then: (GuideOutcome) -> Unit) {
        val l = layer
        val f = (piece as? GuideEntry)?.let { frameInWindow(it) }
        if (l == null || f == null || runtime.reducedMotion()) return then(GuideOutcome.DONE)
        val g = gen
        l.press(AppGuide.tapSpot(f, windowSize(l.root)))
        later(GuideMotion.PRESS_MS) { if (g == gen) then(GuideOutcome.DONE) }
    }

    override fun type(piece: GuidePiece, steps: List<String>, each: (String) -> Unit, then: (GuideOutcome) -> Unit) {
        val g = gen
        fun tick(k: Int) {
            if (g != gen) return
            if (k >= steps.size) return then(GuideOutcome.DONE)
            each(steps[k])
            if (g != gen) return
            if (k + 1 >= steps.size) return then(GuideOutcome.DONE)
            later(GuideMotion.TYPE_TICK_MS) { tick(k + 1) }
        }
        tick(0)
    }

    override fun highlight(piece: GuidePiece, note: String, shows: GuideShows, then: (GuideOutcome) -> Unit) {
        val e = piece as? GuideEntry ?: return then(GuideOutcome.GONE)
        val g = gen
        inSight(e) { ok ->
            if (g != gen) return@inSight
            val host = e.host()
            val l = if (ok && host != null) layerFor(host) else null
            if (l == null || host == null) return@inSight then(GuideOutcome.GONE)
            l.ring(e, note, shows, runtime.reducedMotion()) { place(e, l) }
            if (note.isNotEmpty()) say(host, AppGuide.spokenNote(runtime.guideName, note))
            then(GuideOutcome.DONE)
        }
    }

    override fun bringIntoView(piece: GuidePiece, then: (GuideOutcome) -> Unit) {
        val e = piece as? GuideEntry ?: return then(GuideOutcome.GONE)
        val g = gen
        inSight(e) { ok -> if (g == gen) then(if (ok) GuideOutcome.DONE else GuideOutcome.GONE) }
    }

    override fun rest(shows: GuideShows) {
        layer?.rest(shows)
    }

    /** The person has seen what stayed on for them to read, or went on: it goes, never before its own time. */
    fun letGo() {
        layer?.letGo()
    }

    /** Where the ring is in [root]'s window (its pixels); null while none shows there. */
    fun ringIn(root: View): Rect? = layer?.takeIf { it.root === root }?.ringPx()

    /** What stands there changed: the tag and a note look whether their side is still free. */
    fun chooseAgain() {
        layer?.chooseAgain()
    }

    /** The ring came, went or moved. */
    fun ringMoved() = runtime.ringMoved()

    override fun cancel() {
        gen++
        cancelTimers()
        // A highlight keeps to its own time; what says the guide is about to do something doesn't outlive it.
        layer?.stop()
    }

    /** The person's own touch: what the guide was about to do stops, and what it had shown goes. */
    fun personTouched() {
        letGo()
        runtime.personTouched()
    }

    // ── into view ──────────────────────────────────────────────────────────

    /**
     * In view, and in sight: a chat beside the app that stands on it there, or
     * has its keyboard there, folds away as a phone's does, and it comes into
     * view once more, now clear of where the bar comes to rest.
     */
    private fun inSight(e: GuideEntry, folds: Boolean = true, then: (Boolean) -> Unit) = intoView(e) { ok ->
        if (ok && folds && e.target()?.frame?.let { runtime.uncover(it) } == true) intoView(e, then) else then(ok)
    }

    /**
     * The element brought into view by its scroll view when it is not — one
     * with a way of its own ([GraineGuideTarget.scrollIntoView]) is always
     * asked: only it knows what hides it in a list the SDK can't see — then
     * given time to come to rest. Clear of the bar over its list, too, when
     * the list can go that far. `then` with whether it is on the screen and
     * shown.
     */
    private fun intoView(e: GuideEntry, then: (Boolean) -> Unit) {
        val t = e.target() ?: return then(false)
        if (!t.shown) return then(false)
        val own = e.spec.scrollIntoView
        val v = e.view
        if (own == null && v != null && pastTheBar(e, v, 1, then)) return
        if (own == null && inView(e)) return then(true)
        val from = frameInWindow(e)
        if (own != null) runCatching { own() } else v?.let {
            runCatching { it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height), runtime.reducedMotion()) }
        }
        whenStill(e, from) { if (own != null) goPastTheBar(e, 1, SystemClock.uptimeMillis() + INTO_VIEW_MS, then) else then(e.target()?.shown == true) }
    }

    /**
     * The bar floats over where a marked view stands, or over where its list
     * would bring it: the list itself is moved, by as far as takes the view
     * clear of the bar ([AppGuide.clearBy]). Asked for the view, a list view
     * goes no farther than the rows it has made, and others count room of their
     * own. In a list inside a list the outer one goes on from where the inner
     * one ends. False when no bar is in the way, or no list of its can go there.
     */
    private fun pastTheBar(e: GuideEntry, v: View, go: Int, then: (Boolean) -> Unit): Boolean {
        val bars = GuideBars.standing(v.rootView)
        val f = e.target()?.frame
        if (f == null || bars.isEmpty() || go > LISTS) return false
        val d = density(v)
        var p = v.parent as? View
        while (p != null) {
            val list = GuideScroll.shown(p)
            val far = if (list == null) 0.0 else AppGuide.clearBy(f, list, bars)
            if (list != null && abs(far) >= 1 && p.canScrollVertically(if (far > 0) 1 else -1) && GuideScroll.scrollsItself(p)) {
                val from = frameInWindow(e)
                // From the side, in a row that scrolls that way, it comes as ever.
                val level = ((list.y + list.height / 2 - f.y) * d).roundToInt()
                runCatching { v.requestRectangleOnScreen(Rect(0, level, v.width, level), runtime.reducedMotion()) }
                runCatching { GuideScroll.by(p, (far * d).roundToInt(), runtime.reducedMotion()) }
                whenStill(e, from) { if (!pastTheBar(e, v, go + 1, then)) then(e.target()?.shown == true) }
                return true
            }
            p = p.parent as? View
        }
        return false
    }

    /**
     * A mark that moves its list itself (Compose's) came to stand behind the
     * bar: its list goes on, [until] a second has gone. While such a list is on
     * its own way to the mark it takes no step of ours, and setting off on it,
     * it cuts ours short: gone less far than asked, it is asked again once the
     * mark is still. No farther then either: its end.
     */
    private fun goPastTheBar(e: GuideEntry, go: Int, until: Long, then: (Boolean) -> Unit) {
        val f = e.target()?.frame
        val root = e.host()?.rootView
        val far = if (f == null || root == null || e.spec.scrollBy == null) 0.0
        else AppGuide.clearBy(f, GuideScreens.screenRect(GuideBars.comingDown(root)), GuideBars.standing(root))
        val g = gen
        var done = false
        fun once(went: Double?) {
            if (done) return
            done = true
            if (g != gen) return
            val more = went != null && abs(went) < abs(far) - 1 && (go == 1 || went != 0.0) && go < LISTS
            if (!more) return then(e.target()?.shown == true)
            whenStill(e, frameInWindow(e), until - SystemClock.uptimeMillis()) { goPastTheBar(e, go + 1, until, then) }
        }
        val left = until - SystemClock.uptimeMillis()
        if (far == 0.0 || left <= 0) return once(null)
        later(left) { once(null) }
        runCatching { e.scrollBy(far) { went -> once(went) } }.onFailure { once(null) }
    }

    /** Once the element is still: the same place three times in a row, 50 ms apart, once it moved, twice when it never did, or [most] gone. */
    private fun whenStill(e: GuideEntry, from: GuideRect?, most: Long = INTO_VIEW_MS, then: () -> Unit) {
        var last = from
        val g = gen
        var moved = false
        var still = 0
        var waited = 0L
        fun look() {
            if (g != gen) return
            val now = frameInWindow(e)
            waited += SETTLE_TICK_MS
            if (now == last) {
                still++
            } else {
                last = now
                moved = true
                still = 0
            }
            if (still >= (if (moved) 3 else 2) || waited >= most) return then()
            later(SETTLE_TICK_MS) { look() }
        }
        later(SETTLE_TICK_MS) { look() }
    }

    /** In view: its middle (or near its start, when wide) inside the screen, and not clipped away by a scroll view. */
    private fun inView(e: GuideEntry): Boolean {
        val v = e.view
        if (v != null) {
            // The part of the view that shows, and where the view starts, in the same pixels.
            val r = Rect()
            val at = Point()
            if (!v.getGlobalVisibleRect(r, at)) return false
            val inset = (NEAR_START * density(v)).toInt()
            if (!r.contains(at.x + minOf(v.width / 2, inset), at.y + v.height / 2)) return false
        }
        val f = e.target()?.frame ?: return false
        val s = GuideScreens.screenRect(GuideBars.comingDown(e.host()?.rootView))
        val cy = f.y + f.height / 2
        val cx = f.x + minOf(f.width / 2, NEAR_START)
        return cy >= s.y + GuideMotion.EDGE && cy <= s.y + s.height - GuideMotion.EDGE && cx >= s.x && cx <= s.x + s.width
    }

    @Suppress("DEPRECATION")
    private fun say(host: View, text: String) {
        runCatching { host.announceForAccessibility(text) }
    }

    companion object {
        const val INTO_VIEW_MS = 1_000L
        const val SETTLE_TICK_MS = 50L
        /** Lists inside one another that are moved for one element. */
        const val LISTS = 3
        /** A wide element is in view when this much of its start is. */
        const val NEAR_START = 96.0

        /** What is left of a control's place above and under a card across it. */
        fun without(card: Rect, r: Rect): List<Rect> =
            if (!Rect.intersects(card, r)) listOf(r)
            else listOf(Rect(r.left, r.top, r.right, card.top), Rect(r.left, card.bottom, r.right, r.bottom)).filter { it.bottom > it.top }

        /** One of the SDK's own views: the guide's own controls, and never part of what the guide reads or scrolls. */
        fun isSdkView(v: View): Boolean =
            v is GraineAgentBarView || v is GraineWidgetView || v is GraineLauncherView || v is GraineChatView || v is GuideLayer
    }
}

/**
 * What the guide draws over one window: a ring around the element, its tag
 * beside it, a tap, and a note's card. One view, which moves itself once a
 * frame while it has something to show, keeping to the element as the person
 * scrolls. It never takes a touch, and screen readers pass over it (they hear
 * what it shows, said politely).
 */
@SuppressLint("ViewConstructor")
internal class GuideLayer(context: Context, private val stage: GuideStage, val root: ViewGroup) : View(context) {
    private val d = resources.displayMetrics.density

    /** Over the whole of its window, however little room it asked for: a dialog is as big as what it holds, and never grows for it. */
    override fun layout(l: Int, t: Int, r: Int, b: Int) = super.layout(0, 0, root.width, root.height)

    fun cover() = layout(0, 0, root.width, root.height)

    var color = Color.parseColor(Appearance.DEFAULT_ACCENT)
    /** Taken off its window: it moves no more. */
    var gone = false

    /** On its way since [start], from where it was — null: it wasn't on the screen — and how much of it showed there. */
    private class Reach(val from: GuideRect?, val shown: Float, val start: Long) {
        fun part(now: Long): Double = (now - start).toDouble() / GuideMotion.REACH_MS
    }

    /** Going where it stands since [start], from how much of it showed. */
    private class Fade(val from: Float, val start: Long) {
        fun left(now: Long): Float = from * (1 - (now - start).toFloat() / GuideMotion.FADE_MS)
    }

    // The ring.
    /** The element ringed; null while none is. */
    var ringed: GuideEntry? = null
        private set
    private var place: () -> GuideRect? = { null }
    /** Until when a highlight keeps the ring. */
    private var ringUntil = 0L
    /** Until when a typed conversation keeps what was pointed at or highlighted, with its tag or note: 0 once it may go ([letGo]). */
    private var stays = 0L
    private var ringReach: Reach? = null
    private var ringFade: Fade? = null
    /** Its line as it is drawn (window dp), and how much of it shows; null while none does. */
    var ringAt: GuideRect? = null
        private set
    private var ringShown = 0f

    // Its tag: what the guide is doing.
    var tagged = false
        private set
    private var tagUntil = 0L
    private var tagReach: Reach? = null
    private var tagFade: Fade? = null
    private var tagSide = -1
    /** Since when its words appear, and whether it pops up meanwhile. */
    private var tagSince = 0L
    private var tagPops = false
    private var tagLetters: List<String> = emptyList()
    private var tagLettersMs = 0L
    private var tagIs = GuideSize(0.0, 0.0)
    /** Where it is drawn (window dp) and where it stands or is going; null while it doesn't show. */
    var tagAt: GuideRect? = null
        private set
    private var tagGoes: GuideRect? = null
    private var tagShown = 0f

    // Its note.
    /** The words beside the ring; "" for none. Laid out, and its side chosen, as it is first placed. */
    var note = ""
        private set(v) { field = v; card = null; cardAt = null; cardSide = -1 }
    private var card: StaticLayout? = null
    private var cardFor = 0
    private var cardIs = GuideSize(0.0, 0.0)
    private var cardSide = -1
    /** What stands round them changed since they were last placed. */
    private var again = false
    private var cardSince = 0L
    /** Where its card stands (window dp); null while it doesn't show. */
    var cardAt: GuideRect? = null
        private set

    // The tap.
    private var spotAt: GuidePoint? = null
    private var spotSince = 0L

    private val wash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    /** White either side of the ring's line, so it shows on any screen. */
    private val hairline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f * resources.displayMetrics.density
        color = Color.argb(230, 255, 255, 255)
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = RING_LINE.toFloat() * resources.displayMetrics.density }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * resources.displayMetrics.density }
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
        typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 600, false) else Typeface.DEFAULT_BOLD
    }

    // The note's card: white in the dark too, as on a website.
    private val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val cardEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * resources.displayMetrics.density }
    private val cardWords = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(17, 24, 39)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
        typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 500, false) else Typeface.DEFAULT
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isClickable = false
        isFocusable = false
        outlineProvider = null
        translationZ = 10_000f
        if (Build.VERSION.SDK_INT >= 28) {
            pill.setShadowLayer(4f * d, 0f, 1f * d, Color.argb(46, 0, 0, 0))
            paper.setShadowLayer(8f * d, 0f, 4f * d, Color.argb(41, 0, 0, 0))
        }
    }

    private fun size(): GuideSize = GuideSize(width / d.toDouble(), height / d.toDouble())

    // ── what it is asked to show ───────────────────────────────────────────

    /**
     * The element shown, for what the guide is about to do: ringed, [said] on
     * a tag beside it, both there until [rest]. They glide from the element
     * shown before; else the ring closes in and the tag pops up. With less
     * motion they are there at once.
     */
    fun hold(e: GuideEntry, said: String, reduced: Boolean, place: () -> GuideRect?) {
        val now = SystemClock.uptimeMillis()
        val was = tagAt?.takeIf { tagged && !reduced }
        tagReach = was?.let { Reach(it, 1f, now) }
        if (ringed !== e || !tagged) tagSide = -1
        tagged = true
        tagFade = null
        stays = 0
        // Never longer than several steps may take: [rest] ends it.
        tagUntil = now + AppGuide.STEPS_GUARD_MS
        write(said, now, reduced, pops = was == null)
        circle(e, null, 0, now, reduced, place)
    }

    /**
     * A ring around the element, keeping to it as it moves, for as long as
     * [shows] says from now, [note] beside it ("" for none). Around this very
     * element already, it stays on, as long as either asked for. Around
     * another, that one's goes, with its tag.
     */
    fun ring(e: GuideEntry, note: String, shows: GuideShows, reduced: Boolean, place: () -> GuideRect?) {
        val now = SystemClock.uptimeMillis()
        if (ringed !== e) { tagOff(now); stays = 0 }
        stays = maxOf(stays, now + shows.stayMs)
        circle(e, note, shows.ms, now, reduced, place)
    }

    /** A tap: a spot spreads in the element. */
    fun press(at: GuidePoint) {
        spotAt = at
        spotSince = SystemClock.uptimeMillis()
        go()
    }

    /** What it holds rests for as long as [shows] says, then fades. */
    fun rest(shows: GuideShows) {
        if (!tagged) return
        val now = SystemClock.uptimeMillis()
        tagUntil = now + shows.ms
        stays = maxOf(stays, now + shows.stayMs)
    }

    /** What stayed on may go: at once, or when its own time is over. */
    fun letGo() {
        stays = 0
    }

    /** The guide's own controls took another size or place: the tag and a note look whether their side is still free. */
    fun chooseAgain() {
        again = true
    }

    /** The side it stands on, unless something came to stand there: it chooses then. */
    private fun side(on: Int, f: GuideRect, size: GuideSize, view: GuideSize): Int {
        if (!again || on < 0) return on
        val at = AppGuide.notePlace(f, size, view, on) { emptyList() }
        val there = GuideRect(at.x, at.y, size.width, size.height)
        return if (taken(view).any { AppGuide.overlaps(it, there) }) -1 else on
    }

    /** The ring as it is drawn, in the window's pixels; null while none shows. */
    fun ringPx(): Rect? = ringAt?.let { at ->
        Rect(Math.floor(at.x * d).toInt(), Math.floor(at.y * d).toInt(), Math.ceil((at.x + at.width) * d).toInt(), Math.ceil((at.y + at.height) * d).toInt())
    }

    /** The guide won't do what it was about to: the tag and the tap go now. A highlight keeps to its own time. */
    fun stop() {
        if (tagged) tagUntil = SystemClock.uptimeMillis()
        spotAt = null
        invalidate()
    }

    private fun circle(e: GuideEntry, words: String?, ms: Long, now: Long, reduced: Boolean, where: () -> GuideRect?) {
        val on = ringed === e
        ringUntil = maxOf(if (on) ringUntil else 0L, now + ms)
        ringed = e
        place = where
        // The same element keeps its note, unless this says otherwise.
        if (!on || words != null) note = words ?: ""
        if (!on) ringReach = if (reduced) null else Reach(ringAt, if (ringAt == null) 0f else ringShown, now)
        ringFade = null
        step(now)
        go()
    }

    /** The tag's words, and its size for all of them: never wider than the screen less its edges. */
    private fun write(said: String, now: Long, reduced: Boolean, pops: Boolean) {
        val most = maxOf(1f, width - ((2 * GuideMotion.EDGE).toFloat() + 2 * TAG_ACROSS) * d)
        val fits = TextUtils.ellipsize(said, words, most, TextUtils.TruncateAt.END).toString()
        val fm = words.fontMetrics
        tagIs = GuideSize(Math.ceil(words.measureText(fits).toDouble()) / d + 2 * TAG_ACROSS, Math.ceil((fm.descent - fm.ascent).toDouble()) / d + 2 * TAG_DOWN)
        tagLetters = AppGuide.graphemes(fits)
        tagLettersMs = if (reduced) 0L else AppGuide.labelWordsMs(fits)
        tagSince = now
        tagPops = pops && !reduced
    }

    // ── once a frame ───────────────────────────────────────────────────────

    private var ticking = false
    /** Its own clock, not this view's: what is shown ends even when the window it is over has closed. */
    private val frame = Choreographer.FrameCallback {
        ticking = false
        if (!gone) {
            val now = SystemClock.uptimeMillis()
            step(now)
            redraw(now)
            if (ringed == null && ringAt == null && !tagged && tagAt == null && spotAt == null) stage.leave(this) else go()
        }
    }

    private var drawn: List<Any?> = emptyList()
    private var moving = false

    /** Drawn again only when something on it is not as it was: resting beside an element that stays still, it costs no drawing. */
    private fun redraw(now: Long) {
        val looks = listOf(ringAt, ringShown, tagAt, tagShown, cardAt, note)
        val moves = spotAt != null || (tagAt != null && now - tagSince <= maxOf(GuideMotion.LABEL_POP_MS, tagLettersMs)) ||
            (cardAt != null && now - cardSince <= CARD_IN_MS)
        // Once more after the last of it moved: at rest, and with nothing left of a tap.
        if (moves || moving || looks != drawn) invalidate()
        moving = moves
        drawn = looks
    }

    private fun go() {
        if (ticking || gone) return
        ticking = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /** Everything on it, where and as it is now. */
    private fun step(now: Long) {
        val was = ringAt
        advance(now)
        if (ringAt != was) stage.ringMoved()
    }

    private fun advance(now: Long) {
        if (tagged && now >= maxOf(tagUntil, stays)) tagOff(now)
        if (ringed != null) {
            val f = if (tagged || now < maxOf(ringUntil, stays)) place() else null
            if (f == null) ringOff(now) else follow(f, now)
        }
        ringFade?.let { fade ->
            ringShown = fade.left(now)
            if (ringShown <= 0f) { ringFade = null; ringAt = null; note = "" }
        }
        tagFade?.let { fade ->
            tagShown = fade.left(now)
            if (tagShown <= 0f) { tagFade = null; tagAt = null; tagGoes = null }
        }
        if (now - spotSince >= GuideMotion.PRESS_MS) spotAt = null
    }

    /** The ring, its tag and its note, beside the element at [f]. */
    private fun follow(f: GuideRect, now: Long) {
        val view = size()
        var at = AppGuide.ringAround(f, view, RING_OUT, RING_LINE)
        ringShown = 1f
        ringReach?.let { way ->
            val t = way.part(now)
            if (t < 1) {
                at = AppGuide.reachAt(way.from, at, t)
                ringShown = way.shown + (1 - way.shown) * AppGuide.easeInOut(t).toFloat()
            } else {
                ringReach = null
            }
        }
        ringAt = at
        val inSight = AppGuide.overlaps(f, GuideRect(0.0, 0.0, view.width, view.height))
        // While the chat folds away, and the bar comes down with its keyboard, they keep the side they have, and look once.
        val later = GuideBars.folding(root)
        if (later) again = false
        if (tagged) placeTag(f, view, inSight, now)
        placeNote(f, view, inSight, now)
        again = later
    }

    /** The tag beside its element, clear of a note already there; while that is scrolled off the screen it doesn't show. */
    private fun placeTag(f: GuideRect, view: GuideSize, inSight: Boolean, now: Long) {
        if (!inSight) {
            tagAt = null
            tagGoes = null
            return
        }
        val to = AppGuide.notePlace(f, tagIs, view, side(tagSide, f, tagIs, view)) { taken(view) + listOfNotNull(cardAt) }
        tagSide = to.side
        val there = GuideRect(to.x, to.y, tagIs.width, tagIs.height)
        tagGoes = there
        tagAt = there
        tagShown = 1f
        tagReach?.let { way ->
            val t = way.part(now)
            if (t < 1) tagAt = AppGuide.reachAt(way.from, there, t) else tagReach = null
        }
    }

    /** The note beside its element; while that is scrolled off the screen it doesn't show. */
    private fun placeNote(f: GuideRect, view: GuideSize, inSight: Boolean, now: Long) {
        if (note.isEmpty() || !inSight || width <= 0) {
            cardAt = null
            return
        }
        if (cardAt == null) cardSince = now
        layCard()
        val at = AppGuide.notePlace(f, cardIs, view, side(cardSide, f, cardIs, view)) { taken(view) + listOfNotNull(tagGoes.takeIf { tagged }) }
        cardSide = at.side
        cardAt = GuideRect(at.x, at.y, cardIs.width, cardIs.height)
    }

    /** The tag fades where it is. */
    private fun tagOff(now: Long) {
        if (!tagged) return
        tagged = false
        tagReach = null
        if (tagAt != null) tagFade = Fade(tagShown, now)
    }

    /** The ring, its tag and its note fade where they are. */
    private fun ringOff(now: Long) {
        ringed = null
        ringReach = null
        tagOff(now)
        if (ringAt != null) ringFade = Fade(ringShown, now)
    }

    // ── beside the element ─────────────────────────────────────────────────

    /** The card's words laid out, and its size (dp): at most 260 wide, and never past the screen's edges. */
    private fun layCard() {
        if (card != null && cardFor == width) return
        cardFor = width
        val widest = minOf((GuideMotion.NOTE_WIDE * d).toInt(), width - (2 * GuideMotion.EDGE * d).toInt())
        val most = maxOf(1, widest - (2 * CARD_ACROSS * d).toInt())
        fun lay(across: Int): StaticLayout = StaticLayout.Builder.obtain(note, 0, note.length, cardWords, across)
            .setLineSpacing(2.5f * d, 1f)
            .setIncludePad(false)
            // Each note reads the way its own words do, whatever the app's language.
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .build()
        val first = lay(minOf(most, Math.ceil(Layout.getDesiredWidth(note, cardWords).toDouble()).toInt().coerceAtLeast(1)))
        // A wrapped card is as wide as its longest line.
        val longest = (0 until first.lineCount).maxOf { Math.ceil(first.getLineMax(it).toDouble()).toInt() }.coerceIn(1, first.width)
        val laid = if (longest < first.width) lay(longest) else first
        card = laid
        cardIs = GuideSize((laid.width + 2 * CARD_ACROSS * d) / d.toDouble(), (laid.height + 2 * CARD_DOWN * d) / d.toDouble())
    }

    /**
     * What the tag and a note don't cover, where they can help it: the guide's
     * own controls, the keyboard, and the edges the phone keeps to itself (the
     * status bar, a cutout, the navigation bar).
     */
    private fun taken(view: GuideSize): List<GuideRect> {
        val out = ArrayList<GuideRect>()
        ownControls(toStandBeside = true) { r -> out.add(GuideRect(r.left / d.toDouble(), r.top / d.toDouble(), r.width() / d.toDouble(), r.height() / d.toDouble())); false }
        val bars = edges()
        out.add(GuideRect(0.0, 0.0, view.width, bars[1]))
        out.add(GuideRect(0.0, view.height - bars[3], view.width, bars[3]))
        out.add(GuideRect(0.0, 0.0, bars[0], view.height))
        out.add(GuideRect(view.width - bars[2], 0.0, bars[2], view.height))
        return out.filter { it.width > 0 && it.height > 0 }
    }

    /** The window's own edges in dp — left, top, right, bottom: its bars, a cutout, the keyboard unless it is leaving. */
    @Suppress("DEPRECATION")
    private fun edges(): DoubleArray {
        val insets = rootWindowInsets ?: return DoubleArray(4)
        val leaves = GuideBars.comingDown(root)
        val px = if (Build.VERSION.SDK_INT >= 30) {
            val keyboard = if (leaves) 0 else WindowInsets.Type.ime()
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or keyboard)
            intArrayOf(i.left, i.top, i.right, i.bottom)
        } else {
            val below = if (leaves) insets.stableInsetBottom else insets.systemWindowInsetBottom
            intArrayOf(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, below)
        }
        return DoubleArray(4) { px[it] / d.toDouble() }
    }

    /** It only notices: a press of the person's own, anywhere but the guide's own controls, and the touch goes on as before. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && !ownControlAt(event.x, event.y)) stage.personTouched()
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = false

    /** The point (window pixels) is on the guide's own controls: a bar, a launcher, the chat. */
    private fun ownControlAt(x: Float, y: Float): Boolean {
        var hit = false
        ownControls { r -> hit = r.contains(x.toInt(), y.toInt()); hit }
        return hit
    }

    /**
     * The guide's own controls in this window, each by where it is (window pixels), until [each] answers true. A bar's
     * card that gives way is none of them: its place is the app's again. For what is [toStandBeside] them, a bar whose
     * chat folds away counts where it will be, too, and the chat no more: the side chosen now is right then. Not asked
     * of the window's own root: a screen the SDK's chat screen covers is invisible until that has gone.
     */
    private fun ownControls(toStandBeside: Boolean = false, each: (Rect) -> Boolean) {
        var stop = false
        var seen = 0
        val at = IntArray(2)
        fun walk(v: View) {
            if (stop || seen++ > 2_000 || v === this || (v !== root && v.visibility != View.VISIBLE)) return
            if (v !is GuideLayer && GuideStage.isSdkView(v)) {
                val bar = v as? GraineAgentBarView
                if (toStandBeside && bar != null && bar.guideFolds()) {
                    stop = bar.guideOnItsWay(ringPx()).any(each)
                    return
                }
                v.getLocationInWindow(at)
                val whole = Rect(at[0], at[1], at[0] + v.width, at[1] + v.height)
                val away = bar?.guideGivenWay()
                stop = if (away == null) each(whole) else GuideStage.without(away, whole).any(each)
                return
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }

    // ── drawn ──────────────────────────────────────────────────────────────

    private fun px(r: GuideRect): RectF =
        RectF(r.x.toFloat() * d, r.y.toFloat() * d, (r.x + r.width).toFloat() * d, (r.y + r.height).toFloat() * d)

    /** Drawn as one piece, so much of it showing. */
    private fun faded(canvas: Canvas, shown: Float, box: RectF, draw: () -> Unit) {
        val a = (255 * shown).toInt()
        if (a <= 0) return
        if (a >= 255) return draw()
        val saved = canvas.saveLayerAlpha(RectF(box).apply { inset(-16f * d, -16f * d) }, a)
        draw()
        canvas.restoreToCount(saved)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        ringAt?.let { at ->
            val box = px(at)
            faded(canvas, ringShown, box) {
                val round = minOf(12f * d, box.width() / 2, box.height() / 2)
                wash.color = color
                wash.alpha = 20
                canvas.drawRoundRect(box, round, round, wash)
                canvas.drawRoundRect(box, round, round, hairline)
                line.color = color
                canvas.drawRoundRect(box, round, round, line)
            }
        }
        drawCard(canvas, now)
        drawSpot(canvas, now)
        drawTag(canvas, now)
    }

    /** The note's card beside the ring, under the tag where they meet. */
    private fun drawCard(canvas: Canvas, now: Long) {
        val at = cardAt ?: return
        val laid = card ?: return
        val box = px(at)
        val shown = minOf(1f, (now - cardSince) / CARD_IN_MS) * (if (ringFade != null) ringShown else 1f)
        faded(canvas, shown, box) {
            canvas.drawRoundRect(box, 10f * d, 10f * d, paper)
            // Its edge in the guide's colour, inside the card.
            cardEdge.color = color
            val inside = RectF(box).apply { inset(0.75f * d, 0.75f * d) }
            canvas.drawRoundRect(inside, 9.25f * d, 9.25f * d, cardEdge)
            canvas.save()
            canvas.translate(box.left + CARD_ACROSS * d, box.top + CARD_DOWN * d)
            laid.draw(canvas)
            canvas.restore()
        }
    }

    /** A tap, as a finger's: light, its edge in the guide's colour, so it shows on a button of that colour too. */
    private fun drawSpot(canvas: Canvas, now: Long) {
        val at = spotAt ?: return
        val t = ((now - spotSince).toFloat() / GuideMotion.PRESS_MS).coerceIn(0f, 1f)
        val shown = 0.95f * (1 - t)
        canvas.save()
        canvas.translate(at.x.toFloat() * d, at.y.toFloat() * d)
        val s = (GuideMotion.PRESS_FROM + (GuideMotion.PRESS_TO - GuideMotion.PRESS_FROM) * t).toFloat()
        canvas.scale(s, s)
        val round = (GuideMotion.PRESS_SIZE / 2).toFloat() * d
        light.alpha = (255 * 0.55f * shown).toInt()
        canvas.drawCircle(0f, 0f, round, light)
        rim.color = color
        rim.alpha = (255 * shown).toInt()
        canvas.drawCircle(0f, 0f, round, rim)
        canvas.restore()
    }

    /** The tag: it pops up from 60% (240 ms), its words a character at a time. */
    private fun drawTag(canvas: Canvas, now: Long) {
        val at = tagAt ?: return
        val box = px(at)
        val since = now - tagSince
        val t = if (tagPops) (since.toFloat() / GuideMotion.LABEL_POP_MS).coerceIn(0f, 1f) else 1f
        val popped = 1 - (1 - t) * (1 - t) * (1 - t)
        faded(canvas, tagShown * popped, box) {
            canvas.save()
            val s = (GuideMotion.LABEL_FROM + (1 - GuideMotion.LABEL_FROM) * popped).toFloat()
            canvas.scale(s, s, box.centerX(), box.centerY())
            pill.color = color
            canvas.drawRoundRect(box, box.height() / 2, box.height() / 2, pill)
            words.color = if (AppGuide.lightColor(color)) Color.BLACK else Color.WHITE
            val n = tagLetters.size
            val many = if (since >= tagLettersMs) n else Math.ceil(since.toDouble() / tagLettersMs * n).toInt().coerceIn(1, n)
            canvas.clipRect(box)
            canvas.drawText(tagLetters.subList(0, many).joinToString(""), box.left + TAG_ACROSS * d, box.top + TAG_DOWN * d - words.fontMetrics.ascent, words)
            canvas.restore()
        }
    }

    private companion object {
        /** The ring's line: this thick, this far outside the element. */
        const val RING_OUT = 4.0
        const val RING_LINE = 3.0
        /** The tag's words from its ends, and from its top and bottom. */
        const val TAG_ACROSS = 9f
        const val TAG_DOWN = 5f
        /** The card's words from its sides, and from its top and bottom, its edge included. */
        const val CARD_ACROSS = 13.5f
        const val CARD_DOWN = 9.5f
        const val CARD_IN_MS = 160f
    }
}
