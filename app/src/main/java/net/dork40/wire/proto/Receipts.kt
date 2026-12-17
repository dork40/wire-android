package net.dork40.wire.proto

import org.json.JSONObject

/** Receipts sent back for an incoming chat line. One 'message_read' implies delivered
 *  (desktop since c5a3a14 and this app both treat it that way), so the sender rewrites
 *  its history once per message instead of twice. Incoming 'message_delivered' is still handled. */
object Receipts {
    fun forIncoming(id: String): List<JSONObject> = listOf(JSONObject().put("kind", "message_read").put("id", id))
}
