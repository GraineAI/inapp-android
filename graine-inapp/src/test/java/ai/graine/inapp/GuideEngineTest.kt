package ai.graine.inapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * THE GUIDE'S ACTIONS, RUN (contract page-guide/1 §10.5–10.7): the one path
 * every action takes, with the marks, the buddy, the clock and the app's hooks
 * faked. A refusal moves nothing; the veto is asked after the dashboard and the
 * mark allowed it, and only `true` lets it go, within two seconds; the person's
 * own touch stops an act before it happens; several steps keep to their time
 * and stop where the person takes over; and after a tap the screen is read
 * back and goes to the agent before the answer.
 */
class GuideEngineTest {
    /** A clock the test moves: what is scheduled runs as time passes, in order. */
    private class Clock {
        private class Task(val at: Long, val seq: Int, val run: () -> Unit)
        var now = 0L
        private var seq = 0
        private val tasks = ArrayList<Task>()

        fun schedule(delayMs: Long, run: () -> Unit): () -> Unit {
            val t = Task(now + delayMs, seq++, run)
            tasks.add(t)
            return { tasks.remove(t) }
        }

        fun advance(ms: Long) {
            val until = now + ms
            while (true) {
                val next = tasks.filter { it.at <= until }.minWithOrNull(compareBy<Task>({ it.at }, { it.seq })) ?: break
                tasks.remove(next)
                now = next.at
                next.run()
            }
            now = until
        }
    }

    /** One marked element: what it shows, and what the guide did to it through its handlers. */
    private class Piece(override val id: Int, var t: AppTarget?) : GuidePiece {
        var taps = 0
        val typed = ArrayList<String>()
        var max: Int? = null
        var switched: Boolean? = null
        var chose: String? = null
        override fun target(): AppTarget? = t
        /** What the app does when it is tapped. */
        var tapping: () -> Unit = {}
        override fun tap() { taps++; tapping() }
        /** An app that shows the text or a choice in its own time, or not at all; null: at once. */
        var typing: ((String) -> Unit)? = null
        var choosing: ((Any) -> Unit)? = null
        override fun setText(value: String) { typed.add(value); t = t?.copy(text = value); typing?.invoke(value) }
        override fun maxLength(): Int? = max
        override fun switchTo(on: Boolean) {
            switched = on
            choosing?.let { return it(on) }
            t = t?.let { if (it.role == "radio") it.copy(selected = on) else it.copy(on = on) }
        }
        override fun choose(option: String) {
            chose = option
            choosing?.let { return it(option) }
            t = t?.copy(chosen = option)
        }
        /** Asked to move its list by so many dp: how far it goes; null, it never answers. */
        var goes: (Double) -> Double? = { 0.0 }
        val asked = ArrayList<Double>()
        override fun scrollBy(distance: Double, done: (Double) -> Unit) {
            asked.add(distance)
            // Some answer more than once: the first is heard.
            goes(distance)?.let { done(it); done(it) }
        }
    }

    /** What is shown: each move ends after its time on the clock, unless cancelled. */
    private class Buddy(val clock: Clock) : GuideBuddy {
        val calls = ArrayList<String>()
        var showMs = 600L
        var pressMs = 280L
        var cancels = 0
        var rests = 0
        /** How long each thing shown was asked to stay, in order. */
        val stayed = ArrayList<GuideShows>()
        private val live = ArrayList<() -> Unit>()

        override fun show(piece: GuidePiece, doing: String?, then: (GuideOutcome) -> Unit) {
            calls.add("show e${piece.id} ${doing ?: "point"}")
            live.add(clock.schedule(showMs) { then(GuideOutcome.DONE) })
        }
        override fun press(piece: GuidePiece, then: (GuideOutcome) -> Unit) {
            calls.add("press e${piece.id}")
            live.add(clock.schedule(pressMs) { then(GuideOutcome.DONE) })
        }
        override fun type(piece: GuidePiece, steps: List<String>, each: (String) -> Unit, then: (GuideOutcome) -> Unit) {
            calls.add("type e${piece.id} ${steps.size}")
            var i = 0
            fun tick() {
                if (i >= steps.size) return then(GuideOutcome.DONE)
                each(steps[i++])
                live.add(clock.schedule(GuideMotion.TYPE_TICK_MS) { tick() })
            }
            tick()
        }
        override fun highlight(piece: GuidePiece, note: String, shows: GuideShows, then: (GuideOutcome) -> Unit) {
            stayed.add(shows)
            calls.add("highlight e${piece.id}" + if (note.isEmpty()) "" else " “$note”")
            live.add(clock.schedule(0) { then(GuideOutcome.DONE) })
        }
        override fun bringIntoView(piece: GuidePiece, then: (GuideOutcome) -> Unit) {
            calls.add("into view e${piece.id}")
            live.add(clock.schedule(100) { then(GuideOutcome.DONE) })
        }
        override fun rest(shows: GuideShows) { rests++; stayed.add(shows) }
        override fun cancel() {
            cancels++
            live.forEach { it() }
            live.clear()
        }
    }

    private class Host(val clock: Clock, override val buddy: Buddy) : GuideHost {
        override var session: AppGuideSession? = AppGuideSession("Ava", "", GuideAllow(click = true, fill = true, select = true, navigate = true))
        val marks = ArrayList<GuidePiece>()
        var last = 0
        var view = GuideRect(0.0, 0.0, 390.0, 844.0)
        var name: String? = "Checkout"
        var reduced = false
        var vetoWith: GuideVeto? = null
        var routeWith: ((String) -> Boolean)? = null
        val asides = ArrayList<String>()
        var moves: (String) -> Boolean = { true }
        val scrolls = ArrayList<String>()
        var acted = 0

        override fun pieces(): List<GuidePiece> = marks
        override fun lastId(): Int = last
        override fun screen(): GuideRect = view
        var title: String? = null
        /** Another screen is on its way in. */
        var coming = false
        var typedChat = false
        /** What went to the agent, in order: a screen it hadn't been sent, and each answer. */
        val sent = ArrayList<String>()
        private var sentAs: String? = null
        override fun screenNow(): AppScreenName? = name?.let { AppScreenName(it, title) }
        override fun sees(): String = "$name $title ${marks.map { it.target() }}"
        override fun arriving(): Boolean = coming
        override fun sendScreen() {
            val now = sees()
            if (now == sentAs) return
            sentAs = now
            sent.add("the screen $name")
        }
        override fun typed(): Boolean = typedChat
        override fun scrolled(): Double? = null
        override fun reducedMotion(): Boolean = reduced
        override fun veto(): GuideVeto? = vetoWith
        override fun router(): ((String) -> Boolean)? = routeWith
        override fun stepAside(name: String) { asides.add(name) }
        /** The screen's own scroll view: most of the screen, unless a test says otherwise. */
        var listAt: GuideRect? = GuideRect(0.0, 100.0, 390.0, 700.0)
        override fun list(): GuideRect? = listAt
        override fun scrollList(direction: String, done: (Boolean) -> Unit) {
            if (listAt == null) return done(false)
            scrolls.add(direction)
            if (!moves(direction)) return done(false)
            clock.schedule(GuideScroll.SETTLE_MS) { done(true) }
        }
        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit = clock.schedule(delayMs, task)
        override fun now(): Long = clock.now
        override fun acted() { acted++ }

        fun add(t: AppTarget): Piece = Piece(t.id, t).also { marks.add(it); last = maxOf(last, t.id) }
    }

    private val clock = Clock()
    private val buddy = Buddy(clock)
    private val host = Host(clock, buddy)
    private val engine = GuideEngine(host)

    private lateinit var name: Piece
    private lateinit var go: Piece
    private lateinit var time: Piece
    private lateinit var offers: Piece
    private lateinit var card: Piece
    private lateinit var settings: Piece
    private lateinit var summary: Piece

    @Before fun marks() {
        name = host.add(AppTarget(1, "Your name", "textbox", frame = GuideRect(20.0, 200.0, 350.0, 44.0), text = "", type = true))
        go = host.add(AppTarget(2, "Continue", "button", frame = GuideRect(20.0, 700.0, 350.0, 50.0), tap = true))
        time = host.add(AppTarget(3, "Best time", "combobox", frame = GuideRect(20.0, 380.0, 170.0, 44.0),
            options = listOf("Any time", "Morning", "Evening"), chosen = "Any time", choose = true))
        offers = host.add(AppTarget(4, "Email me offers", "switch", frame = GuideRect(20.0, 260.0, 350.0, 44.0), on = false, choose = true))
        card = host.add(AppTarget(5, "Card number", "textbox", frame = GuideRect(20.0, 320.0, 350.0, 44.0), type = true, protected = true))
        settings = host.add(AppTarget(6, "Settings", "link", frame = GuideRect(20.0, 800.0, 100.0, 30.0), tap = true, route = "/settings"))
        summary = host.add(AppTarget(7, "Order summary", "region", frame = GuideRect(20.0, 40.0, 350.0, 120.0), readable = true, text = "2 items"))
        // The conversation is on: the agent has this screen.
        host.sendScreen()
        host.sent.clear()
    }

    private fun run(name: String, vararg args: Pair<String, Any?>): MutableList<AppAnswer> {
        val got = ArrayList<AppAnswer>()
        val o = JSONObject()
        args.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) }
        engine.run(name, o) { got.add(it); host.sent.add(it.message) }
        return got
    }

    private fun steps(vararg s: JSONObject): MutableList<AppAnswer> = run("page_steps", "steps" to JSONArray(s.toList()))
    private fun step(action: String, vararg args: Pair<String, Any?>): JSONObject =
        JSONObject().put("action", action).also { o -> args.forEach { (k, v) -> o.put(k, v) } }

    private fun only(answers: List<AppAnswer>): AppAnswer {
        assertEquals("answered once: $answers", 1, answers.size)
        return answers[0]
    }

    // ── refusals move nothing ──────────────────────────────────────────────

    @Test fun aRefusalMovesNothingAndAsksNobody() {
        var asked = 0
        host.vetoWith = GuideVeto.Now { asked++; true }
        val protectedFill = run("page_fill", "ref" to "e5", "value" to "4111")
        val missing = run("page_click", "ref" to "e99")
        host.last = 20
        val gone = run("page_point", "ref" to "e14")
        val nowhere = run("page_point", "ref" to "Nothing here")
        clock.advance(10_000)
        assertEquals("protected", only(protectedFill).data["reason"])
        assertEquals("not_found", only(missing).data["reason"])
        assertEquals("gone", only(gone).data["reason"])
        assertEquals("That element is no longer on the screen.", gone[0].message)
        assertEquals("not_found", only(nowhere).data["reason"])
        assertEquals("no buddy, no veto, no chat stepping aside", listOf<String>(), buddy.calls)
        assertEquals(0, asked)
        assertTrue(host.asides.isEmpty())
        assertTrue(card.typed.isEmpty())
    }

    @Test fun anActionTheGuideDoesNotKnowIsRefused() {
        val a = only(run("page_dance", "ref" to "e2"))
        assertEquals("refused", a.status)
        assertEquals("unsupported", a.data["reason"])
        assertEquals("The guide doesn't do “page_dance”.", a.message)
    }

    @Test fun anElementTheAppGaveNoHandlerIsThePersons() {
        go.t = go.t!!.copy(tap = false)
        val a = only(run("page_click", "ref" to "e2"))
        assertEquals("not_allowed", a.data["reason"])
        assertEquals("The app doesn't let the guide tap “Continue” — the person can.", a.message)
        assertTrue(buddy.calls.isEmpty())
    }

    @Test fun whatTheDashboardDidNotTurnOnIsRefused() {
        host.session = AppGuideSession("Ava", "", GuideAllow.NONE)
        assertEquals("Tapping isn't turned on for “Continue”.", only(run("page_click", "ref" to "e2")).message)
        assertEquals("Opening screens isn't turned on in this app.", only(run("page_navigate", "to" to "/orders")).message)
        assertTrue(buddy.calls.isEmpty())
    }

    @Test fun withTheGuideOffEveryActionSaysSo() {
        host.session = null
        val a = only(run("page_point", "ref" to "e2"))
        assertEquals(AppGuide.offAnswer(), a)
        assertTrue(buddy.calls.isEmpty())
    }

    // ── the app's veto ─────────────────────────────────────────────────────

    @Test fun theVetoSeesTheActionAndItsNoStopsIt() {
        var seen: GraineGuideAction? = null
        host.vetoWith = GuideVeto.Now { a -> seen = a; false }
        val a = only(run("page_click", "ref" to "e2"))
        assertEquals("refused", a.status)
        assertEquals(mapOf("ref" to "e2", "name" to "Continue", "reason" to "vetoed"), a.data)
        assertEquals("The app didn't allow that.", a.message)
        val s = seen!!
        assertEquals("page_click", s.name)
        assertEquals("e2", s.ref)
        assertEquals("Continue", s.target)
        assertEquals("Checkout", s.screen)
        assertEquals(mapOf("ref" to "e2"), s.arguments)
        assertTrue("nothing moved", buddy.calls.isEmpty())
        assertTrue("the chat stayed", host.asides.isEmpty())
        assertEquals(0, go.taps)
    }

    @Test fun aVetoThatThrowsRefuses() {
        host.vetoWith = GuideVeto.Now { throw IllegalStateException("no") }
        assertEquals("vetoed", only(run("page_click", "ref" to "e2")).data["reason"])
        assertEquals(0, go.taps)
    }

    @Test fun aDeferredVetoHasTwoSecondsAndOnlyItsFirstAnswerCounts() {
        var answer: ((Boolean) -> Unit)? = null
        host.vetoWith = GuideVeto.Later { _, ok -> answer = ok }
        val got = run("page_click", "ref" to "e2")
        clock.advance(AppGuide.VETO_MS - 1)
        assertTrue("still asking", got.isEmpty())
        clock.advance(1)
        assertEquals("vetoed", only(got).data["reason"])
        // Its late yes changes nothing: no second answer, no tap.
        answer!!(true)
        clock.advance(5_000)
        assertEquals(1, got.size)
        assertEquals(0, go.taps)
        assertTrue(buddy.calls.isEmpty())
    }

    @Test fun aDeferredYesLetsItGo() {
        host.vetoWith = GuideVeto.Later { _, ok -> clock.schedule(500) { ok(true); ok(false) } }
        val got = run("page_click", "ref" to "e2")
        clock.advance(500)
        assertTrue(got.isEmpty())
        clock.advance(5_000)
        assertEquals("Tapped “Continue”.", only(got).message)
        assertEquals(1, go.taps)
    }

    // ── what the buddy shows, and does ─────────────────────────────────────

    @Test fun aClickFliesPressesThenTapsThroughTheMarksHandler() {
        val got = run("page_click", "ref" to "e2")
        clock.advance(599)
        assertEquals(0, go.taps)
        clock.advance(1 + 280)
        assertEquals(1, go.taps)
        assertTrue("the screen is read back first", got.isEmpty())
        clock.advance(AppGuide.SCREEN_STILL_MS)
        val a = only(got)
        assertEquals("ok", a.status)
        assertEquals(mapOf("ref" to "e2", "name" to "Continue"), a.data)
        assertEquals("Tapped “Continue”.", a.message)
        assertEquals(listOf("show e2 tap", "press e2"), buddy.calls)
        assertEquals(1, go.taps)
        assertEquals(listOf("page_click"), host.asides)
        assertEquals(1, buddy.rests)
        assertEquals(1, host.acted)
    }

    @Test fun aTouchOfThePersonsOwnStopsTheTap() {
        val got = run("page_click", "ref" to "e2")
        clock.advance(300)
        engine.personTouched()
        val a = only(got)
        assertEquals("refused", a.status)
        assertEquals("taken_over", a.data["reason"])
        assertEquals("e2", a.data["ref"])
        clock.advance(5_000)
        assertEquals("the tap never happens", 0, go.taps)
        assertTrue(buddy.cancels >= 1)
        assertEquals(listOf("show e2 tap"), buddy.calls)
    }

    @Test fun aTouchDuringThePressStopsTheTapToo() {
        val got = run("page_click", "ref" to "e2")
        clock.advance(650)
        engine.personTouched()
        assertEquals("taken_over", only(got).data["reason"])
        clock.advance(5_000)
        assertEquals(0, go.taps)
    }

    @Test fun anElementThatLeftOnTheWayIsSaid() {
        val got = run("page_click", "ref" to "e2")
        clock.advance(300)
        go.t = null
        clock.advance(5_000)
        val a = only(got)
        assertEquals("gone", a.data["reason"])
        assertEquals("“Continue” left the screen.", a.message)
        assertEquals(0, go.taps)
    }

    @Test fun pointingHighlightingAndScrollingAnElement() {
        val point = run("page_point", "ref" to "e2")
        clock.advance(1_000)
        assertEquals("Pointing at “Continue”.", only(point).message)
        val highlight = run("page_highlight", "ref" to "continue")
        clock.advance(1_000)
        assertEquals("Highlighted “Continue”.", only(highlight).message)
        val scroll = run("page_scroll", "ref" to "e2")
        clock.advance(1_000)
        assertEquals("Scrolled “Continue” into view.", only(scroll).message)
        assertEquals(listOf("show e2 point", "highlight e2", "into view e2"), buddy.calls)
        assertEquals(listOf("page_point", "page_highlight", "page_scroll"), host.asides)
        assertEquals(0, go.taps)
    }

    @Test fun aHighlightBringsItsNoteAndAStepNever() {
        val noted = run("page_highlight", "ref" to "e2", "note" to "  Takes you\nto payment ")
        clock.advance(1_000)
        assertEquals("Highlighted “Continue” with the note “Takes you to payment”.", only(noted).message)
        val plain = run("page_highlight", "ref" to "e2", "note" to 7)
        clock.advance(1_000)
        assertEquals("Highlighted “Continue”.", only(plain).message)
        val steps = run("page_steps", "steps" to JSONArray()
            .put(JSONObject().put("action", "highlight").put("ref", "e2").put("note", "Never read"))
            .put(JSONObject().put("action", "scroll").put("ref", "e2")))
        clock.advance(5_000)
        assertEquals("ok", only(steps).status)
        assertEquals(listOf("highlight e2 “Takes you to payment”", "highlight e2", "highlight e2", "into view e2"), buddy.calls)
    }

    @Test fun theAppsVetoSeesTheNote() {
        host.vetoWith = GuideVeto.Now { it.arguments["note"] != "Not this one" }
        val refused = run("page_highlight", "ref" to "e2", "note" to "Not this one")
        clock.advance(1_000)
        assertEquals("vetoed", only(refused).data["reason"])
        assertTrue(buddy.calls.isEmpty())
        val allowed = run("page_highlight", "ref" to "e2", "note" to "This one")
        clock.advance(1_000)
        assertEquals("ok", only(allowed).status)
    }

    @Test fun aTouchWhilePointingChangesNothingItDid() {
        val got = run("page_point", "ref" to "e2")
        clock.advance(200)
        engine.personTouched()
        assertEquals("Pointing at “Continue”.", only(got).message)
    }

    @Test fun readingNeverMovesTheChatAside() {
        val one = run("page_read", "ref" to "e7")
        clock.advance(1_000)
        val a = only(one)
        assertEquals(mapOf("ref" to "e7", "name" to "Order summary", "text" to "2 items"), a.data)
        val screen = only(run("page_read"))
        assertEquals("ok", screen.status)
        assertTrue(screen.data["text"].toString().contains("Order summary: 2 items"))
        assertFalse("a protected field's words are never read", screen.data["text"].toString().contains("4111"))
        assertTrue(host.asides.isEmpty())
    }

    @Test fun aFieldIsTypedIntoTickByTick() {
        val got = run("page_fill", "ref" to "e1", "value" to "Riya")
        clock.advance(5_000)
        assertEquals(listOf("R", "Ri", "Riy", "Riya"), name.typed)
        assertEquals("Typed into “Your name”.", only(got).message)
        assertEquals(listOf("show e1 type", "press e1", "type e1 4"), buddy.calls)
    }

    @Test fun lessMotionTypesAtOnce() {
        host.reduced = true
        val got = run("page_fill", "ref" to "e1", "value" to "Riya")
        clock.advance(5_000)
        assertEquals(listOf("Riya"), name.typed)
        assertEquals("ok", only(got).status)
    }

    @Test fun aChangeThePersonMakesToTheFieldStopsTheTyping() {
        val got = run("page_fill", "ref" to "e1", "value" to "Riya Sen")
        clock.advance(600 + 280 + 45)
        assertEquals(listOf("R", "Ri"), name.typed)
        name.t = name.t!!.copy(text = "X")
        clock.advance(5_000)
        assertEquals("taken_over", only(got).data["reason"])
        assertEquals(listOf("R", "Ri"), name.typed)
        assertEquals("X", name.t!!.text)
    }

    @Test fun aFieldsLimitIsKeptAndSaid() {
        name.max = 3
        val got = run("page_fill", "ref" to "e1", "value" to "Riya")
        clock.advance(5_000)
        assertEquals("Riy", name.typed.last())
        assertEquals("Typed into “Your name”. It takes at most 3 characters, so the rest was left out.", only(got).message)
    }

    @Test fun aLimitNeverSplitsACharacter() {
        name.max = 3
        val got = run("page_fill", "ref" to "e1", "value" to "ab😀c")
        clock.advance(5_000)
        assertEquals("ab", name.typed.last())
        assertEquals("ok", only(got).status)
    }

    @Test fun anOptionIsChosenByItsWords() {
        val got = run("page_select", "ref" to "e3", "option" to "  EVENING ")
        clock.advance(5_000)
        assertEquals("Evening", time.chose)
        assertEquals("Chose “Evening” in “Best time”.", only(got).message)
        assertEquals(listOf("show e3 choose", "press e3"), buddy.calls)
    }

    @Test fun aSwitchIsTurnedOn() {
        val got = run("page_select", "ref" to "e4", "option" to "on")
        clock.advance(5_000)
        assertEquals(true, offers.switched)
        assertEquals("Turned “Email me offers” on.", only(got).message)
    }

    @Test fun aChoiceMadeAlreadyOrImpossibleIsAnsweredBeforeAnythingMoves() {
        var asked = 0
        host.vetoWith = GuideVeto.Now { asked++; true }
        assertEquals("“Email me offers” is already off.", only(run("page_select", "ref" to "e4", "option" to "off")).message)
        assertEquals("not_found", only(run("page_select", "ref" to "e3", "option" to "Night")).data["reason"])
        assertEquals(0, asked)
        assertTrue(buddy.calls.isEmpty())
        assertNull(offers.switched)
    }

    @Test fun aChoiceThatDidNotTakeIsAnError() {
        // A list that ignores the choice: it still shows "Any time".
        host.marks[2] = IgnoringPiece(3, time.t!!)
        val got = run("page_select", "ref" to "e3", "option" to "Morning")
        clock.advance(5_000)
        val a = only(got)
        assertEquals("error", a.status)
        assertEquals("“Best time” didn't change.", a.message)
    }

    @Test fun aChoiceTheAppShowsOnItsNextFrameIsMade() {
        offers.choosing = { on -> clock.schedule(16) { offers.t = offers.t!!.copy(on = on as Boolean) } }
        time.choosing = { option -> clock.schedule(16) { time.t = time.t!!.copy(chosen = option as String) } }
        val turned = run("page_select", "ref" to "e4", "option" to "on")
        clock.advance(5_000)
        assertEquals("Turned “Email me offers” on.", only(turned).message)
        val chose = run("page_select", "ref" to "e3", "option" to "Morning")
        clock.advance(5_000)
        assertEquals("Chose “Morning” in “Best time”.", only(chose).message)
    }

    @Test fun aSwitchTheAppPutsBackDidNotChange() {
        offers.choosing = {
            offers.t = offers.t!!.copy(on = true)
            clock.schedule(50) { offers.t = offers.t!!.copy(on = false) }
        }
        val got = run("page_select", "ref" to "e4", "option" to "on")
        clock.advance(5_000)
        assertEquals("“Email me offers” didn't change.", only(got).message)
    }

    @Test fun aChoiceThatClosesItsSheetIsMade() {
        time.choosing = { clock.schedule(30) { time.t = null } }
        val got = run("page_select", "ref" to "e3", "option" to "Evening")
        clock.advance(5_000)
        assertEquals("Chose “Evening” in “Best time”.", only(got).message)
    }

    @Test fun aRadioButtonThatDoesNotSayItIsChosenWasTapped() {
        val monthly = host.add(AppTarget(8, "Monthly", "radio", frame = GuideRect(20.0, 560.0, 120.0, 44.0), tap = true, choose = true))
        monthly.choosing = {}
        val tapped = run("page_select", "ref" to "e8", "option" to "on")
        clock.advance(5_000)
        assertEquals("Tapped “Monthly”.", only(tapped).message)
        monthly.choosing = null
        val chose = run("page_select", "ref" to "e8", "option" to "on")
        clock.advance(5_000)
        assertEquals("Chose “Monthly”.", only(chose).message)
    }

    @Test fun aFieldThatWritesItsOwnWayOnItsNextFrameIsNotThePerson() {
        name.typing = { v -> clock.schedule(16) { name.t = name.t!!.copy(text = v.uppercase()) } }
        val got = run("page_fill", "ref" to "e1", "value" to "save-20 now")
        clock.advance(5_000)
        assertEquals("Typed into “Your name”.", only(got).message)
        assertEquals("SAVE-20 NOW", name.t!!.text)
    }

    @Test fun aFieldThatRefusesTheTextAMomentLaterDidNotTakeIt() {
        host.reduced = true
        name.typing = { clock.schedule(16) { name.t = name.t!!.copy(text = "") } }
        val refused = run("page_fill", "ref" to "e1", "value" to "save20")
        clock.advance(5_000)
        assertEquals("“Your name” didn't take that value.", only(refused).message)
        // The person's own words, put there as the last letter went in, are theirs.
        name.typing = { clock.schedule(16) { name.t = name.t!!.copy(text = "Mine"); engine.personTouched() } }
        val taken = run("page_fill", "ref" to "e1", "value" to "save20")
        clock.advance(5_000)
        assertEquals("taken_over", only(taken).data["reason"])
        assertEquals("Mine", name.t!!.text)
    }

    @Test fun aCodeThatSubmitsItselfWithItsLastDigitIsTyped() {
        name.typing = { v -> if (v == "4821") clock.schedule(60) { name.t = null } }
        val got = run("page_fill", "ref" to "e1", "value" to "4821")
        clock.advance(5_000)
        assertEquals("Typed into “Your name”.", only(got).message)
    }

    private class IgnoringPiece(override val id: Int, val t: AppTarget) : GuidePiece {
        override fun target(): AppTarget = t
        override fun tap() {}
        override fun setText(value: String) {}
        override fun maxLength(): Int? = null
        override fun switchTo(on: Boolean) {}
        override fun choose(option: String) {}
    }

    // ── the screen itself ──────────────────────────────────────────────────

    @Test fun theScreensListMovesByDirection() {
        val down = run("page_scroll", "direction" to "DOWN")
        clock.advance(GuideScroll.SETTLE_MS - 1)
        assertTrue(down.isEmpty())
        clock.advance(1)
        assertEquals("Scrolled down.", only(down).message)
        assertEquals(listOf("down"), host.scrolls)
        assertEquals(listOf("page_scroll"), host.asides)

        host.moves = { false }
        assertEquals("There is nothing to scroll that way on this screen.", only(run("page_scroll", "direction" to "top")).message)
        val sideways = only(run("page_scroll", "direction" to "sideways"))
        assertEquals("Scroll to an element (its ref), or up, down, to the top or to the bottom.", sideways.message)
        assertEquals(listOf("down", "top"), host.scrolls)
    }

    @Test fun aVetoedScrollSaysNoElement() {
        host.vetoWith = GuideVeto.Now { false }
        val a = only(run("page_scroll", "direction" to "down"))
        assertEquals(mapOf("reason" to "vetoed"), a.data)
        assertTrue(host.scrolls.isEmpty())
    }

    // ── the lists the marks are in ─────────────────────────────────────────

    /** Only these marks, each able to move the list it is in. */
    private fun items(vararg at: Pair<String, Double>): List<Piece> {
        host.marks.clear()
        return at.map { (name, y) -> item(name, y) }
    }

    private fun item(name: String, y: Double): Piece =
        host.add(AppTarget(host.last + 1, name, "button", frame = GuideRect(20.0, y, 350.0, 44.0), tap = true, scrolls = true))

    @Test fun theScreensMainListIsMovedAndTheMarksAreNotAsked() {
        val (shoes) = items("Shoes" to 300.0)
        shoes.goes = { it }
        val down = run("page_scroll", "direction" to "down")
        clock.advance(GuideScroll.SETTLE_MS)
        assertEquals("Scrolled down.", only(down).message)
        assertTrue(shoes.asked.isEmpty())
        // It is at its end: the list the mark is in goes on.
        host.moves = { false }
        val more = run("page_scroll", "direction" to "down")
        clock.advance(0)
        assertEquals("ok", only(more).status)
        assertEquals(1, shoes.asked.size)
    }

    @Test fun aSmallScrollViewComesAfterTheListsTheMarksAreIn() {
        val (shoes) = items("Shoes" to 300.0)
        host.listAt = GuideRect(20.0, 200.0, 350.0, 120.0)
        shoes.goes = { it }
        val up = run("page_scroll", "direction" to "up")
        clock.advance(0)
        assertEquals("Scrolled up.", only(up).message)
        assertEquals(-844 * 0.6, shoes.asked.single(), 0.01)
        assertTrue(host.scrolls.isEmpty())
        shoes.goes = { 0.0 }
        val again = run("page_scroll", "direction" to "up")
        clock.advance(GuideScroll.SETTLE_MS)
        assertEquals("ok", only(again).status)
        assertEquals(listOf("up"), host.scrolls)
    }

    @Test fun aMarkInNoListGoesNowhereAndTheNextIsAsked() {
        host.listAt = null
        val (back, shoes, pay) = items("Back" to 50.0, "Shoes" to 300.0, "Pay" to 780.0)
        val order = ArrayList<String>()
        var top = 0.0
        back.goes = { order.add("Back"); 0.0 }
        pay.goes = { order.add("Pay"); 0.0 }
        // 300 dp of list are left below.
        shoes.goes = { d -> order.add("Shoes"); minOf(d, 300 - top).also { top += it } }
        val down = run("page_scroll", "direction" to "down")
        clock.advance(0)
        assertEquals("Scrolled down.", only(down).message)
        assertEquals(300.0, top, 0.0)
        // The lowest first; then again for what is left, until none of them goes anywhere.
        assertEquals(listOf("Pay", "Shoes", "Pay", "Shoes", "Back"), order)
        assertEquals(844 * 0.6, shoes.asked[0], 0.01)
        assertEquals(844 * 0.6 - 300, shoes.asked[1], 0.01)
        assertTrue("nothing is ringed for the screen itself", buddy.calls.isEmpty())
    }

    @Test fun toTheBottomGoesOnWithTheMarksOnTheScreenThen() {
        host.listAt = null
        val first = items("Item 1" to 600.0).single()
        val asked = ArrayList<String>()
        // Each goes until it leaves the screen, and the next comes in with it.
        fun leaves(p: Piece, n: Int) {
            p.goes = { d ->
                asked.add("Item $n")
                if (n == 6) 0.0 else {
                    host.marks.remove(p)
                    leaves(item("Item ${n + 1}", 600.0), n + 1)
                    minOf(d, 700.0)
                }
            }
        }
        leaves(first, 1)
        val bottom = run("page_scroll", "direction" to "bottom")
        clock.advance(0)
        assertEquals("Scrolled to the bottom.", only(bottom).message)
        assertEquals((1..6).map { "Item $it" }, asked)
        // A list that never ends is left after twenty.
        val endless = items("Video" to 600.0).single()
        endless.goes = { 40.0 }
        val on = run("page_scroll", "direction" to "bottom")
        clock.advance(0)
        assertEquals("ok", only(on).status)
        assertEquals(AppGuide.SCROLL_ASKS, endless.asked.size)
    }

    @Test fun aMarkThatNeverAnswersHoldsNothingUp() {
        host.listAt = null
        val shoes = items("Shoes" to 300.0).single()
        shoes.goes = { null }
        val down = run("page_scroll", "direction" to "down")
        clock.advance(AppGuide.SCROLL_MS - 1)
        assertTrue(down.isEmpty())
        clock.advance(1)
        assertEquals("There is nothing to scroll that way on this screen.", only(down).message)
        shoes.goes = { throw IllegalStateException("no") }
        val broken = run("page_scroll", "direction" to "down")
        clock.advance(0)
        assertEquals("refused", only(broken).status)
    }

    @Test fun aTouchOfThePersonsOwnEndsTheScroll() {
        host.listAt = null
        val shoes = items("Shoes" to 300.0).single()
        shoes.goes = { engine.personTouched(); 100.0 }
        val down = run("page_scroll", "direction" to "down")
        clock.advance(0)
        assertEquals("it did go 100", "ok", only(down).status)
        assertEquals(1, shoes.asked.size)
    }

    // ── other screens ──────────────────────────────────────────────────────

    @Test fun aScreenIsOpenedOnlyThroughTheAppsRouter() {
        assertEquals("This app doesn't let the guide open screens.", only(run("page_navigate", "to" to "/orders")).message)
        val opened = ArrayList<String>()
        host.routeWith = { to -> opened.add(to); to == "/settings" }
        val settings = run("page_navigate", "to" to "Settings")
        clock.advance(AppGuide.SCREEN_STILL_MS)
        assertEquals("Opened “/settings”.", only(settings).message)
        assertEquals("“Profile” isn't a screen the app opens.", only(run("page_navigate", "to" to "  Profile ")).message)
        assertEquals(listOf("/settings", "Profile"), opened)
        host.routeWith = { throw IllegalStateException("no") }
        assertEquals("not_a_page", only(run("page_navigate", "to" to "/orders")).data["reason"])
        assertEquals(listOf("page_navigate", "page_navigate", "page_navigate"), host.asides)
    }

    @Test fun aVetoedNavigationSaysWhere() {
        host.routeWith = { true }
        host.vetoWith = GuideVeto.Now { a -> a.arguments["to"] != "/orders" }
        assertEquals(mapOf("to" to "/orders", "reason" to "vetoed"), only(run("page_navigate", "to" to "/orders")).data)
    }

    // ── the screen, read back ──────────────────────────────────────────────

    /** From the request to the tap itself: the ring's way, and the press. */
    private val toTheTap = 600L + 280L

    /** The tap opens another screen: the one in front goes to the back, and the next comes up [ms] after the tap. */
    private fun opens(p: Piece, ms: Long, screen: String, called: String?) {
        p.tapping = {
            clock.schedule(30) { host.coming = true }
            clock.schedule(ms) {
                host.coming = false
                host.name = screen
                host.title = called
                host.marks.clear()
                host.add(AppTarget(20, "Pay now", "button", frame = GuideRect(20.0, 700.0, 350.0, 50.0), tap = true))
            }
        }
    }

    @Test fun aTapThatOpensAScreenIsAnsweredOnceThatIsThere() {
        opens(go, 400, "payment", "Pay ₹499")
        val got = run("page_click", "ref" to "e2")
        // The next screen is seen at the first look after it came up, and has to rest from there.
        clock.advance(toTheTap + 400 + AppGuide.SCREEN_STILL_MS - 1)
        assertTrue("not before it is there, and at rest", got.isEmpty())
        clock.advance(AppGuide.SCREEN_LOOK_MS)
        val a = only(got)
        assertEquals("ok", a.status)
        assertEquals("Tapped “Continue”. The screen is now “Pay ₹499”.", a.message)
        assertEquals(mapOf("ref" to "e2", "name" to "Continue", "screen" to "payment"), a.data)
        assertEquals("the agent has the screen before the answer", listOf("the screen payment", a.message), host.sent)
    }

    @Test fun aTapThatChangesNothingIsAnsweredAMomentLaterAndNamesNoScreen() {
        val got = run("page_click", "ref" to "e2")
        clock.advance(toTheTap + AppGuide.SCREEN_STILL_MS - 1)
        assertTrue(got.isEmpty())
        clock.advance(1)
        assertEquals("Tapped “Continue”.", only(got).message)
        assertEquals("nothing new to send", listOf("Tapped “Continue”."), host.sent)
    }

    @Test fun whatATapChangedOnItsOwnScreenIsSentBeforeTheAnswer() {
        go.tapping = { clock.schedule(60) { offers.t = offers.t!!.copy(on = true) } }
        val got = run("page_click", "ref" to "e2")
        clock.advance(toTheTap + 5_000)
        assertEquals("Tapped “Continue”.", only(got).message)
        assertEquals(listOf("the screen Checkout", "Tapped “Continue”."), host.sent)
    }

    @Test fun aScreenThatNeverRestsIsAnsweredWithinASecond() {
        var n = 0
        fun tick() { summary.t = summary.t!!.copy(text = "${n++} seconds"); clock.schedule(50) { tick() } }
        go.tapping = { tick() }
        val got = run("page_click", "ref" to "e2")
        clock.advance(toTheTap + AppGuide.SCREEN_MOST_MS - 1)
        assertTrue(got.isEmpty())
        clock.advance(1)
        assertEquals("Tapped “Continue”.", only(got).message)
        // So is one that is still on its way in: a phone that left the app for another.
        go.tapping = { host.coming = true }
        val away = run("page_click", "ref" to "e2")
        clock.advance(toTheTap + AppGuide.SCREEN_MOST_MS)
        assertEquals("ok", only(away).status)
    }

    @Test fun anAppThatReportsNoScreenHasItsMarksReadBack() {
        host.name = null
        host.sendScreen()
        host.sent.clear()
        go.tapping = { clock.schedule(60) { offers.t = offers.t!!.copy(on = true) } }
        val got = run("page_click", "ref" to "e2")
        clock.advance(toTheTap + 60)
        assertTrue(got.isEmpty())
        clock.advance(1_000)
        assertEquals("no name to give", "Tapped “Continue”.", only(got).message)
        assertEquals(mapOf("ref" to "e2", "name" to "Continue"), got[0].data)
        assertEquals("what it changed is there first", listOf("the screen null", "Tapped “Continue”."), host.sent)
    }

    @Test fun nothingIsReadBackAfterAnythingButATapOrAnOpenedScreen() {
        val point = run("page_point", "ref" to "e1")
        clock.advance(600)
        assertEquals("Pointing at “Your name”.", only(point).message)
        val refused = run("page_click", "ref" to "e3")
        assertEquals("not a tap that ran", "refused", only(refused).status)
    }

    @Test fun theScreenThePersonMovedOnToIsNamedByAnyAnswer() {
        val got = run("page_point", "ref" to "e2")
        clock.advance(300)
        host.name = "help"
        clock.advance(300)
        assertEquals("Pointing at “Continue”. The screen is now “help”.", only(got).message)
        host.title = "Help centre"
        val refused = run("page_click", "ref" to "e99")
        assertEquals("one that was there when it was asked isn't news", "There is no “e99” on this screen.", only(refused).message)
        assertEquals(listOf("the screen help", got[0].message, "the screen help", refused[0].message), host.sent)
    }

    @Test fun theNextActionWaitsForTheScreen() {
        opens(go, 400, "payment", null)
        val first = run("page_click", "ref" to "e2")
        val second = run("page_point", "ref" to "Pay now")
        clock.advance(10_000)
        assertEquals("Tapped “Continue”. The screen is now “payment”.", only(first).message)
        // It was asked from the screen before, and finds the element on this one.
        assertEquals("Pointing at “Pay now”. The screen is now “payment”.", only(second).message)
    }

    @Test fun severalStepsReadTheScreenBackOnce() {
        opens(go, 300, "payment", "Payment")
        val got = steps(step("fill", "ref" to "e1", "value" to "Riya"), step("click", "ref" to "e2"))
        clock.advance(10_000)
        val a = only(got)
        assertEquals("Did all 2 steps. Typed into “Your name”. Tapped “Continue”. The screen is now “Payment”.", a.message)
        assertEquals(listOf("the screen payment", a.message), host.sent)
    }

    @Test fun goingOffWhileTheScreenIsReadBackAnswersWhatWasDone() {
        opens(go, 100, "payment", "Payment")
        val got = run("page_click", "ref" to "e2")
        clock.advance(toTheTap + 110)
        assertTrue(got.isEmpty())
        engine.stop()
        assertEquals("Tapped “Continue”. The screen is now “Payment”.", only(got).message)
        clock.advance(10_000)
        assertEquals(1, got.size)
    }

    // ── what stays to be read beside a typed answer ────────────────────────

    @Test fun inATypedConversationWhatWasShownStays() {
        host.typedChat = true
        run("page_point", "ref" to "e2"); clock.advance(5_000)
        run("page_highlight", "ref" to "e2", "note" to "Free above ₹999"); clock.advance(5_000)
        run("page_read", "ref" to "e7"); clock.advance(5_000)
        run("page_click", "ref" to "e2"); clock.advance(5_000)
        run("page_fill", "ref" to "e1", "value" to "Riya"); clock.advance(5_000)
        run("page_select", "ref" to "e4", "option" to "on"); clock.advance(5_000)
        assertEquals(listOf(GuideMotion.STAY_MS, GuideMotion.STAY_MS, 0L, 0L, 0L, 0L), buddy.stayed.map { it.stayMs })
        assertEquals("each its own time first", listOf(1_600L, AppGuide.highlightMs("Free above ₹999"), 1_600L, 1_600L, 1_600L, 1_600L), buddy.stayed.map { it.ms })
        // On a call the agent's voice goes with it: nothing stays.
        host.typedChat = false
        buddy.stayed.clear()
        run("page_point", "ref" to "e2"); clock.advance(5_000)
        run("page_highlight", "ref" to "e2"); clock.advance(5_000)
        assertEquals(listOf(0L, 0L), buddy.stayed.map { it.stayMs })
    }

    // ── one at a time, and the guide going off ─────────────────────────────

    @Test fun actionsAreAnsweredOneAtATimeInOrder() {
        val first = run("page_click", "ref" to "e2")
        val second = run("page_point", "ref" to "e1")
        clock.advance(100)
        assertEquals(listOf("show e2 tap"), buddy.calls)
        clock.advance(900)
        assertEquals(1, first.size)
        assertTrue(second.isEmpty())
        clock.advance(1_000)
        assertEquals(1, second.size)
        assertEquals(listOf("show e2 tap", "press e2", "show e1 point"), buddy.calls)
    }

    @Test fun goingOffAnswersWhatIsUnderWayAndWaitingAndNothingMore() {
        val first = run("page_click", "ref" to "e2")
        val second = run("page_fill", "ref" to "e1", "value" to "Riya")
        clock.advance(300)
        engine.stop()
        assertEquals(AppGuide.offAnswer(), only(first))
        assertEquals(AppGuide.offAnswer(), only(second))
        clock.advance(10_000)
        assertEquals(1, first.size)
        assertEquals(0, go.taps)
        assertTrue(name.typed.isEmpty())
        assertFalse(engine.active)
    }

    // ── several steps ──────────────────────────────────────────────────────

    @Test fun stepsFillAFormInOrder() {
        val got = steps(step("fill", "ref" to "e1", "value" to "Riya"), step("select", "ref" to "e4", "option" to "on"), step("click", "ref" to "e2"))
        clock.advance(10_000)
        val a = only(got)
        assertEquals("ok", a.status)
        assertEquals(3, a.data["done"])
        assertEquals(3, a.data["of"])
        assertEquals("Did all 3 steps. Typed into “Your name”. Turned “Email me offers” on. Tapped “Continue”.", a.message)
        assertEquals("Riya", name.t!!.text)
        assertEquals(true, offers.switched)
        assertEquals(1, go.taps)
        assertEquals("one answer, one hold of the chat", 1, host.acted)
    }

    @Test fun aStepThatMayOpenAnotherScreenLetsTheRestWait() {
        val got = steps(step("click", "ref" to "e6"), step("click", "ref" to "e2"))
        clock.advance(10_000)
        val a = only(got)
        assertEquals("ok", a.status)
        assertEquals(listOf(2), a.data["left"])
        assertTrue(a.message, a.message.contains("Step 1 may open another screen"))
        assertEquals(1, settings.taps)
        assertEquals(0, go.taps)
    }

    @Test fun aStepThatWouldNotFitTheTimeIsLeft() {
        buddy.showMs = 1_500
        val got = steps(step("click", "ref" to "e2"), step("click", "ref" to "e2"), step("click", "ref" to "e2"))
        clock.advance(10_000)
        val a = only(got)
        assertEquals("ok", a.status)
        assertEquals(listOf(3), a.data["left"])
        assertTrue(a.message, a.message.startsWith("Did steps 1–2 of 3:"))
        assertEquals(2, go.taps)
    }

    @Test fun aTouchDuringAStepEndsTheStepsThere() {
        val got = steps(step("fill", "ref" to "e1", "value" to "Riya Sen"), step("click", "ref" to "e2"))
        clock.advance(600 + 280 + 45)
        engine.personTouched()
        val a = only(got)
        assertEquals("refused", a.status)
        assertEquals("taken_over", a.data["reason"])
        assertEquals(0, a.data["done"])
        assertEquals(listOf(1, 2), a.data["left"])
        @Suppress("UNCHECKED_CAST")
        val lines = a.data["steps"] as List<Map<String, Any?>>
        assertEquals("the step it stopped in is said", 1, lines.size)
        assertEquals("taken_over", lines[0]["reason"])
        clock.advance(10_000)
        assertEquals(0, go.taps)
    }

    @Test fun aTouchWhilePointingEndsTheStepsBeforeTheNext() {
        val got = steps(step("point", "ref" to "e2"), step("click", "ref" to "e2"))
        clock.advance(200)
        engine.personTouched()
        clock.advance(10_000)
        val a = only(got)
        assertEquals("taken_over", a.data["reason"])
        assertEquals(1, a.data["done"])
        assertEquals(listOf(2), a.data["left"])
        assertEquals(0, go.taps)
    }

    @Test fun stepsLeaveByTheGuardAndTheStepGoingStops() {
        buddy.showMs = 60_000
        val got = steps(step("click", "ref" to "e2"), step("click", "ref" to "e2"))
        clock.advance(AppGuide.STEPS_GUARD_MS - 1)
        assertTrue(got.isEmpty())
        clock.advance(1)
        val a = only(got)
        assertEquals("error", a.status)
        assertEquals("late", a.data["reason"])
        assertEquals(listOf(2), a.data["left"])
        clock.advance(120_000)
        assertEquals("nothing happens after the answer", 0, go.taps)
        assertEquals(1, got.size)
        assertTrue(buddy.cancels >= 1)
    }

    @Test fun aRefusedStepStopsTheRest() {
        val got = steps(step("click", "ref" to "e2"), step("fill", "ref" to "e5", "value" to "4111"), step("click", "ref" to "e2"))
        clock.advance(10_000)
        val a = only(got)
        assertEquals("refused", a.status)
        assertEquals("protected", a.data["reason"])
        assertEquals(listOf(3), a.data["left"])
        assertEquals(1, go.taps)
        assertTrue(card.typed.isEmpty())
    }

    @Test fun aPlanTheGuideCannotDoDoesNothing() {
        assertEquals("Give the steps to do, in order.", only(run("page_steps", "steps" to JSONArray())).message)
        val nine = JSONArray().also { a -> repeat(9) { a.put(step("point", "ref" to "e1")) } }
        assertEquals(9, only(run("page_steps", "steps" to nine)).data["steps"])
        assertTrue(buddy.calls.isEmpty())
    }

    // ── another of the app's screens on its way in (§10.5) ─────────────────

    @Test fun aScreenIsOnItsWayInUntilItsWindowHasTheFocus() {
        val coming = ScreenComing()
        assertFalse("nothing opened", coming.look(0, focused = true))
        assertFalse("nor did anything because another window has the focus", coming.look(0, focused = false))
        // A tap opens a screen: the one before goes to the back, this one comes up, is laid out, then gets the focus.
        coming.left()
        assertTrue("none is up", coming.look(40, focused = false))
        assertTrue("the focus the last one had says nothing", coming.look(80, focused = true))
        coming.came(100)
        assertTrue("up, and not yet to be seen", coming.look(120, focused = false))
        assertFalse("there", coming.look(200, focused = true))
        assertFalse("and a dialog it opens later is no screen on its way", coming.look(240, focused = false))
        // One that never gets the focus is waited for a second, once.
        coming.left(); coming.came(1_000)
        assertTrue(coming.look(1_999, focused = false))
        assertFalse(coming.look(2_000, focused = false))
        assertFalse(coming.look(2_040, focused = false))
        // The SDK's own chat or call screen over the app: the marks under it count as they are.
        coming.left(); coming.cameOverTheApp()
        assertFalse(coming.look(3_000, focused = false))
    }

    // ── the chat steps aside (§10.4) ───────────────────────────────────────

    /** A sheet or a chat screen the guide folds: no window has the focus until the app's has it back, and its screen is there all along. */
    @Test fun theScreenUnderOurOwnChatCountsUntilTheFocusIsBackOnTheApp() {
        val chat = ChatOver()
        val no = { false }
        val yes = { true }
        assertFalse("never there", chat.look(0, over = false, focused = no))
        assertTrue("under the chat", chat.look(100, over = true, focused = no))
        assertTrue("it left just now", chat.look(110, over = false, focused = no))
        assertTrue(chat.look(400, over = false, focused = no))
        assertFalse("the app's own window has the focus, and says so itself", chat.look(420, over = false, focused = yes))
        assertFalse("from then on a window without it is behind another", chat.look(430, over = false, focused = no))
        // A slow phone gives the focus back late, or it went to somebody else's window: three seconds, no more.
        assertTrue(chat.look(1_000, over = true, focused = no))
        assertTrue(chat.look(3_999, over = false, focused = no))
        assertFalse(chat.look(4_000, over = false, focused = no))
        assertFalse(chat.look(4_010, over = false, focused = no))
        // The app had the focus back, and the tap opened a dialog of its own at once: what is under that is behind it.
        assertTrue(chat.look(5_000, over = true, focused = no))
        chat.focusIsBack()
        assertFalse(chat.look(5_100, over = false, focused = no))
    }

    /** The width at which the website's own panel covers the page (§7.1). */
    @Test fun aWindowNarrowerThan640IsAPhones() {
        for (w in listOf(320f, 411f, 600f, 639.9f)) assertTrue("$w", GuideAside.onPhone(w))
        for (w in listOf(640f, 800f, 1_280f)) assertFalse("$w", GuideAside.onPhone(w))
    }

    @Test fun theChatStepsAsideForWhatShowsAndNeverForReading() {
        // Reading shows the person nothing: whatever covers the screen stays.
        assertEquals(GuideAside.Way.NONE, GuideAside.decide("page_read", keptOpen = false, barCovers = true, appChat = true))
        // Every other action folds the bar's covering chat back to the bar…
        for (name in listOf("page_point", "page_highlight", "page_scroll", "page_click", "page_fill", "page_select", "page_navigate")) {
            assertEquals(name, GuideAside.Way.BAR, GuideAside.decide(name, keptOpen = false, barCovers = true, appChat = false))
        }
        // …unless the person brought it back during this answer: it stays until they say something new.
        assertEquals(GuideAside.Way.NONE, GuideAside.decide("page_click", keptOpen = true, barCovers = true, appChat = true))
        // The bar's chat is the one on screen: the app's hook is not asked as well.
        assertEquals(GuideAside.Way.BAR, GuideAside.decide("page_click", keptOpen = false, barCovers = true, appChat = true))
        // A chat the app shows itself hears its hook instead.
        assertEquals(GuideAside.Way.APP, GuideAside.decide("page_fill", keptOpen = false, barCovers = false, appChat = true))
        assertEquals(GuideAside.Way.NONE, GuideAside.decide("page_select", keptOpen = false, barCovers = false, appChat = false))
        assertEquals(30_000L, GuideAside.HOLD_MS)
        assertEquals("Tap to show the chat", GuideAside.BAR_WORDS)
    }
}
