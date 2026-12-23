package ai.graine.inapp

import android.content.res.Resources
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.widget.AbsSpinner
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArraySet

/*
 * THE PAGE GUIDE IN YOUR APP — what you mark (contract page-guide/1 §10.2).
 * An app has no page to read: the guide knows only the controls and text you
 * mark, and acts only through the handlers they carry — a tap through the
 * view's own click, typing through the field's own editing, a choice through
 * its own setter. It never makes a touch, a key press or an accessibility
 * action of its own, and nothing here does anything until the dashboard turns
 * the guide on for apps (Embed & Widgets → Page guide → In your apps).
 */

/** What a mark is, as the agent is told. Left null, it follows from what the mark has. */
enum class GraineGuideRole(internal val wire: String) {
    BUTTON("button"), LINK("link"), TEXTBOX("textbox"), SWITCH("switch"), CHECKBOX("checkbox"),
    RADIO("radio"), COMBOBOX("combobox"), TAB("tab"), MENUITEM("menuitem"), REGION("region"),
}

/**
 * One of the guide's actions, as your veto sees it ([GraineGuide.beforeAction]):
 * asked on the main thread before it happens.
 */
data class GraineGuideAction(
    /** "page_click", "page_fill", … */
    val name: String,
    /** The element's ref ("e12"), when the action names one. */
    val ref: String?,
    /** The mark's name, when the action names one: what your app called it. */
    val target: String?,
    /** The screen your app set (setScreen), when there is one. */
    val screen: String?,
    /** What the agent asked, as it asked it: `value`, `option`, `to`, `direction`, `note`. */
    val arguments: Map<String, Any?>,
)

/**
 * A mark of your own (§10.2) — for anything that is not a plain view: a view
 * you draw yourself, another UI toolkit. Give it a name, where it is, and the
 * handlers for what the guide may do with it; register it with
 * [GraineGuide.register] while it is on screen and remove it when it leaves.
 *
 *     val mark = GraineGuide.register(GraineGuideTarget("Continue") {
 *         bounds = { Rect(x, y, x + w, y + h) }   // in its window's pixels
 *         root = { canvasView }                   // a view in that window
 *         onTap = { next() }
 *     })
 *
 * From Java: `GraineGuideTarget.builder("Continue")`, its setters, then `build()`.
 */
class GraineGuideTarget private constructor(b: Builder) {
    /** What the person sees on it, and what the agent calls it. */
    val name: String = b.name
    /** What it is; null follows from what it has (a tap: button, a text: textbox, on/off: switch, options: combobox). */
    val role: GraineGuideRole? = b.role
    /** Told to the agent beside it (at most 160 characters). */
    val description: String? = b.description
    /** Where it is now, in its window's pixels; null while it is not laid out. */
    val bounds: () -> Rect? = b.bounds
    /** A view in the window it is drawn in; null: the screen the person is on. */
    val root: () -> View? = b.root
    /** It is on screen now. */
    val shown: () -> Boolean = b.shown
    /** What a tap does: `page_click` runs it. None: the guide never taps it — the person does. */
    val onTap: (() -> Unit)? = b.onTap
    /** The text it holds or shows. */
    val text: (() -> String?)? = b.text
    /** Sets its text: `page_fill` types through it, a few characters at a time. */
    val onText: ((String) -> Unit)? = b.onText
    /** On or off. */
    val isOn: (() -> Boolean)? = b.isOn
    /** Turns it on or off: `page_select` with on / off. */
    val onSwitch: ((Boolean) -> Unit)? = b.onSwitch
    /** Its options' words. */
    val options: (() -> List<String>)? = b.options
    /** The option chosen now. */
    val chosen: (() -> String?)? = b.chosen
    /** Chooses an option, by its words: `page_select` with an option. */
    val onChoose: ((String) -> Unit)? = b.onChoose
    /** `page_read` answers its text, and the agent sees it. */
    val readable: Boolean = b.readable
    /** Listed by its name only: never read, typed into or changed. */
    val protected: Boolean = b.protected
    val disabled: () -> Boolean = b.disabled
    val required: () -> Boolean = b.required
    val invalid: () -> Boolean = b.invalid
    /** What is wrong with it, while [invalid]. */
    val error: () -> String? = b.error
    val selected: () -> Boolean = b.selected
    /** The screen it opens ("/orders"): shown to the agent as a link. */
    val route: String? = b.route
    /** Brings it into view (its list scrolled). Asked before each action on it: one that is in view already stays put. */
    val scrollIntoView: (() -> Unit)? = b.scrollIntoView
    /**
     * Moves the list it is in by so many pixels — down is more than 0 — and
     * answers how far it went once it is still: 0 when the list can't go that
     * way, or it is in none. For a list you draw yourself: `page_scroll` up,
     * down, to the top and to the bottom move it through the marks in it. A
     * view that scrolls (RecyclerView, ScrollView, WebView) needs none.
     */
    val scrollBy: ((distance: Float, done: (Float) -> Unit) -> Unit)? = b.scrollBy

    /** A builder holding everything this target says, to change some of it. */
    fun toBuilder(): Builder = Builder(name).also { n ->
        n.role = role; n.description = description; n.bounds = bounds; n.root = root; n.shown = shown
        n.onTap = onTap; n.text = text; n.onText = onText; n.isOn = isOn; n.onSwitch = onSwitch
        n.options = options; n.chosen = chosen; n.onChoose = onChoose; n.readable = readable; n.protected = protected
        n.disabled = disabled; n.required = required; n.invalid = invalid; n.error = error; n.selected = selected
        n.route = route; n.scrollIntoView = scrollIntoView; n.scrollBy = scrollBy
    }

    class Builder(var name: String) {
        var role: GraineGuideRole? = null
        var description: String? = null
        var bounds: () -> Rect? = { null }
        var root: () -> View? = { null }
        var shown: () -> Boolean = { true }
        var onTap: (() -> Unit)? = null
        var text: (() -> String?)? = null
        var onText: ((String) -> Unit)? = null
        var isOn: (() -> Boolean)? = null
        var onSwitch: ((Boolean) -> Unit)? = null
        var options: (() -> List<String>)? = null
        var chosen: (() -> String?)? = null
        var onChoose: ((String) -> Unit)? = null
        var readable: Boolean = false
        var protected: Boolean = false
        var disabled: () -> Boolean = { false }
        var required: () -> Boolean = { false }
        var invalid: () -> Boolean = { false }
        var error: () -> String? = { null }
        var selected: () -> Boolean = { false }
        var route: String? = null
        var scrollIntoView: (() -> Unit)? = null
        var scrollBy: ((distance: Float, done: (Float) -> Unit) -> Unit)? = null

        fun build(): GraineGuideTarget = GraineGuideTarget(this)
    }

    companion object {
        /** `GraineGuideTarget("Continue") { onTap = ::next; bounds = { … } }`. */
        operator fun invoke(name: String, configure: Builder.() -> Unit = {}): GraineGuideTarget = Builder(name).apply(configure).build()

        @JvmStatic
        fun builder(name: String): Builder = Builder(name)
    }
}

/** A mark, as [GraineGuide.mark] and [GraineGuide.register] return it. */
class GraineGuideMark internal constructor(entry: GuideEntry) {
    private val entry = WeakReference(entry)

    /** The ref the agent knows it by ("e12"): the same for as long as the mark stays. */
    val ref: String = "e${entry.id}"

    /** The guide no longer sees or reaches it; its ref is gone. */
    fun remove() = GuideMarks.onMain { entry.get()?.let { GuideMarks.remove(it) } }

    /** What the mark says, replaced; its ref stays. */
    fun update(target: GraineGuideTarget) = GuideMarks.onMain { entry.get()?.let { GuideMarks.update(it, target) } }
}

/**
 * Marks, privacy, and your app's say over the guide (contract page-guide/1
 * §10.2, §10.4, §10.7). Everything here is held until the guide is on and then
 * used only as the dashboard allows; with it off, nothing is drawn, listed or
 * reached. Main thread for views; a call from another thread is moved there.
 */
object GraineGuide {
    /**
     * Marks a view the guide may know, by the [name] the person sees on it.
     * What it may do follows from the view: an EditText is typed into (its
     * own text editing: its watchers run); a CompoundButton is switched
     * (isChecked: its listener runs); a Spinner chooses among its adapter's
     * items; any other clickable view is tapped through performClick(). Say
     * more — or less — in [configure]. The mark follows its view: shown while
     * the view is on screen, gone when it leaves, removed with it. Password
     * fields, and fields whose name, hint or autofill hints say card or bank
     * details, are protected whatever the mark says.
     */
    @JvmStatic
    @JvmOverloads
    fun mark(view: View, name: String, configure: (GraineGuideTarget.Builder.() -> Unit)? = null): GraineGuideMark =
        GuideMarks.markView(view, name, configure)

    /** Nothing in [view], or inside it, is listed or reached by the guide — marked or not. */
    @JvmStatic
    @JvmOverloads
    fun keepPrivate(view: View, private: Boolean = true) = GuideMarks.onMain { GuideMarks.setPrivate(view, private) }

    /** Registers a mark of your own (anything that is not a plain view); remove it when it leaves the screen. */
    @JvmStatic
    fun register(target: GraineGuideTarget): GraineGuideMark = GuideMarks.add(target, null)

    /**
     * Your say before every action, on the main thread, after the dashboard and
     * the mark allowed it: only `true` lets it go; `false` or a throw refuses it
     * (`vetoed`). Null takes it away.
     */
    @JvmStatic
    fun beforeAction(veto: ((GraineGuideAction) -> Boolean)?) {
        GuideMarks.veto = veto?.let { GuideVeto.Now(it) }
    }

    /** [beforeAction] answered later — a confirmation, a check: no answer within 2 seconds refuses it. */
    @JvmStatic
    fun beforeActionDeferred(veto: ((GraineGuideAction, (Boolean) -> Unit) -> Unit)?) {
        GuideMarks.veto = veto?.let { GuideVeto.Later(it) }
    }

    /**
     * Your router, for `page_navigate`: given a marked link's route, a route,
     * or a screen's name; answers whether it opened it. Without one, the guide
     * opens no screens.
     */
    @JvmStatic
    fun onNavigate(router: ((String) -> Boolean)?) {
        GuideMarks.router = router
    }

    /**
     * A chat your app shows itself — in its own screen, a `GraineChatView`,
     * or the SDK's chat screen your app opened: called as the guide is about
     * to show the person something (every action but `page_read`, once it is
     * allowed and your veto said yes) while that chat is up, so it can step
     * aside the way the bar's own chat does. The conversation is kept: it
     * stays connected until 30 seconds after the guide's last action. Called
     * once for each answer — a chat the person opens again stays, until they
     * say something new. Main thread. The bar's own chat needs none.
     */
    @JvmStatic
    var onStepAside: (() -> Unit)?
        get() = GuideMarks.onStepAside
        set(v) { GuideMarks.onStepAside = v }
}

/**
 * One mark: what it says ([spec]) and, for a marked view, the view — held
 * weakly; the view holds this (as its attach listener), so a view that goes
 * away takes its mark with it. Its id is never handed out again.
 */
internal class GuideEntry(override val id: Int, spec: GraineGuideTarget, view: View?) : GuidePiece, View.OnAttachStateChangeListener {
    @Volatile var spec: GraineGuideTarget = spec
    val viewRef: WeakReference<View>? = view?.let { WeakReference(it) }
    @Volatile var removed = false

    val view: View? get() = viewRef?.get()

    /** A view in the window it is drawn in: its view, its target's root, else the screen the person is on. */
    fun host(): View? = view ?: GuideMarks.safe(null) { spec.root() } ?: GuideScreens.appWindowView()

    override fun target(): AppTarget? = GuideMarks.targetOf(this)
    override fun tap() { spec.onTap?.invoke() }
    override fun setText(value: String) { spec.onText?.invoke(value) }
    override fun maxLength(): Int? = GuideMarks.space.maxLength(this)
    override fun switchTo(on: Boolean) { spec.onSwitch?.invoke(on) }
    override fun choose(option: String) { spec.onChoose?.invoke(option) }
    override fun scrollBy(distance: Double, done: (Double) -> Unit) {
        val move = spec.scrollBy ?: return done(0.0)
        val d = GuideMarks.space.density(this)
        move((distance * d).toFloat()) { went -> done(went / d) }
    }

    override fun onViewAttachedToWindow(v: View) = GuideMarks.changed()
    override fun onViewDetachedFromWindow(v: View) = GuideMarks.changed()
}

/** What only a device can say about a mark: where it is on the screen, and whether it is in front. Faked on the JVM. */
internal interface GuideSpace {
    /** Its view is on a window. */
    fun attached(view: View): Boolean
    /** Where it is on the screen, in dp; null while it is not laid out. */
    fun frameOf(entry: GuideEntry): GuideRect?
    /** It is not behind another screen (a sheet or a dialog your app presented over it). */
    fun inFront(entry: GuideEntry): Boolean
    /** Inside a view kept private. */
    fun isPrivate(entry: GuideEntry): Boolean
    /** Its view says it holds a password or card details, whatever the mark says. */
    fun viewProtected(entry: GuideEntry): Boolean
    /** The most characters its field takes, when it says. */
    fun maxLength(entry: GuideEntry): Int?
    /** A field like that lies where the mark is: the field a textbox mark stands for is that one. */
    fun privateUnder(entry: GuideEntry): Boolean = false
    /** The pixels in a dp where it is drawn. */
    fun density(entry: GuideEntry): Double = 1.0
}

internal object GuideMarks {
    private val lock = Any()
    private var lastId = 0
    /** Every mark by id: a view's weakly (its view holds it), a registered one strongly too ([held]) until removed. */
    private val all = LinkedHashMap<Int, WeakReference<GuideEntry>>()
    private val held = HashSet<GuideEntry>()
    private val byView = WeakHashMap<View, WeakReference<GuideEntry>>()
    /** Views kept private (keepPrivate): nothing inside them is listed or reached. */
    internal val hidden = WeakHashMap<View, Boolean>()
    private val watchers = CopyOnWriteArraySet<() -> Unit>()

    @Volatile var veto: GuideVeto? = null
    @Volatile var router: ((String) -> Boolean)? = null
    @Volatile var onStepAside: (() -> Unit)? = null
    @Volatile var space: GuideSpace = AndroidGuideSpace

    private val mainHandler by lazy { Looper.getMainLooper()?.let { Handler(it) } }

    fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler?.post(block) ?: block()
    }

    inline fun <T> safe(fallback: T, f: () -> T): T = try { f() } catch (e: Throwable) { fallback }

    /** The highest id handed out so far. */
    fun lastId(): Int = synchronized(lock) { lastId }

    /** A mark changed, came or went: whoever shows the screen to the agent looks again. */
    fun watch(w: () -> Unit): () -> Unit { watchers.add(w); return { watchers.remove(w) } }

    fun changed() = watchers.forEach { runCatching { it() } }

    fun add(spec: GraineGuideTarget, view: View?): GraineGuideMark {
        val e = synchronized(lock) {
            val id = ++lastId
            GuideEntry(id, spec, view).also { e ->
                all[id] = WeakReference(e)
                if (view == null) held.add(e) else byView[view] = WeakReference(e)
            }
        }
        if (view != null) onMain { view.addOnAttachStateChangeListener(e) }
        changed()
        return GraineGuideMark(e)
    }

    fun markView(view: View, name: String, configure: (GraineGuideTarget.Builder.() -> Unit)?): GraineGuideMark {
        val b = GuideViews.builderFor(view, name)
        configure?.let { runCatching { b.it() } }
        val spec = b.build()
        val known = synchronized(lock) { byView[view]?.get()?.takeIf { !it.removed } }
        if (known != null) {
            known.spec = spec
            changed()
            return GraineGuideMark(known)
        }
        return add(spec, view)
    }

    fun update(e: GuideEntry, spec: GraineGuideTarget) {
        if (e.removed) return
        e.spec = spec
        changed()
    }

    fun remove(e: GuideEntry) {
        synchronized(lock) {
            if (e.removed) return
            e.removed = true
            all.remove(e.id)
            held.remove(e)
            e.view?.let { v -> if (byView[v]?.get() === e) byView.remove(v) }
        }
        e.view?.removeOnAttachStateChangeListener(e)
        changed()
    }

    fun setPrivate(view: View, private: Boolean) {
        synchronized(lock) { if (private) hidden[view] = true else hidden.remove(view) }
        changed()
    }

    /** True when [view] or a view holding it is kept private. */
    fun isPrivateView(view: View?): Boolean {
        var v: View? = view
        var depth = 0
        while (v != null && depth < 256) {
            if (synchronized(lock) { hidden[v] == true }) return true
            v = v.parent as? View
            depth++
        }
        return false
    }

    /** Every mark that is still there (its view not collected, not removed), in the order they were made. */
    fun entries(): List<GuideEntry> = synchronized(lock) {
        val out = ArrayList<GuideEntry>(all.size)
        val it = all.values.iterator()
        while (it.hasNext()) {
            val e = it.next().get()
            if (e == null || e.removed) it.remove() else out.add(e)
        }
        out
    }

    /** The window a mark in front is in: a dialog or a sheet the app opened over its screen, while the person is on it. */
    fun frontRoot(): View? = entries().firstNotNullOfOrNull { e ->
        e.host()?.takeIf { it.isAttachedToWindow && it.hasWindowFocus() }?.rootView
    }

    /** What a role a mark with none says follows from: a field, a switch, a list, a link, a button, else words. */
    fun inferRole(s: GraineGuideTarget): GraineGuideRole = when {
        s.onText != null -> GraineGuideRole.TEXTBOX
        s.isOn != null || s.onSwitch != null -> GraineGuideRole.SWITCH
        s.options != null || s.onChoose != null -> GraineGuideRole.COMBOBOX
        s.route != null -> GraineGuideRole.LINK
        s.onTap != null -> GraineGuideRole.BUTTON
        s.text != null && !s.readable -> GraineGuideRole.TEXTBOX
        else -> GraineGuideRole.REGION
    }

    /**
     * The mark as the guide sees it now; null when it is not on a screen (its
     * view detached or gone, removed, or kept private). A protected one keeps
     * its words to itself: its text is never read.
     */
    fun targetOf(e: GuideEntry): AppTarget? {
        if (e.removed) return null
        val s = e.spec
        val sp = space
        if (e.viewRef != null) {
            val v = e.view ?: return null
            if (!safe(false) { sp.attached(v) }) return null
        }
        if (safe(true) { sp.isPrivate(e) }) return null
        val role = s.role ?: inferRole(s)
        // Whatever the mark says: a password or card field, a textbox whose name says payment or a secret, or one
        // standing over such a field (Compose's and hand-registered fields tell the SDK nothing else).
        val prot = s.protected || safe(true) { sp.viewProtected(e) } ||
            (role == GraineGuideRole.TEXTBOX && (AppGuide.looksPrivate(s.name) || safe(true) { sp.privateUnder(e) }))
        val frame = safe(null) { sp.frameOf(e) }
        val shown = frame != null && safe(false) { s.shown() } && safe(false) { sp.inFront(e) }
        return AppTarget(
            id = e.id,
            name = s.name,
            role = role.wire,
            description = s.description,
            frame = frame,
            shown = shown,
            disabled = safe(false) { s.disabled() },
            required = safe(false) { s.required() },
            invalid = safe(false) { s.invalid() },
            error = if (prot) null else safe(null) { s.error() },
            selected = safe(false) { s.selected() },
            on = s.isOn?.let { f -> safe<Boolean?>(null) { f() } },
            text = if (prot) null else s.text?.let { f -> safe<String?>(null) { f() } },
            readable = s.readable && !prot,
            protected = prot,
            options = s.options?.let { f -> safe<List<String>?>(null) { f() } },
            chosen = s.chosen?.let { f -> safe<String?>(null) { f() } },
            route = s.route,
            tap = s.onTap != null,
            type = s.onText != null,
            choose = s.onChoose != null || s.onSwitch != null,
            scrolls = s.scrollBy != null,
        )
    }

    /**
     * It is on the screen and shows. Asked every frame while the guide rings
     * it, so nothing the app says of its value is asked for.
     */
    fun shows(e: GuideEntry): Boolean {
        if (e.removed) return false
        val sp = space
        if (e.viewRef != null) {
            val v = e.view ?: return false
            if (!safe(false) { sp.attached(v) }) return false
        }
        return !safe(true) { sp.isPrivate(e) } && safe(false) { e.spec.shown() } && safe(false) { sp.inFront(e) }
    }

    /** Forget every mark and setting: tests only. */
    internal fun reset() {
        synchronized(lock) {
            lastId = 0
            all.clear()
            held.clear()
            byView.clear()
            hidden.clear()
        }
        watchers.clear()
        veto = null
        router = null
        onStepAside = null
        space = AndroidGuideSpace
    }
}

/** What a marked view offers, from what kind of view it is. The app's configure says more, after. */
internal object GuideViews {
    fun builderFor(view: View, name: String): GraineGuideTarget.Builder {
        val b = GraineGuideTarget.Builder(name)
        b.bounds = { windowRect(view) }
        b.root = { view }
        b.shown = { shownInTree(view) }
        b.disabled = { !view.isEnabled }
        when (view) {
            is EditText -> {
                b.role = GraineGuideRole.TEXTBOX
                b.text = { view.text?.toString() ?: "" }
                // The field's own editing: its filters and watchers run, the cursor ends after what was typed.
                b.onText = { v ->
                    view.setText(v)
                    runCatching { view.setSelection(view.text?.length ?: 0) }
                }
                b.invalid = { view.error != null }
                b.error = { view.error?.toString() }
            }
            is CompoundButton -> {
                val kind = view.accessibilityClassName?.toString() ?: ""
                val radio = view is RadioButton || kind.endsWith("RadioButton")
                b.role = when {
                    radio -> GraineGuideRole.RADIO
                    kind.endsWith("Switch") || kind.endsWith("SwitchCompat") || kind.endsWith("ToggleButton") -> GraineGuideRole.SWITCH
                    else -> GraineGuideRole.CHECKBOX
                }
                b.isOn = { view.isChecked }
                b.onSwitch = { on -> view.isChecked = on }
                b.onTap = { view.performClick() }
                if (radio) b.selected = { view.isChecked }
            }
            is AbsSpinner -> {
                b.role = GraineGuideRole.COMBOBOX
                b.options = { optionsOf(view) }
                b.chosen = { view.selectedItem?.toString() }
                b.onChoose = { option ->
                    val i = optionsOf(view).indexOfFirst { AppGuide.nameKey(it) == AppGuide.nameKey(option) }
                    if (i >= 0) view.setSelection(i)
                }
            }
            else -> {
                if (view.isClickable) {
                    b.role = GraineGuideRole.BUTTON
                    b.onTap = { view.performClick() }
                } else {
                    b.role = GraineGuideRole.REGION
                }
                if (view is TextView) b.text = { view.text?.toString() }
            }
        }
        return b
    }

    private fun optionsOf(s: AbsSpinner): List<String> {
        val a = s.adapter ?: return emptyList()
        return (0 until minOf(a.count, 200)).map { a.getItem(it)?.toString() ?: "" }
    }

    /** Where a view is in its window, in pixels. */
    fun windowRect(v: View): Rect? {
        if (!v.isAttachedToWindow || v.width <= 0 || v.height <= 0) return null
        val at = IntArray(2)
        v.getLocationInWindow(at)
        return Rect(at[0], at[1], at[0] + v.width, at[1] + v.height)
    }

    /**
     * Shown: it and every view holding it visible and not see-through. The
     * window's own root is left to [GuideSpace.inFront] — a screen under the
     * SDK's full-screen chat is still the one the person is on.
     */
    fun shownInTree(v: View): Boolean {
        if (!v.isAttachedToWindow) return false
        val root = v.rootView
        var p: View? = v
        var depth = 0
        while (p != null && p !== root && depth < 256) {
            if (p.visibility != View.VISIBLE || p.alpha <= 0f) return false
            p = p.parent as? View
            depth++
        }
        return true
    }

    /**
     * A password field (every password input type: text, visible, web and
     * number), one whose autofill hints say password, card or one-time code,
     * or a field whose words — name, hint, label, id, hints — say payment or a
     * secret (the website's card rule, and the apps' secret words).
     */
    fun protectedView(v: View, name: String): Boolean {
        if (v is TextView) {
            if (passwordType(v.inputType)) return true
            if (v.transformationMethod is PasswordTransformationMethod) return true
        }
        val hints = if (Build.VERSION.SDK_INT >= 26) v.autofillHints?.filterNotNull().orEmpty() else emptyList()
        if (hints.any { privateHint(it) }) return true
        if (v is EditText) {
            val id = if (v.id != View.NO_ID) runCatching { v.resources?.getResourceEntryName(v.id) }.getOrNull() else null
            val words = listOfNotNull(name, v.hint?.toString(), v.contentDescription?.toString(), id) + hints
            if (AppGuide.looksPrivate(words.joinToString(" "))) return true
        }
        return false
    }

    /** Every password variation an input type has: text, visible, web, and a number's. */
    fun passwordType(type: Int): Boolean {
        val variation = type and InputType.TYPE_MASK_VARIATION
        return when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /**
     * An autofill hint for a password (password, newPassword, …), a card
     * (creditCardNumber, creditCardSecurityCode, the expiry's) or a one-time
     * code (smsOTPCode, emailOTPCode, 2faAppOTPCode).
     */
    fun privateHint(hint: String): Boolean {
        val h = hint.lowercase(java.util.Locale.ROOT)
        return h.contains("password") || h.contains("creditcard") || h.contains("otpcode") || h == "onetimecode" || h == "one-time-code"
    }

    /**
     * A private field ([protectedView]) covers most of [rect] (window pixels),
     * or [rect] most of it, among the views of [root]'s window. A walk of the
     * window, kept for 100 ms.
     */
    fun privateFieldUnder(rect: Rect, root: View): Boolean {
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return privateFields(root).any { f ->
            val both = Rect()
            if (!both.setIntersect(f, rect) || both.width() <= 0 || both.height() <= 0) return@any false
            both.width().toLong() * both.height() * 2 >= minOf(f.width().toLong() * f.height(), rect.width().toLong() * rect.height())
        }
    }

    private var kept: Triple<WeakReference<View>, Long, List<Rect>>? = null

    private fun privateFields(root: View): List<Rect> {
        val now = android.os.SystemClock.uptimeMillis()
        kept?.let { (r, at, rects) -> if (r.get() === root && now - at < 100) return rects }
        val found = ArrayList<Rect>()
        var seen = 0
        fun walk(v: View, depth: Int) {
            if (depth > 64 || seen++ > 2_000 || v.visibility != View.VISIBLE || v.alpha <= 0.01f) return
            if (v is EditText) {
                if (protectedView(v, "")) windowRect(v)?.let { found.add(it) }
                return
            }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
        }
        walk(root, 0)
        kept = Triple(WeakReference(root), now, found)
        return found
    }

    fun maxLength(v: View?): Int? {
        val t = v as? TextView ?: return null
        return t.filters?.filterIsInstance<InputFilter.LengthFilter>()?.firstOrNull()?.max?.takeIf { it in 1 until Int.MAX_VALUE }
    }
}

/** The device's answers about a mark. */
internal object AndroidGuideSpace : GuideSpace {
    override fun attached(view: View): Boolean = view.isAttachedToWindow

    override fun frameOf(entry: GuideEntry): GuideRect? {
        val host = entry.host() ?: return null
        if (!host.isAttachedToWindow) return null
        val b = GuideMarks.safe(null) { entry.spec.bounds() } ?: return null
        val origin = IntArray(2)
        host.rootView.getLocationOnScreen(origin)
        val d = host.resources.displayMetrics.density.toDouble()
        return GuideRect((origin[0] + b.left) / d, (origin[1] + b.top) / d, b.width() / d, b.height() / d)
    }

    override fun inFront(entry: GuideEntry): Boolean = GuideScreens.inFront(entry.host())

    override fun isPrivate(entry: GuideEntry): Boolean =
        GuideMarks.isPrivateView(entry.view ?: GuideMarks.safe(null) { entry.spec.root() })

    /** The marked view — or, for a registered target, its root — is a password or card field. */
    override fun viewProtected(entry: GuideEntry): Boolean {
        val v = entry.view ?: GuideMarks.safe(null) { entry.spec.root() } ?: return false
        return GuideViews.protectedView(v, entry.spec.name)
    }

    override fun privateUnder(entry: GuideEntry): Boolean {
        val host = entry.host() ?: return false
        if (!host.isAttachedToWindow) return false
        val b = GuideMarks.safe(null) { entry.spec.bounds() } ?: return false
        return GuideViews.privateFieldUnder(b, host.rootView)
    }

    override fun maxLength(entry: GuideEntry): Int? = GuideViews.maxLength(entry.view)

    override fun density(entry: GuideEntry): Double =
        (entry.host()?.resources ?: Resources.getSystem()).displayMetrics.density.toDouble()
}
