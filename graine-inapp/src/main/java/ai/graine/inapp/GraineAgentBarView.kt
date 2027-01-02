package ai.graine.inapp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/**
 * THE VOICE BAR — what the customer sees during a call, drawn by the SDK
 * exactly as the dashboard's Garage draws it in its phone preview.
 *
 * A bar rather than a sheet: the agent can see the screen and tell the
 * customer what to tap, and a sheet would cover the very thing it is talking
 * about. Place it at the bottom of your layout, above your tab bar.
 *
 * The DASHBOARD decides how it looks — the design the brand chose, element by
 * element as contract/DESIGN.md → Voice bar specifies, and nothing the app
 * passes: a 60 dp bar in `surface` (translucent under glass) with its outline,
 * `radius.xl` corners and the floating shadow or the hard offset; the accent
 * avatar with the design's launcher glyph (or the brand's logo, whole, on its
 * plate — contract/DESIGN.md "The brand's logo" — or the first letter);
 * the heading and a status line whose four-bar meter moves at the design's
 * pace; the microphone in `accent` (`danger` when muted); the end button in
 * `danger` on a call and a quiet close otherwise. The SDK's own icons are
 * drawn in the design's icon style, the words in the design's typeface, which
 * the SDK fetches itself. Above the bar, the line being said sits on a card
 * of its own, and it rises in over the design's duration. Under a design's
 * window chrome that card, the chat and the components open as desktop
 * windows: traffic lights and a monospaced title (contract/DESIGN.md →
 * Window chrome).
 *
 * It says the network's name out loud — "Weak connection", "No connection",
 * "Reconnecting…" — because a customer whose agent goes quiet on a train
 * reads "Listening" and concludes the agent is broken. While the call is
 * coming up, and while the agent works out its answer, the status line IS the
 * dashboard's loader, in the brand's words — and a connect says where it is: a
 * retry or a switch to the other transport is the loader's "reconnecting"
 * moment, a wait past four seconds "Still connecting…" (only while the brand
 * kept the default words), and a call nothing could carry "Couldn’t connect ·
 * tap to retry", with the microphone starting a new one.
 *
 * One unit, bottom up: the bar, the live caption, and the components the
 * agent draws ([widgetView]) — so a card the agent shows sits on the bar and
 * moves with it.
 *
 *  - [accent], [name], [avatarUrl], [scheme] and [radius] override one thing
 *    each; the design is the source for everything else. From a server that
 *    predates designs, the bar is Graine Classic in the dashboard's accent,
 *    corners and light/dark — the look every surface had before designs.
 *  - The CUSTOMER decides where it sits: drag it up or down (a tap still
 *    taps). Restore a saved spot with [placementOffset]; hear about a new one
 *    in [onPlacementChange] and persist it — the SDK has no storage of its own.
 *  - The KEYBOARD never covers it: it rises by the keyboard's height minus
 *    whatever the app has done already, a window that shrank or a screen moved
 *    up ([KeyboardLift.liftFor]), so it is
 *    right under adjustResize, adjustPan and edge-to-edge alike.
 *  - [onClose] hears the end button when there is no call to end (and after a
 *    hang-up): hide the bar there, or go back to your launcher.
 *
 * Built from plain platform widgets: no AndroidX, no Compose, no Material, so
 * it drops into any app without a dependency conflict. Every piece is public
 * state on [GraineVoice]; an app with its own design system can draw its own
 * from those and ignore this class.
 */
class GraineAgentBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs), GraineListener {

    // ── overrides: the dashboard is the source, these are the exceptions ──

    /** #RRGGBB for the avatar, the microphone and the meter. Default: the design's accent. */
    var accent: String? = null
        set(v) { field = v; applyLook() }
    /** The name beside the status. Default: the dashboard's heading, else "Assistant". */
    var name: String? = null
        set(v) { field = v; applyLook() }
    /**
     * A picture for the avatar, filling its circle — the app's own, so it is
     * the app's to crop. Default: the design's glyph, else the dashboard's
     * logo (drawn whole on its plate, never cropped), else the first letter.
     */
    var avatarUrl: String? = null
        set(v) { field = v; applyLook() }
    /** "light", "dark" or "auto" (the device). Default: the design's scheme. */
    var scheme: String? = null
        set(v) { field = v; applyLook(); widgetView.scheme = v }
    /** Corner rounding in dp for the caption card (the bar takes it plus 8, at most 26). Default: the design's radius.lg and radius.xl. */
    var radius: Int? = null
        set(v) { field = v; applyLook() }

    /**
     * The end button was pressed with no call to end, or a call was just hung
     * up (once its goodbye has left the speaker): close the bar — hide it, or
     * show your launcher again. Unset, a close does nothing: the bar stays.
     */
    var onClose: (() -> Unit)? = null

    // ── where it sits ──────────────────────────────────────────────────────

    /** Let the customer drag it up and down. The offset is 0 while off. */
    var draggable: Boolean = true
        set(v) { field = v; if (!v) { offsetDp = 0; applyTranslation() } }

    /**
     * Where the customer left it: dp above its anchor. Set it to restore a
     * position you persisted; it is clamped to the screen once the bar has
     * been laid out.
     */
    var placementOffset: Int
        get() = offsetDp
        set(v) { pendingRestore = v; if (isLaidOut && rootView.height > 0) restorePlacement() }

    /** The customer let go somewhere new. Persist the value and hand it back to [placementOffset]. */
    var onPlacementChange: ((bottomOffset: Int) -> Unit)? = null

    /** Rise above the soft keyboard, by as much as the app's layout has not already done. On by default. */
    var keyboardAware: Boolean = true
        set(v) { field = v; updateKeyboard() }

    /** Put it back on its anchor, and say so. */
    fun resetPlacement() {
        offsetDp = 0
        applyTranslation()
        onPlacementChange?.invoke(0)
    }

    /** The components the agent draws, mounted above the caption so they move with the bar. */
    val widgetView: GraineWidgetView = GraineWidgetView(context)

    /**
     * The agent this bar talks to — the default one unless set:
     * `bar.graine = GraineInApp.get("sales")` for another of the app's agents
     * (GraineInApp.init's name). Its voice (attach it once, as the default
     * agent's: `GraineInApp.get("sales").voice.attach(activity)`), its design
     * and, unless [chat] was set to a conversation of the app's own, its chat.
     * Set it on a screen's way in; a call already live stays with its own agent.
     */
    var graine: GraineInApp = GraineInApp.primary()
        set(v) {
            if (field === v) return
            val old = field
            val attached = isAttachedToWindow
            if (attached) {
                old.voice.barShown(this, false)
                old.removeListener(this)
                unwatch?.invoke()
                unwatch = null
                unwatchCaptions?.invoke()
                unwatchCaptions = null
            }
            field = v
            widgetView.graine = v
            // The chat window is drawn for one agent: the next one is made for this one.
            chatWindow?.let { chatSlot.removeView(it) }
            chatWindow = null
            dismissBigChat()
            if (attached) {
                old.chatScreenWatchers.remove(screenClosed)
                v.chatScreenWatchers.add(screenClosed)
                old.chatScreenCallWatchers.remove(screenCall)
                v.chatScreenCallWatchers.add(screenCall)
            }
            // The chat follows the agent, unless the app draws a conversation of its own.
            if (chat === old.chat) chat = v.chat
            if (attached) {
                v.addListener(this)
                v.voice.barShown(this, isShown)
                unwatch = v.onDesignChange { applyLook() }
                unwatchCaptions = v.voice.onCaptionsChange(captionsWatcher)
            }
            chosenSurface = null
            applyLook()
        }
    private val voice get() = graine.voice

    /** Redraw when the chat changes — a line arrived or grew, it came online, it dropped. */
    private val chatWatcher = Runnable { if (isAttachedToWindow) refresh() }

    /**
     * The text conversation the bar opens beside the call, with the switch
     * between them, as the dashboard decides (Appearance → mode and start:
     * voice, chat, or both — contract/DESIGN.md → Chat window). The SDK's own
     * chat ([GraineChat], `GraineInApp.get().chat`) by default; set your own
     * [ChatSource] to draw a conversation the app runs itself, or null for the
     * call alone whatever the dashboard offers.
     */
    var chat: ChatSource? = graine.chat
        set(v) {
            if (field === v) return
            field?.let { old -> old.removeChangeListener(chatWatcher); if (chatOnScreen) old.shown(false) }
            chatOnScreen = false
            field = v
            if (isAttachedToWindow) v?.addChangeListener(chatWatcher)
            chosenSurface = null
            refresh()
        }

    /** The chat is the surface on screen now — what [ChatSource.shown] was last told. */
    private var chatOnScreen = false

    private var lastCaption: String? = null
    private var unwatchCaptions: (() -> Unit)? = null

    /** The voice's captions switch moved, or its captions were cleared: the card follows. */
    private val captionsWatcher: () -> Unit = {
        if (voice.captions.isEmpty()) { lastCaption = null; captionLive = false }
        if (isAttachedToWindow) refresh()
    }
    private var captionRole = Role.AGENT
    private var captionLive = false
    private var micDenied = false
    private var look = Look.resolve(this)
    private var unwatch: (() -> Unit)? = null
    private var captionShown = false
    private var chatShown = false
    /** The loader moment and words the status line shows; null while it shows words alone. */
    private var shownLoader: String? = null
    /** The customer's last switch between the call and the chat; null follows the dashboard. */
    private var chosenSurface: String? = null
    private var chatWindow: ChatWindowView? = null
    /** A bigger chat window — a phone's sheet, a tablet's panel — in its own window over the app. */
    private var bigChat: ChatWindowDialog? = null
    /** The full-screen chat this bar opened ([GraineChatActivity]) is up. */
    private var screenOpen = false
    /**
     * The page guide folded this bar's chat away to show the person something
     * in the app (contract page-guide/1 §10.4): the conversation is kept, the
     * bar says it is still there, and one tap on its words brings it back.
     */
    private var guideAside = false
    /** The agent's words of that chat, on the card above the bar while it is folded away; null when they aren't shown. */
    private var folded: FoldedWords? = null
    /** The words a screen reader has heard of it: an answer is said once, when it is whole. */
    private var foldedSaid: String? = null
    /** The app's opens of the chat ([GraineChat.open]) this bar has seen: a new one moves it to the chat. */
    private var seenOpens = 0
    /** That full-screen chat was closed: do what the chevron does. */
    private val screenClosed: () -> Unit = { post { if (screenOpen) { screenOpen = false; closeChat() } } }
    /** That full-screen chat asked for a call: back here, and the call starts — its close then has nothing left to do. */
    private val screenCall: () -> Unit = { post { if (screenOpen) { screenOpen = false; callFromChat() } } }
    /** Icons drawn for this look, by name and colour: a caption arriving redraws the buttons, not the drawings. */
    private val icons = HashMap<String, Drawable>()
    /** The bar's corners and whether its face is opaque, for the outline this view casts its shadow in. */
    private var barCornerPx = 0f
    private var barOpaque = true

    private val captionYou = TextView(context).apply {
        text = "YOU"
        maxLines = 1
        visibility = GONE
    }
    private val captionText = TextView(context).apply {
        maxLines = VoiceBar.CAPTION_LINES
        ellipsize = TextUtils.TruncateAt.END
    }
    /** The caption card's title bar, when the design opens it as a window. */
    private val captionBar = WindowTitleBar(context).apply {
        visibility = GONE
        // "captions" names the card; what TalkBack reads is the line on it.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private val captionBody = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(captionYou, Ui.matchWidth().apply { bottomMargin = Ui.dp(context, 2) })
        addView(captionText, Ui.matchWidth())
    }
    private val caption = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = GONE
        Ui.holdsTouches(this)
        // With the folded chat's words on it, a tap shows the chat: said as what it does.
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (folded != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "show the chat"))
            }
        }
        addView(captionBar, Ui.matchWidth())
        addView(captionBody, Ui.matchWidth())
    }
    private val chatSlot = FrameLayout(context).apply { visibility = GONE }
    private val avatar = FrameLayout(context)
    private val nameView = TextView(context).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val statusText = TextView(context).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val meter = MeterView(context)
    private val statusRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(meter, Ui.wrap())
        addView(statusText, Ui.wrap())
    }
    /** The status line: the meter and words, or the loader while waiting. */
    private val statusSlot = FrameLayout(context)
    private val words = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(nameView, Ui.matchWidth())
        addView(statusSlot, Ui.matchWidth().apply { topMargin = Ui.dp(context, 1) })
    }
    private val switchButton = RoundButton(context).apply { visibility = GONE; setOnClickListener { switchSurface() } }
    private val micButton = RoundButton(context).apply { setOnClickListener { pressMic() } }
    private val endButton = RoundButton(context).apply { setOnClickListener { pressEnd() } }
    private val bar = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        Ui.holdsTouches(this)
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        bar.addView(avatar, LayoutParams(px(VoiceBar.BUTTON), px(VoiceBar.BUTTON)))
        bar.addView(words, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(switchButton, Ui.wrap())
        bar.addView(micButton, Ui.wrap())
        bar.addView(endButton, Ui.wrap())
        statusSlot.addView(statusRow)
        addView(widgetView, Ui.matchWidth())
        addView(chatSlot, Ui.matchWidth().apply { bottomMargin = px(VoiceBar.STACK_GAP) })
        addView(caption, Ui.matchWidth().apply { bottomMargin = px(VoiceBar.STACK_GAP) })
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, px(VoiceBar.HEIGHT)))
        // The floating shadow is cast by THIS view, in the bar's outline. Cast by the bar, it was drawn
        // inside this view and cut off at its bottom edge — the bar's own — as a grey box behind the corners.
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (bar.width <= 0 || bar.height <= 0) { outline.setEmpty(); return }
                outline.setRoundRect(bar.left, bar.top, bar.right, bar.bottom, barCornerPx)
                // A translucent (glass) face casts no shadow, as the platform rules for any translucent fill.
                outline.alpha = if (barOpaque) 1f else 0f
            }
        }
        applyLook()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // The bar moves down this view when a caption or a component appears above it: the shadow follows.
        invalidateOutline()
        // What the page guide says beside an element keeps clear of this bar as it is now, and the card of what it shows.
        if (changed) graine.guide?.barMoved()
        guideMakeWay()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        GuideBars.add(this)
        graine.addListener(this)
        graine.chatScreenWatchers.add(screenClosed)
        graine.chatScreenCallWatchers.add(screenCall)
        seenOpens = (chat as? GraineChat)?.opens ?: 0
        chat?.addChangeListener(chatWatcher)
        voice.barShown(this, isShown)
        unwatch = graine.onDesignChange { applyLook() }
        unwatchCaptions = voice.onCaptionsChange(captionsWatcher)
        viewTreeObserver.addOnGlobalLayoutListener(layoutWatcher)
        viewTreeObserver.addOnPreDrawListener(placeWatcher)
        setOnApplyWindowInsetsListener { v, insets ->
            // Android 11 can announce a keyboard's animation and never start it: by now it has started, or there is none.
            post { if (!keyboardMoves) movingKeyboard = null; updateKeyboard() }
            v.onApplyWindowInsets(insets)
        }
        if (Build.VERSION.SDK_INT >= 30) setWindowInsetsAnimationCallback(ImeAnimation())
        applyLook()
    }

    override fun onDetachedFromWindow() {
        GuideBars.remove(this)
        voice.barShown(this, false)
        graine.removeListener(this)
        graine.chatScreenWatchers.remove(screenClosed)
        graine.chatScreenCallWatchers.remove(screenCall)
        chat?.removeChangeListener(chatWatcher)
        dismissBigChat()
        showChat(false)
        unwatch?.invoke()
        unwatch = null
        unwatchCaptions?.invoke()
        unwatchCaptions = null
        viewTreeObserver.removeOnGlobalLayoutListener(layoutWatcher)
        viewTreeObserver.removeOnPreDrawListener(placeWatcher)
        movingKeyboard = null
        keyboardMoves = false
        place.forget()
        setOnApplyWindowInsetsListener(null)
        if (Build.VERSION.SDK_INT >= 30) setWindowInsetsAnimationCallback(null)
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        applyLook()
        // Turned: a sheet or a panel takes its size again.
        bigChat?.takeIf { it.isShowing }?.place()
    }

    /**
     * Shown or hidden — this view, or anything holding it (onClose hiding it
     * is the usual way). While it is on screen the customer's UI is open: a
     * page still loading behind it is a connect they wait on, and the last
     * bar leaving forgets a failed connect, as the React Native launcher does
     * when it is deactivated. Only ever dispatched to an attached view.
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        voice.barShown(this, isShown)
        if (isAttachedToWindow) refresh()
    }

    /** Tell the chat whether this bar shows it: on screen it connects; off every screen it closes after a moment. */
    private fun showChat(on: Boolean) {
        if (on == chatOnScreen) return
        chatOnScreen = on
        chat?.shown(on)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        // Back from Settings with the microphone granted: "Needs microphone" is no longer true, and the button may act again.
        if (hasWindowFocus && micDenied && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            micDenied = false
            refresh()
        }
    }

    // ── the dashboard is the source; the view follows it ─────────────────────

    /** Everything visual, resolved once from the design and the overrides. */
    private class Look(
        /** The design's tokens for now — Graine Classic when the server sent none. */
        val t: ThemeTokens,
        val accent: Int,
        /** What reads on [accent]: the design's own, unless a host override replaced the accent. */
        val onAccent: Int,
        /** The accent at chip strength: the switch and close buttons. */
        val soft: Int,
        val name: String,
        /** A host's own avatar picture; it wins over the glyph. */
        val hostImage: String?,
        val logoUrl: String?,
        /** What the logo sits on: the accent, or white with a hairline. */
        val logoPlate: LogoPlate,
        val loader: LoaderLook,
        val loaderColor: Int,
        val barRadiusDp: Double,
        val captionRadiusDp: Double,
        val appearance: JSONObject?,
    ) {
        val surface = Themed.surface(t)
        val border = Themed.color(t.colors.border)
        val text = Themed.color(t.colors.text)
        val muted = Themed.color(t.colors.textMuted)
        val danger = Themed.color(t.colors.danger)

        companion object {
            fun resolve(v: GraineAgentBarView): Look {
                val g = v.graine
                val appearance: JSONObject? = g.session?.appearance
                val dash = Appearance.resolve(appearance, Appearance.DEFAULT_ACCENT, "Assistant", origin = g.config.baseUrl)
                val designed = g.themeTokens(v.context, v.scheme)
                // No design — a server that predates designs, or the moment before the session arrives: Graine
                // Classic in the dashboard's light or dark, accent and corners, the look before designs.
                val t = designed ?: if (Appearance.isDark(v.scheme ?: Js.strOrEmpty(appearance?.opt("theme")).ifEmpty { "auto" }, Ui.isDeviceDark(v.context)))
                    Design.CLASSIC_DARK else Design.CLASSIC_LIGHT
                val accentHex = v.accent?.takeIf { Appearance.argb(it) != null } ?: designed?.colors?.accent ?: dash.accent
                val own = Design.normaliseHex(accentHex) == Design.normaliseHex(t.colors.accent)
                val loader = Loaders.resolve(appearance?.opt("loader"))
                // The dashboard's corner rounding scales Classic's radii, as the server scales them for such an embed.
                val corners = if (designed == null) dash.radius / 18.0 else 1.0
                val accent = Appearance.argb(accentHex) ?: Color.parseColor(Appearance.DEFAULT_ACCENT)
                return Look(
                    t = t,
                    accent = accent,
                    onAccent = Themed.color(if (own) t.colors.onAccent else Themed.readableOnHex(accentHex), Color.WHITE),
                    soft = Themed.color(VoiceBar.softFor(accentHex, t)),
                    name = v.name ?: dash.heading,
                    hostImage = v.avatarUrl?.takeIf { it.isNotBlank() },
                    logoUrl = dash.logoUrl,
                    logoPlate = dash.logoPlate,
                    loader = loader,
                    // The loader's own colour, else the design's accent — as the React Native loader draws it.
                    loaderColor = Appearance.argb(loader.color) ?: Appearance.argb(designed?.colors?.accent ?: dash.accent) ?: accent,
                    barRadiusDp = v.radius?.let { minOf(26, it + 8).toDouble() } ?: (t.shape.radius.xl * corners),
                    captionRadiusDp = v.radius?.toDouble() ?: (t.shape.radius.lg * corners),
                    appearance = appearance,
                )
            }
        }
    }

    private fun applyLook() {
        look = Look.resolve(this)
        icons.clear()
        val l = look
        val t = l.t
        val line = Themed.px(context, t.shape.borderWidth)

        // The bar: 60 high, 9 either side, items 10 apart; surface, outline, radius.xl, and its depth.
        val pad = px(VoiceBar.PADDING)
        val corner = Themed.px(context, l.barRadiusDp).toFloat()
        Themed.surface(bar, t, l.surface, corner, line, l.border, t.elevation.floating, pad, 0, pad, 0)
        // Its soft shadow is cast by this view instead (see the outline provider): same depth, same colour.
        barCornerPx = corner
        barOpaque = Color.alpha(l.surface) == 255
        elevation = bar.elevation
        if (Build.VERSION.SDK_INT >= 28) {
            outlineSpotShadowColor = bar.outlineSpotShadowColor
            outlineAmbientShadowColor = bar.outlineAmbientShadowColor
        }
        bar.elevation = 0f
        invalidateOutline()
        // A hard offset is drawn inside the view, below the face: the view grows by it, the face stays 60.
        val room = t.elevation.hardOffset?.let { Themed.px(context, Math.abs(it.y)) } ?: 0
        bar.layoutParams = (bar.layoutParams as LayoutParams).apply { height = px(VoiceBar.HEIGHT) + room }
        Ui.gap(bar, px(VoiceBar.GAP))

        // The name: 14, the body family at weights.strong. The status: caption size, weights.body, textMuted.
        nameView.text = l.name
        nameView.setTextColor(l.text)
        type(nameView, t.font.weights.strong, VoiceBar.NAME_SP, VoiceBar.NAME_LINE_SP)
        statusText.setTextColor(l.muted)
        type(statusText, t.font.weights.body, t.font.scale.caption, t.font.scale.caption * VoiceBar.STATUS_LINE)
        Ui.gap(statusRow, px(VoiceBar.STATUS_GAP))
        meter.configure(l.accent, t.motion)

        // The caption: surface, outline, radius.lg, the card shadow or the hard offset, 12 by 8 inside —
        // and with window chrome, a 24 dp "captions" title bar across its top, the 12 by 8 under it.
        val ph = px(VoiceBar.CAPTION_PAD_H); val pv = px(VoiceBar.CAPTION_PAD_V)
        val captionCorner = Themed.px(context, l.captionRadiusDp).toFloat()
        val window = WindowChrome.titleBar(t, WindowChrome.Surface.CAPTION)
        if (window == null) {
            Themed.surface(caption, t, l.surface, captionCorner, line, l.border, t.elevation.card, ph, pv, ph, pv)
            captionBar.visibility = GONE
            captionBody.setPadding(0, 0, 0, 0)
        } else {
            captionBar.frame(caption, captionBody, window, t, l.surface, captionCorner, line, l.border, t.elevation.card, ph, pv, ph, pv)
        }
        captionYou.setTextColor(l.accent)
        type(captionYou, t.font.weights.strong, VoiceBar.YOU_SP, null)
        captionYou.letterSpacing = VoiceBar.YOU_TRACKING_EM.toFloat()
        captionText.setTextColor(l.text)
        type(captionText, t.font.weights.strong, VoiceBar.CAPTION_SP, VoiceBar.CAPTION_LINE_SP)

        // A circle: the logo fitted into 70% of it, whole, on its plate.
        Mark.fill(avatar, t, VoiceBar.BUTTON, VoiceBar.AVATAR_GLYPH, "circle", null, l.accent, l.onAccent, l.hostImage, l.logoUrl,
            l.logoPlate, l.name.trim().firstOrNull()?.uppercase() ?: "A")
        shownLoader = null
        refresh()
    }

    /** Text in the design's body family at a weight and size, spaced as the design spaces body text. */
    private fun type(tv: TextView, weight: Int, sp: Double, lineSp: Double?) {
        val f = look.t.font
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp.toFloat())
        Themed.face(tv, f.body, weight, graine)
        tv.letterSpacing = f.letterSpacing.body.toFloat()
        lineSp?.let { Ui.lineHeight(tv, it.toFloat()) }
    }

    /** An SDK icon in the design's style, at the bar's icon size. */
    private fun icon(name: String, color: Int): Drawable = icons.getOrPut("$name|$color") {
        IconDrawable(name, look.t.icons.style, look.t.icons.stroke, color, px(VoiceBar.ICON))
    }

    override fun onSessionReady(session: SessionConfig) = applyLook()
    override fun onCallState(connected: Boolean, connecting: Boolean) {
        if (connected || connecting) micDenied = false
        refresh()
    }
    override fun onQuality(quality: ConnectionQuality) = refresh()
    override fun onNetwork(online: Boolean) = refresh()
    override fun onReconnecting(active: Boolean) = refresh()
    override fun onConnectProgress(stage: ConnectStage?, slow: Boolean, failed: Boolean) = refresh()
    override fun onConnectivity(state: Connectivity, attempt: Int, reason: String?) = refresh()
    override fun onTransport(transport: Transport, requested: Transport, reason: String?, message: String?) = refresh()
    override fun onError(message: String) = refresh()
    override fun onChatState(connected: Boolean, connecting: Boolean) = refresh()
    override fun onEnded() { lastCaption = null; captionLive = false; refresh() }
    override fun onMicDenied(reason: String) { micDenied = true; refresh() }

    override fun onCaption(role: Role, text: String, live: Boolean) {
        if (text.isNotBlank()) { lastCaption = text; captionRole = role; captionLive = live }
        refresh()
    }

    /** The surfaces as they stand: the dashboard's, a chat attached or not, the customer's last switch. */
    private fun surfaces(): VoiceBar.Surfaces? = chat?.let { VoiceBar.surfaces(look.appearance, chosenSurface) }

    private fun refresh() {
        val l = look
        val t = l.t
        val source = chat
        // The app opened the chat (GraineChat.open): the bar moves to it, where the agent offers one.
        (source as? GraineChat)?.let { g ->
            if (g.opens != seenOpens) {
                seenOpens = g.opens
                if (surfaces()?.allowed?.contains("chat") == true) chosenSurface = "chat"
                // Folded away by the page guide, it is asked for again: as a tap on the bar's words brings it back.
                if (guideAside) { guideAside = false; graine.guide?.personReopened() }
            }
        }
        val s = surfaces()
        val inChat = source != null && s?.start == "chat"
        val canSwitch = source != null && s?.canSwitch == true
        // Folded away by the page guide: kept, and said so, until the person brings it back (or leaves the chat).
        if (!inChat) guideAside = false
        val aside = guideAside
        val failed = voice.connectivity == Connectivity.FAILED
        val callFailed = voice.callFailed

        val status = VoiceBar.status(VoiceBar.StatusInput(
            error = voice.error != null,
            chat = inChat,
            chatOnline = source?.online == true,
            chatFailed = source?.failed == true,
            chatDisconnected = (source as? GraineChat)?.disconnected == true,
            online = voice.online,
            reconnecting = voice.reconnecting,
            connectivity = voice.connectivity,
            micDenied = micDenied,
            ready = voice.ready,
            connecting = voice.connecting,
            muted = voice.muted,
            connected = voice.connected,
            thinking = voice.phase == CallPhase.THINKING,
            speaking = voice.phase == CallPhase.SPEAKING,
            quality = voice.quality,
            callFailed = callFailed,
            connectStage = voice.connectStage,
            slowConnect = voice.slowConnect,
            connectingText = l.loader.text.connecting ?: VoiceBar.DEFAULT_CONNECTING,
        ))
        val moment = if (aside) null else status.loader
        if (moment != null) {
            // Waiting: the status line IS the loader the brand chose, in its words for this moment —
            // or the bar's own, when it has some ("Still connecting…").
            val loaderWords = VoiceBar.loaderWords(status, l.loader.text)
            val key = "$moment|$loaderWords"
            if (shownLoader != key) {
                shownLoader = key
                statusSlot.removeAllViews()
                statusSlot.addView(GraineLoaderView.withLabel(context, l.loader, l.loaderColor, l.border, l.muted,
                    loaderWords, sizeDp = VoiceBar.LOADER, logoUrl = l.logoUrl) { label ->
                    type(label, t.font.weights.strong, maxOf(t.font.scale.caption, Math.round(VoiceBar.LOADER * 0.65).toDouble()), null)
                    label.maxLines = 1
                    label.ellipsize = TextUtils.TruncateAt.END
                }.apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START })
            }
        } else {
            if (shownLoader != null || statusRow.parent == null) {
                shownLoader = null
                statusSlot.removeAllViews()
                statusSlot.addView(statusRow)
            }
            statusText.text = if (aside) GuideAside.BAR_WORDS else status.text
            meter.visibility = if (status.meter && !aside) VISIBLE else GONE
        }
        // "Couldn’t load · tap to retry" and "Couldn’t connect · tap to retry" mean the words too, not only
        // the microphone: a failed load reloads the page, a call nothing could carry is placed again.
        val chatRetries = inChat && source?.failed == true && source.online.not()
        val retries = ((failed || callFailed) && !inChat) || chatRetries
        words.setOnClickListener(when {
            aside -> OnClickListener { guideBringBack() }
            retries -> OnClickListener {
                when {
                    chatRetries -> retryChat()
                    voice.connectivity == Connectivity.FAILED -> voice.retry()
                    else -> voice.start()
                }
            }
            else -> null
        })
        words.isClickable = aside || retries

        // The way to the other surface, only when both are offered.
        switchButton.visibility = if (canSwitch) VISIBLE else GONE
        if (canSwitch) {
            switchButton.draw(l.soft, icon(if (inChat) SdkIcons.CALL else SdkIcons.CHAT, l.text), if (inChat) "Switch to a call" else "Switch to chat")
        }

        // Off a call the microphone STARTS one; on a call it is the mute; after a failed load it retries.
        micButton.visibility = if (inChat) GONE else VISIBLE
        val muted = voice.muted
        micButton.draw(
            if (muted) l.danger else l.accent,
            icon(if (muted) SdkIcons.MIC_OFF else SdkIcons.MIC, if (muted) Color.WHITE else l.onAccent),
            when { failed || callFailed -> "Try again"; !voice.connected -> "Start talking to ${l.name}"; muted -> "Unmute"; else -> "Mute" },
            enabled = !VoiceBar.micBlocked(voice.error != null, micDenied, voice.connecting, voice.ready, voice.connectivity),
        )

        // Loud only while there is a call to end; otherwise it closes.
        val live = voice.connected
        endButton.draw(
            if (live) l.danger else l.soft,
            icon(if (live) SdkIcons.END else SdkIcons.CLOSE, if (live) Color.WHITE else l.muted),
            if (live) "End call" else "Close",
        )

        // How big the chat is (contract/DESIGN.md "Chat window" → Size): above the bar, a phone's sheet or a
        // tablet's panel, or the whole screen — the open's size, then the app's, then the design's.
        val metrics = resources.displayMetrics
        val decided = ChatWindowLayout.barPresentation(
            source != null && inChat, (source as? GraineChat)?.openedSize, graine.config.chatSize, t.chat?.size,
            metrics.widthPixels / metrics.density.toDouble(), metrics.heightPixels / metrics.density.toDouble(),
        )
        // A sheet or a panel needs an activity to open its window from; a bar made without one keeps the compact window.
        val fits = if ((decided == ChatWindowLayout.Presentation.SHEET || decided == ChatWindowLayout.Presentation.PANEL) &&
            Ui.activity(context) == null) ChatWindowLayout.Presentation.WINDOW else decided
        // Folded away by the page guide: no window shows it until the person brings it back.
        val presentation = if (aside) null else fits
        showBigChat(source, presentation)

        // Above the bar: the compact chat window in the chat, else the line being said on a call.
        if (source != null && presentation == ChatWindowLayout.Presentation.WINDOW) {
            val w = chatWindow ?: ChatWindowView(context, graine).also { cw ->
                chatWindow = cw
                cw.onSend = { text -> chat?.send(text) }
                cw.onRetry = { retryChat() }
                cw.onCancelCall = { id -> (chat as? GraineChat)?.cancelUpcomingCall(id) }
                cw.onBook = { openBooking() }
                cw.onNewConversation = { (chat as? GraineChat)?.newConversation() }
                cw.onCollapse = { closeChat() }
                wireChatV2(cw)
                chatSlot.addView(cw, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            }
            w.render(t, l.accent, l.onAccent, l.name, l.hostImage, l.logoUrl, l.logoPlate, source.messages, source.online,
                replying = source.typing, failed = source.failed, keyboardUp = keyboardUp, loader = l.loader, loaderColor = l.loaderColor,
                upcoming = (source as? GraineChat)?.upcomingRows() ?: emptyList(), callName = graine.schedulingRules.callName ?: l.name,
                bookable = source is GraineChat && graine.bookingAvailable,
                extras = ChatExtras.of(source, canCall = canSwitch))
            chatSlot.visibility = VISIBLE
            if (!chatShown) Themed.enter(chatSlot, t, px(VoiceBar.RISE).toFloat())
        } else {
            chatSlot.visibility = GONE
        }
        chatShown = presentation == ChatWindowLayout.Presentation.WINDOW
        // The chat connects while this bar shows it, and only then (folded away, the guide holds it a while).
        showChat(inChat && isAttachedToWindow && isShown && !aside)

        // Folded away by the page guide, the chat's answer is read on the card instead, while the chat is kept.
        showFolded(if (aside && source?.online == true) AppGuide.foldedWords(source.messages) else null)
        // The voice's captions switch (CC) can hide the card; what is said is kept either way.
        val showCaption = folded != null || (!inChat && voice.connected && voice.captionsOn && !lastCaption.isNullOrBlank())
        captionText.text = folded?.text ?: lastCaption
        // Still arriving: the words at 75%, the card itself solid.
        captionText.alpha = if (folded?.live ?: captionLive) VoiceBar.LIVE_ALPHA else 1f
        // WHO is saying it: captions carry both sides, and an unlabelled line reads as the agent talking to itself.
        captionYou.visibility = if (folded == null && captionRole == Role.CUSTOMER) VISIBLE else GONE
        when {
            !showCaption -> { caption.visibility = GONE; captionShown = false }
            // Where it will stand is known once it is laid out: it comes in then, unless it would cover what the guide shows.
            folded != null -> if (caption.visibility == GONE) { caption.visibility = INVISIBLE; captionShown = false }
            else -> showCaptionCard(true)
        }
    }

    /** The caption card is there, or gives way with its place kept. It rises in over the design's duration; with no motion, it is simply there. */
    private fun showCaptionCard(on: Boolean) {
        caption.visibility = if (on) VISIBLE else INVISIBLE
        if (on && !captionShown) Themed.enter(caption, look.t, px(VoiceBar.RISE).toFloat())
        captionShown = on
    }

    /** The card carries the folded chat's words, or a call's captions again: then a tap on it opens nothing. */
    private fun showFolded(words: FoldedWords?) {
        val was = folded
        folded = words
        if (words == null) foldedSaid = null
        if ((was == null) != (words == null)) {
            if (words != null) {
                caption.setOnTouchListener(null)
                caption.setOnClickListener { guideBringBack() }
            } else {
                caption.setOnClickListener(null)
                caption.isClickable = false
                Ui.holdsTouches(caption)
            }
        }
        // Once it is whole, politely, as what the guide shows is.
        if (words != null && !words.live && words.text != foldedSaid) {
            foldedSaid = words.text
            announceForAccessibility(words.text)
        }
    }

    /**
     * The card with the folded chat's words never stands on what the guide
     * shows: while it would, or while it comes down over it with the keyboard,
     * it gives way. Asked as the bar is laid out or moves, and as the ring does.
     */
    internal fun guideMakeWay() {
        if (folded == null || caption.visibility == GONE || caption.height <= 0) return
        val ring = graine.guide?.ringIn(rootView)
        val covers = ring != null && Rect.intersects(ring, cardPlace().apply { bottom += guideDownPx() })
        if (covers != captionShown) return
        showCaptionCard(!covers)
        // Its place is the app's while it gives way: the guide's tag and note look whether their side is still free.
        graine.guide?.barMoved()
    }

    /** Where the card stands in this window, not where its way in has it now. */
    private fun cardPlace(): Rect {
        val at = IntArray(2)
        caption.getLocationInWindow(at)
        val top = at[1] - caption.translationY.toInt()
        return Rect(at[0], top, at[0] + caption.width, top + caption.height)
    }

    /** The card's place while it gives way: the app's again, for what is ringed there and for a touch on it. Null while it shows. */
    internal fun guideGivenWay(): Rect? =
        if (folded != null && caption.visibility == INVISIBLE && caption.height > 0) cardPlace() else null

    /**
     * What of it stands over the app while the guide shows something, on the
     * screen, in dp: the bar, under what stays up above it — a component the
     * agent drew, and the chat where the window is wide enough to keep it. One
     * folded a moment ago is still laid out there: it doesn't count, and where
     * its keyboard leaves with it the bar counts where it comes to rest.
     */
    internal fun guideStands(): GuideRect {
        val at = IntArray(2)
        bar.getLocationOnScreen(at)
        val above = (if (widgetView.visibility == VISIBLE) widgetView.height else 0) +
            (if (chatSlot.visibility == VISIBLE) chatSlot.height + px(VoiceBar.STACK_GAP) else 0)
        val d = resources.displayMetrics.density.toDouble()
        return GuideRect(at[0] / d, (at[1] - above + guideDownPx()) / d, bar.width / d, (bar.height + above) / d)
    }

    /** The chat is folding away: as long as that takes, and the bar to come down with the chat's keyboard. */
    internal fun guideFolds(): Boolean = guideAside && (sinceFold() < GuideAside.FOLDS_MS || guideComesDown())

    /** The keyboard that was up in the chat leaves with it, and the bar is on its way down — unless a field of the app's own has it now. */
    internal fun guideComesDown(): Boolean {
        if (!guideAside || !keyboardLeaves) return false
        val since = sinceFold()
        return since < GuideAside.FOLDS_MS || (since < GuideAside.COMES_DOWN_MS &&
            (keyboardHeightPx() > 0 || wayDownPx() > 1) && rootView?.findFocus()?.onCheckIsTextEditor() != true)
    }

    private fun sinceFold(): Long = SystemClock.uptimeMillis() - foldedAt

    /** How far up the keyboard has it. */
    private fun wayDownPx(): Float = maxOf(0f, raisedPx - translationY - offsetDp * density)

    /** How far it still has to come down then. */
    private fun guideDownPx(): Int = if (guideComesDown()) Math.round(wayDownPx()) else 0

    /**
     * What is taken then, in the window's pixels: the bar, under a component
     * the agent drew, where it is and where it comes to rest, and the room there
     * for the answer's words, unless what is [ringed] has that.
     */
    internal fun guideOnItsWay(ringed: Rect?): List<Rect> {
        val at = IntArray(2)
        bar.getLocationInWindow(at)
        val above = if (widgetView.visibility == VISIBLE) widgetView.height else 0
        val now = Rect(at[0], at[1] - above, at[0] + bar.width, at[1] + bar.height)
        val down = guideDownPx()
        val words = Rect(now.left, at[1] + down - px(AppGuide.CLEAR_WORDS), now.right, at[1] + down)
        val out = arrayListOf(now, Rect(now).apply { offset(0, down) })
        if (ringed == null || !Rect.intersects(ringed, words)) out.add(words)
        return out
    }

    private fun pressMic() {
        if (voice.connectivity == Connectivity.FAILED) { voice.retry(); return }
        if (voice.connected) voice.setMuted(!voice.muted) else voice.start()
        refresh()
    }

    /** Hang up, THEN close: the goodbye leaves the speaker first, and a page torn down sooner files the call as dropped. */
    private fun pressEnd() {
        guideAside = false
        val live = voice.connected || voice.connecting
        if (live) voice.end()
        // Closing a chat-only bar ends the chat, as hanging up ends a call.
        if (surfaces()?.start == "chat") (chat as? GraineChat)?.close()
        val close = onClose ?: return
        if (live) postDelayed({ close() }, VoiceBar.CLOSE_AFTER_END_MS) else close()
    }

    private fun setSurface(next: String) {
        chosenSurface = next
        refresh()
    }

    private fun switchSurface() {
        guideAside = false
        val next = if (surfaces()?.start == "chat") "voice" else "chat"
        // Into the chat, the call ends: two conversations with one agent is the agent answering twice.
        if (next == "chat" && (voice.connected || voice.connecting)) voice.end()
        // Back to the call, the chat ends — at once, not when it is next unseen. The size an open asked for stays,
        // for the way back.
        if (next == "voice") { showChat(false); (chat as? GraineChat)?.hangUp() }
        setSurface(next)
    }

    /** The chevron, and closing a sheet, a panel or the full screen: back to the call where there is one, else close. */
    private fun closeChat() {
        when (ChatWindowLayout.close(surfaces()?.canSwitch == true)) {
            ChatWindowLayout.Close.BACK_TO_CALL -> switchSurface()
            ChatWindowLayout.Close.CLOSE_BAR -> pressEnd()
        }
    }

    /**
     * The chat's microphone or call button: a call with the agent, exactly as
     * this bar places one — the switch to the call (the chat ends), then the
     * microphone's start. Offered only where the agent takes calls as well.
     */
    private fun callFromChat() {
        if (surfaces()?.canSwitch != true) return
        if (surfaces()?.start == "chat") switchSurface()
        if (!voice.connected && !voice.connecting) pressMic()
    }

    /** A chat window's v2 pieces, answered here: quick replies, the rating, the paperclip and the call. */
    private fun wireChatV2(w: ChatWindowView) {
        w.onQuickReply = { reply -> (chat as? GraineChat)?.sendQuickReply(reply) ?: chat?.send(reply.text) }
        w.onRate = { style, value -> chat?.rate(style, value) }
        w.onAttach = { (chat as? GraineChat)?.onAttach?.invoke() }
        w.onCall = { callFromChat() }
    }

    /**
     * A bigger chat window: a phone's sheet or a tablet's panel in a window of
     * its own ([ChatWindowDialog]), the agent's components above its composer;
     * the whole screen in the chat's own activity, opened once. Anything else
     * takes them away.
     */
    private fun showBigChat(source: ChatSource?, presentation: ChatWindowLayout.Presentation?) {
        val l = look
        val inDialog = presentation == ChatWindowLayout.Presentation.SHEET || presentation == ChatWindowLayout.Presentation.PANEL
        if (source != null && presentation != null && inDialog) {
            val d = bigChat?.takeIf { it.presentation == presentation } ?: run {
                dismissBigChat()
                ChatWindowDialog(context, graine, presentation) { post { closeChat() } }.also { dialog ->
                    dialog.chat.onSend = { text -> chat?.send(text) }
                    dialog.chat.onRetry = { retryChat() }
                    dialog.chat.onCancelCall = { id -> (chat as? GraineChat)?.cancelUpcomingCall(id) }
                    dialog.chat.onBook = { openBooking() }
                    // A sheet and a panel offer New conversation like the window above the bar.
                    dialog.chat.onNewConversation = { (chat as? GraineChat)?.newConversation() }
                    dialog.chat.onCollapse = { closeChat() }
                    wireChatV2(dialog.chat)
                    dialog.chat.setAccessory(GraineWidgetView(context).also { it.graine = graine; it.scheme = scheme })
                    bigChat = dialog
                }
            }
            d.chat.collapseLabel = if (surfaces()?.canSwitch == true) "Collapse" else "Close"
            d.paint(l.t)
            d.chat.render(l.t, l.accent, l.onAccent, l.name, l.hostImage, l.logoUrl, l.logoPlate, source.messages, source.online,
                replying = source.typing, failed = source.failed, loader = l.loader, loaderColor = l.loaderColor,
                upcoming = (source as? GraineChat)?.upcomingRows() ?: emptyList(), callName = graine.schedulingRules.callName ?: l.name,
                bookable = source is GraineChat && graine.bookingAvailable,
                extras = ChatExtras.of(source, canCall = surfaces()?.canSwitch == true))
            val host = Ui.activity(context)
            if (!d.isShowing && isAttachedToWindow && host != null && !host.isFinishing) d.show()
        } else {
            dismissBigChat()
        }
        // The bar's own components step aside while a bigger window carries them.
        widgetView.visibility = if (inDialog) GONE else VISIBLE
        if (source != null && presentation == ChatWindowLayout.Presentation.SCREEN && !screenOpen && isAttachedToWindow) {
            screenOpen = true
            GraineChatActivity.openFromBar(context, graine.name)
        }
    }

    /** "Book a call" in the chat: the booking sheet over the bar's activity. A booking refreshes the card. */
    private fun openBooking() {
        val host = Ui.activity(context) ?: return
        graine.presentBooking(host) { _, _ -> }
    }

    private fun dismissBigChat() {
        val d = bigChat ?: return
        bigChat = null
        if (d.isShowing) d.dismiss()
    }

    /** Nothing could connect the chat: the customer asked to try again. */
    private fun retryChat() {
        val c = chat ?: return
        if (c is GraineChat) c.connect() else { c.shown(false); c.shown(true) }
    }

    private fun px(dp: Double): Int = Ui.dp(context, dp.toFloat())

    // ── the page guide (contract page-guide/1 §10.4) ─────────────────────────

    /**
     * This bar's chat covers what the guide would show: the full screen it
     * opened, a phone's sheet, or on a phone the window above the bar. On a
     * tablet a panel, and that window, stand beside it ([guideChat]).
     */
    internal fun guideCovers(): Boolean = !guideAside && (screenOpen ||
        bigChat?.let { it.isShowing && it.presentation == ChatWindowLayout.Presentation.SHEET } == true ||
        (chatShown && GuideAside.onPhone(resources.displayMetrics.let { it.widthPixels / it.density })))

    /** Its chat beside the app: the window above the bar, or a panel. Null without one, and once it folds away. */
    private fun chatBeside(): View? =
        if (guideAside) null else (bigChat?.takeIf { it.isShowing }?.chat ?: chatSlot.takeIf { chatShown && it.visibility == VISIBLE })?.takeIf { it.width > 0 && it.height > 0 }

    /** Where that chat stands, on the screen in dp. */
    internal fun guideChat(): GuideRect? {
        val chat = chatBeside() ?: return null
        val at = IntArray(2)
        chat.getLocationOnScreen(at)
        val d = resources.displayMetrics.density.toDouble()
        return GuideRect(at[0] / d, at[1] / d, chat.width / d, chat.height / d)
    }

    /** The keyboard while the person types in that chat, on the screen in dp: over the app with it, and gone with it. */
    internal fun guideKeyboard(): GuideRect? {
        val root = rootView ?: return null
        if (chatBeside()?.hasFocus() != true || keyboardHeightPx() <= 0) return null
        val at = IntArray(2)
        root.getLocationOnScreen(at)
        val d = resources.displayMetrics.density.toDouble()
        val top = minOf(keyboardTopPx(), root.height)
        return GuideRect(at[0] / d, (at[1] + top) / d, root.width / d, (root.height - top) / d)
    }

    /** A sheet, a panel or this bar's full-screen chat is over the app. */
    internal fun guideSheetShowing(): Boolean = bigChat?.isShowing == true || screenOpen

    /** This bar has the conversation: on screen, or folded away by the guide. */
    internal fun guideShowsChat(): Boolean = chatOnScreen || guideAside

    /** Fold the chat back to the bar: the conversation is kept, the bar says it is still there. */
    internal fun guideStepAside() {
        if (guideAside) return
        // Up while a chat is over the app in a window of its own, the keyboard is that chat's.
        keyboardLeaves = guideSheetShowing() || (chatSlot.hasFocus() && keyboardHeightPx() > 0)
        foldedAt = SystemClock.uptimeMillis()
        guideAside = true
        if (screenOpen) {
            // Its close then finds nothing left to do (screenOpen is already false).
            screenOpen = false
            GuideScreens.chatScreen()?.takeIf { it.guideFromBar && it.guideAgent === graine }?.finish()
        }
        refresh()
    }

    /** One tap on the bar's words: the chat is back, and stays while the guide is on this answer. */
    private fun guideBringBack() {
        guideAside = false
        graine.guide?.personReopened()
        refresh()
    }

    // ── dragging: the customer decides where it sits ───────────────────────

    private var offsetDp = 0
    private var pendingRestore: Int? = null
    private var imeLiftPx = 0
    /** How much of the keyboard's height the app's own layout has the bar up. */
    private var raisedPx = 0
    /** When the guide folded the chat away last, and whether a keyboard that was up leaves with it. */
    private var foldedAt = 0L
    private var keyboardLeaves = false
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var dragStart = 0

    private val density get() = resources.displayMetrics.density

    /** Space to keep clear at the top: RN's 48, or the status bar if that is taller. */
    @Suppress("DEPRECATION")
    private fun topMarginDp(): Double {
        val insets = rootWindowInsets ?: return 48.0
        val top = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.statusBars()).top else insets.systemWindowInsetTop
        return maxOf(48.0, top / density + 8.0)
    }

    /** Where it may sit, in dp, measured from where the host laid it out (translation excluded). */
    private fun bounds(): Placement.Bounds {
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val layoutBottom = loc[1] - translationY + height
        val windowHeight = rootView.height.toFloat()
        return Placement.Bounds(
            windowHeight = (windowHeight / density).toDouble(),
            baseBottom = ((windowHeight - layoutBottom) / density).toDouble(),
            barHeight = (height / density).toDouble(),
            topMargin = topMarginDp(),
        )
    }

    /** Drag offset plus keyboard lift, never past the top margin however they add up. */
    private fun applyTranslation() {
        if (!isLaidOut) return
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val layoutTop = loc[1] - translationY
        val maxUp = maxOf(0f, layoutTop - (topMarginDp() * density).toFloat())
        val want = offsetDp * density + imeLiftPx
        translationY = -minOf(want, maxUp)
    }

    private fun restorePlacement() {
        val want = pendingRestore ?: return
        if (!isLaidOut || rootView.height <= 0) return
        pendingRestore = null
        offsetDp = if (draggable) Placement.clampOffset(want.toDouble(), bounds()) else 0
        applyTranslation()
    }

    private fun isDrag(ev: MotionEvent): Boolean {
        val dx = ((ev.rawX - downX) / density).toDouble()
        val dy = ((ev.rawY - downY) / density).toDouble()
        // Vertical only: a sideways swipe belongs to whatever is under the finger (a carousel in a card).
        return !Placement.isTap(dx, dy) && Math.abs(dy) > Math.abs(dx)
    }

    private fun beginDrag() {
        dragging = true
        dragStart = offsetDp
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun dragTo(ev: MotionEvent): Int =
        Placement.offsetDuringDrag(dragStart.toDouble(), ((ev.rawY - downY) / density).toDouble(), bounds())

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!draggable) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; dragging = false }
            // Claimed only once it is clearly a drag, so a tap on the bar and its buttons still taps.
            MotionEvent.ACTION_MOVE -> if (!dragging && isDrag(ev)) { beginDrag(); return true }
        }
        return dragging
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        // Empty space passes through to the app underneath, as a box-none view does.
        if (!draggable || ev.actionMasked == MotionEvent.ACTION_DOWN) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && isDrag(ev)) beginDrag()
                if (dragging) { offsetDp = dragTo(ev); applyTranslation() }
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                val next = dragTo(ev)
                offsetDp = next
                dragging = false
                applyTranslation()
                if (next != dragStart) onPlacementChange?.invoke(next)
            }
            MotionEvent.ACTION_CANCEL -> if (dragging) { offsetDp = dragStart; dragging = false; applyTranslation() }
        }
        return true
    }

    // ── the keyboard: never behind it ──────────────────────────────────────

    private var tallestContent = 0
    private var measuredWidth0 = 0
    private var baselineCovered = Int.MAX_VALUE
    /** The keyboard is up, or on its way up: the chat's messages give way to it. */
    private var keyboardUp = false
    /** Its height this moment while it moves (Android 11+): the platform already reports where it will end. */
    private var movingKeyboard: Int? = null
    private var keyboardMoves = false
    private val place = PlaceRise()
    private var placeSeen = 0
    /** Where it was drawn last: the keyboard and a drag move it without laying it out. */
    private var stood = 0
    private val spot = IntArray(2)

    /** The lower edge of where the layout puts it, in the window: its own translation excluded. */
    private fun placeBottom(): Int {
        getLocationInWindow(spot)
        return Math.round(spot[1] - translationY + height)
    }

    /** An app's layout can move this bar without laying it out again: Compose does, with the keyboard, frame by frame. */
    private val placeWatcher = ViewTreeObserver.OnPreDrawListener {
        if (isLaidOut && Math.abs(placeBottom() - placeSeen) > 1) updateKeyboard()
        val stands = Math.round(placeBottom() + translationY)
        if (stands != stood) {
            stood = stands
            graine.guide?.barMoved()
            guideMakeWay()
        }
        true
    }

    private val layoutWatcher = ViewTreeObserver.OnGlobalLayoutListener {
        updateKeyboard()
        if (pendingRestore != null) restorePlacement()
        else if (draggable && offsetDp > 0 && !dragging) {
            // The screen or the bar changed shape (a card appeared, a rotation): stay on screen.
            val c = Placement.clampOffset(offsetDp.toDouble(), bounds())
            if (c != offsetDp) offsetDp = c
        }
        applyTranslation()
    }

    /** The keyboard's height in px as the platform reports it; 0 when hidden. */
    @Suppress("DEPRECATION")
    private fun keyboardHeightPx(from: WindowInsets? = null): Int {
        val root = rootView ?: return 0
        if (Build.VERSION.SDK_INT >= 30) {
            val wi = from ?: root.rootWindowInsets ?: return 0
            val ime = wi.getInsets(WindowInsets.Type.ime()).bottom
            val bars = wi.getInsets(WindowInsets.Type.systemBars()).bottom
            return maxOf(0, ime - bars)
        }
        // Before Android 11: what the visible frame lost, over what it loses with no keyboard (the nav bar).
        val r = Rect()
        root.getWindowVisibleDisplayFrame(r)
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        val covered = loc[1] + root.height - r.bottom
        baselineCovered = minOf(baselineCovered, covered)
        val kb = covered - baselineCovered
        return if (kb > root.height * 0.15f) kb else 0
    }

    /** How much shorter the content window is than with no keyboard — what adjustResize already did. */
    private fun windowShrinkPx(): Int {
        val content = rootView?.findViewById<View>(android.R.id.content) ?: return 0
        if (content.width != measuredWidth0) {
            // A rotation, not a keyboard: start measuring again.
            measuredWidth0 = content.width
            tallestContent = 0
            baselineCovered = Int.MAX_VALUE
            place.forget()
        }
        tallestContent = maxOf(tallestContent, content.height)
        return tallestContent - content.height
    }

    /** Where its upper edge ends up, in the window. */
    @Suppress("DEPRECATION")
    private fun keyboardTopPx(): Int {
        val root = rootView ?: return Int.MAX_VALUE
        if (Build.VERSION.SDK_INT >= 30) return root.height - (root.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0)
        val r = Rect()
        root.getWindowVisibleDisplayFrame(r)
        root.getLocationOnScreen(spot)
        return r.bottom - spot[1]
    }

    private fun updateKeyboard() {
        val settled = if (isAttachedToWindow) keyboardHeightPx() else 0
        val shrink = windowShrinkPx()
        val moving = movingKeyboard
        var raised = 0
        if (isLaidOut) {
            val bottom = placeBottom()
            placeSeen = bottom
            if (settled == 0 && moving == null) place.rests(bottom)
            else raised = place.by(bottom, maxOf(settled, moving ?: 0), keyboardTopPx())
        }
        raisedPx = raised
        val lift = if (!keyboardAware || !isAttachedToWindow) 0
        else KeyboardLift.liftFor((moving ?: settled).toDouble(), maxOf(shrink, raised).toDouble())
        if (lift != imeLiftPx) {
            imeLiftPx = lift
            applyTranslation()
        }
        // The chat's messages give up height while the keyboard is up.
        if (keyboardUp != settled > 0) {
            keyboardUp = settled > 0
            if (chatShown) refresh()
        }
    }

    /** Android 11+: follow the keyboard frame by frame, instead of jumping after it lands. */
    @android.annotation.TargetApi(30)
    private inner class ImeAnimation : WindowInsetsAnimation.Callback(WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
        private val WindowInsetsAnimation.isKeyboard get() = typeMask and WindowInsets.Type.ime() != 0

        // From here on the platform reports the end of the way; the keyboard is still where it was.
        override fun onPrepare(animation: WindowInsetsAnimation) {
            if (animation.isKeyboard && movingKeyboard == null) movingKeyboard = keyboardHeightPx()
        }
        override fun onStart(animation: WindowInsetsAnimation, bounds: WindowInsetsAnimation.Bounds): WindowInsetsAnimation.Bounds {
            if (animation.isKeyboard) keyboardMoves = true
            return bounds
        }
        override fun onProgress(insets: WindowInsets, running: MutableList<WindowInsetsAnimation>): WindowInsets {
            if (running.any { it.isKeyboard }) {
                movingKeyboard = keyboardHeightPx(insets)
                updateKeyboard()
            }
            return insets
        }
        override fun onEnd(animation: WindowInsetsAnimation) {
            if (animation.isKeyboard) {
                movingKeyboard = null
                keyboardMoves = false
            }
            updateKeyboard()
        }
    }

}
