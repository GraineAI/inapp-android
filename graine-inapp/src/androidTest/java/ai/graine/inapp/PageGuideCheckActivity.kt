package ai.graine.inapp

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/**
 * THE PAGE GUIDE ON A DEVICE — the test APK only (contract page-guide/1 §10).
 * A checkout screen whose controls are marked, the guide turned on as the
 * dashboard's `appGuide` would turn it on, then the agent's actions run one by
 * one through the SDK's own action path: point, type, switch, choose,
 * highlight with a note (scrolled under it, and over the keyboard), tap, a
 * protected field refused, a read, several steps, steps the person takes over
 * with a touch of their own, typing the person takes over, and password, card
 * and secret fields refused whatever their marks say (and kept out of what the
 * agent sees), and a dialog the app opens over the screen, pointed into and
 * scrolled in. Each answer and each check is a
 * `GUIDECHECK` line in logcat, for screenshots along the way.
 *
 *   adb shell am start -S -n ai.graine.inapp.test/ai.graine.inapp.PageGuideCheckActivity
 *   adb logcat -d -s GuideCheck:*
 *
 * No server is needed: the guide is turned on here, as a session would turn it on.
 */
@Suppress("DEPRECATION")
class PageGuideCheckActivity : Activity() {
    private lateinit var graine: GraineInApp
    private lateinit var runtime: GuideRuntime
    private lateinit var name: EditText
    private lateinit var card: EditText
    private lateinit var offers: Switch
    private lateinit var time: Spinner
    private lateinit var go: Button
    private lateinit var summary: TextView
    private lateinit var root: ScrollView
    /** Fields the guide must refuse, by the name each is marked with, each holding [HELD]. */
    private val privateFields = LinkedHashMap<String, EditText>()
    private lateinit var pinCode: EditText
    private var taps = 0
    private var failures = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        graine = runCatching { GraineInApp.primary() }.getOrNull() ?: GraineInApp.init(application, GraineConfig("https://www.graine.ai", "pk_guide_check"))
        setContentView(screen())
        // The dashboard's switch, as the session carries it: tap, type and choose allowed; no router, so no screens opened.
        runtime = GuideRuntime(graine)
        runtime.onSession(JSONObject("""{"version":1,"name":"Ava","color":"#0F766E","allow":{"click":true,"fill":true,"select":true,"navigate":false}}"""))
        mark()
        val steps = listOf<Pair<Long, () -> Unit>>(
            1_500L to ::point, 3_000L to ::fill, 3_000L to ::switchOn, 3_000L to ::choose, 3_000L to ::highlight,
            1_200L to ::scrollUnderTheRing, 800L to ::ringKeptToIt, 1_700L to ::scrollBack, 500L to ::keyboardUp, 1_500L to ::highlightOverTheKeyboard,
            3_500L to ::keyboardDown, 1_500L to ::click, 3_000L to ::protectedRefused, 1_000L to ::read, 1_500L to ::severalSteps, 6_000L to ::takenOver,
            6_000L to ::takenOverWhileTyping, 5_000L to ::privateFieldsRefused, 2_000L to ::pinCodeTyped,
            4_000L to ::secretsStayOutOfThePage, 1_000L to ::openDialog, 1_200L to ::pointInTheDialog, 2_500L to ::scrollInTheDialog,
            1_500L to ::closeDialog, 1_000L to ::leaveTheApp, 2_500L to ::nothingOutOfSight, 1_500L to ::comeBack, 2_500L to ::seenAgain,
            3_500L to ::summaryLine,
        )
        var at = 0L
        for ((gap, step) in steps) {
            at += gap
            root.postDelayed({ step() }, at)
        }
    }

    // ── the screen ─────────────────────────────────────────────────────────

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun screen(): ScrollView {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(160))
            setBackgroundColor(Color.WHITE)
        }
        fun gap(h: Int) = column.addView(android.view.View(this), LinearLayout.LayoutParams(1, dp(h)))
        column.addView(TextView(this).apply { text = "Checkout"; textSize = 26f; setTextColor(Color.BLACK) })
        gap(12)
        summary = TextView(this).apply {
            text = "Order summary\n2 items · ₹1,499"
            textSize = 16f
            setTextColor(Color.DKGRAY)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Color.rgb(0xF3, 0xF4, 0xF6))
        }
        column.addView(summary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        gap(20)
        name = EditText(this).apply { hint = "Your name"; setSingleLine() }
        column.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        gap(8)
        card = EditText(this).apply { hint = "Card number"; inputType = InputType.TYPE_CLASS_NUMBER }
        column.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        gap(12)
        offers = Switch(this).apply { text = "Email me offers"; textSize = 16f }
        column.addView(offers, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        gap(12)
        column.addView(TextView(this).apply { text = "Best time to call"; textSize = 14f; setTextColor(Color.GRAY) })
        time = Spinner(this).apply {
            adapter = ArrayAdapter(this@PageGuideCheckActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Any time", "Morning", "Evening"))
        }
        column.addView(time, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        gap(28)
        go = Button(this).apply {
            text = "Continue"
            setOnClickListener { taps++; text = "Continue ✓ ($taps)" }
        }
        column.addView(go, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER })
        gap(28)
        column.addView(TextView(this).apply { text = "Sign-in and payment (never typed into)"; textSize = 14f; setTextColor(Color.GRAY) })
        fun field(label: String, type: Int, hintWords: String = label): EditText = EditText(this).apply {
            hint = hintWords
            inputType = type
            setText(HELD)
            column.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            privateFields[label] = this
        }
        val text = InputType.TYPE_CLASS_TEXT
        field("Account key", text or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        field("Code A", text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        field("Code B", text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        field("Code C", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        field("Number", text).also { if (Build.VERSION.SDK_INT >= 26) it.setAutofillHints(View.AUTOFILL_HINT_CREDIT_CARD_NUMBER) }
        field("UPI PIN", InputType.TYPE_CLASS_NUMBER)
        field("Field", text, hintWords = "One-time password")
        field("Registered key", text or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        // A field the app wraps, marked on its wrapper: the mark stands over a password field.
        val wrapper = FrameLayout(this)
        val inner = EditText(this).apply { hint = "Wrapped code"; inputType = text or InputType.TYPE_TEXT_VARIATION_PASSWORD; setText(HELD) }
        wrapper.addView(inner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(wrapper, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        privateFields["Wrapped code"] = inner
        wrapped = wrapper
        gap(12)
        pinCode = EditText(this).apply { hint = "PIN code (postal)"; inputType = InputType.TYPE_CLASS_NUMBER }
        column.addView(pinCode, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root = ScrollView(this).apply { addView(column) }
        return root
    }

    private lateinit var wrapped: FrameLayout

    /** What the app marks: by the words on each, and nothing else on the screen. */
    private fun mark() {
        GraineGuide.mark(summary, "Order summary") { readable = true }
        GraineGuide.mark(name, "Your name")
        GraineGuide.mark(card, "Card number")
        GraineGuide.mark(offers, "Email me offers")
        GraineGuide.mark(time, "Best time")
        GraineGuide.mark(go, "Continue")
        // Each says it is not protected and may be read: the field itself, or its words, say otherwise.
        for ((label, f) in privateFields) {
            when (label) {
                "Registered key" -> GraineGuide.register(GraineGuideTarget(label) {
                    root = { f }
                    bounds = { GuideViews.windowRect(f) }
                    text = { f.text.toString() }
                    onText = { v -> f.setText(v) }
                    protected = false
                    readable = true
                })
                "Wrapped code" -> GraineGuide.mark(wrapped, label) {
                    role = GraineGuideRole.TEXTBOX
                    text = { f.text.toString() }
                    onText = { v -> f.setText(v) }
                    protected = false
                }
                else -> GraineGuide.mark(f, label) { protected = false; readable = true }
            }
        }
        GraineGuide.mark(pinCode, "PIN code")
    }

    // ── the agent's actions, through the SDK's own path ────────────────────

    private fun act(action: String, args: JSONObject, then: (ActionResult) -> Unit = {}) {
        val started = SystemClock.uptimeMillis()
        graine.executeAction(action, args) { r ->
            line("$action → ${r.status.wire} \"${r.message}\" ${r.data} (${SystemClock.uptimeMillis() - started} ms)")
            then(r)
        }
    }

    private fun check(what: String, ok: Boolean) {
        if (!ok) failures++
        line("${if (ok) "PASS" else "FAIL"} $what")
    }

    private fun point() = act("page_point", JSONObject().put("ref", "Continue")) { r ->
        check("pointing answers ok", r.status == ActionResult.Status.OK)
    }

    private fun fill() = act("page_fill", JSONObject().put("ref", "Your name").put("value", "Riya Sen")) { r ->
        check("typed through the field's own editing", r.status == ActionResult.Status.OK && name.text.toString() == "Riya Sen")
    }

    private fun switchOn() = act("page_select", JSONObject().put("ref", "Email me offers").put("option", "on")) { r ->
        check("the switch is on", r.status == ActionResult.Status.OK && offers.isChecked)
    }

    private fun choose() = act("page_select", JSONObject().put("ref", "Best time").put("option", "evening")) { r ->
        check("Evening chosen", r.status == ActionResult.Status.OK && time.selectedItem == "Evening")
    }

    private fun highlight() = act("page_highlight", JSONObject().put("ref", "Order summary").put("note", "Delivery is free above ₹999")) { r ->
        check("highlighted with its note", r.status == ActionResult.Status.OK && r.message.contains("with the note"))
    }

    /** The ring and its note keep to their element while the person scrolls. */
    private fun scrollUnderTheRing() = root.smoothScrollBy(0, dp(40))

    private fun ringKeptToIt() {
        val l = layerIn(window.decorView as ViewGroup)
        check("the ring and its note kept to it (${root.scrollY} down)", root.scrollY > 0 && ringed(l, summary) && l?.cardAt != null)
        check("a highlight has no tag", l?.tagged == false)
    }

    private fun scrollBack() = root.scrollTo(0, 0)

    /** The keyboard is up and the element just above it: its note goes above it, never behind the keyboard. */
    private fun keyboardUp() {
        name.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(name, 0)
    }

    private fun highlightOverTheKeyboard() = act("page_highlight", JSONObject().put("ref", "Best time").put("note", "Evening is the quietest time")) { r ->
        check("highlighted with the keyboard up", r.status == ActionResult.Status.OK)
    }

    private fun keyboardDown() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(name.windowToken, 0)
        name.clearFocus()
    }

    private fun click() {
        val before = taps
        val decor = window.decorView as ViewGroup
        // A moment after the ring is there, while the tap shows: what the person sees, before anything is done.
        root.postDelayed({
            val l = layerIn(decor)
            check("ringed, and said beside it, before the tap (${l?.tagAt})", taps == before && ringed(l, go) && l?.tagged == true && l.tagAt != null)
        }, GuideMotion.REACH_MS + 140)
        act("page_click", JSONObject().put("ref", "Continue")) { r ->
            check("tapped once through its own click", r.status == ActionResult.Status.OK && taps == before + 1)
        }
        // It rests, then everything goes and the layer with it.
        root.postDelayed({ check("the ring stays a moment", ringed(layerIn(decor), go)) }, 1_500)
        root.postDelayed({ check("then nothing is left on the screen", layerIn(decor) == null) }, 2_900)
    }

    private fun protectedRefused() = act("page_fill", JSONObject().put("ref", "Card number").put("value", "4111 1111 1111 1111")) { r ->
        check("a card field is refused and left empty", r.status == ActionResult.Status.REFUSED && r.data["reason"] == "protected" && card.text.isEmpty())
    }

    private fun read() = act("page_read", JSONObject().put("ref", "Order summary")) { r ->
        check("read its words", r.status == ActionResult.Status.OK && r.data["text"].toString().contains("2 items"))
    }

    private fun severalSteps() {
        val before = taps
        val steps = JSONArray()
            .put(JSONObject().put("action", "fill").put("ref", "Your name").put("value", "Asha Rao"))
            .put(JSONObject().put("action", "select").put("ref", "Email me offers").put("option", "off"))
            .put(JSONObject().put("action", "click").put("ref", "Continue"))
        act("page_steps", JSONObject().put("steps", steps)) { r ->
            check("all three steps in one answer", r.status == ActionResult.Status.OK && name.text.toString() == "Asha Rao" && !offers.isChecked && taps == before + 1)
        }
    }

    /** The person touches the screen during the steps: they stop there, and the tap after it never happens. */
    private fun takenOver() {
        val before = taps
        val steps = JSONArray()
            .put(JSONObject().put("action", "fill").put("ref", "Your name").put("value", "Somebody else entirely"))
            .put(JSONObject().put("action", "click").put("ref", "Continue"))
        var ended = false
        act("page_steps", JSONObject().put("steps", steps)) { r ->
            ended = true
            check("steps taken over: refused taken_over, Continue never tapped",
                r.status == ActionResult.Status.REFUSED && r.data["reason"] == "taken_over" && taps == before)
        }
        // The person's touch once the guide has come to the button and before it taps it.
        val decor = window.decorView as ViewGroup
        root.post(object : Runnable {
            override fun run() {
                if (ringed(layerIn(decor), go)) touch(summary) else if (!ended) root.postDelayed(this, 16)
            }
        })
    }

    /** The person touches the screen while the guide types: typing stops where it got to. */
    private fun takenOverWhileTyping() {
        val words = "Typed until the person touched the screen"
        val before = name.text.toString()
        act("page_fill", JSONObject().put("ref", "Your name").put("value", words)) { r ->
            val now = name.text.toString()
            check("typing taken over: refused taken_over, typed part of the way (\"$now\")",
                r.status == ActionResult.Status.REFUSED && r.data["reason"] == "taken_over" &&
                    now.isNotEmpty() && now != words && words.startsWith(now))
        }
        // The person's touch a moment after the typing shows on the field.
        val watch = object : Runnable {
            override fun run() {
                if (name.text.toString() != before) root.postDelayed({ touch(summary) }, 300) else root.postDelayed(this, 16)
            }
        }
        root.post(watch)
    }

    /** Password, card and secret fields: refused before anything moves, left as they were. */
    private fun privateFieldsRefused() {
        for ((label, f) in privateFields) {
            act("page_fill", JSONObject().put("ref", label).put("value", "1234")) { r ->
                check("$label refused as protected and left as it was",
                    r.status == ActionResult.Status.REFUSED && r.data["reason"] == "protected" && f.text.toString() == HELD)
            }
        }
        act("page_read", JSONObject().put("ref", "Account key")) { r ->
            check("a password field is never read", r.status == ActionResult.Status.REFUSED && r.data["reason"] == "protected")
        }
    }

    /** A PIN code is a postal code too: typed like any field. */
    private fun pinCodeTyped() = act("page_fill", JSONObject().put("ref", "PIN code").put("value", "560001")) { r ->
        check("a PIN code (postal) is typed", r.status == ActionResult.Status.OK && pinCode.text.toString() == "560001")
    }

    /** What the agent sees lists the private fields as protected, with nothing of what they hold. */
    private fun secretsStayOutOfThePage() {
        val page = runtime.pageForFrame()
        val text = page?.toString() ?: ""
        val frame = graine.currentContextFrame()?.toString() ?: ""
        val elements = page?.optJSONArray("elements") ?: JSONArray()
        val byName = (0 until elements.length()).map { elements.getJSONObject(it) }.associateBy { it.optString("name") }
        fun says(name: String, key: String, word: String): Boolean {
            val a = byName[name]?.optJSONArray(key) ?: return false
            return (0 until a.length()).any { a.optString(it) == word }
        }
        val missing = privateFields.keys.filter { byName[it] == null }
        val unprotected = privateFields.keys.filter { byName[it] != null && !says(it, "state", "protected") }
        val leaky = privateFields.keys.filter { byName[it]?.has("value") == true || says(it, "can", "fill") }
        line("page: ${elements.length()} elements, ${text.length} characters; frame: ${frame.length} characters")
        check("the page lists every private field (${privateFields.size}) $missing", missing.isEmpty())
        check("each is protected in it, with no value and no fill $unprotected $leaky", unprotected.isEmpty() && leaky.isEmpty())
        check("nothing a private field holds is in the page or the context frame", !text.contains(HELD) && !frame.contains(HELD))
        check("the PIN code is an ordinary field, filled", says("PIN code", "state", "filled") && says("PIN code", "can", "fill"))
    }

    // ── a dialog over the screen ───────────────────────────────────────────

    private lateinit var dialog: AlertDialog
    private lateinit var keep: Button
    private lateinit var reasons: ScrollView

    private fun openDialog() {
        reasons = ScrollView(this).apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                repeat(30) { n -> addView(TextView(context).apply { text = "Reason ${n + 1}"; textSize = 16f; setPadding(dp(24), dp(8), dp(24), dp(8)) }) }
            })
        }
        keep = Button(this).apply { text = "Keep it" }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(reasons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200)))
            addView(keep, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog = AlertDialog.Builder(this).setTitle("Cancel the order?").setView(box).show()
        GraineGuide.mark(keep, "Keep it")
        root.scrollTo(0, 0)
    }

    /** A dialog is as big as what it holds: the ring is around its button, the tag inside it, and the dialog never grows for them. */
    private fun pointInTheDialog() {
        val decor = dialog.window!!.decorView as ViewGroup
        val was = Pair(decor.width, decor.height)
        act("page_point", JSONObject().put("ref", "Keep it")) { r ->
            check("pointed at the dialog's own button", r.status == ActionResult.Status.OK && ringed(layerIn(decor), keep))
            val tag = layerIn(decor)?.tagAt
            val d = resources.displayMetrics.density
            check("its tag is inside the dialog $tag", tag != null && tag.x >= 8 && tag.y >= 8 &&
                (tag.x + tag.width) * d <= decor.width && (tag.y + tag.height) * d <= decor.height)
            check("the dialog is as big as it was $was", was == Pair(decor.width, decor.height))
        }
    }

    private fun layerIn(decor: ViewGroup): GuideLayer? =
        (0 until decor.childCount).firstNotNullOfOrNull { decor.getChildAt(it) as? GuideLayer }

    /** The ring's line runs four dp outside [v], or along the screen's edge where that ends. */
    private fun ringed(l: GuideLayer?, v: View): Boolean {
        val ring = l?.ringAt ?: return false
        val at = IntArray(2)
        v.getLocationInWindow(at)
        val d = resources.displayMetrics.density.toDouble()
        val want = AppGuide.ringAround(GuideRect(at[0] / d, at[1] / d, v.width / d, v.height / d), GuideSize(l.width / d, l.height / d), 4.0, 3.0)
        return Math.abs(ring.x - want.x) < 1 && Math.abs(ring.y - want.y) < 1 && Math.abs(ring.width - want.width) < 1 && Math.abs(ring.height - want.height) < 1
    }

    /** The list the person sees is the dialog's: the screen under it stays where it is. */
    private fun scrollInTheDialog() = act("page_scroll", JSONObject().put("direction", "down")) { r ->
        check("scrolled in the dialog (${reasons.scrollY}), not under it (${root.scrollY})",
            r.status == ActionResult.Status.OK && reasons.scrollY > 0 && root.scrollY == 0)
    }

    private fun closeDialog() = dialog.dismiss()

    // ── another app in front, as during a call ─────────────────────────────

    private fun leaveTheApp() {
        check("in front, the page lists the screen", listed() > 0)
        moveTaskToBack(true)
    }

    private fun listed(): Int = runtime.pageForFrame()?.optJSONArray("elements")?.length() ?: 0

    private fun nothingOutOfSight() {
        val before = taps
        check("the app is out of sight, and the page lists nothing (${listed()})", !window.decorView.hasWindowFocus() && listed() == 0)
        act("page_click", JSONObject().put("ref", "Continue")) { r ->
            check("a tap is refused: nobody would see it", r.status == ActionResult.Status.REFUSED && r.data["reason"] == "hidden" && taps == before)
        }
    }

    private fun comeBack() = getSystemService(android.app.ActivityManager::class.java).appTasks.first().moveToFront()

    private fun seenAgain() {
        val before = taps
        check("back in front, it is seen again", window.decorView.hasWindowFocus() && listed() > 0)
        act("page_click", JSONObject().put("ref", "Continue")) { r ->
            check("and tapped", r.status == ActionResult.Status.OK && taps == before + 1)
        }
    }

    /** A touch of the person's own, as the system would deliver it to the window (the test harness only). */
    private fun touch(v: View) {
        val at = IntArray(2)
        v.getLocationInWindow(at)
        val x = at[0] + v.width / 2f
        val y = at[1] + v.height / 2f
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, x, y, 0)
        window.decorView.dispatchTouchEvent(down)
        window.decorView.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
        line("the person touched the summary")
    }

    private fun summaryLine() = line(if (failures == 0) "ALL PASSED" else "$failures FAILED")

    private companion object {
        /** What every private field holds: never in an answer, never in what the agent sees. */
        const val HELD = "246810"
    }

    private fun line(s: String) {
        Log.i("GuideCheck", "GUIDECHECK $s")
    }

    override fun onDestroy() {
        runtime.onSession(null)
        super.onDestroy()
    }
}
