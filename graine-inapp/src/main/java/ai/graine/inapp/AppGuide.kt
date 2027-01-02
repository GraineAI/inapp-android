package ai.graine.inapp

import org.json.JSONArray
import org.json.JSONObject
import java.text.BreakIterator
import java.util.Locale

/*
 * THE PAGE GUIDE IN AN APP — the rules every app SDK shares (contract
 * page-guide/1 §10): what the person sees around an element and where its tag
 * and a note stand, how a value is typed, which marked parts of a screen the agent is shown and how,
 * which element a request names and why one is refused, and how several steps
 * are checked and answered. Pure — no views, no threads, no clock — so the
 * shared cases (contract/app-guide.json) prove every rule on the JVM, and the
 * iOS SDK answers the same cases the same way. Frames are in dp.
 */

internal data class GuidePoint(val x: Double, val y: Double)

internal data class GuideSize(val width: Double, val height: Double)

internal data class GuideRect(val x: Double, val y: Double, val width: Double, val height: Double) {
    val size: GuideSize get() = GuideSize(width, height)
}

/** What the dashboard lets the guide do in apps: tap (click), type (fill), choose (select), open screens (navigate). */
internal data class GuideAllow(
    val click: Boolean = false,
    val fill: Boolean = false,
    val select: Boolean = false,
    val navigate: Boolean = false,
) {
    fun allows(need: String): Boolean = when (need) {
        "click" -> click
        "fill" -> fill
        "select" -> select
        "navigate" -> navigate
        else -> false
    }

    companion object {
        val NONE = GuideAllow()

        /** As served: only `true` allows. */
        fun parse(raw: Any?): GuideAllow {
            val o = raw as? JSONObject ?: return NONE
            return GuideAllow(o.opt("click") == true, o.opt("fill") == true, o.opt("select") == true, o.opt("navigate") == true)
        }
    }
}

/** The session's `appGuide`: the guide's name, its colour ("" for the app's accent) and what it may do. */
internal data class AppGuideSession(val name: String, val color: String, val allow: GuideAllow) {
    companion object {
        /** Null for anything but version 1 — an app never guesses at a shape it does not know. */
        fun parse(raw: Any?): AppGuideSession? {
            val o = raw as? JSONObject ?: return null
            if (Js.finite(o.opt("version")) != AppGuide.VERSION.toDouble()) return null
            val name = AppGuide.cut(AppGuide.oneLine(Js.strOrEmpty(o.opt("name"))), AppGuide.GUIDE_NAME_MAX).ifEmpty { "Guide" }
            val color = Js.strOrEmpty(o.opt("color")).trim().takeIf { Regex("^#[0-9A-Fa-f]{6}$").matches(it) } ?: ""
            return AppGuideSession(name, color, GuideAllow.parse(o.opt("allow")))
        }
    }
}

/**
 * One marked element as the SDK sees it at this moment: what the mark says and
 * what its view shows now. Its ref is "e" + id. A frame is in dp on the screen,
 * or null before it is laid out.
 */
internal data class AppTarget(
    val id: Int,
    val name: String,
    val role: String,
    val description: String? = null,
    val frame: GuideRect? = null,
    val shown: Boolean = true,
    val disabled: Boolean = false,
    val required: Boolean = false,
    val invalid: Boolean = false,
    val error: String? = null,
    val selected: Boolean = false,
    val on: Boolean? = null,
    val text: String? = null,
    val readable: Boolean = false,
    val protected: Boolean = false,
    val options: List<String>? = null,
    val chosen: String? = null,
    val route: String? = null,
    val tap: Boolean = false,
    val type: Boolean = false,
    val choose: Boolean = false,
    /** It can move the list it is in: one a toolkit draws itself (Compose), which is no scroll view the SDK can find. */
    val scrolls: Boolean = false,
)

/** One element of the snapshot the agent reads (contract §3's element). */
internal data class AppElement(
    val ref: String,
    val role: String,
    val name: String,
    val target: String? = null,
    val description: String? = null,
    val state: List<String>? = null,
    val value: String? = null,
    val options: List<String>? = null,
    val href: String? = null,
    val can: List<String>? = null,
    val error: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ref", ref)
        put("role", role)
        put("name", name)
        target?.let { put("target", it) }
        description?.let { put("description", it) }
        state?.let { put("state", JSONArray(it)) }
        value?.let { put("value", it) }
        options?.let { put("options", JSONArray(it)) }
        href?.let { put("href", it) }
        can?.let { put("can", JSONArray(it)) }
        error?.let { put("error", it) }
    }
}

/** What an app sends as `page` beside its screen. */
internal data class AppSnapshot(val elements: List<AppElement>, val omitted: Int? = null, val scrolled: Int? = null) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("version", AppGuide.VERSION)
        put("elements", JSONArray().also { a -> elements.forEach { a.put(it.toJson()) } })
        omitted?.let { put("omitted", it) }
        scrolled?.let { put("scrolled", it) }
    }
}

/** An answer to the agent: `ok`, `refused` (with `data.reason`) or `error`. */
internal data class AppAnswer(val status: String, val data: Map<String, Any?>, val message: String) {
    /** The SDK's own result — masked on its way out, as everything leaving the app is. */
    fun toResult(): ActionResult {
        val masked = Masking.deep(Protocol.toJson(data)) as? JSONObject ?: JSONObject()
        @Suppress("UNCHECKED_CAST")
        val plain = (Js.plain(masked) as? Map<String, Any?>) ?: emptyMap()
        val s = when (status) {
            "ok" -> ActionResult.Status.OK
            "refused" -> ActionResult.Status.REFUSED
            else -> ActionResult.Status.ERROR
        }
        return ActionResult(s, Masking.mask(message), plain)
    }
}

/**
 * Where a note's card stands (its top-left): under its element (side 0), above it (1), right of it (2), left of it (3),
 * or over its lower end (-1).
 */
internal data class NotePlace(val side: Int, val x: Double, val y: Double)

/** How long an action's ring stays, with its tag or its note: [ms]; then, in a typed conversation, up to [stayMs] ([AppGuide.showsFor]). */
internal data class GuideShows(val ms: Long, val stayMs: Long)

/** The agent's words above the bar while the guide has the chat folded away; [live]: still arriving. */
internal data class FoldedWords(val text: String, val live: Boolean)

/** The screen the app reported (setScreen): its name, and the title people see. */
internal data class AppScreenName(val screen: String, val title: String? = null)

/** The element a request names, or why there is none. */
internal data class Found(val target: AppTarget?, val ref: String, val why: String? = null)

/** What a choice comes to: an option of a list, on or off, or an answer already. */
internal sealed class Choice {
    data class Index(val index: Int) : Choice()
    data class OnOff(val on: Boolean) : Choice()
    data class Answer(val answer: AppAnswer) : Choice()
}

/** Where `page_navigate` goes, or why it does not. */
internal sealed class Navigation {
    data class To(val to: String) : Navigation()
    data class Answer(val answer: AppAnswer) : Navigation()
}

/** The steps a `page_steps` asks for, by kind, each with its arguments — or the refusal that does nothing. */
internal sealed class StepsPlan {
    data class Steps(val kinds: List<String>, val steps: List<JSONObject>) : StepsPlan()
    data class Answer(val answer: AppAnswer) : StepsPlan()
}

/** One step's line in a `page_steps` answer. */
internal data class StepLine(
    val step: Int,
    val action: String,
    val status: String,
    val ref: String? = null,
    val name: String? = null,
    val to: String? = null,
    val reason: String? = null,
    val message: String? = null,
) {
    fun toMap(): Map<String, Any?> = LinkedHashMap<String, Any?>().apply {
        put("step", step)
        put("action", action)
        put("status", status)
        ref?.let { put("ref", it) }
        name?.let { put("name", it) }
        to?.let { put("to", it) }
        reason?.let { put("reason", it) }
        message?.let { put("message", it) }
    }
}

/**
 * Every number the guide draws and moves by, in dp: the same on iOS (points).
 * On a phone the guide has no pointer of its own: a ring closes in on the
 * element, or glides there from the one shown before, its tag beside it — what
 * the guide is doing — and a tap is a spot that spreads in the element; then
 * they rest and fade. (An iPad's arrow beside a pointer is iOS's alone.)
 */
internal object GuideMotion {
    /** The ring's way to its element: from the one shown before, else closing in from this much around it. */
    const val REACH_MS = 320L
    const val REACH_FROM = 16.0
    const val LABEL_POP_MS = 240L
    const val LABEL_CHAR_MS = 22L
    const val LABEL_WORDS_MS = 360L
    const val LABEL_FROM = 0.6
    const val LABEL_NAME_MAX = 28
    /** Nothing the guide says comes nearer to the screen's sides. */
    const val EDGE = 8.0
    /** A tap: a spot this wide, spreading from this part of that to this one. */
    const val PRESS_MS = 280L
    const val PRESS_SIZE = 28.0
    const val PRESS_FROM = 0.35
    const val PRESS_TO = 1.7
    const val REST_MS = 1600L
    const val FADE_MS = 220L
    const val HIGHLIGHT_MS = 2400L
    /** In a typed conversation no voice goes with the ring: what the guide pointed at or highlighted keeps it this long at most. */
    const val STAY_MS = 30_000L
    /** A note beside the ring: its card is at most this wide, this far from the element. */
    const val NOTE_WIDE = 260.0
    const val NOTE_GAP = 14.0
    /** With a note the ring stays as long as reading it takes: this, and this for each character. */
    const val NOTE_READ_MS = 1400L
    const val NOTE_CHAR_MS = 60L
    const val TYPE_TICK_MS = 45L
    const val TYPE_ALL_MS = 900L
    /** What was changed is read back after this long: an app shows it on its next frame, or puts it back. */
    const val SETTLE_MS = 120L

    /** Every number above by its shared name, for the contract test. */
    val all: Map<String, Double> = mapOf(
        "reachMs" to REACH_MS.toDouble(), "reachFrom" to REACH_FROM,
        "labelPopMs" to LABEL_POP_MS.toDouble(), "labelCharMs" to LABEL_CHAR_MS.toDouble(), "labelWordsMs" to LABEL_WORDS_MS.toDouble(),
        "labelFrom" to LABEL_FROM, "labelNameMax" to LABEL_NAME_MAX.toDouble(), "edge" to EDGE,
        "pressMs" to PRESS_MS.toDouble(), "pressSize" to PRESS_SIZE, "pressFrom" to PRESS_FROM, "pressTo" to PRESS_TO,
        "restMs" to REST_MS.toDouble(), "fadeMs" to FADE_MS.toDouble(), "highlightMs" to HIGHLIGHT_MS.toDouble(),
        "stayMs" to STAY_MS.toDouble(),
        "noteWide" to NOTE_WIDE, "noteGap" to NOTE_GAP, "noteReadMs" to NOTE_READ_MS.toDouble(), "noteCharMs" to NOTE_CHAR_MS.toDouble(),
        "typeTickMs" to TYPE_TICK_MS.toDouble(), "typeAllMs" to TYPE_ALL_MS.toDouble(), "settleMs" to SETTLE_MS.toDouble(),
    )
}

internal object AppGuide {
    const val VERSION = 1

    /** The guide's name on its label, at most. */
    const val GUIDE_NAME_MAX = 24
    /** An element's name in a snapshot. */
    const val ELEMENT_NAME = 80
    /** A description, and an invalid field's error, in a snapshot. */
    const val SNAPSHOT_DESCRIPTION = 160
    /** Elements in one snapshot. */
    const val SNAPSHOT_ELEMENTS = 80
    /** A list's options in a snapshot. */
    const val OPTIONS = 8
    /** What `page_read` answers. */
    const val READ_CHARS = 1500
    /** How long the app's veto may take before the action is refused. */
    const val VETO_MS = 2000L
    /** Steps in one `page_steps` request. */
    const val STEPS = 8
    /** The words of a highlight's note. */
    const val NOTE = 80
    /** A snapshot's elements are kept within this many bytes as [elementCost] counts them. */
    const val SNAPSHOT_BUDGET = 11_000
    /** The value of a readable target, in a snapshot. */
    const val VALUE_MAX = 160
    /** page_steps: the answer's time, and the latest it may leave. */
    const val STEPS_BUDGET_MS = 4_500L
    const val STEPS_GUARD_MS = 5_000L
    /**
     * The screen read back after a tap or an opened screen ([ScreenRest]): a look this often, at rest once it has been
     * the same this long, for at most so long, and within so long of the request: before a conversation answers in the
     * app's place that the action did not finish ([CallFrames.ACTION_ANSWER_BY_MS]).
     */
    const val SCREEN_LOOK_MS = 40L
    const val SCREEN_STILL_MS = 120L
    const val SCREEN_MOST_MS = 1_000L
    const val SCREEN_ANSWER_MS = 5_300L

    val ROLES = listOf("button", "link", "textbox", "switch", "checkbox", "radio", "combobox", "tab", "menuitem", "region")
    private val CHOOSABLE = setOf("switch", "checkbox", "radio", "combobox")
    val STEP_ACTIONS = listOf("point", "highlight", "scroll", "click", "fill", "select", "navigate")
    private val STATE_ORDER = listOf(
        "disabled", "checked", "unchecked", "expanded", "collapsed", "selected", "current",
        "required", "invalid", "empty", "filled", "protected", "offscreen",
    )

    /** The permission each action needs from the dashboard (apps); null: always, where the guide is on. */
    val ACTION_OPT_IN: Map<String, String?> = linkedMapOf(
        "page_point" to null, "page_highlight" to null, "page_scroll" to null, "page_read" to null,
        "page_click" to "click", "page_fill" to "fill", "page_select" to "select", "page_navigate" to "navigate", "page_steps" to null,
    )

    private val DOING_WORDS = mapOf("tap" to "Tapping", "type" to "Typing in", "choose" to "Choosing", "read" to "Reading", "open" to "Opening")
    private val VERB = mapOf("click" to "Tapping", "fill" to "Typing", "select" to "Choosing", "navigate" to "Opening screens")

    /** JavaScript's `\s`: what a name's spaces are, on every platform alike (ICU's `\s` would differ on a phone). */
    private const val JS_SPACE = "\\t\\n\\u000B\\f\\r\\u0020\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"
    private val SPACES = Regex("[$JS_SPACE]+")
    private val FORMATTING = Regex("[$JS_SPACE\\-\\u2013().\\/+,]")
    private val ON_WORDS = Regex("^(on|true|yes|checked|check|1|select|selected)$")
    private val OFF_WORDS = Regex("^(off|false|no|unchecked|uncheck|0|clear|deselect)$")
    private val REF = Regex("^e([0-9]{1,9})$")
    /**
     * JavaScript's `.`: one UTF-16 unit that is not a line's end. Java's own
     * `.` also stops at U+0085, and takes an emoji's two units as one.
     */
    private const val JS_DOT = "[^\\n\\r\\u2028\\u2029\\x{10000}-\\x{10FFFF}]"

    /*
     * The words rules below are matched on the words with A–Z lowered and
     * nothing else: JavaScript's `/i`. Java's and a phone's case-insensitive
     * matching also fold letters beyond ASCII ("ſ" as "s", the Kelvin sign as
     * "k"), which the website's never do.
     */
    private val PAYMENT = Regex(
        "(^|[^a-z])(cc|card|cvv|cvc|csc|cvv2|iban|expiry|exp)([^a-z]|$)|card$JS_DOT?num|credit$JS_DOT?card|security$JS_DOT?code|mm[$JS_SPACE]*/[$JS_SPACE]*yy",
    )
    private val SECRET = Regex(
        "(^|[^a-z])(pass(words?|wd|codes?|phrases?)|pass phrases?|otps?|one[${JS_SPACE}_\\-]?time[${JS_SPACE}_\\-]?(passwords?|passcodes?|codes?|pins?)" +
            "|m-?pins?|t-?pins?|(upi|atm|login|transaction|security|secret)[${JS_SPACE}_\\-]?pins?)([^a-z]|$)",
    )
    /** Words written together ("newPassword"), taken apart first. */
    private val JOINED = Regex("([a-z])([A-Z])")

    /** A–Z lowered, every other character as it is: how JavaScript's `/i` compares. */
    private fun asciiLower(s: String): String {
        if (s.none { it in 'A'..'Z' }) return s
        val out = StringBuilder(s.length)
        for (c in s) out.append(if (c in 'A'..'Z') c + 32 else c)
        return out.toString()
    }

    // ── 10.4 what the person sees ───────────────────────────────────────────

    /** Eased in and out: 3t² − 2t³ of t held to 0…1. */
    fun easeInOut(t: Double): Double {
        val u = t.coerceIn(0.0, 1.0)
        return u * u * (3 - 2 * u)
    }

    /**
     * Where the ring, or its tag, is at time t of its way to [to] (0 = setting
     * off, 1 = there): from where it was; with nothing on the screen before
     * (null), closing in from `reachFrom` all around.
     */
    fun reachAt(from: GuideRect?, to: GuideRect, t: Double): GuideRect {
        val wide = GuideMotion.REACH_FROM
        val a = from ?: GuideRect(to.x - wide, to.y - wide, to.width + 2 * wide, to.height + 2 * wide)
        val s = easeInOut(t)
        fun on(p: Double, q: Double): Double = p + (q - p) * s
        return GuideRect(on(a.x, to.x), on(a.y, to.y), on(a.width, to.width), on(a.height, to.height))
    }

    /** Where a tap shows: the middle of what the screen shows of the element. */
    fun tapSpot(frame: GuideRect, view: GuideSize): GuidePoint {
        fun mid(at: Double, size: Double, all: Double): Double = jsRound((at.coerceIn(0.0, all) + (at + size).coerceIn(0.0, all)) / 2)
        return GuidePoint(mid(frame.x, frame.width, view.width), mid(frame.y, frame.height, view.height))
    }

    /** How long the tag's words take to appear: one character every labelCharMs, never longer than labelWordsMs. */
    fun labelWordsMs(words: String): Long = minOf(GuideMotion.LABEL_WORDS_MS, graphemes(words).size * GuideMotion.LABEL_CHAR_MS)

    /** A highlight's note as it is shown: one line of plain text, at most 80 characters. "" for none. */
    fun noteText(raw: Any?): String = if (raw is String) cut(oneLine(raw), NOTE) else ""

    /** How long a highlight stays: with a note, as long as reading it takes. */
    fun highlightMs(note: String): Long =
        if (note.isEmpty()) GuideMotion.HIGHLIGHT_MS
        else maxOf(GuideMotion.HIGHLIGHT_MS, GuideMotion.NOTE_READ_MS + GuideMotion.NOTE_CHAR_MS * graphemes(note).size)

    /**
     * How long an action's ring stays, with its tag or its note, once the guide
     * has shown what it was asked to (a highlight's counts from its start). In
     * a [typed] conversation what it pointed at or highlighted stays on, so it
     * is still there when the answer is read: that ends — never before
     * [GuideShows.ms] — with a touch of the person's own, when they open the
     * chat again or say something new, when the guide shows something else,
     * and with the element or the conversation. What only said what the guide
     * was doing ("Tapping Continue") goes as in a call.
     */
    fun showsFor(name: String, note: String, typed: Boolean): GuideShows {
        val shows = name == "page_point" || name == "page_highlight"
        return GuideShows(
            if (name == "page_highlight") highlightMs(note) else GuideMotion.REST_MS,
            if (typed && shows) GuideMotion.STAY_MS else 0L,
        )
    }

    /**
     * The line of the ring around an element: [out] beyond it and [line] thick.
     * Where the element ends on the screen, so does its ring: a row as wide as
     * the phone has a whole one, just inside the edges. One that runs off the
     * screen takes its ring with it.
     */
    fun ringAround(frame: GuideRect, view: GuideSize, out: Double, line: Double): GuideRect {
        val half = line / 2
        val right = frame.x + frame.width
        val bottom = frame.y + frame.height
        val x = maxOf(frame.x - out, minOf(frame.x, 0.0) + half)
        val y = maxOf(frame.y - out, minOf(frame.y, 0.0) + half)
        return GuideRect(
            x, y,
            maxOf(0.0, minOf(right + out, maxOf(right, view.width) - half) - x),
            maxOf(0.0, minOf(bottom + out, maxOf(bottom, view.height) - half) - y),
        )
    }

    /**
     * Where a note, or the tag, stands beside its element: the first side — under, above,
     * right, left — where all of it is on the screen and it covers nothing
     * [taken]; with none free, the first where it is all on the screen; with
     * none at all, over the lower end of the element itself. It stays on the
     * [side] it stands on (-1: none yet) while it is whole there, so it doesn't
     * jump about as the screen scrolls; [taken] is only asked for when a side
     * is chosen.
     */
    fun notePlace(frame: GuideRect, note: GuideSize, view: GuideSize, side: Int = -1, taken: () -> List<GuideRect>): NotePlace {
        val edge = GuideMotion.EDGE
        val gap = GuideMotion.NOTE_GAP
        fun within(v: Double, size: Double, all: Double): Double = jsRound(maxOf(edge, minOf(all - edge - size, v)))
        val x = within(frame.x + (frame.width - note.width) / 2, note.width, view.width)
        val y = within(frame.y + (frame.height - note.height) / 2, note.height, view.height)
        val at = listOf(
            GuidePoint(x, jsRound(frame.y + frame.height + gap)),
            GuidePoint(x, jsRound(frame.y - gap - note.height)),
            GuidePoint(jsRound(frame.x + frame.width + gap), y),
            GuidePoint(jsRound(frame.x - gap - note.width), y),
        )
        fun whole(p: GuidePoint): Boolean =
            p.x >= edge && p.y >= edge && p.x + note.width <= view.width - edge && p.y + note.height <= view.height - edge
        if (side in at.indices && whole(at[side])) return NotePlace(side, at[side].x, at[side].y)
        val fits = at.indices.filter { whole(at[it]) }
        val first = fits.firstOrNull()
            ?: return NotePlace(-1, x, within(frame.y + frame.height - gap - note.height, note.height, view.height))
        val held = taken()
        val best = fits.firstOrNull { i -> held.none { overlaps(GuideRect(at[i].x, at[i].y, note.width, note.height), it) } } ?: first
        return NotePlace(best, at[best].x, at[best].y)
    }

    /** The guide's colour (0xAARRGGBB) is a light one: its tag's words are black on it, not white. */
    fun lightColor(argb: Int): Boolean =
        0.2126 * ((argb shr 16) and 0xFF) + 0.7152 * ((argb shr 8) and 0xFF) + 0.0722 * (argb and 0xFF) > 0.6 * 255

    /** What a screen reader hears of a note. */
    fun spokenNote(guide: String, note: String): String = "$guide: $note"

    /** The tag: the guide's name; while it acts, what it is doing and to what — "Ava · Tapping Continue". */
    fun labelText(guide: String, doing: String?, element: String?): String {
        val words = doing?.let { DOING_WORDS[it] } ?: return guide
        val name = cut(oneLine(element ?: ""), GuideMotion.LABEL_NAME_MAX)
        return "$guide · $words" + if (name.isNotEmpty()) " $name" else ""
    }

    /** What a screen reader hears, politely, as the guide shows something. */
    fun spokenText(guide: String, doing: String?, element: String): String {
        val name = oneLine(element)
        val words = doing?.let { DOING_WORDS[it] } ?: return "$guide is pointing at $name"
        return "$guide is ${words.lowercase(Locale.ROOT)} $name"
    }

    /**
     * The words above the bar while the guide has the chat folded away: the
     * agent's latest since the person's last, on one line and without the
     * marks of their formatting. Null while there are none: the bar alone says
     * the chat is there.
     */
    fun foldedWords(turns: List<GraineChatTurn>): FoldedWords? {
        for (t in turns.asReversed()) {
            if (t.role != Role.AGENT || t.restored || t.channel == GraineChatTurn.Channel.VOICE) return null
            val text = oneLine(ChatRules.markdownText(ChatRules.markdown(t.text, t.live)))
            if (text.isNotEmpty()) return FoldedWords(text, t.live)
        }
        return null
    }

    // ── text ────────────────────────────────────────────────────────────────

    /**
     * The grapheme clusters of a string: what a person would call its
     * characters. The platform's character breaks, with the joins an older
     * Java's rules miss made here (a skin tone, a joined emoji, a flag), so
     * every runtime counts the same.
     */
    fun graphemes(s: String): List<String> {
        if (s.isEmpty()) return emptyList()
        val it = BreakIterator.getCharacterInstance(Locale.ROOT)
        it.setText(s)
        val parts = ArrayList<String>()
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            parts.add(s.substring(start, end))
            start = end
            end = it.next()
        }
        val out = ArrayList<String>(parts.size)
        for (p in parts) {
            val last = out.lastOrNull()
            if (last != null && joinsPrevious(last, p)) out[out.size - 1] = last + p else out.add(p)
        }
        return out
    }

    private fun joinsPrevious(previous: String, next: String): Boolean {
        val first = next.codePointAt(0)
        val lastCp = previous.codePointBefore(previous.length)
        if (lastCp == 0x200D || first == 0x200D) return true
        if (first in 0x1F3FB..0x1F3FF || first == 0xFE0E || first == 0xFE0F || first in 0xE0020..0xE007F) return true
        when (Character.getType(first)) {
            Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt() -> return true
        }
        // Two regional indicators are one flag.
        if (first in 0x1F1E6..0x1F1FF && previous.codePointCount(0, previous.length) == 1 && lastCp in 0x1F1E6..0x1F1FF) return true
        return false
    }

    /** Whitespace of any kind collapsed to single spaces, and trimmed. */
    fun oneLine(s: String): String = s.split(SPACES).filter { it.isNotEmpty() }.joinToString(" ")

    /** At most [max] characters (graphemes): a longer one keeps max − 1 and ends with "…". */
    fun cut(s: String, max: Int): String {
        val g = graphemes(s)
        return if (g.size <= max) s else g.take(maxOf(0, max - 1)).joinToString("") + "…"
    }

    /** The key a name is matched by: one line, lower case. */
    fun nameKey(s: String): String = oneLine(s).lowercase(Locale.ROOT)

    /**
     * What the field holds after each tick as the value is typed: a few
     * characters a tick, the whole value within typeAllMs (all at once when the
     * person asked their device for less motion). The first tick replaces what
     * was there.
     */
    fun typingSteps(value: String, reduced: Boolean): List<String> {
        val g = graphemes(value)
        if (g.isEmpty()) return listOf("")
        val ticks = if (reduced) 1 else maxOf(1, minOf(g.size, (GuideMotion.TYPE_ALL_MS / GuideMotion.TYPE_TICK_MS).toInt()))
        val size = Math.ceil(g.size.toDouble() / ticks).toInt()
        val out = ArrayList<String>()
        var shown = size
        while (true) {
            out.add(g.take(minOf(shown, g.size)).joinToString(""))
            if (shown >= g.size) return out
            shown += size
        }
    }

    /**
     * Has the field taken the value? Exactly, or when only what an app's own
     * formatting changes differs: spaces, punctuation and capital letters.
     * While the guide types, the same says whether the field still holds its
     * text.
     */
    fun typedTakes(want: String, got: String): Boolean {
        fun plain(v: String) = v.replace(FORMATTING, "").lowercase(Locale.ROOT)
        return want == got || plain(want) == plain(got)
    }

    /** The words that turn a switch or checkbox on, or off: null for anything else. */
    fun onOffOf(option: String): Boolean? {
        val k = nameKey(option)
        if (ON_WORDS.matches(k)) return true
        if (OFF_WORDS.matches(k)) return false
        return null
    }

    /**
     * A field whose words say it holds a card's number, expiry or security
     * code, or a bank account (the website's rule, §3.2): its name, hint and
     * content type, joined. Such a field is protected whatever its mark says.
     */
    fun looksLikePayment(words: String): Boolean = PAYMENT.containsMatchIn(asciiLower(words))

    /**
     * A field whose words say it holds a secret: a password, passcode or
     * passphrase, a one-time code, or a PIN that unlocks something (MPIN,
     * TPIN, a UPI, ATM, login or transaction PIN). A bare "PIN" is not one —
     * a PIN code is a postal code too.
     */
    fun looksLikeSecret(words: String): Boolean =
        SECRET.containsMatchIn(asciiLower(JOINED.replace(words, "$1 $2")))

    /** A field the guide never reads, types into or changes, by its words alone: payment details, or a secret. */
    fun looksPrivate(words: String): Boolean = looksLikePayment(words) || looksLikeSecret(words)

    // ── 10.2 what the app marks, and 10.3 what the agent sees ────────────────

    private fun utf8(s: String): Int = s.toByteArray(Charsets.UTF_8).size

    /**
     * What an element costs of the budget — a count every platform reproduces
     * exactly: 24, plus each text field's UTF-8 bytes + 12, each option's + 4,
     * and each state's and permission's + 3.
     */
    fun elementCost(e: AppElement): Int {
        var n = 24
        for (v in listOf(e.ref, e.role, e.name, e.target, e.description, e.value, e.href, e.error)) if (v != null) n += utf8(v) + 12
        e.options?.forEach { n += utf8(it) + 4 }
        e.state?.forEach { n += utf8(it) + 3 }
        e.can?.forEach { n += utf8(it) + 3 }
        return n
    }

    private fun laidOut(t: AppTarget): Boolean = t.frame != null && t.frame.width > 0 && t.frame.height > 0

    fun overlaps(a: GuideRect, b: GuideRect): Boolean =
        a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height

    /** How far a frame is outside the view: the gap across, plus the gap down. */
    private fun gapTo(f: GuideRect, v: GuideRect): Double {
        val across = maxOf(0.0, v.x - (f.x + f.width), f.x - (v.x + v.width))
        val down = maxOf(0.0, v.y - (f.y + f.height), f.y - (v.y + v.height))
        return across + down
    }

    /** Reading order: rows of 8 dp from the top, then left to right, then the earlier mark. */
    private val readingOrder = Comparator<AppTarget> { a, b ->
        val fa = a.frame!!
        val fb = b.frame!!
        val rows = Math.floor(fa.y / 8) - Math.floor(fb.y / 8)
        if (rows != 0.0) return@Comparator Math.signum(rows).toInt()
        val across = fa.x - fb.x
        if (across != 0.0) return@Comparator Math.signum(across).toInt()
        a.id.compareTo(b.id)
    }

    /** One marked element as the agent sees it (masking comes after, on the whole frame). */
    fun appElement(t: AppTarget, offscreen: Boolean, allow: GuideAllow): AppElement? {
        val name = cut(oneLine(t.name), ELEMENT_NAME)
        if (name.isEmpty() || t.role !in ROLES) return null
        val description = t.description?.takeIf { it.isNotEmpty() }?.let { cut(oneLine(it), SNAPSHOT_DESCRIPTION) } ?: ""
        val states = HashSet<String>()
        if (t.disabled) states.add("disabled")
        if ((t.role == "switch" || t.role == "checkbox") && t.on != null) states.add(if (t.on) "checked" else "unchecked")
        if (t.selected) states.add("selected")
        if (t.required) states.add("required")
        if (t.invalid) states.add("invalid")
        if (t.role == "textbox" && !t.protected) states.add(if (oneLine(t.text ?: "").isNotEmpty()) "filled" else "empty")
        if (t.protected) states.add("protected")
        if (offscreen) states.add("offscreen")
        val state = STATE_ORDER.filter { it in states }
        var value: String? = null
        if (!t.protected) {
            val text = t.text
            val chosen = t.chosen
            if (t.readable && !text.isNullOrEmpty() && oneLine(text).isNotEmpty()) value = cut(oneLine(text), VALUE_MAX)
            else if (t.role == "combobox" && !chosen.isNullOrEmpty() && oneLine(chosen).isNotEmpty()) value = cut(oneLine(chosen), ELEMENT_NAME)
        }
        var options: List<String>? = null
        if ((t.role == "combobox" || t.role == "radio") && !t.options.isNullOrEmpty()) {
            val o = t.options.map { cut(oneLine(it), ELEMENT_NAME) }.filter { it.isNotEmpty() }.take(OPTIONS)
            if (o.isNotEmpty()) options = o
        }
        val route = t.route
        val href = if (route != null && route.startsWith("/") && !route.startsWith("//")) cut(route, 200) else null
        val can = ArrayList<String>()
        if (!t.disabled) {
            if (t.tap && allow.click) can.add("click")
            if (t.type && t.role == "textbox" && !t.protected && allow.fill) can.add("fill")
            if (t.choose && !t.protected && allow.select && t.role in CHOOSABLE) can.add("select")
        }
        val error = t.error
        return AppElement(
            ref = "e${t.id}",
            role = t.role,
            name = name,
            // The runtime shows a description only beside a target's name: every marked element is one.
            target = if (description.isNotEmpty()) name else null,
            description = description.ifEmpty { null },
            state = state.ifEmpty { null },
            value = value,
            options = options,
            href = href,
            can = can.ifEmpty { null },
            error = if (t.invalid && !error.isNullOrEmpty() && oneLine(error).isNotEmpty()) cut(oneLine(error), SNAPSHOT_DESCRIPTION) else null,
        )
    }

    /**
     * The snapshot of a screen: the marked elements on it in reading order,
     * then those scrolled out of view (nearest first, `offscreen`); never one
     * that is hidden, covered or not laid out. At most 80, within
     * [SNAPSHOT_BUDGET]; the rest are counted in `omitted`.
     */
    fun appSnapshot(view: GuideRect, targets: List<AppTarget>, allow: GuideAllow, scrolled: Double?): AppSnapshot {
        val shown = targets.filter { it.shown && laidOut(it) }
        val inView = shown.filter { overlaps(it.frame!!, view) }.sortedWith(readingOrder)
        val out = shown.filter { !overlaps(it.frame!!, view) }.sortedWith(Comparator { a, b ->
            val gap = gapTo(a.frame!!, view) - gapTo(b.frame!!, view)
            if (gap != 0.0) Math.signum(gap).toInt() else readingOrder.compare(a, b)
        })
        val elements = ArrayList<AppElement>()
        var spent = 0
        var listed = 0
        var considered = 0
        for ((t, offscreen) in inView.map { it to false } + out.map { it to true }) {
            val e = appElement(t, offscreen, allow) ?: continue
            considered++
            if (listed >= SNAPSHOT_ELEMENTS) continue
            val cost = elementCost(e)
            if (spent + cost > SNAPSHOT_BUDGET) continue
            elements.add(e)
            spent += cost
            listed++
        }
        val keptScroll = scrolled?.takeIf { !it.isNaN() && !it.isInfinite() }?.let { jsRound(it).coerceIn(0.0, 100.0).toInt() }
        return AppSnapshot(elements, if (considered > listed) considered - listed else null, keptScroll)
    }

    /** How far down a list the person has scrolled, 0–100: null when it does not scroll. */
    fun scrolledPercent(offsetY: Double, contentHeight: Double, viewHeight: Double): Int? {
        val max = contentHeight - viewHeight
        if (!(max > 0)) return null
        return jsRound(100 * offsetY / max).coerceIn(0.0, 100.0).toInt()
    }

    // ── 10.5 what the agent may do ──────────────────────────────────────────

    /** The actions an app registers while the guide is on for it: point, highlight, scroll, read and steps always; the rest as allowed. */
    fun appActionsFor(allow: GuideAllow): List<String> =
        ACTION_OPT_IN.filter { (_, need) -> need == null || allow.allows(need) }.keys.toList()

    fun ok(data: Map<String, Any?>, message: String): AppAnswer = AppAnswer("ok", LinkedHashMap(data), message)

    fun refused(reason: String, data: Map<String, Any?>, message: String): AppAnswer =
        AppAnswer("refused", LinkedHashMap(data).apply { remove("reason"); put("reason", reason) }, message)

    /** “Words”, quoted as the agent repeats them. */
    fun quote(s: String): String = "“$s”"

    private fun labelOf(t: AppTarget): String = cut(oneLine(t.name), ELEMENT_NAME)

    /**
     * The element a request names: a ref from the snapshot ("e12"), or a
     * marked element's name in any case (the first in reading order). A ref
     * handed out once whose element has left the screen is `gone`; anything
     * else unknown is `not_found`. [lastId] is the highest id handed out so far.
     */
    fun findTarget(raw: Any?, targets: List<AppTarget>, lastId: Int, view: GuideRect): Found {
        val ref = if (raw is String) oneLine(raw) else ""
        if (ref.isEmpty()) return Found(null, "", "not_found")
        REF.matchEntire(ref)?.let { m ->
            val id = m.groupValues[1].toLong()
            val t = targets.firstOrNull { it.id.toLong() == id }
            if (t != null) return Found(t, ref)
            return Found(null, ref, if (id >= 1 && id <= lastId) "gone" else "not_found")
        }
        val key = nameKey(ref)
        val named = targets.filter { nameKey(it.name) == key }
        if (named.isEmpty()) return Found(null, ref, "not_found")
        val placed = named.filter { laidOut(it) }
        val inView = placed.filter { it.shown && overlaps(it.frame!!, view) }.sortedWith(readingOrder)
        val t = inView.firstOrNull() ?: placed.sortedWith(readingOrder).firstOrNull() ?: named[0]
        return Found(t, "e${t.id}")
    }

    /** What the guide says it did not find. */
    fun notFoundAnswer(found: Found): AppAnswer = refused(
        found.why ?: "not_found", mapOf("ref" to found.ref.ifEmpty { null }),
        if (found.why == "gone") "That element is no longer on the screen." else "There is no ${quote(found.ref)} on this screen.",
    )

    /**
     * Why this element cannot take this action, or null when it can — in the
     * website guide's order: protected, the dashboard's permission, shown, the
     * read rule, disabled, what kind of element it is; then the app's own say
     * (an element it gave no handler for that action). The veto is asked after.
     */
    fun refusalFor(name: String, t: AppTarget, allow: GuideAllow, ref: String): AppAnswer? {
        val label = labelOf(t)
        val data = mapOf("ref" to ref, "name" to label)
        val q = quote(label)
        val acting = name == "page_click" || name == "page_fill" || name == "page_select"
        if (t.protected && name != "page_point" && name != "page_highlight" && name != "page_scroll") {
            return refused("protected", data, "$q is a password or payment field — the guide never reads, types into or changes those.")
        }
        val need = ACTION_OPT_IN[name]
        if (need != null && need != "navigate" && !allow.allows(need)) return refused("not_allowed", data, "${VERB[need]} isn't turned on for $q.")
        if (!t.shown || !laidOut(t)) return refused("hidden", data, "$q isn't visible on the screen right now.")
        if (name == "page_read" && t.role == "textbox" && !t.readable) {
            return refused("not_allowed", data, "What is typed in $q isn't read — only fields the app marks readable.")
        }
        if (!acting) return null
        if (t.disabled) return refused("disabled", data, "$q is disabled.")
        if (name == "page_fill" && t.role != "textbox") return refused("unsupported", data, "$q isn't a field that takes text.")
        if (name == "page_select" && t.role !in CHOOSABLE) return refused("unsupported", data, "$q isn't a list, checkbox, radio button or switch.")
        // The app's own say: an element it gave no handler for is the person's to use.
        if (name == "page_click" && !t.tap) return refused("not_allowed", data, "The app doesn't let the guide tap $q — the person can.")
        if (name == "page_fill" && !t.type) return refused("not_allowed", data, "The app doesn't let the guide type into $q — the person can.")
        if (name == "page_select" && !t.choose) return refused("not_allowed", data, "The app doesn't let the guide change $q — the person can.")
        return null
    }

    /** What `page_read` answers for an element: its text when it may be read, else the words on it (its name). */
    fun readAnswer(t: AppTarget, ref: String): AppAnswer {
        val label = labelOf(t)
        val text = if (t.readable && !t.text.isNullOrEmpty()) cut(t.text, READ_CHARS) else label
        return ok(mapOf("ref" to ref, "name" to label, "text" to text), "Read ${quote(label)}.")
    }

    /** What `page_read` with no ref answers: the words of every shown element in view, in reading order, within readChars. */
    fun readScreenAnswer(snapshot: AppSnapshot): AppAnswer {
        val lines = ArrayList<String>()
        for (e in snapshot.elements) {
            if (e.state?.contains("offscreen") == true) continue
            lines.add(if (!e.value.isNullOrEmpty()) "${e.name}: ${e.value}" else e.name)
        }
        val text = cut(lines.joinToString("\n"), READ_CHARS)
        return ok(mapOf("text" to text), if (text.isNotEmpty()) "Read what is on screen." else "There is no text on screen.")
    }

    /**
     * The option a `page_select` names, for a list: its index by its words in
     * any case, or a refusal. For a switch, checkbox or radio button: on or off
     * ([onOffOf]), or that it already is.
     */
    fun chooseOption(t: AppTarget, option: Any?, ref: String): Choice {
        val label = labelOf(t)
        val data = mapOf("ref" to ref, "name" to label)
        val q = quote(label)
        val words = Js.strOrEmpty(option)
        if (t.role == "combobox") {
            val want = nameKey(words)
            val index = (t.options ?: emptyList()).indexOfFirst { nameKey(it) == want }
            if (index < 0) return Choice.Answer(refused("not_found", data, "$q has no option ${quote(words)}."))
            return Choice.Index(index)
        }
        val on = onOffOf(words) ?: return Choice.Answer(refused("unsupported", data, "Choose “on” or “off” for $q."))
        if (t.role == "radio" && !on) return Choice.Answer(refused("unsupported", data, "A radio button is turned off by choosing another one."))
        val now = if (t.role == "radio") t.selected else t.on == true
        if (now == on) return Choice.Answer(ok(data, "$q is already ${if (on) "on" else "off"}."))
        return Choice.OnOff(on)
    }

    /**
     * Whether the element shows the choice, read back SETTLE_MS after it was
     * made. [now]: the element as it is by then, null when it left the screen
     * with the choice (a sheet that closes once something is chosen): it took
     * it. A list that doesn't say what is chosen is taken at its word.
     */
    fun choiceShows(now: AppTarget?, options: List<String>, chosen: Choice): Boolean = when {
        now == null -> true
        chosen is Choice.Index -> now.chosen == null || nameKey(now.chosen) == nameKey(options.getOrNull(chosen.index) ?: "")
        chosen is Choice.OnOff -> (if (now.role == "radio") now.selected else now.on ?: chosen.on) == chosen.on
        else -> false
    }

    /** The answer once a choice was made: what it says, by kind. */
    fun choseAnswer(t: AppTarget, ref: String, chosen: Choice, took: Boolean): AppAnswer {
        val label = labelOf(t)
        val data = mapOf("ref" to ref, "name" to label)
        val q = quote(label)
        // A radio button is chosen by its tap: one that doesn't say it is the current one was tapped, no more.
        if (!took && t.role == "radio") return ok(data, "Tapped $q.")
        if (!took) return AppAnswer("error", LinkedHashMap(data), "$q didn't change.")
        if (chosen is Choice.Index) return ok(data, "Chose ${quote(oneLine((t.options ?: emptyList()).getOrNull(chosen.index) ?: ""))} in $q.")
        val on = (chosen as? Choice.OnOff)?.on == true
        return ok(data, if (t.role == "radio") "Chose $q." else "Turned $q ${if (on) "on" else "off"}.")
    }

    /** The answer once a value was typed. */
    fun typedAnswer(t: AppTarget, ref: String, want: String, got: String, cutTo: Int?): AppAnswer {
        val label = labelOf(t)
        val data = mapOf("ref" to ref, "name" to label)
        val q = quote(label)
        if (!typedTakes(want, got)) return AppAnswer("error", LinkedHashMap(data), "$q didn't take that value.")
        return ok(data, "Typed into $q." + if (cutTo != null) " It takes at most $cutTo characters, so the rest was left out." else "")
    }

    /** The person took over while the guide was acting: what was left undone stays undone. */
    fun takenOverAnswer(t: AppTarget?, ref: String?): AppAnswer = refused(
        "taken_over", if (t != null) mapOf("ref" to ref, "name" to labelOf(t)) else emptyMap(),
        "The person took over the screen (a touch of their own) before it was done. Ask them before going on.",
    )

    /** `page_navigate`: what to hand the app's router, or the refusal. `to` may be a marked element's name with a route. */
    fun navigateTarget(to: Any?, targets: List<AppTarget>, allow: GuideAllow, hasRouter: Boolean): Navigation {
        if (!allow.navigate) return Navigation.Answer(refused("not_allowed", emptyMap(), "Opening screens isn't turned on in this app."))
        val said = if (to is String) oneLine(to) else ""
        if (said.isEmpty()) return Navigation.Answer(refused("not_found", emptyMap(), "Say which screen to open."))
        if (!hasRouter) return Navigation.Answer(refused("not_allowed", mapOf("to" to said), "This app doesn't let the guide open screens."))
        val link = targets.firstOrNull { it.route != null && it.route.startsWith("/") && nameKey(it.name) == nameKey(said) }
        return Navigation.To(link?.route ?: said)
    }

    /** What the guide answers once it showed or did what was asked: pointed, highlighted, scrolled into view or tapped. */
    fun doneAnswer(name: String, t: AppTarget, ref: String): AppAnswer {
        val label = labelOf(t)
        val q = quote(label)
        val said = when (name) {
            "page_point" -> "Pointing at $q."
            "page_highlight" -> "Highlighted $q."
            "page_scroll" -> "Scrolled $q into view."
            else -> "Tapped $q."
        }
        return ok(mapOf("ref" to ref, "name" to label), said)
    }

    /** What the guide answers once it drew a ring around an element, with the note beside it when there is one. */
    fun highlightedAnswer(t: AppTarget, ref: String, note: String): AppAnswer {
        val label = labelOf(t)
        val with = if (note.isEmpty()) "" else " with the note ${quote(note)}"
        return ok(mapOf("ref" to ref, "name" to label), "Highlighted ${quote(label)}$with.")
    }

    /** The element left the screen while the guide was on its way to it: nothing was done to it. */
    fun leftAnswer(t: AppTarget, ref: String): AppAnswer {
        val label = labelOf(t)
        return refused("gone", mapOf("ref" to ref, "name" to label), "${quote(label)} left the screen.")
    }

    /** The app's veto said no, threw, or did not answer in time. */
    fun vetoedAnswer(data: Map<String, Any?>): AppAnswer = refused("vetoed", data, "The app didn't allow that.")

    /** An action that reached an app whose guide is off (the dashboard's switch, or the build's). */
    fun offAnswer(): AppAnswer = refused("not_allowed", emptyMap(), "The guide isn't on in this app.")

    /** What the router's answer means. */
    fun navigatedAnswer(to: String, took: Boolean): AppAnswer =
        if (took) ok(mapOf("to" to to), "Opened ${quote(to)}.") else refused("not_a_page", mapOf("to" to to), "${quote(to)} isn't a screen the app opens.")

    /**
     * Whether the screen is read back before this answer leaves: a tap ran, or
     * the router opened a screen — in several steps, when the last one done was
     * either. Not when the person took over, or the time had run out.
     */
    fun readsScreenBack(name: String, r: AppAnswer): Boolean {
        if (name == "page_click" || name == "page_navigate") return r.status == "ok"
        val why = r.data["reason"]
        if (name != "page_steps" || why == "taken_over" || why == "late") return false
        val last = (r.data["steps"] as? List<*>)?.mapNotNull { it as? Map<*, *> }?.lastOrNull { it["status"] == "ok" } ?: return false
        return last["action"] == "click" || last["action"] == "navigate"
    }

    /** How long the screen may be looked at, so long after the request came. */
    fun screenLookMs(sinceRequestMs: Long): Long = (SCREEN_ANSWER_MS - sinceRequestMs).coerceIn(0L, SCREEN_MOST_MS)

    /**
     * The answer as it leaves: when the app's screen is another one than the
     * request found, it says which, by its title when it has one, and names it
     * in `data.screen`.
     */
    fun withScreen(r: AppAnswer, was: AppScreenName?, now: AppScreenName?): AppAnswer {
        if (now == null || (was != null && was.screen == now.screen && (was.title ?: "") == (now.title ?: ""))) return r
        val name = oneLine(now.screen)
        val words = cut(oneLine(now.title ?: "").ifEmpty { name }, ELEMENT_NAME)
        if (words.isEmpty()) return r
        val data = LinkedHashMap(r.data).apply { put("screen", cut(name.ifEmpty { words }, ELEMENT_NAME)) }
        return AppAnswer(r.status, data, "${r.message} The screen is now ${quote(words)}.")
    }

    /** The direction words `page_scroll` takes with no ref. */
    fun scrollDirection(raw: Any?): String? {
        val d = if (raw is String) nameKey(raw) else ""
        return if (d == "up" || d == "down" || d == "top" || d == "bottom") d else null
    }

    /**
     * `page_scroll` with a direction moves the screen's main list: its scroll view.
     * A toolkit that draws its own lists (Compose) has none, so its marks move them
     * ([AppTarget.scrolls]): each is asked to move the list it is in by
     * [scrollToGo], in the order of [scrollersFor], until one of them went
     * somewhere; then again with what is on the screen now, for the distance still
     * to go. At most [SCROLL_ASKS] moves for one action, answered within
     * [SCROLL_MS] with what was done by then.
     *
     * [SCROLL_PART]: of the screen's height, for a list whose own isn't known —
     * shorter than the screen (its bars), so none of it is skipped. [SCROLL_SCREENS]:
     * to an end, this many screens at most.
     */
    const val SCROLL_PART = 0.6
    const val SCROLL_SCREENS = 20
    const val SCROLL_ASKS = 20
    const val SCROLL_MS = 3_000L

    /**
     * Whether the screen's scroll view is moved before the marks are asked: one
     * that takes half the screen or more is its main list. A smaller one (a web
     * view in a card, a long text field) comes after the lists the marks are in.
     */
    fun listGoesFirst(list: GuideRect?, view: GuideRect): Boolean =
        list != null && list.width * list.height * 2 >= view.width * view.height

    /**
     * How far is still to go once the list has gone [gone] (down is more than 0):
     * most of a screen, or to an end. 0 when it is there.
     */
    fun scrollToGo(direction: String, viewHeight: Double, gone: Double): Double {
        val all = viewHeight * (if (direction == "up" || direction == "down") SCROLL_PART else SCROLL_SCREENS.toDouble())
        val left = all - Math.abs(gone)
        if (left < 1) return 0.0
        return if (direction == "up" || direction == "top") -left else left
    }

    /**
     * The marks to ask, by id: those on the screen that can move the list they
     * are in. The one that stays on the screen longest first — going down the
     * lowest, going up the highest. One in no list (a bar's button) goes nowhere,
     * and the next is asked.
     */
    fun scrollersFor(direction: String, view: GuideRect, targets: List<AppTarget>): List<Int> {
        val up = direction == "up" || direction == "top"
        return targets
            .filter { it.scrolls && it.shown && laidOut(it) && overlaps(it.frame!!, view) }
            .sortedWith(compareBy<AppTarget>({ if (up) it.frame!!.y else -(it.frame!!.y + it.frame.height) }, { it.id }))
            .map { it.id }
    }

    /**
     * The bar floats over the app, so a list runs on under it, and the agent's
     * words stand above it ([CLEAR_WORDS]: two lines of them). What the guide is
     * about to show comes to stand [CLEAR_GAP] clear of both, when its list can go
     * that far.
     */
    const val CLEAR_WORDS = 60.0
    const val CLEAR_GAP = 24.0

    /** A part of a list's height, on the screen. */
    private class Part(val low: Double, val high: Double)

    /**
     * How far the list an element is in has to go on (down is more than 0) for the
     * element to stand clear of the SDK's own bars, and of the words above them:
     * into the free part of the list, above a bar or below it, that is nearest and
     * tall enough; with none, its start goes to the top of the tallest. 0 when no
     * bar is in its way: it stands clear, or the list would bring it to the same
     * place without one. [list]: where the list shows, or the whole screen for a
     * mark that moves its list itself.
     */
    fun clearBy(frame: GuideRect, list: GuideRect, bars: List<GuideRect>): Double {
        val whole = Part(list.y, list.y + list.height)
        val free = bars
            .filter { it.x < frame.x + frame.width && frame.x < it.x + it.width }
            .fold(listOf(whole)) { parts, b ->
                parts.flatMap { p ->
                    listOf(Part(p.low, minOf(p.high, b.y - CLEAR_WORDS)), Part(maxOf(p.low, b.y + b.height), p.high))
                        .filter { it.high > it.low }
                }
            }
        val by = goInto(frame, free)
        return if (Math.abs(by - goInto(frame, listOf(whole))) < 1) 0.0 else by
    }

    private fun goInto(frame: GuideRect, parts: List<Part>): Double {
        val start = frame.y
        val end = frame.y + frame.height
        if (parts.isEmpty() || parts.any { start >= it.low && end <= it.high }) return 0.0
        parts.filter { frame.height + 2 * CLEAR_GAP <= it.high - it.low }
            .map { if (start - CLEAR_GAP < it.low) start - CLEAR_GAP - it.low else end + CLEAR_GAP - it.high }
            .minByOrNull { Math.abs(it) }?.let { return it }
        val tallest = parts.maxByOrNull { it.high - it.low } ?: return 0.0
        // One that fills it stays as it is.
        return if (start <= tallest.low && end >= tallest.high) 0.0 else start - CLEAR_GAP - tallest.low
    }

    /**
     * A chat beside the app — on a wide screen, its window above the bar or its
     * panel — stands on what the guide is about to show: the middle of what the
     * screen has of the element is under it. It folds away then, as a phone's does.
     */
    fun chatCovers(frame: GuideRect, view: GuideRect, chat: GuideRect): Boolean {
        val left = maxOf(frame.x, view.x); val right = minOf(frame.x + frame.width, view.x + view.width)
        val top = maxOf(frame.y, view.y); val bottom = minOf(frame.y + frame.height, view.y + view.height)
        if (right <= left || bottom <= top) return false
        val x = (left + right) / 2; val y = (top + bottom) / 2
        return x >= chat.x && x <= chat.x + chat.width && y >= chat.y && y <= chat.y + chat.height
    }

    fun scrolledAnswer(direction: String?, moved: Boolean): AppAnswer {
        if (direction == null) return refused("unsupported", emptyMap(), "Scroll to an element (its ref), or up, down, to the top or to the bottom.")
        if (!moved) return refused("unsupported", mapOf("direction" to direction), "There is nothing to scroll that way on this screen.")
        return ok(mapOf("direction" to direction), if (direction == "up" || direction == "down") "Scrolled $direction." else "Scrolled to the $direction.")
    }

    // ── 10.6 several steps ──────────────────────────────────────────────────

    /** The steps a request asks for, by kind — or the refusal that does nothing. */
    fun planSteps(raw: Any?): StepsPlan {
        val list: List<Any?> = when (raw) {
            is JSONArray -> (0 until raw.length()).map { raw.opt(it) }
            is List<*> -> raw
            else -> emptyList()
        }
        val n = list.size
        if (n == 0) return StepsPlan.Answer(refused("unsupported", emptyMap(), "Give the steps to do, in order."))
        if (n > STEPS) {
            return StepsPlan.Answer(refused("unsupported", mapOf("steps" to n), "At most $STEPS steps at a time: send the first $STEPS, then the rest."))
        }
        val kinds = ArrayList<String>()
        val steps = ArrayList<JSONObject>()
        for (i in 0 until n) {
            val s = list[i] as? JSONObject
            val action = s?.opt("action")
            val kind = if (action is String) nameKey(action).replace(Regex("^page_"), "") else ""
            if (kind !in STEP_ACTIONS) {
                return StepsPlan.Answer(refused("unsupported", mapOf("step" to i + 1),
                    "Step ${i + 1} isn't one the guide does in steps: point, highlight, scroll, click, fill, select or navigate. Read on its own."))
            }
            kinds.add(kind)
            val args = JSONObject()
            // A step brings no note: the next one would take it away before it is read.
            s!!.keys().forEach { k -> if (k != "action" && k != "note") args.put(k, s.opt(k)) }
            steps.add(args)
        }
        return StepsPlan.Steps(kinds, steps)
    }

    /** The most a step may take: the ring's way there, a tap, the typing, and a scroll when its element is out of view. */
    fun stepCostMs(kind: String, reachMs: Long, offscreen: Boolean): Long {
        var ms = when (kind) {
            "navigate" -> 400L
            "highlight", "scroll" -> 300L
            else -> reachMs + 120
        }
        if (kind == "click" || kind == "select" || kind == "fill") ms += GuideMotion.PRESS_MS
        if (kind == "fill") ms += GuideMotion.TYPE_ALL_MS
        if (kind == "select" || kind == "fill") ms += GuideMotion.SETTLE_MS
        if (offscreen && kind != "navigate") ms += 1000
        return ms
    }

    /** Whether step k (from 0) may start: the first always; a later one while it, plus the worst overrun so far, fits the budget. */
    fun stepFits(k: Int, elapsedMs: Long, costMs: Long, overMs: Long): Boolean = k == 0 || elapsedMs + costMs + overMs <= STEPS_BUDGET_MS

    /** One step's line in the answer. */
    fun stepLine(k: Int, kind: String, r: AppAnswer?): StepLine {
        val d = r?.data ?: emptyMap()
        fun text(key: String): String? = (d[key] as? String)?.takeIf { it.isNotEmpty() }
        return StepLine(
            step = k + 1,
            action = kind,
            status = r?.status?.takeIf { it.isNotEmpty() } ?: "error",
            ref = text("ref"),
            name = text("name"),
            to = text("to"),
            reason = text("reason"),
            message = r?.message?.takeIf { it.isNotEmpty() },
        )
    }

    private fun span(a: Int, b: Int): String = if (a == b) "step $a" else "steps $a–$b"

    /**
     * The whole answer to page_steps: what was done, why it stopped, what is
     * left. [why]: null (all done), "left" (another screen may open), "time",
     * "taken" (the person took over), "late", or "stopped" (a step not done).
     */
    fun stepsAnswer(n: Int, done: List<StepLine>, why: String?, at: Int, r: AppAnswer?): AppAnswer {
        val said = ArrayList<String>()
        var okCount = 0
        for (line in done) {
            if (line.status == "ok") {
                okCount++
                line.message?.let { said.add(it) }
            }
        }
        val left = ArrayList<Int>()
        var i = if (why == "late") done.size + 1 else at + if (why == "stopped") 1 else 0
        while (i < n) { left.add(i + 1); i++ }
        val data = LinkedHashMap<String, Any?>()
        data["steps"] = done.map { it.toMap() }
        data["done"] = okCount
        data["of"] = n
        if (left.isNotEmpty()) data["left"] = left
        val tail = if (left.isNotEmpty()) {
            " " + span(left.first(), left.last()).replaceFirstChar { if (it == 's') 'S' else it } + (if (left.size > 1) " weren't" else " wasn't") + " done."
        } else ""
        val joined = said.joinToString(" ")
        return when (why) {
            null -> ok(data, (if (n == 1) "Done. " else "Did all $n steps. ") + joined)
            "left" -> ok(data, "$joined Step $at may open another screen, so the rest wait for it.$tail")
            "time" -> ok(data, "Did ${span(1, at)} of $n: $joined$tail Send them in another page_steps.")
            "taken" -> {
                data["reason"] = "taken_over"
                val msg = (if (okCount > 0) "Did ${span(1, okCount)}: $joined Then the" else "The") +
                    " person took over the screen (a touch of their own).$tail Ask them before going on."
                AppAnswer("refused", data, msg)
            }
            "late" -> {
                data["reason"] = "late"
                AppAnswer("error", data, (if (okCount > 0) "$joined " else "") +
                    "Step ${done.size + 1} was still going when the time ran out — check the screen before going on.$tail")
            }
            else -> {
                data["reason"] = (r?.data?.get("reason") as? String)?.takeIf { it.isNotEmpty() } ?: "failed"
                val msg = (if (okCount > 0) "Did ${span(1, at)}: $joined " else "") + "Stopped at step ${at + 1}: ${r?.message?.takeIf { it.isNotEmpty() } ?: "it couldn't be done."}$tail"
                AppAnswer(r?.status?.takeIf { it.isNotEmpty() } ?: "error", data, msg)
            }
        }
    }

    /** After a step that may take the person to another screen (an opened screen, or a tap on something with a route), the rest wait. */
    fun stepMayLeave(kind: String, t: AppTarget?): Boolean {
        if (kind == "navigate") return true
        return kind == "click" && t != null && (t.role == "link" || (t.route != null && t.route.startsWith("/")))
    }

    /** `Math.round`: half rounds up, toward +∞, as JavaScript does. */
    private fun jsRound(d: Double): Double = Math.floor(d + 0.5)
}

/**
 * The screen at rest, look by look: nothing on its way in, and the same seen
 * for SCREEN_STILL_MS — or [mostMs] gone.
 */
internal class ScreenRest(private val mostMs: Long = AppGuide.SCREEN_MOST_MS) {
    private var since = 0L
    private var seen: String? = null

    /** One look, so long after the first: what the agent would see, and whether another screen is still on its way in. */
    fun look(at: Long, now: String, moving: Boolean): Boolean {
        if (moving || now != seen) {
            since = at
            seen = if (moving) null else now
        }
        return at >= mostMs || (!moving && at - since >= AppGuide.SCREEN_STILL_MS)
    }
}
