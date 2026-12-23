package net.dork40.wire.proto

import org.json.JSONObject

/** This app has no voice calls yet. Say so to the caller, who would otherwise wait for an answer. */
object VoiceCalls {
    fun answer(frame: JSONObject): JSONObject? = if (frame.optString("kind") == "offer") JSONObject().put("kind", "end") else null
}
