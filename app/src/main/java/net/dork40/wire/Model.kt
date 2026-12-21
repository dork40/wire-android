package net.dork40.wire

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

enum class LinkState { NONE, ASKING, CONNECTING, OPEN }
enum class Att { OFFERED, INCOMING, WAITING, SENDING, RECEIVING, PAUSED, DONE, DECLINED, FAILED }

/** One attachment row (file, image or video), sent or received. */
class Attachment(
    val id: String, val name: String, val size: Long, val image: Boolean, val outgoing: Boolean,
    state: Att, uri: String? = null,
) {
    var state by mutableStateOf(state)
    var progress by mutableFloatStateOf(if (state == Att.DONE) 1f else 0f)
    var uri by mutableStateOf(uri)
    var detail by mutableStateOf("")
    val video get() = net.dork40.wire.proto.FileTransfer.isVideo(name)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("size", size).put("image", image)
        .put("out", outgoing).put("state", if (state == Att.DONE || state == Att.DECLINED) state.name else Att.FAILED.name).put("uri", uri ?: "")

    companion object {
        fun fromJson(o: JSONObject) = Attachment(o.getString("id"), o.getString("name"), o.getLong("size"), o.optBoolean("image"),
            o.optBoolean("out"), runCatching { Att.valueOf(o.getString("state")) }.getOrDefault(Att.FAILED), o.optString("uri").ifEmpty { null })
    }
}

class Msg(
    val id: String, val from: String, text: String, val time: Long, val mine: Boolean,
    val attachment: Attachment? = null, val system: Boolean = false, val replyTo: String? = null,
) {
    var text by mutableStateOf(text)
    var delivered by mutableStateOf(false)
    var read by mutableStateOf(false)
    var edited by mutableStateOf(false)
    var deleted by mutableStateOf(false)
    /** Mine, and the other side has not confirmed it yet: it is sent again on the next connection. */
    var pending by mutableStateOf(false)
    var reactions by mutableStateOf(listOf<String>())
    /** A screen-share offer waiting for the user. */
    var shareId by mutableStateOf<String?>(null)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("from", from).put("text", text).put("time", time).put("mine", mine)
        .put("system", system).put("delivered", delivered).put("read", read).put("edited", edited).put("deleted", deleted).put("pending", pending)
        .apply { attachment?.let { put("att", it.toJson()) }; replyTo?.let { put("reply_to", it) } }

    companion object {
        fun fromJson(o: JSONObject) = Msg(o.getString("id"), o.getString("from"),
            o.optString("text").let { if (o.optBoolean("system")) net.dork40.wire.proto.ShareLines.staleOnLoad(it) else it }, o.optLong("time"), o.optBoolean("mine"),
            o.optJSONObject("att")?.let { Attachment.fromJson(it) }, o.optBoolean("system"), o.optString("reply_to").ifEmpty { null }).apply {
            delivered = o.optBoolean("delivered"); read = o.optBoolean("read"); edited = o.optBoolean("edited"); deleted = o.optBoolean("deleted"); pending = o.optBoolean("pending")
        }
    }
}

class Chat(val key: String, val title: String) {
    val group get() = key.startsWith("group:")
    val messages = mutableStateListOf<Msg>()
    var link by mutableStateOf(LinkState.NONE)
    var route by mutableStateOf(net.dork40.wire.proto.Route.UNKNOWN)
    /** The path dropped but may come back (ICE "disconnected"). */
    var interrupted by mutableStateOf(false)
    var typingUntil by mutableLongStateOf(0L)
    var unread by androidx.compose.runtime.mutableIntStateOf(0)
    var lastActivity by mutableLongStateOf(0L)
    var loaded = false
}

data class Friend(val name: String, val online: Boolean, val dnd: Boolean)
data class ChatRequest(val name: String, val identity: JSONObject)
data class GroupInvite(val group: String, val from: String)
