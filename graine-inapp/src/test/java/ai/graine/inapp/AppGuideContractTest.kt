package ai.graine.inapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * THE PAGE GUIDE IN APPS (contract page-guide/1 §10; vectors
 * sdk/contract/app-guide.json, generated from the reference): the buddy's
 * motion, the text rules, the snapshot the agent sees, every answer an action
 * gives, and several steps — every case of every section, numbers within
 * 0.001, words and lists exactly. Never skipped.
 */
class AppGuideContractTest {
    private val contract: JSONObject by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "sdk/contract/app-guide.json").exists() && !File(dir, "contract/app-guide.json").exists()) dir = dir.parentFile
        val f = listOf(File(dir, "sdk/contract/app-guide.json"), File(dir, "contract/app-guide.json")).firstOrNull { it.exists() }
            ?: error("sdk/contract/app-guide.json missing — this contract is never skipped")
        JSONObject(f.readText())
    }

    private fun sec(name: String): JSONObject = contract.getJSONObject(name)

    private fun cases(section: String, name: String): List<JSONObject> {
        val list = sec(section).getJSONArray(name)
        assertTrue("$section.$name is empty", list.length() > 0)
        return (0 until list.length()).map { list.getJSONObject(it) }
    }

    // ── reading the vectors ────────────────────────────────────────────────

    private fun nul(v: Any?): Any? = if (v == JSONObject.NULL) null else v
    private fun JSONObject.str(k: String): String? = nul(opt(k)) as String?
    private fun pt(o: JSONObject) = GuidePoint(o.getDouble("x"), o.getDouble("y"))
    private fun rect(o: Any?): GuideRect? = (nul(o) as? JSONObject)?.let { GuideRect(it.getDouble("x"), it.getDouble("y"), it.getDouble("width"), it.getDouble("height")) }
    private fun size(o: JSONObject) = GuideSize(o.getDouble("width"), o.getDouble("height"))
    private fun allow(o: JSONObject) = GuideAllow(o.optBoolean("click"), o.optBoolean("fill"), o.optBoolean("select"), o.optBoolean("navigate"))
    private fun strings(a: Any?): List<String>? = (nul(a) as? JSONArray)?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }

    private val targetKeys = setOf(
        "id", "name", "role", "description", "frame", "shown", "disabled", "required", "invalid", "error", "selected", "on",
        "text", "readable", "protected", "options", "chosen", "route", "tap", "type", "choose", "scrolls",
    )

    private fun target(o: JSONObject): AppTarget {
        for (k in o.keys()) assertTrue("a target says \"$k\", which this test does not read", k in targetKeys)
        return AppTarget(
            id = o.getInt("id"),
            name = o.str("name") ?: "",
            role = o.getString("role"),
            description = o.str("description"),
            frame = rect(o.opt("frame")),
            shown = o.optBoolean("shown", true),
            disabled = o.optBoolean("disabled"),
            required = o.optBoolean("required"),
            invalid = o.optBoolean("invalid"),
            error = o.str("error"),
            selected = o.optBoolean("selected"),
            on = nul(o.opt("on")) as Boolean?,
            text = o.str("text"),
            readable = o.optBoolean("readable"),
            protected = o.optBoolean("protected"),
            options = strings(o.opt("options")),
            chosen = o.str("chosen"),
            route = o.str("route"),
            tap = o.optBoolean("tap"),
            type = o.optBoolean("type"),
            choose = o.optBoolean("choose"),
            scrolls = o.optBoolean("scrolls"),
        )
    }

    private fun targets(a: JSONArray): List<AppTarget> = (0 until a.length()).map { target(a.getJSONObject(it)) }

    private val actionTargets: List<AppTarget> by lazy { targets(sec("actions").getJSONArray("targets")) }
    private fun actionTarget(id: Int): AppTarget = actionTargets.first { it.id == id }

    @Suppress("UNCHECKED_CAST")
    private fun answer(o: Any?): AppAnswer? = (nul(o) as? JSONObject)?.let {
        AppAnswer(it.getString("status"), (Js.plain(it.getJSONObject("data")) as Map<String, Any?>), it.getString("message"))
    }

    private fun line(o: JSONObject) = StepLine(
        step = o.getInt("step"), action = o.getString("action"), status = o.getString("status"),
        ref = o.str("ref"), name = o.str("name"), to = o.str("to"), reason = o.str("reason"), message = o.str("message"),
    )

    private fun element(o: JSONObject) = AppElement(
        ref = o.getString("ref"), role = o.getString("role"), name = o.getString("name"),
        target = o.str("target"), description = o.str("description"), state = strings(o.opt("state")),
        value = o.str("value"), options = strings(o.opt("options")), href = o.str("href"), can = strings(o.opt("can")),
        error = o.str("error"),
    )

    private fun snapshot(o: JSONObject): AppSnapshot {
        val list = o.getJSONArray("elements")
        return AppSnapshot((0 until list.length()).map { element(list.getJSONObject(it)) }, nul(o.opt("omitted")) as Int?, nul(o.opt("scrolled")) as Int?)
    }

    // ── comparing: as the vectors say it, null-valued keys included ────────

    private fun json(v: Any?): Any? = when (v) {
        null -> JSONObject.NULL
        is JSONObject, is JSONArray -> v
        is AppAnswer -> JSONObject().put("status", v.status).put("data", json(v.data)).put("message", v.message)
        is AppSnapshot -> v.toJson()
        is AppElement -> v.toJson()
        is StepLine -> json(v.toMap())
        is GuidePoint -> JSONObject().put("x", v.x).put("y", v.y)
        is Map<*, *> -> JSONObject().also { o -> v.forEach { (k, x) -> o.put(k as String, json(x)) } }
        is List<*> -> JSONArray().also { a -> v.forEach { a.put(json(it)) } }
        else -> v
    }

    private fun same(where: String, want: Any?, got: Any?) {
        val w = nul(want)
        val g = nul(json(got))
        when (w) {
            null -> assertTrue("$where: wanted null, got $g", g == null)
            is JSONObject -> {
                val o = g as? JSONObject ?: return fail("$where: wanted $w, got $g")
                assertEquals("$where: keys", w.keys().asSequence().toSortedSet(), o.keys().asSequence().toSortedSet())
                for (k in w.keys()) same("$where.$k", w.opt(k), o.opt(k))
            }
            is JSONArray -> {
                val a = g as? JSONArray ?: return fail("$where: wanted $w, got $g")
                assertEquals("$where: length of $w vs $a", w.length(), a.length())
                for (i in 0 until w.length()) same("$where[$i]", w.opt(i), a.opt(i))
            }
            is Number -> {
                val n = g as? Number ?: return fail("$where: wanted $w, got $g")
                assertEquals(where, w.toDouble(), n.toDouble(), 0.001)
            }
            else -> assertEquals(where, w, g)
        }
    }

    // ── motion ─────────────────────────────────────────────────────────────

    @Test fun everyMotionNumberIsTheContracts() {
        val c = sec("motion").getJSONObject("constants")
        val names = c.keys().asSequence().toSortedSet()
        assertEquals("the same numbers, by name", names, GuideMotion.all.keys.toSortedSet())
        for (k in names) assertEquals(k, c.getDouble(k), GuideMotion.all.getValue(k), 0.001)
    }

    @Test fun theRingsWayAndATapsPlaceAreTheContracts() {
        for (c in cases("motion", "easeInOut")) assertEquals("easeInOut ${c.get("t")}", c.getDouble("out"), AppGuide.easeInOut(c.getDouble("t")), 0.001)
        for (c in cases("motion", "reaches")) {
            val at = c.getJSONArray("at")
            assertTrue("${c.getString("name")} has moments", at.length() > 0)
            for (i in 0 until at.length()) {
                val one = at.getJSONObject(i)
                val got = AppGuide.reachAt(rect(nul(c.opt("from"))), rect(c.get("to"))!!, one.getDouble("t"))
                same("${c.getString("name")} t=${one.get("t")}", one.get("out"), JSONObject().put("x", got.x).put("y", got.y).put("width", got.width).put("height", got.height))
            }
        }
        for (c in cases("motion", "tapSpots")) {
            same("a tap: ${c.getString("name")}", c.get("out"), AppGuide.tapSpot(rect(c.get("frame"))!!, size(c.getJSONObject("view"))))
        }
    }

    @Test fun whatTheTagSaysIsTheContracts() {
        for (c in cases("motion", "labels")) {
            val doing = c.str("doing")
            assertEquals("label ${c.get("element")}", c.getString("out"), AppGuide.labelText(c.getString("guide"), doing, c.str("element")))
            assertEquals("spoken ${c.get("element")}", c.getString("spoken"), AppGuide.spokenText(c.getString("guide"), doing, c.getString("element")))
        }
        for (c in cases("motion", "labelWordsMs")) {
            assertEquals("words ms: ${c.getString("words")}", c.getDouble("ms"), AppGuide.labelWordsMs(c.getString("words")).toDouble(), 0.001)
        }
    }

    @Test fun theTagsWordsShowOnAnyColour() {
        // The same rule as iOS: black words on a light colour.
        for (c in listOf(0xFFFFFFFF, 0xFFFACC15, 0xFFA3E635, 0xFF7DD3FC)) assertTrue("%08X".format(c), AppGuide.lightColor(c.toInt()))
        for (c in listOf(0xFF000000, 0xFF0F766E, 0xFF3B82F6, 0xFFDC2626, 0xFF6D28D9)) assertFalse("%08X".format(c), AppGuide.lightColor(c.toInt()))
    }

    @Test fun aNoteIsCutTimedAndPlacedAsTheContractSays() {
        for (c in cases("motion", "notes")) {
            val raw = nul(c.opt("raw"))
            val note = AppGuide.noteText(raw)
            assertEquals("note $raw", c.getString("note"), note)
            assertEquals("how long “$note” stays", c.getLong("ms"), AppGuide.highlightMs(note))
            assertEquals("spoken $raw", c.getString("spoken"), AppGuide.spokenNote("Ava", note))
        }
        for (c in cases("motion", "rings")) {
            val ring = AppGuide.ringAround(rect(c.get("frame"))!!, size(c.getJSONObject("view")), c.getDouble("out"), c.getDouble("line"))
            same("the ring: ${c.getString("name")}", c.get("ring"), JSONObject().put("x", ring.x).put("y", ring.y).put("width", ring.width).put("height", ring.height))
        }
        for (c in cases("motion", "notePlaces")) {
            val name = c.getString("name")
            val taken = c.getJSONArray("taken").let { a -> (0 until a.length()).map { rect(a.get(it))!! } }
            val got = AppGuide.notePlace(rect(c.get("frame"))!!, size(c.getJSONObject("note")), size(c.getJSONObject("view")), c.getInt("side")) { taken }
            same("a note's place: $name", c.get("out"), JSONObject().put("side", got.side).put("x", got.x).put("y", got.y))
        }
    }

    @Test fun whatWasShownStaysAsLongAsTheContractSays() {
        for (c in cases("motion", "shows")) {
            val got = AppGuide.showsFor(c.getString("name"), c.getString("note"), c.getBoolean("typed"))
            same("${c.getString("name")} “${c.getString("note")}” typed=${c.getBoolean("typed")}", c.get("out"),
                JSONObject().put("ms", got.ms).put("stayMs", got.stayMs))
        }
    }

    // ── the chat, folded away ──────────────────────────────────────────────

    @Test fun theFoldedChatsWordsAreTheContracts() {
        for (c in cases("text", "folded")) {
            val turns = c.getJSONArray("turns").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.mapIndexed { i, t ->
                for (k in t.keys()) assertTrue("a turn says \"$k\", which this test does not read", k in setOf("role", "text", "live", "restored", "channel"))
                GraineChatTurn("t$i", if (t.getString("role") == "agent") Role.AGENT else Role.CUSTOMER, t.getString("text"), java.util.Date(0),
                    live = t.optBoolean("live"), restored = t.optBoolean("restored"),
                    channel = if (t.str("channel") == "voice") GraineChatTurn.Channel.VOICE else GraineChatTurn.Channel.CHAT)
            }
            same("folded: ${c.getString("name")}", c.opt("out"), AppGuide.foldedWords(turns)?.let { JSONObject().put("text", it.text).put("live", it.live) })
        }
    }

    // ── the screen, read back ──────────────────────────────────────────────

    private fun screenName(o: Any?): AppScreenName? = (nul(o) as? JSONObject)?.let { AppScreenName(it.getString("screen"), it.str("title")) }

    @Test fun theScreenIsReadBackAsTheContractSays() {
        val c = sec("screen").getJSONObject("constants")
        val mine = mapOf(
            "lookMs" to AppGuide.SCREEN_LOOK_MS, "stillMs" to AppGuide.SCREEN_STILL_MS,
            "mostMs" to AppGuide.SCREEN_MOST_MS, "answerMs" to AppGuide.SCREEN_ANSWER_MS,
        )
        assertEquals(mine.keys, c.keys().asSequence().toSet())
        for ((k, v) in mine) assertEquals(k, c.getLong(k), v)
        assertTrue("before the conversation answers in its place that it did not finish", AppGuide.SCREEN_ANSWER_MS + 100 <= CallFrames.ACTION_ANSWER_BY_MS)
        assertTrue("the longest steps still have their screen read back", AppGuide.STEPS_GUARD_MS + AppGuide.SCREEN_STILL_MS <= AppGuide.SCREEN_ANSWER_MS)
        for (r in cases("screen", "reads")) {
            val a = answer(r.get("r"))!!
            assertEquals("${r.getString("name")} $a", r.getBoolean("out"), AppGuide.readsScreenBack(r.getString("name"), a))
        }
        for (l in cases("screen", "lookMs")) assertEquals("after ${l.getLong("since")}", l.getLong("out"), AppGuide.screenLookMs(l.getLong("since")))
        for (r in cases("screen", "rests")) {
            val rest = ScreenRest(r.optLong("most", AppGuide.SCREEN_MOST_MS))
            val looks = r.getJSONArray("looks").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            val at = looks.indexOfFirst { rest.look(it.getLong("at"), it.getString("seen"), it.getBoolean("moving")) }
            assertEquals("at rest: ${r.getString("name")}", r.getInt("out"), at)
        }
        for (s in cases("screen", "answers")) {
            same("the screen named: ${s.getString("name")}", s.get("out"), AppGuide.withScreen(answer(s.get("r"))!!, screenName(s.opt("was")), screenName(s.opt("now"))))
        }
    }

    // ── text ───────────────────────────────────────────────────────────────

    @Test fun textRulesAreTheContracts() {
        for (c in cases("text", "oneLine")) assertEquals("oneLine ${c.getString("in")}", c.getString("out"), AppGuide.oneLine(c.getString("in")))
        for (c in cases("text", "cut")) assertEquals("cut ${c.getString("s")}", c.getString("out"), AppGuide.cut(c.getString("s"), c.getInt("max")))
        for (c in cases("text", "nameKey")) assertEquals("nameKey ${c.getString("in")}", c.getString("out"), AppGuide.nameKey(c.getString("in")))
        for (c in cases("text", "typing")) {
            same("typing ${c.getString("value")} reduced=${c.getBoolean("reduced")}", c.get("out"),
                AppGuide.typingSteps(c.getString("value"), c.getBoolean("reduced")))
        }
        for (c in cases("text", "takes")) {
            assertEquals("takes ${c.getString("want")} / ${c.getString("got")}", c.getBoolean("out"), AppGuide.typedTakes(c.getString("want"), c.getString("got")))
        }
        for (c in cases("text", "onOff")) assertEquals("onOff ${c.getString("in")}", nul(c.opt("out")), AppGuide.onOffOf(c.getString("in")))
    }

    // ── the snapshot ───────────────────────────────────────────────────────

    @Test fun theSnapshotLimitsAreTheContracts() {
        assertEquals(sec("snapshot").getInt("budget"), AppGuide.SNAPSHOT_BUDGET)
        assertEquals(sec("snapshot").getInt("valueMax"), AppGuide.VALUE_MAX)
    }

    @Test fun everySnapshotIsTheContracts() {
        val form = targets(sec("snapshot").getJSONArray("form"))
        for (c in cases("snapshot", "cases")) {
            val input = c.getJSONObject("input")
            val list = if (input.opt("targets") == "form") form else targets(input.getJSONArray("targets"))
            val scrolled = (nul(input.opt("scrolled")) as Number?)?.toDouble()
            val got = AppGuide.appSnapshot(rect(input.get("view"))!!, list, allow(input.getJSONObject("allow")), scrolled)
            same("snapshot: ${c.getString("name")}", c.get("out"), got)
        }
    }

    @Test fun everyElementCostsWhatTheContractSays() {
        for (c in cases("snapshot", "costs")) {
            val e = c.getJSONObject("element")
            assertEquals("cost of ${e.getString("name")}", c.getInt("cost"), AppGuide.elementCost(element(e)))
        }
        for (c in cases("snapshot", "scrolledPercent")) {
            val got = AppGuide.scrolledPercent(c.getDouble("offsetY"), c.getDouble("contentHeight"), c.getDouble("viewHeight"))
            same("scrolled ${c.get("offsetY")} of ${c.get("contentHeight")} in ${c.get("viewHeight")}", c.opt("out"), got)
        }
    }

    // ── the actions ────────────────────────────────────────────────────────

    @Test fun theActionsRegisteredAreTheContracts() {
        for (c in cases("actions", "registered")) {
            same("registered for ${c.getJSONObject("allow")}", c.get("out"), AppGuide.appActionsFor(allow(c.getJSONObject("allow"))))
        }
    }

    @Test fun everyFindIsTheContracts() {
        val phone = GuideRect(0.0, 0.0, 390.0, 844.0)
        for (c in cases("actions", "finds")) {
            val raw = nul(c.opt("raw"))
            val f = AppGuide.findTarget(raw, actionTargets, 20, phone)
            assertEquals("find $raw: ref", c.getString("ref"), f.ref)
            assertEquals("find $raw: id", nul(c.opt("id")), f.target?.id)
            assertEquals("find $raw: why", c.str("why"), f.why)
        }
        for (c in cases("actions", "notFound")) {
            val f = c.getJSONObject("found")
            same("not found ${f.get("ref")}", c.get("out"), AppGuide.notFoundAnswer(Found(null, f.getString("ref"), f.str("why"))))
        }
    }

    @Test fun everyRefusalIsTheContracts() {
        val all = GuideAllow(click = true, fill = true, select = true, navigate = true)
        val cases = cases("actions", "refusals")
        assertEquals("every element × every action, then the ones a permission decides", 100, cases.size)
        for (c in cases) {
            val t = actionTarget(c.getInt("target"))
            val a = if (c.getString("allow") == "all") all else GuideAllow.NONE
            same("refusal e${t.id} ${c.getString("name")} (${c.getString("allow")})", c.opt("out"), AppGuide.refusalFor(c.getString("name"), t, a, "e${t.id}"))
        }
    }

    @Test fun everyReadIsTheContracts() {
        for (c in cases("actions", "reads")) {
            val t = actionTarget(c.getInt("target"))
            same("read e${t.id}", c.get("out"), AppGuide.readAnswer(t, "e${t.id}"))
        }
        for ((i, c) in cases("actions", "readScreen").withIndex()) {
            same("read the screen #$i", c.get("out"), AppGuide.readScreenAnswer(snapshot(c.getJSONObject("snapshot"))))
        }
    }

    @Test fun everyChoiceIsTheContracts() {
        for (c in cases("actions", "chooses")) {
            val t = actionTarget(c.getInt("target"))
            val option = nul(c.opt("option"))
            val want = c.getJSONObject("out")
            when (val got = AppGuide.chooseOption(t, option, "e${t.id}")) {
                is Choice.Index -> same("choose $option in e${t.id}", want, JSONObject().put("index", got.index))
                is Choice.OnOff -> same("choose $option in e${t.id}", want, JSONObject().put("on", got.on))
                is Choice.Answer -> {
                    assertTrue("choose $option in e${t.id}: wanted $want, got an answer", want.has("answer"))
                    same("choose $option in e${t.id}", want.get("answer"), got.answer)
                }
            }
        }
        for (c in cases("actions", "shows")) {
            val t = actionTarget(c.getInt("target"))
            val chosen = c.getJSONObject("chosen")
            val choice = if (chosen.has("index")) Choice.Index(chosen.getInt("index")) else Choice.OnOff(chosen.getBoolean("on"))
            val now = (nul(c.opt("now")) as JSONObject?)?.let {
                t.copy(chosen = nul(it.opt("chosen")) as String?, on = nul(it.opt("on")) as Boolean?, selected = nul(it.opt("selected")) == true)
            }
            assertEquals("shows $c", c.getBoolean("out"), AppGuide.choiceShows(now, t.options ?: emptyList(), choice))
        }
        for (c in cases("actions", "chose")) {
            val t = actionTarget(c.getInt("target"))
            val chosen = c.getJSONObject("chosen")
            val choice = if (chosen.has("index")) Choice.Index(chosen.getInt("index")) else Choice.OnOff(chosen.getBoolean("on"))
            same("chose $chosen in e${t.id} took=${c.getBoolean("took")}", c.get("out"), AppGuide.choseAnswer(t, "e${t.id}", choice, c.getBoolean("took")))
        }
    }

    @Test fun everyTypedAnswerIsTheContracts() {
        val t = actionTarget(1)
        for (c in cases("actions", "typed")) {
            val cutTo = nul(c.opt("cutTo")) as Int?
            same("typed ${c.getString("want")} / ${c.getString("got")}", c.get("out"), AppGuide.typedAnswer(t, "e1", c.getString("want"), c.getString("got"), cutTo))
        }
        for (c in cases("actions", "takenOver")) {
            val id = nul(c.opt("target")) as Int?
            same("taken over $id", c.get("out"), AppGuide.takenOverAnswer(id?.let { actionTarget(it) }, id?.let { "e$it" }))
        }
    }

    @Test fun everyNavigationIsTheContracts() {
        for (c in cases("actions", "navigate")) {
            val to = nul(c.opt("to"))
            val want = c.getJSONObject("out")
            when (val got = AppGuide.navigateTarget(to, actionTargets, allow(c.getJSONObject("allow")), c.getBoolean("router"))) {
                is Navigation.To -> same("navigate $to", want, JSONObject().put("to", got.to))
                is Navigation.Answer -> {
                    assertTrue("navigate $to: wanted $want, got an answer", want.has("answer"))
                    same("navigate $to", want.get("answer"), got.answer)
                }
            }
        }
        for (c in cases("actions", "navigated")) {
            same("navigated ${c.getString("to")}", c.get("out"), AppGuide.navigatedAnswer(c.getString("to"), c.getBoolean("took")))
        }
    }

    @Test fun doneLeftVetoedAndOffAreTheContracts() {
        for (c in cases("actions", "done")) {
            val t = actionTarget(c.getInt("target"))
            same("done ${c.getString("name")}", c.get("out"), AppGuide.doneAnswer(c.getString("name"), t, "e${t.id}"))
        }
        for (c in cases("actions", "highlighted")) {
            val t = actionTarget(c.getInt("target"))
            val note = c.getString("note")
            same("highlighted e${t.id} with “$note”", c.get("out"), AppGuide.highlightedAnswer(t, "e${t.id}", note))
        }
        for (c in cases("actions", "left")) {
            val t = actionTarget(c.getInt("target"))
            same("left e${t.id}", c.get("out"), AppGuide.leftAnswer(t, "e${t.id}"))
        }
        for (c in cases("actions", "vetoed")) {
            @Suppress("UNCHECKED_CAST")
            val data = Js.plain(c.getJSONObject("data")) as Map<String, Any?>
            same("vetoed $data", c.get("out"), AppGuide.vetoedAnswer(data))
        }
        same("off", sec("actions").get("off"), AppGuide.offAnswer())
    }

    @Test fun paymentWordsAreTheContracts() {
        for (c in cases("actions", "payment")) {
            assertEquals("payment words \"${c.getString("words")}\"", c.getBoolean("out"), AppGuide.looksLikePayment(c.getString("words")))
        }
    }

    @Test fun secretWordsAreTheContracts() {
        val all = cases("actions", "secret")
        assertTrue("secret cases", all.isNotEmpty())
        for (c in all) {
            val words = c.getString("words")
            assertEquals("secret words \"$words\"", c.getBoolean("out"), AppGuide.looksLikeSecret(words))
            assertEquals("private words \"$words\"", c.getBoolean("private"), AppGuide.looksPrivate(words))
        }
    }

    @Test fun scrollingIsTheContracts() {
        for (c in cases("actions", "scrolls")) {
            val raw = nul(c.opt("raw"))
            assertEquals("scroll direction $raw", c.str("direction"), AppGuide.scrollDirection(raw))
        }
        for (c in cases("actions", "scrolled")) {
            val d = c.str("direction")
            same("scrolled $d moved=${c.getBoolean("moved")}", c.get("out"), AppGuide.scrolledAnswer(d, c.getBoolean("moved")))
        }
    }

    // ── several steps ──────────────────────────────────────────────────────

    @Test fun theStepsTimesAreTheContracts() {
        val b = sec("steps").getJSONObject("budget")
        assertEquals(b.getLong("budgetMs"), AppGuide.STEPS_BUDGET_MS)
        assertEquals(b.getLong("guardMs"), AppGuide.STEPS_GUARD_MS)
        for (c in cases("steps", "costs")) {
            assertEquals("cost ${c.getString("kind")} offscreen=${c.getBoolean("offscreen")}", c.getLong("ms"),
                AppGuide.stepCostMs(c.getString("kind"), c.getLong("reach"), c.getBoolean("offscreen")))
        }
        for (c in cases("steps", "fits")) {
            assertEquals("fits $c", c.getBoolean("out"), AppGuide.stepFits(c.getInt("k"), c.getLong("elapsedMs"), c.getLong("costMs"), c.getLong("overMs")))
        }
    }

    @Test fun everyPlanIsTheContracts() {
        for (c in cases("steps", "plans")) {
            val want = c.getJSONObject("out")
            when (val got = AppGuide.planSteps(c.get("raw"))) {
                is StepsPlan.Steps -> {
                    assertTrue("${c.getString("name")}: wanted $want, got steps", want.has("kinds"))
                    same("${c.getString("name")}: kinds", want.get("kinds"), got.kinds)
                    same("${c.getString("name")}: steps", want.get("steps"), JSONArray().also { a -> got.steps.forEach { a.put(it) } })
                }
                is StepsPlan.Answer -> {
                    assertTrue("${c.getString("name")}: wanted $want, got an answer", want.has("answer"))
                    same(c.getString("name"), want.get("answer"), got.answer)
                }
            }
        }
    }

    @Test fun everyStepsAnswerIsTheContracts() {
        for (c in cases("steps", "answers")) {
            val done = c.getJSONArray("done").let { a -> (0 until a.length()).map { line(a.getJSONObject(it)) } }
            val got = AppGuide.stepsAnswer(c.getInt("n"), done, c.str("why"), c.getInt("at"), answer(c.opt("r")))
            same("steps: ${c.getString("name")}", c.get("out"), got)
        }
        for (c in cases("steps", "leaves")) {
            val t = (nul(c.opt("target")) as JSONObject?)?.let { target(it) }
            assertEquals("may leave: ${c.getString("kind")} ${t?.name}", c.getBoolean("out"), AppGuide.stepMayLeave(c.getString("kind"), t))
        }
    }

    @Test fun theListsTheMarksAreInAreMovedAlike() {
        val c = sec("actions").getJSONObject("scrollConstants")
        val mine = mapOf(
            "part" to AppGuide.SCROLL_PART, "screens" to AppGuide.SCROLL_SCREENS.toDouble(), "asks" to AppGuide.SCROLL_ASKS.toDouble(),
            "ms" to AppGuide.SCROLL_MS.toDouble(),
        )
        assertEquals(mine.keys, c.keys().asSequence().toSet())
        for ((k, v) in mine) assertEquals(k, c.getDouble(k), v, 0.0)
        for (o in cases("actions", "listFirst")) {
            assertEquals("${o.opt("list")}", o.getBoolean("out"), AppGuide.listGoesFirst(rect(o.opt("list")), rect(o.opt("view"))!!))
        }
        for (o in cases("actions", "scrollToGo")) {
            val d = o.getString("direction")
            val got = AppGuide.scrollToGo(d, o.getDouble("viewHeight"), o.getDouble("gone"))
            assertEquals("$d after ${o.getDouble("gone")}", o.getDouble("out"), got, 0.0011)
        }
        for (o in cases("actions", "scrollers")) {
            val d = o.getString("direction")
            val want = o.getJSONArray("out").let { a -> (0 until a.length()).map { a.getInt(it) } }
            assertEquals(d, want, AppGuide.scrollersFor(d, rect(o.opt("view"))!!, targets(o.getJSONArray("targets"))))
        }
    }

    @Test fun whatIsBehindTheBarIsScrolledClearAlike() {
        val c = sec("actions").getJSONObject("clearConstants")
        val mine = mapOf("words" to AppGuide.CLEAR_WORDS, "gap" to AppGuide.CLEAR_GAP)
        assertEquals(mine.keys, c.keys().asSequence().toSet())
        for ((k, v) in mine) assertEquals(k, c.getDouble(k), v, 0.0)
        for (o in cases("actions", "clear")) {
            val bars = o.getJSONArray("bars").let { a -> (0 until a.length()).map { rect(a.get(it))!! } }
            val got = AppGuide.clearBy(rect(o.opt("frame"))!!, rect(o.opt("list"))!!, bars)
            assertEquals("${o.opt("frame")} under ${o.opt("bars")}", o.getDouble("out"), got, 0.0011)
        }
    }

    @Test fun aChatOnWhatTheGuideShowsIsKnownAlike() {
        for (o in cases("actions", "chatCovers")) {
            val got = AppGuide.chatCovers(rect(o.opt("frame"))!!, rect(o.opt("view"))!!, rect(o.opt("chat"))!!)
            assertEquals("${o.opt("frame")} under ${o.opt("chat")}", o.getBoolean("out"), got)
        }
    }

    @Test fun aStepLineIsWhatItsAnswerSays() {
        // The lines the vectors were written with are the reference's stepLine: rebuilt here from the same answers.
        val ok = AppGuide.ok(mapOf("ref" to "e1", "name" to "Continue"), "Did Continue.")
        same("an ok line", JSONObject("""{"step":1,"action":"click","status":"ok","ref":"e1","name":"Continue","message":"Did Continue."}"""),
            AppGuide.stepLine(0, "click", ok))
        same("no answer", JSONObject("""{"step":1,"action":"click","status":"error"}"""), AppGuide.stepLine(0, "click", null))
        val taken = AppGuide.takenOverAnswer(AppTarget(2, "Email", "textbox"), "e2")
        same("taken over", JSONObject("""{"step":2,"action":"fill","status":"refused","ref":"e2","name":"Email","reason":"taken_over",
            "message":"The person took over the screen (a touch of their own) before it was done. Ask them before going on."}"""),
            AppGuide.stepLine(1, "fill", taken))
    }

    @Test fun everySectionIsRead() {
        // A section added to the vectors without a test here fails, rather than passing unread.
        val read = mapOf(
            "motion" to setOf(
                "constants", "easeInOut", "reaches", "tapSpots", "labels", "labelWordsMs", "notes", "shows", "rings", "notePlaces",
            ),
            // Beside an iPad's pointer: iOS reads these. Nothing on Android flies.
            "pointer" to setOf("constants", "normalizeDegrees", "flights", "tips", "labelOffsets"),
            "text" to setOf("oneLine", "cut", "nameKey", "typing", "takes", "onOff", "folded"),
            "snapshot" to setOf("budget", "valueMax", "form", "cases", "costs", "scrolledPercent"),
            "actions" to setOf(
                "registered", "targets", "finds", "refusals", "notFound", "reads", "readScreen", "chooses", "shows", "chose", "typed", "takenOver",
                "navigate", "done", "highlighted", "left", "vetoed", "off", "payment", "secret", "navigated", "scrolls", "scrolled",
                "scrollConstants", "listFirst", "scrollToGo", "scrollers", "clearConstants", "clear", "chatCovers",
            ),
            "screen" to setOf("constants", "reads", "lookMs", "rests", "answers"),
            "steps" to setOf("budget", "plans", "costs", "fits", "answers", "leaves"),
        )
        val top = contract.keys().asSequence().filter { it != "//" && it != "version" }.toSortedSet()
        assertEquals(read.keys.toSortedSet(), top)
        for ((s, subs) in read) assertEquals("sections of $s", subs.toSortedSet(), sec(s).keys().asSequence().toSortedSet())
        assertEquals(AppGuide.VERSION, contract.getInt("version"))
    }
}
