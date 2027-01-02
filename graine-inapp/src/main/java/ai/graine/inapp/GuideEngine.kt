package ai.graine.inapp

import org.json.JSONObject

/*
 * THE GUIDE'S ACTIONS IN AN APP, AND THE ONE PATH THAT RUNS THEM (contract
 * page-guide/1 §10.5–10.7). Every request is checked in the shared order
 * (AppGuide.refusalFor), put to the app's veto, then shown and done, one at a
 * time, and always answered. The marks, what is drawn (GuideBuddy), the
 * clock and the app's hooks are handed in, so the rules are proven on the JVM
 * with fakes (GuideEngineTest): a refusal moves nothing, the veto answers
 * within two seconds or refuses, the person's own touch stops an act before it
 * happens, and several steps keep to their time. After a tap or an opened
 * screen the screen is read back, and it goes to the agent before the answer:
 * the agent hears what the tap did, not only that it tapped.
 */

/** How showing or doing something ended: done, stopped by the person's own touch, or its element left the screen. */
internal enum class GuideOutcome { DONE, TAKEN, GONE }

/** One marked element, as the engine uses it: what it is now, and the app's handlers for it. Main thread. */
internal interface GuidePiece {
    val id: Int
    /** What it is and shows now; null once it has left the screen. */
    fun target(): AppTarget?
    fun tap()
    fun setText(value: String)
    /** The most characters its field takes, when it says. */
    fun maxLength(): Int?
    fun switchTo(on: Boolean)
    fun choose(option: String)
    /** Moves the list it is in by so many dp (down is more than 0): [done] with how far it went, once it is still. */
    fun scrollBy(distance: Double, done: (Double) -> Unit) = done(0.0)
}

/** What the person sees of the guide. Every call ends once, through its `then`, unless [cancel] came first. Main thread. */
internal interface GuideBuddy {
    /** Brings [piece] into view, rings it and says beside it what the guide is [doing] ("tap", "type", "choose", "read"; null: pointing). */
    fun show(piece: GuidePiece, doing: String?, then: (GuideOutcome) -> Unit)
    /** The tap, as it shows: a spot spreads in [piece]. */
    fun press(piece: GuidePiece, then: (GuideOutcome) -> Unit)
    /** Types into [piece] a tick at a time: [each] is handed what the field holds after each tick. */
    fun type(piece: GuidePiece, steps: List<String>, each: (String) -> Unit, then: (GuideOutcome) -> Unit)
    /** A ring around [piece], once it is in view, with a few words of the guide's own beside it ("" for none), for as long as [shows] says; ends as the ring starts. */
    fun highlight(piece: GuidePiece, note: String, shows: GuideShows, then: (GuideOutcome) -> Unit)
    /** [piece] brought into view by its scroll view; ends once it is still. */
    fun bringIntoView(piece: GuidePiece, then: (GuideOutcome) -> Unit)
    /** After what it showed: it stays as long as [shows] says, then fades. */
    fun rest(shows: GuideShows)
    /** Nothing it was about to show or do happens, and none of its calls ends: what says so goes at once. */
    fun cancel()
}

/** The app's veto (§10.7), as the app set it. */
internal sealed class GuideVeto {
    class Now(val ask: (GraineGuideAction) -> Boolean) : GuideVeto()
    class Later(val ask: (GraineGuideAction, (Boolean) -> Unit) -> Unit) : GuideVeto()
}

/** Everything the engine reads and moves outside itself. Main thread. */
internal interface GuideHost {
    /** The guide as the session turned it on; null while it is off. */
    val session: AppGuideSession?
    val buddy: GuideBuddy
    /** Every mark there is now. */
    fun pieces(): List<GuidePiece>
    /** The highest id handed out so far. */
    fun lastId(): Int
    /** The screen, in the frames' dp. */
    fun screen(): GuideRect
    /** The screen the app reported (setScreen); null before it reports one. */
    fun screenNow(): AppScreenName?
    /** What the agent would see of the screen now — what the app reported of it, and the marks on it — as text. */
    fun sees(): String
    /** Another of the app's screens is on its way in. */
    fun arriving(): Boolean
    /** The screen goes to the agent now, when it hasn't been sent it as it is. */
    fun sendScreen()
    /** The conversation is typed, not a call: no voice goes with what the guide shows. */
    fun typed(): Boolean
    /** How far down the screen's main list is scrolled (0–100), when there is one. */
    fun scrolled(): Double?
    fun reducedMotion(): Boolean
    fun veto(): GuideVeto?
    fun router(): ((String) -> Boolean)?
    /** The guide is about to show the person something: a chat covering the screen steps aside (§10.4). */
    fun stepAside(name: String)
    /** The screen's own scroll view, its main list, where it shows now; null without one. */
    fun list(): GuideRect?
    /** Moves that list: [done] with whether it could go that way, once it is still. */
    fun scrollList(direction: String, done: (Boolean) -> Unit)
    /** Runs [task] on the main thread after [delayMs]; returns what cancels it. */
    fun schedule(delayMs: Long, task: () -> Unit): () -> Unit
    fun now(): Long
    /** An action was answered. */
    fun acted()
}

internal class GuideEngine(private val host: GuideHost) {
    /** One action asked for: the app's screen as it found it, and when it came. */
    private class Request(val name: String, val args: JSONObject, val was: AppScreenName?, val at: Long, val answer: (AppAnswer) -> Unit) {
        /** What came of it, while the screen is read back. */
        var done: AppAnswer? = null
    }

    private val queue = ArrayDeque<Request>()
    private var current: Request? = null
    /** Moves on when the guide stops: whatever was under way before is never answered by it. */
    private var generation = 0
    /** The person's own touches (not on the guide's own controls), counted. */
    private var touches = 0
    /** What ends the move under way, when one is. */
    private var pending: ((GuideOutcome) -> Unit)? = null

    /** A request is being answered. */
    val active: Boolean get() = current != null

    /** One of the guide's actions, from the agent: always answered, one at a time, in order. Main thread. */
    fun run(name: String, args: JSONObject, answer: (AppAnswer) -> Unit) {
        queue.addLast(Request(name, args, host.screenNow(), host.now(), answer))
        if (current == null) next()
    }

    /**
     * The person's own touch, anywhere but the guide's own controls: what the
     * guide was about to do — the tap, the rest of the typing, the next step —
     * does not happen, and what it shows of it goes.
     */
    fun personTouched() {
        touches++
        val p = pending ?: return
        pending = null
        host.buddy.cancel()
        p(GuideOutcome.TAKEN)
    }

    /**
     * The guide went off: what is under way stops, and it and everything
     * waiting are answered that the guide is off — but for what was done
     * already, and only its screen still looked at: that is what it did.
     */
    fun stop() {
        generation++
        val now = current
        current = null
        pending = null
        val waiting = queue.toList()
        queue.clear()
        host.buddy.cancel()
        now?.let { r -> runCatching { r.answer(r.done?.let { AppGuide.withScreen(it, r.was, host.screenNow()) } ?: AppGuide.offAnswer()) } }
        waiting.forEach { r -> runCatching { r.answer(AppGuide.offAnswer()) } }
    }

    private fun next() {
        val r = queue.removeFirstOrNull()
        if (r == null) { current = null; return }
        current = r
        val gen = generation
        var once = false
        act(r.name, r.args, { gen == generation }) { a ->
            if (once || gen != generation) return@act
            once = true
            r.done = a
            readBack(r, a, { gen == generation }) {
                // The screen first: what the agent reads next is what this left.
                host.sendScreen()
                current = null
                host.acted()
                r.answer(AppGuide.withScreen(a, r.was, host.screenNow()))
                next()
            }
        }
    }

    /**
     * After a tap, or a screen the router opened, the screen is read back as a
     * field is after typing: looked at until it is at rest, [then] at once.
     */
    private fun readBack(r: Request, a: AppAnswer, alive: () -> Boolean, then: () -> Unit) {
        val from = host.now()
        val most = if (AppGuide.readsScreenBack(r.name, a)) AppGuide.screenLookMs(from - r.at) else 0L
        if (most <= 0) return then()
        val rest = ScreenRest(most)
        fun look() {
            if (!alive()) return
            if (rest.look(host.now() - from, host.sees(), host.arriving())) then() else host.schedule(AppGuide.SCREEN_LOOK_MS) { look() }
        }
        look()
    }

    private fun act(name: String, args: JSONObject, alive: () -> Boolean, then: (AppAnswer) -> Unit) {
        val s = host.session ?: return then(AppGuide.offAnswer())
        when {
            name == "page_steps" -> steps(args, alive, then)
            name == "page_navigate" -> navigate(s, args, alive, then)
            (name == "page_scroll" || name == "page_read") && !Js.truthy(args.opt("ref")) -> wholeScreen(name, s, args, alive, then)
            name in ELEMENT_ACTIONS -> element(name, s, args, alive, then)
            else -> then(AppGuide.refused("unsupported", emptyMap(), "The guide doesn't do ${AppGuide.quote(name)}."))
        }
    }

    /** Every mark on a screen now, with what it shows. */
    private fun seen(): List<Pair<GuidePiece, AppTarget>> = host.pieces().mapNotNull { p -> p.target()?.let { p to it } }

    private fun action(name: String, ref: String?, target: String?, args: JSONObject): GraineGuideAction {
        @Suppress("UNCHECKED_CAST")
        val arguments = (Js.plain(args) as? Map<String, Any?>) ?: emptyMap()
        return GraineGuideAction(name, ref, target, host.screenNow()?.screen, arguments)
    }

    /** The app's veto: only `true` lets it go; `false`, a throw, or no answer within two seconds refuses it. */
    private fun ask(action: GraineGuideAction, alive: () -> Boolean, then: (Boolean) -> Unit) {
        val veto = host.veto() ?: return then(true)
        var answered = false
        var cancel: () -> Unit = {}
        fun once(ok: Boolean) {
            if (answered) return
            answered = true
            cancel()
            if (alive()) then(ok)
        }
        when (veto) {
            is GuideVeto.Now -> once(try { veto.ask(action) } catch (e: Throwable) { false })
            is GuideVeto.Later -> {
                cancel = host.schedule(AppGuide.VETO_MS) { once(false) }
                try {
                    // Answered from any thread: heard on the main thread, the first answer only.
                    veto.ask(action) { ok -> host.schedule(0) { once(ok) } }
                } catch (e: Throwable) {
                    host.schedule(0) { once(false) }
                }
            }
        }
    }

    /**
     * One move that a touch of the person's own stops: ended at most once — by
     * itself, or by that touch. A touch since [since] means it never starts.
     */
    private fun move(alive: () -> Boolean, since: Int, start: ((GuideOutcome) -> Unit) -> Unit, then: (GuideOutcome) -> Unit) {
        if (!alive()) return
        if (touches != since) return then(GuideOutcome.TAKEN)
        var settled = false
        lateinit var finish: (GuideOutcome) -> Unit
        finish = { o ->
            if (!settled) {
                settled = true
                if (pending === finish) pending = null
                if (alive()) then(o)
            }
        }
        pending = finish
        start(finish)
    }

    /** `page_scroll` with a direction, and `page_read` with no ref: the screen itself. The veto is asked too, about no element. */
    private fun wholeScreen(name: String, s: AppGuideSession, args: JSONObject, alive: () -> Boolean, then: (AppAnswer) -> Unit) {
        if (name == "page_scroll") {
            val d = AppGuide.scrollDirection(args.opt("direction")) ?: return then(AppGuide.scrolledAnswer(null, true))
            ask(action(name, null, null, args), alive) { ok ->
                if (!ok) return@ask then(AppGuide.vetoedAnswer(emptyMap()))
                host.stepAside(name)
                scrollScreen(d, alive) { moved -> if (alive()) then(AppGuide.scrolledAnswer(d, moved)) }
            }
            return
        }
        ask(action(name, null, null, args), alive) { ok ->
            if (!ok) return@ask then(AppGuide.vetoedAnswer(emptyMap()))
            then(AppGuide.readScreenAnswer(AppGuide.appSnapshot(host.screen(), seen().map { it.second }, s.allow, host.scrolled())))
        }
    }

    /**
     * The screen's scroll view, and the lists the marks are in: the main one
     * first ([AppGuide.listGoesFirst]), the other when that can't go this way.
     */
    private fun scrollScreen(d: String, alive: () -> Boolean, then: (Boolean) -> Unit) {
        if (AppGuide.listGoesFirst(host.list(), host.screen())) {
            host.scrollList(d) { moved -> if (moved) then(true) else scrollMarked(d, alive, then) }
        } else {
            scrollMarked(d, alive) { moved -> if (moved) then(true) else host.scrollList(d, then) }
        }
    }

    /** The lists the marks are in, moved by them ([AppGuide.scrollToGo]). A touch of the person's own ends it where it is. */
    private fun scrollMarked(d: String, alive: () -> Boolean, then: (Boolean) -> Unit) {
        if (seen().none { it.second.scrolls }) return then(false)
        val view = host.screen()
        val since = touches
        var gone = 0.0
        var moves = 0
        var ended = false
        var guard: () -> Unit = {}
        fun end() {
            if (ended) return
            ended = true
            guard()
            then(gone >= 1)
        }
        lateinit var move: () -> Unit
        fun ask(pieces: List<GuidePiece>, left: Double) {
            val piece = pieces.firstOrNull()
            if (piece == null || !alive() || touches != since) return end()
            var answered = false
            // Heard on the main thread, the first answer only.
            fun once(went: Double) = host.schedule(0) {
                if (answered || ended) return@schedule
                answered = true
                val far = if (went.isNaN() || went.isInfinite()) 0.0 else Math.abs(went)
                if (far < 1) return@schedule ask(pieces.drop(1), left)
                gone += far
                moves++
                move()
            }
            try { piece.scrollBy(left) { went -> once(went) } } catch (e: Throwable) { once(0.0) }
        }
        move = {
            val left = AppGuide.scrollToGo(d, view.height, gone)
            if (left == 0.0 || moves >= AppGuide.SCROLL_ASKS) {
                end()
            } else {
                val seen = seen()
                ask(AppGuide.scrollersFor(d, view, seen.map { it.second }).map { id -> seen.first { it.second.id == id }.first }, left)
            }
        }
        guard = host.schedule(AppGuide.SCROLL_MS) { end() }
        move()
    }

    private fun navigate(s: AppGuideSession, args: JSONObject, alive: () -> Boolean, then: (AppAnswer) -> Unit) {
        val router = host.router()
        when (val nav = AppGuide.navigateTarget(args.opt("to"), seen().map { it.second }, s.allow, router != null)) {
            is Navigation.Answer -> then(nav.answer)
            is Navigation.To -> ask(action("page_navigate", null, null, args), alive) { ok ->
                if (!ok) return@ask then(AppGuide.vetoedAnswer(mapOf("to" to nav.to)))
                host.stepAside("page_navigate")
                val opened = try { router?.invoke(nav.to) == true } catch (e: Throwable) { false }
                then(AppGuide.navigatedAnswer(nav.to, opened))
            }
        }
    }

    private fun element(name: String, s: AppGuideSession, args: JSONObject, alive: () -> Boolean, then: (AppAnswer) -> Unit) {
        val seen = seen()
        val found = AppGuide.findTarget(args.opt("ref"), seen.map { it.second }, host.lastId(), host.screen())
        val t = found.target ?: return then(AppGuide.notFoundAnswer(found))
        val piece = seen.first { it.second.id == t.id }.first
        val ref = found.ref
        AppGuide.refusalFor(name, t, s.allow, ref)?.let { return then(it) }
        // A choice that cannot be made, or is made already, is answered before anything moves.
        val choice = if (name == "page_select") AppGuide.chooseOption(t, args.opt("option"), ref) else null
        if (choice is Choice.Answer) return then(choice.answer)
        ask(action(name, ref, t.name, args), alive) { ok ->
            if (!ok) return@ask then(AppGuide.vetoedAnswer(mapOf("ref" to ref, "name" to AppGuide.cut(AppGuide.oneLine(t.name), AppGuide.ELEMENT_NAME))))
            if (name != "page_read") host.stepAside(name)
            perform(name, piece, t, ref, args, choice, alive, then)
        }
    }

    private fun perform(
        name: String, piece: GuidePiece, t: AppTarget, ref: String, args: JSONObject, choice: Choice?,
        alive: () -> Boolean, then: (AppAnswer) -> Unit,
    ) {
        val b = host.buddy
        val since = touches
        /** Answered, and what was shown rests a moment — or stays to be read beside a typed answer. */
        fun shown(a: AppAnswer) { b.rest(AppGuide.showsFor(name, "", host.typed())); then(a) }
        /** The element as it is now, while it is still on the screen and shown. */
        fun fresh(): AppTarget? = piece.target()?.takeIf { it.shown }
        /** After a move of an act: a touch stops it, a gone element is said, else it goes on. */
        fun after(o: GuideOutcome, go: (AppTarget) -> Unit) {
            when (o) {
                GuideOutcome.TAKEN -> shown(AppGuide.takenOverAnswer(t, ref))
                GuideOutcome.GONE -> shown(AppGuide.leftAnswer(t, ref))
                GuideOutcome.DONE -> fresh()?.let(go) ?: shown(AppGuide.leftAnswer(t, ref))
            }
        }
        when (name) {
            // Nothing is done to the element: the person's touch meanwhile changes nothing.
            "page_highlight" -> {
                val note = AppGuide.noteText(args.opt("note"))
                b.highlight(piece, note, AppGuide.showsFor(name, note, host.typed())) { o ->
                    if (alive()) then(if (o == GuideOutcome.GONE) AppGuide.leftAnswer(t, ref) else AppGuide.highlightedAnswer(fresh() ?: t, ref, note))
                }
            }
            "page_scroll" -> b.bringIntoView(piece) { o ->
                val now = if (o == GuideOutcome.GONE) null else fresh()
                if (alive()) then(if (now == null) AppGuide.leftAnswer(t, ref) else AppGuide.doneAnswer(name, now, ref))
            }
            "page_point" -> move(alive, since, { b.show(piece, null, it) }) { o ->
                val now = if (o == GuideOutcome.GONE) null else fresh()
                shown(if (now == null) AppGuide.leftAnswer(t, ref) else AppGuide.doneAnswer(name, now, ref))
            }
            "page_read" -> move(alive, since, { b.show(piece, "read", it) }) { o ->
                val now = if (o == GuideOutcome.GONE) null else fresh()
                shown(if (now == null) AppGuide.leftAnswer(t, ref) else AppGuide.readAnswer(now, ref))
            }
            "page_click" -> move(alive, since, { b.show(piece, "tap", it) }) { o ->
                after(o) {
                    move(alive, since, { b.press(piece, it) }) { p ->
                        after(p) { now ->
                            // Its tap action, as the app gave it; a mark that has none any more is not tapped.
                            if (!now.tap) {
                                shown(AppGuide.leftAnswer(now, ref))
                            } else {
                                runCatching { piece.tap() }
                                shown(AppGuide.doneAnswer(name, now, ref))
                            }
                        }
                    }
                }
            }
            "page_fill" -> fill(piece, t, ref, args, since, alive, ::shown)
            "page_select" -> {
                val c = choice ?: return then(AppGuide.offAnswer())
                val options = t.options ?: emptyList()
                move(alive, since, { b.show(piece, "choose", it) }) { o ->
                    after(o) {
                        move(alive, since, { b.press(piece, it) }) { p ->
                            after(p) { now ->
                                // Its setter, as the app gave it; a mark that has none any more is not changed.
                                if (!now.choose) return@after shown(AppGuide.leftAnswer(now, ref))
                                runCatching {
                                    when (c) {
                                        is Choice.Index -> piece.choose(options.getOrNull(c.index) ?: "")
                                        is Choice.OnOff -> piece.switchTo(c.on)
                                        else -> {}
                                    }
                                }
                                settled(alive) { shown(AppGuide.choseAnswer(t, ref, c, AppGuide.choiceShows(fresh(), options, c))) }
                            }
                        }
                    }
                }
            }
            else -> then(AppGuide.refused("unsupported", emptyMap(), "The guide doesn't do ${AppGuide.quote(name)}."))
        }
    }

    /**
     * Typed the way a person types, through the field's own editing: what was
     * there is replaced, then a few characters a tick. A touch of the person's
     * own, or a change they made to the field meanwhile, stops it where it is.
     */
    private fun fill(piece: GuidePiece, t: AppTarget, ref: String, args: JSONObject, since: Int, alive: () -> Boolean, shown: (AppAnswer) -> Unit) {
        val b = host.buddy
        val raw = args.opt("value")
        val value = raw as? String ?: Js.strOrEmpty(raw)
        val max = piece.maxLength()
        var want = value
        var cutTo: Int? = null
        if (max != null && max > 0 && value.length > max) {
            // Never half a character: a pair that would be split stays out whole.
            var end = max
            if (Character.isHighSurrogate(value[end - 1])) end--
            want = value.substring(0, end)
            cutTo = max
        }
        val ticks = AppGuide.typingSteps(want, host.reducedMotion())
        fun fresh(): AppTarget? = piece.target()?.takeIf { it.shown }
        /** False when the move ended the fill: taken over, or gone. */
        fun goesOn(o: GuideOutcome): Boolean = when {
            o == GuideOutcome.TAKEN -> { shown(AppGuide.takenOverAnswer(t, ref)); false }
            o == GuideOutcome.GONE || fresh() == null -> { shown(AppGuide.leftAnswer(t, ref)); false }
            else -> true
        }
        move(alive, since, { b.show(piece, "type", it) }) { o ->
            if (!goesOn(o)) return@move
            move(alive, since, { b.press(piece, it) }) { p ->
                if (!goesOn(p)) return@move
                var held: String? = null
                move(alive, since, { done ->
                    b.type(piece, ticks, { v ->
                        if (!alive() || pending == null) return@type
                        val before = piece.target()?.text
                        val mine = held
                        // Still the guide's text, however the app writes it: anything else is the person's own.
                        if (mine != null && before != null && !AppGuide.typedTakes(mine, before)) {
                            personTouched()
                        } else {
                            runCatching { piece.setText(v) }
                            held = piece.target()?.text
                        }
                    }, done)
                }) { q ->
                    when (q) {
                        GuideOutcome.TAKEN -> shown(AppGuide.takenOverAnswer(t, ref))
                        GuideOutcome.GONE -> shown(AppGuide.leftAnswer(t, ref))
                        GuideOutcome.DONE -> settled(alive) {
                            // One that left the screen with the last letter (a code that submits itself) took it.
                            val got = fresh()?.text ?: want
                            shown(if (touches != since && !AppGuide.typedTakes(want, got)) AppGuide.takenOverAnswer(t, ref) else AppGuide.typedAnswer(t, ref, want, got, cutTo))
                        }
                    }
                }
            }
        }
    }

    /** What was changed is read back a moment later: an app shows it on its next frame, or puts it back. */
    private fun settled(alive: () -> Boolean, then: () -> Unit) {
        host.schedule(GuideMotion.SETTLE_MS) { if (alive()) then() }
    }

    /**
     * page_steps (§10.6): several actions, in order, in one answer — each
     * checked and done as its own action is. It stops at the first step not
     * done; after a step that may open another screen; when the person takes
     * over; and before a step that could not finish in the answer's time. The
     * answer leaves by the guard at the latest, and the step still going stops
     * there.
     */
    private fun steps(args: JSONObject, outer: () -> Boolean, then: (AppAnswer) -> Unit) {
        val plan = AppGuide.planSteps(args.opt("steps"))
        if (plan is StepsPlan.Answer) return then(plan.answer)
        plan as StepsPlan.Steps
        val n = plan.kinds.size
        val started = host.now()
        val since = touches
        val done = ArrayList<StepLine>()
        var finished = false
        var over = 0L
        var guard: () -> Unit = {}
        val alive = { !finished && outer() }
        fun finish(why: String?, at: Int, r: AppAnswer?) {
            if (finished) return
            finished = true
            guard()
            if (why == "late") {
                // The step still going stops where it is.
                pending = null
                host.buddy.cancel()
            }
            if (outer()) then(AppGuide.stepsAnswer(n, done, why, at, r))
        }
        guard = host.schedule(AppGuide.STEPS_GUARD_MS) { finish("late", done.size, null) }
        fun step(k: Int) {
            if (finished) return
            if (k >= n) return finish(null, n, null)
            if (touches != since) return finish("taken", k, null)
            val kind = plan.kinds[k]
            val a = plan.steps[k]
            val at = host.now()
            val (cost, target) = costOf(kind, a)
            if (!AppGuide.stepFits(k, at - started, cost, over)) return finish("time", k, null)
            act("page_$kind", a, alive) { r ->
                if (finished) return@act
                over = maxOf(over, host.now() - at - cost)
                done.add(AppGuide.stepLine(k, kind, r))
                if (r.status == "refused" && r.data["reason"] == "taken_over") return@act finish("taken", k, r)
                if (r.status != "ok") return@act finish("stopped", k, r)
                if (AppGuide.stepMayLeave(kind, target)) return@act finish(if (k + 1 < n) "left" else null, k + 1, null)
                step(k + 1)
            }
        }
        step(0)
    }

    /** A step's most time (AppGuide.stepCostMs), and the element it names. */
    private fun costOf(kind: String, a: JSONObject): Pair<Long, AppTarget?> {
        if (kind == "navigate") return AppGuide.stepCostMs(kind, 0, false) to null
        val view = host.screen()
        val seen = seen()
        val t = if (Js.truthy(a.opt("ref"))) AppGuide.findTarget(a.opt("ref"), seen.map { it.second }, host.lastId(), view).target else null
        val f = t?.frame
        val offscreen = f != null && !(f.x < view.x + view.width && view.x < f.x + f.width && f.y < view.y + view.height && view.y < f.y + f.height)
        return AppGuide.stepCostMs(kind, GuideMotion.REACH_MS, offscreen) to t
    }

    companion object {
        val ELEMENT_ACTIONS = setOf("page_point", "page_highlight", "page_scroll", "page_read", "page_click", "page_fill", "page_select")
    }
}

/**
 * THE CHAT STEPS ASIDE (§10.4): before the guide shows the person something
 * — every action but `page_read`, once it is allowed — a chat that covers the
 * screen folds away, unless the person brought it back during this answer.
 */
internal object GuideAside {
    /** Nothing steps aside; the bar's chat folds back to the bar; the app's own chat hears `GraineGuide.onStepAside`. */
    enum class Way { NONE, BAR, APP }

    /** What the bar says while its chat is folded away: one tap brings it back. */
    const val BAR_WORDS = "Tap to show the chat"

    /** How long the conversation stays connected after the guide's last action, past its usual close delay. */
    const val HOLD_MS = 30_000L

    /** As long as a chat takes to fold away. */
    const val FOLDS_MS = 600L

    /** The bar comes down with the chat's keyboard within this: a sheet and a full screen go first. */
    const val COMES_DOWN_MS = 1_500L

    /** A phone, for this: a window narrower than 640, as on the website (§7.1). */
    fun onPhone(widthDp: Float): Boolean = widthDp < 640f

    /**
     * Before [action] shows the person something (it was allowed, and the
     * veto said yes). [keptOpen]: the person brought the bar's chat back
     * during this answer; [barCovers]: a bar's chat covers the app (the full
     * screen it opened, or on a phone its sheet or its window); [appChat]: a
     * chat the app shows itself is up, its hook is set and not yet called for
     * this answer.
     */
    fun decide(action: String, keptOpen: Boolean, barCovers: Boolean, appChat: Boolean): Way = when {
        action == "page_read" -> Way.NONE
        barCovers -> if (keptOpen) Way.NONE else Way.BAR
        appChat -> Way.APP
        else -> Way.NONE
    }
}
