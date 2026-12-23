package ai.graine.inapp

import android.app.Application
import android.view.View
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.Executor

/**
 * WHAT AN APP MARKS, AND THE GUIDE ON A REAL AGENT (contract page-guide/1
 * §10.1–10.3): marks keep their refs and never hand one out again; a mark's
 * role follows from what it has; card and password fields are protected
 * whatever the mark says; a view kept private is never seen. On an agent: with
 * the dashboard's `appGuide` the guide's actions are registered over the app's
 * of the same names and the snapshot rides the context frame as `page`; with
 * no `appGuide`, an unknown version, or a build that keeps it off, nothing of
 * the guide is there at all.
 */
class GraineGuideTest {
    /** Where marks are, and what is in front: decided by the test. */
    private class Space : GuideSpace {
        val frames = HashMap<Int, GuideRect>()
        var front = true
        override fun attached(view: View): Boolean = true
        override fun frameOf(entry: GuideEntry): GuideRect? = frames[entry.id] ?: GuideRect(20.0, 100.0 * entry.id, 300.0, 44.0)
        override fun inFront(entry: GuideEntry): Boolean = front
        override fun isPrivate(entry: GuideEntry): Boolean = GuideMarks.isPrivateView(entry.view)
        /** Marks whose view is a password or card field; marks standing over such a field. */
        val passwordViews = HashSet<Int>()
        val overPrivate = HashSet<Int>()
        override fun viewProtected(entry: GuideEntry): Boolean = entry.id in passwordViews
        override fun maxLength(entry: GuideEntry): Int? = null
        override fun privateUnder(entry: GuideEntry): Boolean = entry.id in overPrivate
        var density = 1.0
        override fun density(entry: GuideEntry): Double = density
    }

    private val space = Space()

    @Before fun fresh() {
        AppShared.reset()
        GuideMarks.reset()
        GuideMarks.space = space
    }

    @After fun done() {
        GuideMarks.reset()
        AppShared.reset()
        dir.deleteRecursively()
    }

    private fun seen(mark: GraineGuideMark): AppTarget? = GuideMarks.entries().firstOrNull { "e${it.id}" == mark.ref }?.target()

    // ── marks ──────────────────────────────────────────────────────────────

    @Test fun aRefIsKeptAndNeverHandedOutAgain() {
        val a = GraineGuide.register(GraineGuideTarget("Continue") { onTap = {} })
        val b = GraineGuide.register(GraineGuideTarget("Back") { onTap = {} })
        assertEquals("e1", a.ref)
        assertEquals("e2", b.ref)
        a.remove()
        assertNull(seen(a))
        val c = GraineGuide.register(GraineGuideTarget("Next") { onTap = {} })
        assertEquals("a removed mark's ref is never someone else's", "e3", c.ref)
        assertEquals(3, GuideMarks.lastId())
        assertEquals(listOf("Back", "Next"), GuideMarks.entries().map { it.spec.name })
        b.update(GraineGuideTarget("Go back") { onTap = {} })
        assertEquals("Go back", seen(b)!!.name)
        assertEquals("e2", b.ref)
    }

    @Test fun aRoleFollowsFromWhatTheMarkHas() {
        fun role(configure: GraineGuideTarget.Builder.() -> Unit) = GuideMarks.inferRole(GraineGuideTarget("x", configure)).wire
        assertEquals("textbox", role { text = { "" }; onText = {} })
        assertEquals("switch", role { isOn = { false }; onSwitch = {} })
        assertEquals("combobox", role { options = { listOf("A") }; onChoose = {} })
        assertEquals("link", role { route = "/orders"; onTap = {} })
        assertEquals("button", role { onTap = {} })
        assertEquals("textbox", role { text = { "typed" } })
        assertEquals("region", role { text = { "words" }; readable = true })
        assertEquals("region", role { })
        val said = GraineGuide.register(GraineGuideTarget("Plan") { role = GraineGuideRole.TAB; onTap = {} })
        assertEquals("tab", seen(said)!!.role)
    }

    @Test fun aMarkIsSeenAsItIsNow() {
        var on = false
        var words = "Riya"
        val field = GraineGuide.register(GraineGuideTarget("Your name") {
            text = { words }; onText = { words = it }; required = { true }; description = "As on your PAN card"
        })
        val offers = GraineGuide.register(GraineGuideTarget("Email me offers") { isOn = { on }; onSwitch = { on = it } })
        val t = seen(field)!!
        assertEquals("textbox", t.role)
        assertEquals("Riya", t.text)
        assertTrue(t.type)
        assertFalse(t.tap)
        assertTrue(t.required)
        assertEquals("As on your PAN card", t.description)
        assertTrue(t.shown)
        val s = seen(offers)!!
        assertEquals(false, s.on)
        assertTrue(s.choose)
        on = true
        assertEquals(true, seen(offers)!!.on)
        space.front = false
        assertFalse("behind another screen: not shown", seen(offers)!!.shown)
    }

    @Test fun whetherAMarkShowsIsAskedWithoutItsValue() {
        // Asked every frame while the guide rings it.
        var asked = 0
        var there = true
        val field = GraineGuide.register(GraineGuideTarget("Your name") { text = { asked++; "Riya" }; onText = {}; shown = { there } })
        fun shows() = GuideMarks.shows(GuideMarks.entries().first { "e${it.id}" == field.ref } as GuideEntry)
        val entry = GuideMarks.entries().first { "e${it.id}" == field.ref } as GuideEntry
        assertTrue(shows())
        there = false
        assertFalse("hidden", shows())
        there = true
        space.front = false
        assertFalse("behind another screen", shows())
        space.front = true
        assertTrue(shows())
        field.remove()
        assertFalse("gone", GuideMarks.shows(entry))
        assertEquals("its value is nobody's business here", 0, asked)
        val view = View(null)
        GraineGuide.mark(view, "Balance") { readable = true; shown = { true } }
        val balance = GuideMarks.entries().first() as GuideEntry
        assertTrue(GuideMarks.shows(balance))
        GraineGuide.keepPrivate(view)
        assertFalse("kept private", GuideMarks.shows(balance))
    }

    @Test fun aMarkMovesTheListItIsInInItsOwnPixels() {
        val asked = ArrayList<Float>()
        space.density = 3.0
        val item = GraineGuide.register(GraineGuideTarget("Shoes") { onTap = {}; scrollBy = { distance, done -> asked.add(distance); done(distance / 2) } })
        val plain = GraineGuide.register(GraineGuideTarget("Back") { onTap = {} })
        assertTrue(seen(item)!!.scrolls)
        assertFalse(seen(plain)!!.scrolls)
        val went = ArrayList<Double>()
        for (m in listOf(item, plain)) GuideMarks.entries().first { "e${it.id}" == m.ref }.scrollBy(200.0) { went.add(it) }
        assertEquals("the guide counts in dp, the app in pixels", listOf(600f), asked)
        assertEquals(listOf(100.0, 0.0), went)
        assertTrue("a builder keeps it", GuideMarks.entries().first().spec.toBuilder().build().scrollBy != null)
    }

    @Test fun cardAndPasswordFieldsAreProtectedWhateverTheMarkSays() {
        val card = GraineGuide.register(GraineGuideTarget("Card number") { text = { "4111 1111 1111 1111" }; onText = {}; readable = true })
        val t = seen(card)!!
        assertTrue(t.protected)
        assertNull("its words are never read", t.text)
        assertFalse(t.readable)
        val promo = GraineGuide.register(GraineGuideTarget("Promo code") { text = { "SAVE10" }; onText = {} })
        assertFalse(seen(promo)!!.protected)
        val marked = GraineGuide.register(GraineGuideTarget("Secret") { text = { "x" }; onText = {}; protected = true; error = { "Wrong" }; invalid = { true } })
        assertTrue(seen(marked)!!.protected)
        assertNull("not even its error", seen(marked)!!.error)
    }

    @Test fun secretWordsProtectATextboxWhateverTheMarkSays() {
        for (name in listOf("UPI PIN", "One-time password", "newPassword", "Enter OTP", "MPIN", "Passcode")) {
            val m = GraineGuide.register(GraineGuideTarget(name) { text = { "1234" }; onText = {}; protected = false; readable = true })
            val t = seen(m)!!
            assertTrue(name, t.protected)
            assertNull("$name: its words are never read", t.text)
            assertFalse(name, t.readable)
            m.remove()
        }
        // A PIN code is a postal code too, and a button that says "password" holds none.
        assertFalse(seen(GraineGuide.register(GraineGuideTarget("PIN code") { text = { "560001" }; onText = {} }))!!.protected)
        assertFalse(seen(GraineGuide.register(GraineGuideTarget("Forgot password") { onTap = {} }))!!.protected)
    }

    @Test fun aPasswordFieldIsProtectedWhateverTheMarkSays() {
        // The mark calls it a button, readable and not protected: its view is a password field all the same.
        val m = GraineGuide.register(GraineGuideTarget("Thing") {
            role = GraineGuideRole.BUTTON; text = { "hunter2" }; readable = true; protected = false; onTap = {}
        })
        val id = GuideMarks.entries().first { "e${it.id}" == m.ref }.id
        space.passwordViews.add(id)
        val t = seen(m)!!
        assertTrue(t.protected)
        assertNull(t.text)
        assertFalse(t.readable)
    }

    @Test fun aTextboxStandingOverAPasswordFieldIsProtected() {
        val box = GraineGuide.register(GraineGuideTarget("Your code") { text = { "x" }; onText = {} })
        val words = GraineGuide.register(GraineGuideTarget("Help text") { text = { "Read me" }; readable = true })
        for (m in listOf(box, words)) space.overPrivate.add(GuideMarks.entries().first { "e${it.id}" == m.ref }.id)
        assertTrue("the field it stands for is that one", seen(box)!!.protected)
        assertFalse("only a field is judged by what lies under it", seen(words)!!.protected)
    }

    @Test fun everyPasswordInputTypeAndPrivateHintIsKnown() {
        val text = android.text.InputType.TYPE_CLASS_TEXT
        val number = android.text.InputType.TYPE_CLASS_NUMBER
        for (variation in listOf(
            text or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
            text or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            text or android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            text or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            number or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )) assertTrue("input type $variation", GuideViews.passwordType(variation))
        for (other in listOf(
            text, text or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, number,
            android.text.InputType.TYPE_CLASS_PHONE, android.text.InputType.TYPE_NULL,
        )) assertFalse("input type $other", GuideViews.passwordType(other))
        for (hint in listOf(
            "password", "newPassword", "creditCardNumber", "creditCardSecurityCode", "creditCardExpirationDate",
            "creditCardExpirationMonth", "creditCardExpirationYear", "creditCardExpirationDay", "smsOTPCode", "emailOTPCode", "2faAppOTPCode",
        )) assertTrue(hint, GuideViews.privateHint(hint))
        for (hint in listOf("emailAddress", "username", "phone", "postalCode", "name", "promoCode")) assertFalse(hint, GuideViews.privateHint(hint))
    }

    @Test fun wordsAreMatchedAsTheWebsiteMatchesThem() {
        // What the website's own expressions answer (JavaScript's `/i`, `.` and `\s`), for words a phone's matching reads otherwise.
        val payment = mapOf(
            "xcard\uD83D\uDE00num" to false, "xcard\uD83Dnum" to true, "xcard\u0085num" to true, "xcard\u2028num" to false,
            "\u017Fecurity code" to false, "mm\u00A0/\u3000yy" to true,
        )
        for ((w, out) in payment) assertEquals("payment words \"$w\"", out, AppGuide.looksLikePayment(w))
        val secret = mapOf(
            "\u017Fecret pin" to false, "Pa\u017F\u017Fword" to false, "one\u00A0time pin" to true, "one\u2010time pin" to false,
            "one\uFEFFtime code" to true, "mPin" to false, "upiPin" to true, "passWord" to false, "transactionPIN" to true, "smsOTPCode" to false,
        )
        for ((w, out) in secret) assertEquals("secret words \"$w\"", out, AppGuide.looksLikeSecret(w))
    }

    @Test fun aViewKeptPrivateIsNeverSeenMarkedOrNot() {
        val view = View(null)
        val mark = GraineGuide.mark(view, "Balance") { readable = true; text = { "₹1,499" } }
        assertNotNull(seen(mark))
        GraineGuide.keepPrivate(view)
        assertNull(seen(mark))
        GraineGuide.keepPrivate(view, false)
        assertNotNull(seen(mark))
    }

    @Test fun markingAViewAgainKeepsItsRef() {
        val view = View(null)
        val first = GraineGuide.mark(view, "Continue") { onTap = {} }
        val again = GraineGuide.mark(view, "Continue now") { onTap = {} }
        assertEquals(first.ref, again.ref)
        assertEquals(1, GuideMarks.entries().size)
        assertEquals("Continue now", seen(again)!!.name)
    }

    @Test fun theAppsHooksAreHeld() {
        GraineGuide.beforeAction { true }
        assertTrue(GuideMarks.veto is GuideVeto.Now)
        GraineGuide.beforeActionDeferred { _, ok -> ok(true) }
        assertTrue(GuideMarks.veto is GuideVeto.Later)
        GraineGuide.beforeAction(null)
        assertNull(GuideMarks.veto)
        val router: (String) -> Boolean = { true }
        GraineGuide.onNavigate(router)
        assertSame(router, GuideMarks.router)
        val aside: () -> Unit = {}
        GraineGuide.onStepAside = aside
        assertSame(aside, GraineGuide.onStepAside)
    }

    // ── on an agent ────────────────────────────────────────────────────────

    private class TestApp : Application() {
        override fun getPackageName(): String = "com.acme.app"
    }

    private class TestMain(private val clock: ManualScheduler) : MainThread {
        private val pending = HashMap<Runnable, MutableList<() -> Unit>>()
        override fun post(r: Runnable): Boolean = postDelayed(r, 0)
        override fun postDelayed(r: Runnable, delayMs: Long): Boolean {
            val mine = pending.getOrPut(r) { ArrayList() }
            lateinit var cancel: () -> Unit
            cancel = clock.schedule(delayMs) { mine.remove(cancel); r.run() }
            mine += cancel
            return true
        }
        override fun removeCallbacks(r: Runnable) { pending.remove(r)?.forEach { it() } }
    }

    private class NoSocket(val listener: CallSocketListener) : CallSocket {
        override fun send(text: String): Boolean = true
        override fun close(code: Int, reason: String) {}
    }

    private val sockets = ArrayList<NoSocket>()

    private val clock = ManualScheduler()
    private val dir = java.nio.file.Files.createTempDirectory("graine-guide").toFile()

    private fun agent(appGuide: Any?, pageGuide: Boolean = true): GraineInApp {
        val session = JSONObject("""{"agentId":"agent-1","webcallAgentId":"web-1","appearance":{"title":"Asha"},"identity":{"field":"user_id"}}""")
        appGuide?.let { session.put("appGuide", it) }
        val kept = HashMap<String, String>()
        val env = AgentEnv(
            main = TestMain(clock),
            io = Executor { it.run() },
            http = HttpPost { url, _ ->
                if (url.endsWith("/api/embed/ticket")) HttpReply(200, """{"ticket":"tkt_1","wsUrl":"wss://ws.graine.ai/v1/s"}""")
                else HttpReply(200, """{"ok":true}""")
            },
            fetchSession = { _, _ -> session },
            openSocket = { _, _, listener -> NoSocket(listener).also { sockets += it } },
            scheduler = clock,
            ticketIo = { it() },
            device = DeviceStore(File(dir, "device.json")),
            sessionCache = SessionCache(slotRead = { kept[it] }, slotWrite = { slot, text -> kept[slot] = text }),
            fonts = false,
        )
        val g = GraineInApp.make(TestApp(), GraineConfig("https://www.graine.ai", "pk_guide", pageGuide = pageGuide), GraineInApp.DEFAULT) { env }
        settle()
        return g
    }

    private fun settle() = clock.advance(0)

    private val on = JSONObject("""{"version":1,"name":"Ava","color":"#0F766E","allow":{"click":true,"fill":false,"select":false,"navigate":false}}""")

    private fun offered(g: GraineInApp): List<String> {
        val a = g.currentContextFrame()?.optJSONArray("availableActions") ?: return emptyList()
        return (0 until a.length()).map { a.getString(it) }
    }

    private fun run(g: GraineInApp, name: String, args: JSONObject = JSONObject()): ActionResult? {
        var got: ActionResult? = null
        g.executeAction(name, args) { got = it }
        clock.advance(10)
        return got
    }

    /** The app's own chat is up: connected, on a socket that opened. */
    private fun chatOnline(g: GraineInApp) {
        g.chat.connect(); settle()
        sockets.last().listener.onOpen("graine.embed.v1"); settle()
        assertTrue(g.chat.connected)
    }

    @Test fun aChatTheAppShowsHearsItsHookOnceForEachAnswer() {
        val g = agent(on)
        val guide = g.guide!!
        var asked = 0
        GraineGuide.onStepAside = { asked++ }
        guide.stepAside("page_click")
        assertEquals("no conversation, nothing to step aside", 0, asked)
        chatOnline(g)
        guide.stepAside("page_read")
        assertEquals("reading shows the person nothing", 0, asked)
        guide.stepAside("page_click")
        assertEquals(1, asked)
        guide.stepAside("page_point")
        assertEquals("once for this answer: a chat they open again stays", 1, asked)
        g.chat.send("And the next one?"); settle()
        guide.stepAside("page_highlight")
        assertEquals("something new from the person: asked again", 2, asked)
        // The conversation ends; a new one starts afresh.
        guide.stepAside("page_point")
        g.chat.close(); settle()
        chatOnline(g)
        guide.stepAside("page_point")
        assertEquals(3, asked)
    }

    @Test fun withNoAppGuideNothingOfTheGuideIsThere() {
        GraineGuide.register(GraineGuideTarget("Continue") { onTap = {} })
        val g = agent(null)
        g.setScreen(GraineScreen("checkout"))
        assertNull(g.guide)
        val frame = g.currentContextFrame()!!
        assertFalse("no page", frame.getJSONObject("context").has("page"))
        assertTrue(offered(g).none { it.startsWith("page_") })
        assertTrue(g.checkActions().values.flatten().none { it.startsWith("page_") })
        assertEquals("This app build does not implement \"page_point\".", run(g, "page_point")!!.message)
    }

    @Test fun withAppGuideTheActionsAndThePageAreThere() {
        GraineGuide.register(GraineGuideTarget("Continue") { onTap = {} })
        val g = agent(on)
        val guide = g.guide!!
        assertEquals("Ava", guide.guideName)
        assertEquals(listOf("page_point", "page_highlight", "page_scroll", "page_read", "page_click", "page_steps"), offered(g))
        val page = g.currentContextFrame()!!.getJSONObject("context").getJSONObject("page")
        assertEquals(1, page.getInt("version"))
        val first = page.getJSONArray("elements").getJSONObject(0)
        assertEquals("e1", first.getString("ref"))
        assertEquals("Continue", first.getString("name"))
        assertEquals("button", first.getString("role"))
    }

    @Test fun aScreensOwnActionsComeFirstAndTheGuidesAfter() {
        val g = agent(on)
        g.registerAction("fill_pan") { ActionResult.ok() }
        g.setScreen(GraineScreen("kyc", availableActions = listOf("fill_pan", "page_point")))
        assertEquals(listOf("fill_pan", "page_point", "page_highlight", "page_scroll", "page_read", "page_click", "page_steps"), offered(g))
    }

    @Test fun anAppsOwnActionOfTheSameNameIsReplacedWhileTheGuideIsOn() {
        val g = agent(on)
        g.registerAction("page_click") { ActionResult.ok("mine") }
        val guided = run(g, "page_click", JSONObject().put("ref", "e99"))!!
        assertEquals(ActionResult.Status.REFUSED, guided.status)
        assertEquals("There is no “e99” on this screen.", guided.message)
        assertEquals("not_found", guided.data["reason"])
        // The dashboard turned it off: the app's own is back.
        g.guide!!.onSession(null)
        assertEquals("mine", run(g, "page_click")!!.message)
        assertTrue(offered(g).none { it.startsWith("page_") && it != "page_click" })
        assertFalse(g.currentContextFrame()?.getJSONObject("context")?.has("page") ?: false)
    }

    @Test fun theBuildCanKeepItOffWhateverTheDashboardSays() {
        val g = agent(on, pageGuide = false)
        g.setScreen(GraineScreen("checkout"))
        assertNull(g.guide)
        assertTrue(offered(g).none { it.startsWith("page_") })
        assertFalse(g.currentContextFrame()!!.getJSONObject("context").has("page"))
    }

    @Test fun aShapeTheAppDoesNotKnowIsOff() {
        val g = agent(JSONObject("""{"version":2,"name":"Ava","allow":{"click":true}}"""))
        g.setScreen(GraineScreen("checkout"))
        assertNull(g.guide)
        assertTrue(offered(g).none { it.startsWith("page_") })
    }

    @Test fun readingTheScreenIsAnsweredThroughTheGuide() {
        GraineGuide.register(GraineGuideTarget("Order summary") { readable = true; text = { "2 items" } })
        val g = agent(on)
        val r = run(g, "page_read")!!
        assertEquals(ActionResult.Status.OK, r.status)
        assertNotNull(r.data["text"])
    }
}
