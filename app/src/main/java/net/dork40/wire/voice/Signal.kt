package net.dork40.wire.voice

import net.dork40.wire.proto.Identity
import org.json.JSONArray
import org.json.JSONObject

/** What two clients tell each other about a call (rust/PROTOCOL.md, "Voice signalling"). The sound itself is separate. */
sealed interface Signal {
    /** [mesh]: someone already in the call has told them about us. */
    data class Offer(val opus: Boolean = true, val mesh: Boolean = false) : Signal
    data class Accept(val opus: Boolean = true) : Signal
    data object End : Signal
    /** Everyone in the call, for those who are not connected with each other yet. */
    data class Roster(val names: List<String>) : Signal
    data class Ping(val t: Double) : Signal
    data class Pong(val t: Double) : Signal
    data class Report(val loss: Double, val jitter: Double) : Signal

    fun frame(): JSONObject = when (this) {
        is Offer -> JSONObject().put("kind", "offer").put("codecs", codecs(opus)).apply { if (mesh) put("mesh", true) }
        is Accept -> JSONObject().put("kind", "accept").put("codecs", codecs(opus))
        End -> JSONObject().put("kind", "end")
        is Roster -> JSONObject().put("kind", "roster").put("names", JSONArray(names))
        is Ping -> JSONObject().put("kind", "ping").put("t", t)
        is Pong -> JSONObject().put("kind", "pong").put("t", t)
        is Report -> JSONObject().put("kind", "report").put("loss", loss).put("jitter", jitter)
    }

    companion object {
        private fun codecs(opus: Boolean) = JSONArray().apply { if (opus) put("opus") }
        private fun JSONObject.number(name: String) = (opt(name) as? Number)?.toDouble()?.takeIf { it.isFinite() }
        private fun JSONObject.opus() = optJSONArray("codecs")?.let { a -> (0 until minOf(a.length(), 16)).any { a.opt(it) == "opus" } } ?: false

        /** Null for anything unknown or senseless. */
        fun read(f: JSONObject): Signal? = when (f.opt("kind")) {
            "offer" -> Offer(f.opus(), f.opt("mesh") == true)
            "accept" -> Accept(f.opus())
            "end" -> End
            "roster" -> f.optJSONArray("names")?.let { a ->
                Roster((0 until minOf(a.length(), 16)).mapNotNull { a.opt(it) as? String }.filter { Identity.validName(it) }.map { it.lowercase() }) }
            "ping" -> f.number("t")?.let { Ping(it) }
            "pong" -> f.number("t")?.let { Pong(it) }
            "report" -> Report(f.number("loss")?.coerceIn(0.0, 100.0) ?: 0.0, f.number("jitter")?.coerceIn(0.0, 1000.0) ?: 0.0)
            else -> null
        }
    }
}
