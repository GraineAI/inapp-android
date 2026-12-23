package ai.graine.inapp

import org.json.JSONArray
import org.json.JSONObject

/**
 * WHAT THE DEBUG LOG SHOWS OF A MESSAGE — enough to see what happened, never
 * what was said and never a value. A log is copied into tickets and mails, so
 * the words of a conversation and an app's own data have no place in it.
 *
 * One rule for every SDK: sdk/contract/debug-log.json describes it and holds
 * the cases each SDK runs.
 */
internal object DebugLine {
    val SHOWN = setOf("action_id", "active", "code", "connected", "connecting", "continued", "event", "kept", "live", "memory", "mode", "muted", "ok", "online", "purpose", "reason", "requested", "role", "stage", "state", "status", "transport", "version", "widget_id")
    val OBJECTS = mapOf(
        "action" to setOf("action_id", "name"),
        "error" to setOf("code", "reason", "status"),
        "event" to setOf("name"),
        "sample" to setOf("quality"),
        "widget" to setOf("component", "kind", "widget_id"),
    )
    val OWN_MESSAGES = setOf("error", "graine:transport")
    val CONSOLE_MARKERS = listOf("[YOU interim] ", "[YOU final] ", "[AGENT] ", "[transcript]\n")

    /** A message as it arrived: its type and its fields. */
    fun of(raw: String?): String {
        val o = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return text(raw.orEmpty())
        return "${o.optString("type")} ${fields(o)}".trim()
    }

    /** A message's fields, without its type. */
    fun fields(m: JSONObject): String {
        val own = m.optString("type") in OWN_MESSAGES
        return names(m).filter { it != "type" }.joinToString(" ") { k ->
            val v = m.opt(k)
            val inside = OBJECTS[k]
            "$k=" + when {
                own && k == "message" && v is String -> v.take(200)
                inside != null && v is JSONObject -> names(v).joinToString(", ", "{", "}") { n ->
                    val w = v.opt(n)
                    "$n=${value(w, n in inside || (k == "sample" && w !is String))}"
                }
                else -> value(v, k in SHOWN)
            }
        }
    }

    /** A line of the voice engine's console: one that carries speech keeps its marker and the length. */
    fun console(line: String): String {
        for (marker in CONSOLE_MARKERS) {
            val at = line.indexOf(marker)
            if (at >= 0) return line.substring(0, at + marker.length) + text(line.substring(at + marker.length))
        }
        return line
    }

    private fun names(o: JSONObject): List<String> = o.keys().asSequence().toList().sorted()

    private fun value(v: Any?, shown: Boolean): String = when (v) {
        null, JSONObject.NULL -> "null"
        is String -> if (shown && isWord(v)) v else text(v)
        is Number -> if (shown) v.toString() else "number"
        is Boolean -> if (shown) v.toString() else "boolean"
        is JSONArray -> "list(${v.length()})"
        is JSONObject -> names(v).joinToString(", ", "{", "}")
        else -> "value"
    }

    private fun text(s: String): String = "text(${s.length})"

    private fun isWord(s: String): Boolean = s.length in 1..64 &&
        s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_.:+-" }
}
