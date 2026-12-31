package net.dork40.wire.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import net.dork40.wire.Att
import net.dork40.wire.Attachment
import net.dork40.wire.Chat
import net.dork40.wire.LinkState
import net.dork40.wire.Msg
import net.dork40.wire.Notify
import net.dork40.wire.ShareSession
import net.dork40.wire.PhoneShare
import net.dork40.wire.Wire
import net.dork40.wire.voice.Calls

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(chat: Chat, back: () -> Unit, viewShare: () -> Unit, call: (Chat) -> Unit) {
    val ctx = LocalContext.current
    var draft by androidx.compose.runtime.saveable.rememberSaveable(chat.key) { mutableStateOf("") }
    var attachSheet by remember { mutableStateOf(false) }
    var safetySheet by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Msg?>(null) }
    var editing by remember { mutableStateOf<Msg?>(null) }
    var now by remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    val list = rememberLazyListState()
    val peer = chat.key.substringAfter(':')
    val group = if (chat.group) Wire.groups[peer] else null
    val friend = Wire.friends.firstOrNull { it.name.equals(peer, true) }

    DisposableEffect(chat.key) {
        Wire.loadMessages(chat); Wire.visibleChat = chat.key; chat.unread = 0; Notify.clear(chat)
        if (!chat.group && chat.link == LinkState.NONE) Wire.openDirect(peer)
        if (chat.group) Wire.refreshGroups()
        onDispose { Wire.visibleChat = null }
    }
    LaunchedEffect(chat.key) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    LaunchedEffect(chat.messages.size) { if (chat.messages.isNotEmpty()) list.animateScrollToItem(chat.messages.size - 1); chat.unread = 0 }

    // The keyboard or a share bar shrinks the list: keep the newest lines in view.
    LaunchedEffect(chat.key) {
        var before = 0
        androidx.compose.runtime.snapshotFlow { list.layoutInfo.viewportSize.height }.collect { h ->
            if (h in 1 until before) list.scrollBy((before - h).toFloat())
            before = h
        }
    }

    // The newest file gets its buttons when it has arrived: they must not end up under the message box.
    LaunchedEffect(chat.key) {
        androidx.compose.runtime.snapshotFlow { chat.messages.lastOrNull()?.attachment?.state }.collect {
            if (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index != chat.messages.size - 1) return@collect
            delay(50) // until they are laid out
            list.animateScrollToItem(chat.messages.size - 1)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? -> uri?.let { Wire.sendAttachment(chat, it) } }
    val project = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == android.app.Activity.RESULT_OK && data != null)
            ctx.startForegroundService(android.content.Intent(ctx, net.dork40.wire.ShareService::class.java).putExtra("grant", data).putExtra("peer", peer))
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? -> uri?.let { Wire.sendAttachment(chat, it) } }

    val sub = when {
        chat.typingUntil > now -> "typing…"
        chat.group -> group?.let { g -> val m = g.optJSONArray("members"); "${count(m?.length() ?: 0)} · each message goes to everyone directly" } ?: "Group"
        chat.link == LinkState.OPEN && chat.interrupted -> "connection interrupted, reconnecting…"
        chat.link == LinkState.OPEN -> "${chat.route.label} · end-to-end encrypted"
        chat.link == LinkState.ASKING -> "waiting for $peer to accept"
        chat.link == LinkState.CONNECTING -> "connecting peer-to-peer…"
        !Wire.online -> "you're offline"
        friend?.online == false -> "offline"
        else -> "not connected"
    }

    // Lying down with the keyboard open there is no room for the header and the Send button: the button wins.
    var cramped by remember { mutableStateOf(false) }
    val least = with(LocalDensity.current) { 200.dp.roundToPx() }
    Box(Modifier.fillMaxSize().onSizeChanged { cramped = it.height < least }) {
        Column(Modifier.fillMaxSize().imePadding()) {
            if (!cramped) Header(chat.title.ifEmpty { peer }, sub, left = { Back(back) }) {
                if (!chat.group && chat.link != LinkState.OPEN && chat.link != LinkState.ASKING && chat.link != LinkState.CONNECTING) Link("Connect") { Wire.openDirect(peer) }
                if (!Calls.view.active || (!chat.group && Calls.view.people.none { it.name.equals(peer, true) }))
                    Link("Call", Modifier.semantics { contentDescription = "Voice call with ${chat.title.ifEmpty { peer }}" }, color = C.text) { call(chat) }
                if (!chat.group) Link("Safety") { safetySheet = true }
                else Link("Leave") { Wire.leaveGroup(group?.optString("name") ?: peer); back() }
            }
            Hairline()
            Notice()
            if (!chat.group) MiniShare(peer, viewShare, Modifier.align(Alignment.End).padding(end = 10.dp, top = 6.dp))
            if (PhoneShare.state.isNotEmpty() && PhoneShare.peer.equals(peer, true)) Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text((if (PhoneShare.id != null) "Your screen · " else "") + PhoneShare.state, style = T.small, modifier = Modifier.weight(1f))
                if (PhoneShare.id != null) Btn("Stop") { PhoneShare.stop() } else Link("Dismiss") { PhoneShare.state = "" }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                if (chat.messages.isEmpty()) item {
                    Text(if (chat.group) "No messages yet. Members who are online get each message directly."
                         else "No messages yet. Messages travel directly between your devices; nothing is stored on the server.",
                        style = T.small, modifier = Modifier.padding(6.dp))
                }
                items(chat.messages, key = { it.id }) { m -> MessageRow(chat, m, { menuFor = m }, { if (ShareSession.id != it || ShareSession.track == null) ShareSession.start(it); viewShare() }) }
            }
            Composer(draft, { draft = it; Wire.typing(chat) }, editing != null, { attachSheet = true }) {
                val e = editing
                if (e != null) { Wire.editMessage(chat, e, draft.trim()); editing = null } else Wire.sendText(chat, draft)
                draft = ""
            }
        }
        Sheet(attachSheet, { attachSheet = false }) {
            SheetRow("Photo or video", if (Wire.store.webp) "Large photos are sent as WebP; change this in Settings." else "Photos are sent as they are.") {
                attachSheet = false; photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
            Hairline(Modifier.padding(horizontal = 20.dp))
            SheetRow("File", "Any type, up to 500 MB. Checked piece by piece and resumable.") { attachSheet = false; picker.launch(arrayOf("*/*")) }
            if (!chat.group && chat.link == LinkState.OPEN && PhoneShare.id == null) {
                Hairline(Modifier.padding(horizontal = 20.dp))
                SheetRow("Share screen", "$peer sees your screen live over an encrypted peer-to-peer stream.") {
                    attachSheet = false
                    project.launch(ctx.getSystemService(android.media.projection.MediaProjectionManager::class.java).createScreenCaptureIntent())
                }
            }
        }
        Sheet(safetySheet, { safetySheet = false }) {
            val sn = Wire.safety(chat)
            SheetTitle("Safety number with $peer")
            if (sn == null) Text("Connect once to see it.", style = T.small, modifier = Modifier.padding(20.dp))
            else {
                Text("Compare these digits with $peer in person or on a call. If they match, nobody is in the middle. Desktop shows the same number with /safety $peer.",
                    style = T.small, modifier = Modifier.padding(horizontal = 20.dp))
                Box(Modifier.padding(horizontal = 20.dp, vertical = 16.dp).fillMaxWidth().background(C.bg, R10).border(1.dp, C.line, R10).padding(16.dp)) {
                    // Even lines, broken between the groups of digits only.
                    FlowRow(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(18.dp), maxItemsInEachRow = 3) {
                        sn.first.split(' ').forEach { Text(it, style = T.mono.copy(fontSize = 20.sp, letterSpacing = 2.sp, lineHeight = 30.sp), maxLines = 1) }
                    }
                }
                Text("Their fingerprint", style = T.small, modifier = Modifier.padding(horizontal = 20.dp))
                Text(sn.second, style = T.mono.copy(fontSize = 12.sp, color = C.muted, lineHeight = 18.sp), modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
            Spacer(Modifier.height(8.dp))
        }
        Sheet(menuFor != null, { menuFor = null }) {
            val m = menuFor
            if (m != null) {
                if (m.text.isNotEmpty()) SheetRow("Copy text") {
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("message", m.text)); menuFor = null
                }
                if (!chat.group) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("👍", "❤️", "😂", "😮", "👀").forEach { r -> Btn(r, Modifier.weight(1f)) { Wire.react(chat, m, r); menuFor = null } }
                }
                if (m.mine && !chat.group && m.attachment == null && !m.deleted) {
                    SheetRow("Edit", "Changes it on their side too.") { editing = m; draft = m.text; menuFor = null }
                    SheetRow("Delete", "Removes it on their side too.") { Wire.deleteMessage(chat, m); menuFor = null }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageRow(chat: Chat, m: Msg, onLong: () -> Unit, onShare: (String) -> Unit) {
    if (m.system) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(2.dp).height(18.dp).background(C.line))
            Spacer(Modifier.width(10.dp))
            Text(m.text, style = T.small, modifier = Modifier.weight(1f))
            m.shareId?.let { id -> Btn(if (ShareSession.id == id) "Open" else "View", primary = true) { onShare(id) } }
        }
        return
    }
    val shape = if (m.mine) RoundedCornerShape(10.dp, 10.dp, 3.dp, 10.dp) else RoundedCornerShape(10.dp, 10.dp, 10.dp, 3.dp)
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
        if (chat.group && !m.mine) Text(m.from, style = T.tiny, modifier = Modifier.padding(start = 4.dp, bottom = 2.dp))
        Column(
            Modifier.widthIn(max = 300.dp).clip(shape)
                .then(if (m.mine) Modifier.background(C.mine) else Modifier.background(C.surface).border(1.dp, C.line, shape))
                .combinedClickable(onClick = {}, onLongClick = onLong).padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            when {
                m.deleted -> Text("Message deleted", style = T.body.copy(color = C.muted))
                m.attachment != null -> AttachmentView(m.attachment)
                else -> Text(m.text, style = T.body)
            }
            Row(Modifier.align(Alignment.End).padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                if (m.reactions.isNotEmpty()) Text(m.reactions.joinToString(" ") { it.substringAfter(':') } + "  ", style = T.tiny)
                if (m.edited && !m.deleted) Text("edited  ", style = T.tiny)
                Text(clock(m.time), style = T.tiny)
                if (m.mine && !chat.group && m.attachment == null) Text(if (m.read) "  read" else if (m.delivered) "  delivered" else if (m.pending && chat.link != LinkState.OPEN) "  waiting to send" else "  sent", style = T.tiny)
            }
        }
    }
}

@Composable
private fun AttachmentView(a: Attachment) {
    val ctx = LocalContext.current
    fun open() {
        val uri = a.uri ?: return
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), Wire.mime(a.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { Wire.notice = "No app on this phone can open ${a.name}." }
    }
    Column(Modifier.widthIn(min = 200.dp)) {
        if (a.image && a.uri != null && (a.state == Att.DONE || a.outgoing)) {
            AsyncImage(a.uri, a.name, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(R8).combinedClickableOpen { open() })
            Spacer(Modifier.height(6.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(R8).background(C.bg).border(1.dp, C.line, R8), contentAlignment = Alignment.Center) {
                Text(net.dork40.wire.proto.FileTransfer.ext(a.name).take(4).ifEmpty { "file" }, style = T.tiny.copy(fontFamily = Mono, fontSize = 11.sp), maxLines = 1)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f, fill = false)) {
                Text(a.name, style = T.body.copy(fontSize = 14.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(bytes(a.size) + (if (a.detail.isNotEmpty()) " · ${a.detail}" else ""), style = T.small.copy(fontSize = 12.sp))
            }
        }
        if (a.state == Att.SENDING || a.state == Att.RECEIVING || (a.state == Att.PAUSED && a.progress > 0)) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(C.line)) {
                Box(Modifier.fillMaxWidth(a.progress.coerceIn(0f, 1f)).height(3.dp).background(C.accent))
            }
        }
        val actions: List<Pair<String, () -> Unit>> = when {
            a.state == Att.INCOMING -> listOf("Decline" to { Wire.decline(a) }, "Accept" to { Wire.accept(a) })
            a.state == Att.PAUSED && !a.outgoing -> listOf("Resume" to { Wire.resume(a) })
            a.state == Att.DONE && a.uri != null && !a.outgoing -> listOf((if (a.video) "Play" else "Open") to { open() })
            else -> emptyList()
        }
        if (actions.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions.forEachIndexed { i, (l, f) -> Btn(l, primary = i == actions.lastIndex) { f() } } }
        }
    }
}

private fun Modifier.combinedClickableOpen(onClick: () -> Unit) = this.then(Modifier.tap(onClick))

@Composable
private fun Composer(value: String, onChange: (String) -> Unit, editing: Boolean, attach: () -> Unit, send: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp).clip(R10).background(C.surface).border(1.dp, C.line, R10)) {
        BasicTextField(value, onChange, Modifier.fillMaxWidth(), textStyle = T.body, cursorBrush = SolidColor(C.accent), maxLines = 6, decorationBox = { text ->
            Box(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp)) {
                if (value.isEmpty()) Text(if (editing) "Edit message" else "Message", style = T.body.copy(color = C.muted))
                text()
            }
        })
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Btn("Attach", onClick = attach)
            Spacer(Modifier.weight(1f))
            Btn(if (editing) "Save" else "Send", primary = true, enabled = value.isNotBlank(), onClick = send)
        }
    }
}

// ============================================================================ screen share viewer
/** The incoming stream in its own shape, as large as fits. */
@Composable
fun ShareVideo(track: org.webrtc.VideoTrack, modifier: Modifier = Modifier) {
    var aspect by remember { androidx.compose.runtime.mutableFloatStateOf(16f / 9f) }
    Box(modifier, contentAlignment = Alignment.Center) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { c -> ShareVideoView(c, net.dork40.wire.net.Rtc.egl.eglBaseContext) { aspect = it } },
            // Without fillMaxWidth: a wide phone is wider than the picture, which then was cut off above and below.
            modifier = Modifier.aspectRatio(aspect, matchHeightConstraintsFirst = aspect < 1f),
            update = { r -> track.addSink(r) },
            onRelease = { r -> runCatching { track.removeSink(r) }; r.release() },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
/** Their stream, small, over the chat while the viewer is minimized (e.g. while you share your own screen). */
@Composable
fun MiniShare(peer: String, open: () -> Unit, modifier: Modifier = Modifier) {
    val track = ShareSession.track
    if (ShareSession.id == null || track == null || !ShareSession.peer.equals(peer, true)) return
    Column(modifier.width(150.dp).clip(R8).background(androidx.compose.ui.graphics.Color.Black).border(1.dp, C.line, R8)
        .combinedClickable(onClick = open)) {
        ShareVideo(track, Modifier.fillMaxWidth().heightIn(max = 220.dp))
        Text("${ShareSession.peer} · tap to enlarge", style = T.tiny.copy(color = C.text), maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
    }
}

@Composable
fun ShareScreen(minimize: () -> Unit, close: () -> Unit) {
    val track = ShareSession.track
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
        if (track != null) ShareVideo(track, Modifier.align(Alignment.Center).fillMaxSize())
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${ShareSession.peer}'s screen · ${ShareSession.state}" + (if (ShareSession.relayed) " · relayed" else ""), style = T.small.copy(color = C.text), modifier = Modifier.weight(1f)
                .background(androidx.compose.ui.graphics.Color(0x99000000), R8).padding(horizontal = 10.dp, vertical = 6.dp))
            Spacer(Modifier.width(8.dp))
            if (ShareSession.id != null) { Btn("Minimize", fill = androidx.compose.ui.graphics.Color(0x99000000), onClick = minimize); Spacer(Modifier.width(8.dp)) }
            Btn("Close", primary = true, onClick = close)
        }
    }
}
