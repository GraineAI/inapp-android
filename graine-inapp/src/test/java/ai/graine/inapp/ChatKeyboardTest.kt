package ai.graine.inapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * THE CHAT'S KEYBOARD LEAVES WITH THE CHAT. Android hides a keyboard only when
 * nothing takes the focus after the field that had it, and the screen of an app
 * drawn with Compose always takes it: a chat closed, hidden or folded away by
 * the page guide left its keyboard over half of the app. Whose keyboard it is
 * decides — an app's own field keeps its own.
 */
class ChatKeyboardTest {
    private val nobody = { false }
    private val anotherField = { true }

    @Test fun aChatBeingTypedInTakesItsKeyboardWithIt() {
        assertTrue(ChatWindowView.keyboardGoes(hadFocus = true, hasFocus = true) { fail("its own field has the focus: nobody else is asked about"); true })
    }

    @Test fun aChatTakenAwayHasLostTheFocusByThen() {
        // Android takes the focus off a view before it tells it that it has left the window.
        assertTrue(ChatWindowView.keyboardGoes(hadFocus = true, hasFocus = false, otherTypes = nobody))
    }

    @Test fun anAppsOwnFieldKeepsItsKeyboard() {
        // Typed in the chat first, in the app's own field since: beside the chat, or on the screen that took its place.
        assertFalse(ChatWindowView.keyboardGoes(hadFocus = true, hasFocus = false, otherTypes = anotherField))
    }

    @Test fun aChatNobodyTypedInTouchesNoKeyboard() {
        assertFalse(ChatWindowView.keyboardGoes(hadFocus = false, hasFocus = false) { fail("not this chat's: nothing is asked"); false })
    }

    @Test fun everyWayOffTheScreenAsks() {
        val source = listOf(File("src/main/java/ai/graine/inapp/ChatWindow.kt"), File("graine-inapp/src/main/java/ai/graine/inapp/ChatWindow.kt"))
            .first { it.exists() }.readText()
        fun body(signature: String) = source.substringAfter(signature, "").substringBefore("\n    }\n")
        assertTrue("taken off the screen", body("override fun onDetachedFromWindow() {").contains("closeKeyboard()"))
        assertTrue("hidden by the app, or folded into the bar", body("override fun onVisibilityChanged(changedView: View, visibility: Int) {").contains("closeKeyboard()"))
        assertTrue("hidden while it is typed in", body("override fun clearChildFocus(child: View?) {").contains("closeKeyboard()"))
        assertTrue("the close control", body("private fun collapse() {").contains("closeKeyboard()"))
        assertEquals("every close control goes through collapse()", 1, source.split("onCollapse?.invoke()").size - 1)
    }
}
