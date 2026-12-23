package ai.graine.inapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

/** WHAT THE DEBUG LOG SHOWS, against sdk/contract/debug-log.json: every case, the same on every SDK. */
class DebugLineContractTest {
    private val contract: JSONObject by lazy {
        val name = "debug-log.json"
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "sdk/contract/$name").exists() && !File(dir, "contract/$name").exists()) dir = dir.parentFile
        val f = listOf(File(dir, "sdk/contract/$name"), File(dir, "contract/$name")).firstOrNull { it.exists() }
            ?: error("sdk/contract/$name missing — this contract is never skipped")
        JSONObject(f.readText())
    }

    private fun words(a: JSONArray): List<String> = (0 until a.length()).map { a.getString(it) }

    @Test
    fun `the rule is the shared one`() {
        assertEquals(words(contract.getJSONArray("shown")).toSet(), DebugLine.SHOWN)
        assertEquals(words(contract.getJSONArray("ownMessages")).toSet(), DebugLine.OWN_MESSAGES)
        assertEquals(words(contract.getJSONArray("consoleMarkers")), DebugLine.CONSOLE_MARKERS)
        val objects = contract.getJSONObject("objects")
        assertEquals(objects.keys().asSequence().associateWith { words(objects.getJSONArray(it)).toSet() }, DebugLine.OBJECTS)
    }

    @Test
    fun `every message shows what the contract says`() {
        val cases = contract.getJSONArray("messages")
        assertEquals(19, cases.length())
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val raw = c.getString("raw")
            val m = if (raw.startsWith("{")) JSONObject(raw) else null
            val want = if (m == null) c.getString("line") else "${m.getString("type")} ${c.getString("line")}".trim()
            assertEquals(c.getString("name"), want, DebugLine.of(raw))
            if (m != null) assertEquals(c.getString("name"), c.getString("line"), DebugLine.fields(m))
        }
    }

    @Test
    fun `a console line that carries speech keeps its marker only`() {
        val cases = contract.getJSONArray("console")
        assertEquals(5, cases.length())
        for (i in 0 until cases.length()) cases.getJSONObject(i).let { assertEquals(it.getString("shown"), DebugLine.console(it.getString("line"))) }
    }

    @Test
    fun `no log line in the SDK writes a message as it came`() {
        val voice = File("src/main/java/ai/graine/inapp/GraineVoice.kt").readText()
        val raw = voice.lines().filter { "Log.d(" in it && ("json?.take" in it || "json.take" in it || "m.toString()" in it) }
        assertEquals(emptyList<String>(), raw)
        assertFalse("d.data.slice" in SocketTrace.JS)
    }
}
