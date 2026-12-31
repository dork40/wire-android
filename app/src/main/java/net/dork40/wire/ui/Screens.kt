package net.dork40.wire.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import net.dork40.wire.Chat
import net.dork40.wire.LinkState
import net.dork40.wire.Wire
import net.dork40.wire.net.DEFAULT_PORT
import net.dork40.wire.proto.WireCrypto

// ============================================================================ welcome
@Composable
fun WelcomeScreen() {
    var mode by remember { mutableStateOf("new") }
    var name by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var serverSheet by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val page = rememberScrollState()
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val tops = remember { IntArray(3) }
    var at by remember { mutableIntStateOf(0) }
    var end by remember { mutableIntStateOf(0) }
    fun spot(n: Int) = Modifier.onFocusEvent { if (it.hasFocus) at = n }.onGloballyPositioned { tops[n] = it.positionInParent().y.roundToInt() }
    // The keyboard and an error must not hide the button: show it, as long as the field with the cursor stays in view.
    LaunchedEffect(typing, page.viewportSize, end, error) {
        val to = minOf(end - page.viewportSize, tops[at])
        if ((typing || error != null) && to > page.value) page.animateScrollTo(to)
    }

    fun submit() {
        error = null
        if (mode == "new" && pw != pw2) { error = "The passwords don't match."; return }
        busy = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { if (mode == "new") Wire.createAccount(name.trim(), pw) else Wire.signIn(name.trim(), pw) } }
            busy = false
            r.onFailure { error = it.message ?: "Something went wrong." }.onSuccess { Wire.goOnline() }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(page).padding(horizontal = 24.dp)) {
            Spacer(Modifier.height(56.dp))
            Text("wire", style = T.title.copy(fontFamily = Mono, fontSize = 28.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Normal))
            Spacer(Modifier.height(10.dp))
            Text("Messages and files go straight from your phone to the other person, encrypted end to end. The server only introduces you.",
                style = T.small.copy(fontSize = 14.sp, lineHeight = 20.sp))
            Spacer(Modifier.height(28.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("New account", primary = mode == "new") { mode = "new"; error = null }
                Btn("I have one", primary = mode == "old") { mode = "old"; error = null }
            }
            Spacer(Modifier.height(16.dp))
            Field(name, { name = it.filter { c -> c.isLetterOrDigit() }.take(24) }, "Username", spot(0), imeAction = ImeAction.Next)
            Spacer(Modifier.height(10.dp))
            Field(pw, { pw = it }, "Password", spot(1), password = true, imeAction = if (mode == "new") ImeAction.Next else ImeAction.Done, onIme = { if (mode == "old") submit() })
            if (mode == "new") {
                Spacer(Modifier.height(10.dp))
                Field(pw2, { pw2 = it }, "Password again", spot(2), password = true, imeAction = ImeAction.Done, onIme = { submit() })
            }
            Spacer(Modifier.height(10.dp))
            Text(
                if (mode == "new") "Your keys are made on this phone and kept in Android Keystore. The password encrypts a backup on the server so you can sign in on another device."
                else "Signs in with the encrypted backup your other wire client saved on the server. Only one device can be online per account at a time.",
                style = T.small,
            )
            error?.let { Spacer(Modifier.height(12.dp)); Text(it, style = T.small.copy(color = C.red)) }
            Spacer(Modifier.height(16.dp))
            Btn(if (busy) "Working…" else if (mode == "new") "Create account" else "Sign in", Modifier.fillMaxWidth().onGloballyPositioned { end = (it.positionInParent().y + it.size.height).roundToInt() + gap }, primary = true,
                enabled = !busy && name.length >= 3 && pw.isNotEmpty()) { submit() }
            Spacer(Modifier.height(24.dp))
            Hairline()
            Row(Modifier.fillMaxWidth().clickable { serverSheet = true }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Server", style = T.body)
                    Text("${Wire.store.host}:${Wire.store.port}", style = T.small.copy(fontFamily = Mono))
                }
                Text("Change", style = T.small)
            }
        }
        ServerSheet(serverSheet) { serverSheet = false }
    }
}

@Composable
fun ServerSheet(visible: Boolean, onDone: () -> Unit) {
    var value by remember(visible) { mutableStateOf("${Wire.store.host}:${Wire.store.port}") }
    var error by remember(visible) { mutableStateOf<String?>(null) }
    Sheet(visible, onDone) {
        SheetTitle("Directory server")
        Text("The server that knows usernames and introduces devices. Use the same one as your friends.", style = T.small, modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(12.dp))
        Field(value, { value = it.trim() }, "host:port", Modifier.padding(horizontal = 20.dp), mono = true, keyboard = KeyboardType.Uri)
        error?.let { Text(it, style = T.small.copy(color = C.red), modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Default") { value = "${net.dork40.wire.store.Store.DEFAULT_HOST}:$DEFAULT_PORT" }
            Spacer(Modifier.weight(1f))
            Btn("Cancel") { onDone() }
            Btn("Save", primary = true) {
                val host = value.substringBeforeLast(':').ifEmpty { value }
                val port = if (value.contains(':')) value.substringAfterLast(':').toIntOrNull() else DEFAULT_PORT
                if (host.isEmpty() || port == null || port !in 1..65535 || host.any { it.isWhitespace() || it in "/\\@?#" }) { error = "Enter a host name or IP, optionally with :port."; return@Btn }
                Wire.store.host = host; Wire.store.port = port
                if (Wire.me != null) Wire.reconnect()
                onDone()
            }
        }
    }
}

// ============================================================================ home
@Composable
fun HomeScreen(open: (String) -> Unit, settings: () -> Unit) {
    var addSheet by remember { mutableStateOf(false) }
    val chats = Wire.chats.values.toList()
    val friendNames = Wire.friends.map { it.name.lowercase() }.toSet()
    // Friends always appear; other chats once they have history.
    val rows = (Wire.friends.map { Wire.dmKey(it.name) } + chats.filter { it.group || it.messages.isNotEmpty() || it.lastActivity > 0 }.map { it.key } +
        Wire.groups.values.map { "group:" + it.getString("name") }).distinct()
        .map { it to (Wire.chats[it]?.lastActivity ?: 0L) }.sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first }).map { it.first }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // A long reason gets a line of its own, it would push the buttons out.
            val reason = Wire.status.takeIf { !Wire.online && it.length > 12 }
            Header("wire", right = {
                StatusPill(if (Wire.online) "online" else if (reason != null) "offline" else Wire.status, Wire.online) { if (!Wire.online) Wire.reconnect() }
                Link("New") { addSheet = true }
                Link("Settings", onClick = settings)
            })
            reason?.let { Text(it.replaceFirstChar { c -> c.uppercase() }, style = T.small, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp)) }
            Notice()
            LazyColumn(Modifier.fillMaxSize()) {
                if (Wire.friendRequests.isNotEmpty() || Wire.chatRequests.isNotEmpty() || Wire.groupInvites.isNotEmpty()) {
                    item { SectionLabel("Waiting for you") }
                    items(Wire.chatRequests.toList(), key = { "cr" + it.name }) { r ->
                        RequestRow("${r.name} wants to chat", "Opens a direct encrypted connection.", { Wire.acceptChat(r); open(Wire.dmKey(r.name)) }, { Wire.chatRequests.remove(r) })
                    }
                    items(Wire.friendRequests.toList(), key = { "fr$it" }) { n ->
                        RequestRow("$n sent a friend request", "Friends see when you're online.", { Wire.answerFriend(n, true) }, { Wire.answerFriend(n, false) })
                    }
                    items(Wire.groupInvites.toList(), key = { "gi" + it.group }) { g ->
                        RequestRow("${g.from} invited you to ${g.group}", "Group messages go to each member directly.", { Wire.answerInvite(g, true) }, { Wire.answerInvite(g, false) })
                    }
                }
                if (rows.isEmpty()) item {
                    Column(Modifier.padding(20.dp)) {
                        Text("Nothing here yet.", style = T.body)
                        Spacer(Modifier.height(6.dp))
                        Text("Add a friend by username, or open a chat with someone who's online.", style = T.small)
                        Spacer(Modifier.height(14.dp))
                        Btn("Add someone") { addSheet = true }
                    }
                } else item { SectionLabel("Chats") }
                items(rows, key = { it }) { key -> ChatRow(key, friendNames) { open(key) } }
            }
        }
        NewSheet(addSheet, { addSheet = false }, open)
    }
}

@Composable
private fun RequestRow(title: String, detail: String, accept: () -> Unit, decline: () -> Unit) {
    val words = @Composable { Text(title, style = T.body); Text(detail, style = T.small) }
    val buttons = @Composable { Link("Decline", Modifier.padding(end = 4.dp), onClick = decline); Btn("Accept", primary = true, onClick = accept) }
    // Large text needs the whole width, the buttons go below it.
    if (LocalDensity.current.fontScale > 1.3f) Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        words()
        Row(Modifier.align(Alignment.End)) { buttons() }
    } else Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) { words() }
        buttons()
    }
}

@Composable
private fun ChatRow(key: String, friendNames: Set<String>, onClick: () -> Unit) {
    val chat = Wire.chats[key]
    val group = key.startsWith("group:")
    val name = key.substringAfter(':')
    val friend = Wire.friends.firstOrNull { it.name.equals(name, true) }
    val g = if (group) Wire.groups[name.lowercase()] else null
    val title = g?.optString("name") ?: friend?.name ?: chat?.title ?: name
    val last = chat?.messages?.lastOrNull()
    val preview = when {
        chat != null && chat.typingUntil > System.currentTimeMillis() -> "typing…"
        last == null -> if (group) groupLine(g) else if (friend?.online == true) "Online" else "Offline"
        last.deleted -> "Message deleted"
        last.system -> last.text.replace('\n', ' ')
        last.attachment != null -> (if (last.mine) "You sent " else "") + last.attachment.name
        else -> (if (last.mine) "You: " else if (group) "${last.from}: " else "") + last.text.replace('\n', ' ')
    }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(18.dp)) {
            if (group) Text("#", style = T.small.copy(fontFamily = Mono)) else Dot(friend?.online == true || chat?.link == LinkState.OPEN)
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = T.body.copy(fontSize = 16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (!group && name.lowercase() !in friendNames) Text("  not a friend", style = T.tiny, maxLines = 1)
            }
            Text(preview, style = T.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(shortWhen(chat?.lastActivity ?: 0), style = T.tiny)
            if ((chat?.unread ?: 0) > 0) {
                Spacer(Modifier.height(4.dp))
                Box(Modifier.background(C.accent, R8).padding(horizontal = 6.dp, vertical = 1.dp)) {
                    Text("${chat!!.unread}", style = T.tiny.copy(color = C.onAccent, fontSize = 11.sp))
                }
            }
        }
    }
}

private fun groupLine(g: org.json.JSONObject?): String {
    val m = g?.optJSONArray("members") ?: return "Group"
    val online = (0 until m.length()).count { m.getJSONObject(it).optBoolean("online") }
    return "${count(m.length())}, $online online"
}

fun count(members: Int) = if (members == 1) "1 member" else "$members members"

@Composable
fun Notice() {
    val n = Wire.notice ?: return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).background(C.surface, R10).border(1.dp, C.line, R10)
        .padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(n, style = T.small.copy(color = C.text), modifier = Modifier.weight(1f).padding(vertical = 8.dp))
        Link("Dismiss") { Wire.notice = null }
    }
}

@Composable
private fun NewSheet(visible: Boolean, onDismiss: () -> Unit, open: (String) -> Unit) {
    var page by remember(visible) { mutableStateOf("menu") }
    var text by remember(visible) { mutableStateOf("") }
    var members by remember(visible) { mutableStateOf("") }
    Sheet(visible, onDismiss) {
        when (page) {
            "menu" -> {
                SheetRow("Message someone", "Ask a person to open a direct, encrypted chat.") { page = "chat" }
                Hairline(Modifier.padding(horizontal = 20.dp))
                SheetRow("Add a friend", "Friends see each other's online status.") { page = "friend" }
                Hairline(Modifier.padding(horizontal = 20.dp))
                SheetRow("Find people", "Search usernames on this server.") { page = "find" }
                Hairline(Modifier.padding(horizontal = 20.dp))
                SheetRow("New group", "Each message is sent to every member directly.") { page = "group" }
            }
            "chat", "friend" -> {
                SheetTitle(if (page == "chat") "Message someone" else "Add a friend")
                Field(text, { text = it.filter { c -> c.isLetterOrDigit() } }, "Username", Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
                    Btn("Back") { page = "menu" }; Spacer(Modifier.width(8.dp))
                    Btn(if (page == "chat") "Ask to chat" else "Send request", primary = true, enabled = text.length >= 3) {
                        if (page == "chat") { Wire.openDirect(text); open(Wire.dmKey(text)) } else Wire.addFriend(text)
                        onDismiss()
                    }
                }
            }
            "find" -> {
                SheetTitle("Find people")
                Field(text, { text = it; if (it.length >= 2) Wire.search(it) }, "Part of a username", Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                Wire.discover.take(8).forEach { f ->
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Dot(f.online); Spacer(Modifier.width(10.dp))
                        Text(f.name, style = T.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Link("Add") { Wire.addFriend(f.name) }
                        Link("Message") { Wire.openDirect(f.name); open(Wire.dmKey(f.name)); onDismiss() }
                    }
                }
            }
            "group" -> {
                SheetTitle("New group")
                Field(text, { text = it.filter { c -> c.isLetterOrDigit() || c in "_-" }.take(32) }, "Group name", Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                Field(members, { members = it }, "Members, separated by spaces", Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                Text("People are invited; they join when they accept.", style = T.small, modifier = Modifier.padding(horizontal = 20.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), horizontalArrangement = Arrangement.End) {
                    Btn("Back") { page = "menu" }; Spacer(Modifier.width(8.dp))
                    Btn("Create", primary = true, enabled = text.length >= 3) {
                        Wire.createGroup(text, members.split(' ', ',').map { it.trim() }.filter { it.isNotEmpty() }); onDismiss()
                    }
                }
            }
        }
    }
}

// ============================================================================ settings
@Composable
fun SettingsScreen(back: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var serverSheet by remember { mutableStateOf(false) }
    var confirmOut by remember { mutableStateOf(false) }
    var sounds by remember { mutableStateOf<String?>(null) }
    var shownSounds by remember { mutableStateOf("") }
    sounds?.let { shownSounds = it } // the title stays while the sheet slides away
    var tick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val s = Wire.store
    val me = Wire.me
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Header("Settings", left = { Back(back) })
            androidx.compose.runtime.key(tick) {
                SectionLabel("Account")
                SettingRow("Signed in as ${me?.name}", "Your identity keys never leave this phone unencrypted.")
                me?.let {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                        Text("Your fingerprint", style = T.small)
                        Text(WireCrypto.fingerprint(it.xPub), style = T.mono.copy(fontSize = 12.sp, color = C.muted, lineHeight = 18.sp))
                    }
                }
                SettingRow("Server", "${s.host}:${s.port}" + if (Wire.serverVersion.isNotEmpty()) "  ·  v${Wire.serverVersion}" else "", { Text("Change", style = T.small) }) { serverSheet = true }
                SectionLabel("Sending")
                SwitchRow("Send photos as WebP", "Large photos are re-encoded when that makes them at least 10% smaller.", s.webp) { s.webp = it; tick++ }
                SwitchRow("Download photos automatically", "Photos from people you chat with start downloading right away.", s.autoImages) { s.autoImages = it; tick++ }
                SettingRow("Screen share quality", if (s.shareQuality == "auto") "Auto: up to 1080p, resolution and frame rate adjust to the connection." else "Manual: fixed 720p at 30 fps.",
                    { Text(if (s.shareQuality == "auto") "Auto" else "720p", style = T.small) }) { s.shareQuality = if (s.shareQuality == "auto") "manual" else "auto"; tick++ }
                SectionLabel("Privacy")
                SwitchRow("Accept chats from friends", "Friends can open a chat without you tapping Accept.", s.autoAccept) { s.autoAccept = it; tick++ }
                SwitchRow("Allow group invites", "When off, nobody can invite you to a group.", s.groupInvites) { s.groupInvites = it; Wire.syncPreferences(); tick++ }
                SwitchRow("Do not disturb", "Friends see you as busy, and notifications stay quiet.", s.dnd) { s.dnd = it; Wire.syncPreferences(); tick++ }
                SwitchRow("Hide from screenshots", "Blocks screenshots and the recent-apps preview.", s.secureScreen) { s.secureScreen = it; tick++; (ctx as? android.app.Activity)?.recreate() }
                SectionLabel("Sounds")
                SettingRow("Ringtone", if (s.wireRing) "wire's own: W-I-R-E in Morse code." else "The ringtone set in Android.", { Text("Change", style = T.small) }) { sounds = "Ringtone" }
                SettingRow("New message", if (s.wirePing) "wire's own: one W in Morse code." else "The notification sound set in Android.", { Text("Change", style = T.small) }) { sounds = "New message" }
                SectionLabel("Background")
                SwitchRow("Stay online", "Keeps a quiet notification so calls and messages arrive while the app is closed. Off by default.",
                    s.stayOnline) { s.stayOnline = it; net.dork40.wire.OnlineService.sync(ctx); tick++ }
                SectionLabel("About")
                SettingRow("wire for Android ${net.dork40.wire.BuildConfig.VERSION_NAME}", "Talks to wire 1.6 desktop clients. No analytics, no ads, no message storage on the server.")
                Spacer(Modifier.height(12.dp))
                Box(Modifier.padding(horizontal = 20.dp)) { Btn("Sign out of this phone") { confirmOut = true } }
                Spacer(Modifier.height(40.dp))
            }
        }
        ServerSheet(serverSheet) { serverSheet = false; tick++ }
        Sheet(sounds != null, { sounds = null }) {
            val ring = shownSounds == "Ringtone"
            // tick: the check mark follows the choice. The sheet stays open, so that both can be compared.
            val wire = androidx.compose.runtime.key(tick) { if (ring) s.wireRing else s.wirePing }
            fun pick(own: Boolean) {
                if (ring) s.wireRing = own else { s.wirePing = own; net.dork40.wire.Sounds.channel(ctx) }
                net.dork40.wire.Sounds.sample(ctx, ring, own); tick++
            }
            SheetTitle(shownSounds)
            SheetRow("wire", if (wire) "In use" else null) { pick(true) }
            Hairline(Modifier.padding(horizontal = 20.dp))
            SheetRow("Phone's own", if (!wire) "In use" else null) { pick(false) }
        }
        Sheet(confirmOut, { confirmOut = false }) {
            SheetTitle("Sign out?")
            Text("Removes your keys and chat history from this phone. You can sign in again with your password if the server has your backup.",
                style = T.small, modifier = Modifier.padding(horizontal = 20.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.End) {
                Btn("Cancel") { confirmOut = false }; Spacer(Modifier.width(8.dp))
                Btn("Sign out", primary = true) { confirmOut = false; Wire.signOut(); net.dork40.wire.OnlineService.sync(ctx); back() }
            }
        }
    }
}

