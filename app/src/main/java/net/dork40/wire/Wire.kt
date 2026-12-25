package net.dork40.wire

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.dork40.wire.net.DataChannelStream
import net.dork40.wire.net.DirectoryLogin
import net.dork40.wire.net.P2PConnector
import net.dork40.wire.net.Rtc
import net.dork40.wire.net.TlsStream
import net.dork40.wire.proto.FileTransfer
import net.dork40.wire.proto.Frames
import net.dork40.wire.proto.Handshake
import net.dork40.wire.proto.Identity
import net.dork40.wire.proto.Outbox
import net.dork40.wire.proto.Session
import net.dork40.wire.proto.Receipts
import net.dork40.wire.proto.ShareLines
import net.dork40.wire.proto.WireCrypto
import net.dork40.wire.proto.WireCrypto.b64
import net.dork40.wire.proto.WireCrypto.unb64
import net.dork40.wire.store.Store
import net.dork40.wire.voice.Calls
import net.dork40.wire.voice.Signal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val TAG = "wire"
private const val P2P_CONNECT_SECONDS = 45L

/** One authenticated, encrypted data channel to one person. */
class PeerLink(val name: String, val stream: DataChannelStream, val session: Session) {
    @Volatile var alive = true
    /** Chat messages, edits and deletes leave one at a time, so they arrive in the order they were written. */
    val ordered: java.util.concurrent.ExecutorService = Executors.newSingleThreadExecutor()
    fun send(packet: JSONObject) {
        if (!alive) throw IOException("not connected")
        synchronized(this) { Frames.send(stream, packet) }
    }
    fun control(frame: JSONObject) = send(session.control(frame))
    fun sendBinary(body: ByteArray) {
        if (!alive) throw IOException("not connected")
        val frame = Frames.encodeBinary(body)
        synchronized(this) { stream.write(frame) }
    }
    /** Sound for clients without a voice channel. When the line is busy the oldest pieces are dropped. */
    private val sound = java.util.concurrent.ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, java.util.concurrent.ArrayBlockingQueue(8),
        java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy()).apply { allowCoreThreadTimeOut(true) }
    fun audio(piece: ByteArray) {
        val packet = session.audio(piece)
        if (Session.CAP_VOICE in session.caps && stream.sendDatagram(packet.toString().toByteArray())) return
        runCatching { sound.execute { runCatching { send(packet) } } }
    }
    fun close() { alive = false; stream.close(); ordered.shutdown(); sound.shutdownNow() }
}

/** The whole client: directory session, P2P links, chats, transfers. State is Compose-observable. */
@android.annotation.SuppressLint("StaticFieldLeak") // ctx is the application context
object Wire {
    // Only ever the application context (set in init), so it can't leak an Activity.
    lateinit var ctx: Context
    lateinit var store: Store
    private val main = Handler(Looper.getMainLooper())
    val pool = Executors.newCachedThreadPool()
    fun ui(block: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block) }

    var me by mutableStateOf<Identity?>(null)
    var status by mutableStateOf("offline")
    var online by mutableStateOf(false)
    var serverVersion by mutableStateOf("")
    val friends = mutableStateListOf<Friend>()
    val friendRequests = mutableStateListOf<String>()
    val chatRequests = mutableStateListOf<ChatRequest>()
    val groupInvites = mutableStateListOf<GroupInvite>()
    val groups = mutableStateMapOf<String, JSONObject>()
    val chats = mutableStateMapOf<String, Chat>()
    val discover = mutableStateListOf<Friend>()
    var notice by mutableStateOf<String?>(null)
    var visibleChat: String? = null
    var foreground = false

    private var dir: TlsStream? = null
    private var dirKey: ByteArray? = null
    @Volatile private var dirNetwork: Network? = null
    private var p2p: P2PConnector? = null
    private val links = ConcurrentHashMap<String, PeerLink>()
    /** Links both sides have agreed to as a chat. The desktop takes calls only there, not on links made for a group. */
    private val rooms = ConcurrentHashMap.newKeySet<String>()
    private val asks = Asks()
    private fun roomFor(name: String) = name.lowercase() in rooms || asks.coming(name)
    private class Expected(val pub: ByteArray, val event: CountDownLatch = CountDownLatch(1))
    private val expected = ConcurrentHashMap<String, Expected>()
    private val outbox = ConcurrentHashMap<String, Outbox>()
    private val lastAsk = ConcurrentHashMap<String, Long>()
    /** Chats whose connection dropped by itself (not closed by the other person): asked again once possible. */
    private val dropped = ConcurrentHashMap.newKeySet<String>()
    private val retry = Object()
    private var hurry = false // guarded by retry
    @Volatile private var connecting = false
    @Volatile private var wantOnline = false
    private var lastTypingSent = 0L

    // transfer state
    private class OutFile(val att: Attachment, val chat: Chat, val uri: Uri, val file: File?, val offer: JSONObject, val image: Boolean)
    private class InFile(val att: Attachment, val chat: Chat, val peer: String, val offer: JSONObject, val temp: File, val image: Boolean) {
        var written = 0L; var index = 0; var hasher: MessageDigest = MessageDigest.getInstance("SHA-256"); var started = false
    }
    private val outFiles = ConcurrentHashMap<String, OutFile>()
    private val inFiles = ConcurrentHashMap<String, InFile>()
    private val shareOffers = ConcurrentHashMap<String, Pair<String, JSONObject>>()

    fun init(context: Context) {
        if (::ctx.isInitialized) return
        ctx = context.applicationContext
        store = Store(ctx)
        Rtc.init(ctx)
        me = store.loadAccount()?.identity
        loadChatIndex()
        ctx.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (wantOnline) goOnline()
                // The old one often goes a moment later, or half a minute after Wi-Fi has taken over.
                for (after in longArrayOf(0, 3_000, 40_000)) main.postDelayed({ dropDeadDirectory() }, after)
            }
            override fun onLost(network: Network) { main.post { dropDeadDirectory() } }
            // Android cuts the network of apps behind other apps; coming back is not a new network.
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) { if (!blocked && wantOnline) goOnline() }
        })
        main.postDelayed(object : Runnable {
            override fun run() {
                if (online && (foreground || outbox.values.any { !it.isEmpty() })) runCatching { send(JSONObject().put("type", "friends_list")) }
                main.postDelayed(this, 15_000)
            }
        }, 15_000)
    }

    // ===================================================================== account
    fun createAccount(name: String, password: String) {
        if (!Identity.validName(name)) throw IllegalArgumentException("Usernames are 3-24 letters or numbers.")
        if (password.length < 8) throw IllegalArgumentException("Use at least 8 characters for the password.")
        val id = Identity.generate(name)
        val salt = WireCrypto.randomBytes(16)
        val secret = WireCrypto.scrypt(password, salt, 1 shl 14, 8, 5)
        val record = DirectoryLogin.accountRecord(id, secret, salt)
        // Prove the name is free before keeping the keys.
        val (tls, _, _) = DirectoryLogin.connect(id, store.host, store.port, store.pins)
        tls.close()
        store.saveAccount(id, record, secret)
        ui { me = id }
    }

    fun signIn(name: String, password: String) {
        val (record, secret) = DirectoryLogin.fetchBackup(store.host, store.port, store.pins, name, password)
        val id = DirectoryLogin.identityFromRecord(record, secret)
        store.saveAccount(id, record, secret)
        ui { me = id }
    }

    fun signOut() {
        Calls.signedOut()
        wantOnline = false
        disconnect()
        store.signOut()
        outbox.clear(); lastAsk.clear(); dropped.clear(); asks.clear()
        ui { me = null; chats.clear(); friends.clear(); groups.clear() }
    }

    // ===================================================================== directory
    /**
     * A connection belongs to the network it was made on. When that one is gone Android mostly closes it, but not always, and then
     * it looks alive for minutes while nothing gets through.
     */
    private fun dropDeadDirectory() {
        val made = dirNetwork ?: return
        if (dir != null && ctx.getSystemService(ConnectivityManager::class.java).getNetworkCapabilities(made) == null) {
            Log.i(TAG, "directory: its network is gone"); dirNetwork = null
            val d = dir; pool.execute { d?.close() }
        }
    }

    /** Connect now, also when a failed attempt is sitting out its retry delay. */
    fun goOnline() {
        wantOnline = true
        synchronized(retry) { hurry = true; retry.notifyAll() }
        if (dir == null) pool.execute { connect() }
    }

    private fun connect() {
        val id = me ?: return
        synchronized(this) { if (connecting || dir != null) return; connecting = true }
        ui { status = "connecting" }
        var delay = 2000L
        try {
            while (wantOnline && dir == null) {
                try {
                    val network = ctx.getSystemService(ConnectivityManager::class.java).activeNetwork
                    val (tls, key, ready) = DirectoryLogin.connect(id, store.host, store.port, store.pins)
                    dirNetwork = network; dir = tls; dirKey = key
                    Rtc.configureTurn(ready.optJSONObject("turn"))
                    p2p?.close()
                    p2p = P2PConnector(id.name, { send(it) }, ::p2pAllowed) { name, s -> pool.execute { p2pReady(name, s) } }
                    ui { online = true; status = "online"; serverVersion = ready.optString("version"); dropInterrupted(); Calls.online() }
                    Thread({ serverLoop(tls) }, "wire-directory").start()
                    send(JSONObject().put("type", "preferences").put("dnd", store.dnd).put("allow_group_invites", store.groupInvites))
                    send(JSONObject().put("type", "friends_list"))
                    send(JSONObject().put("type", "group_list"))
                    store.loadAccount()?.let { acc -> if (acc.record != null && acc.secret != null) send(DirectoryLogin.backupPacket(acc.record, acc.secret)) }
                } catch (e: Exception) {
                    Log.w(TAG, "directory: ${e.message}")
                    val msg = e.message ?: "unreachable"
                    // After a dropped connection the server can hold on to the dead one and refuse us until it notices.
                    val held = msg.contains("already online")
                    ui { status = if (held) "server still busy with your old connection" else if (msg.contains("SAFETY") || msg.contains("another identity")) msg else "offline" }
                    if (msg.contains("SAFETY") || msg.contains("another identity")) { wantOnline = false; return }
                    synchronized(retry) {
                        if (!hurry) retry.wait(if (held) 5000 else delay)
                        delay = if (hurry) 2000 else minOf(delay * 2, 60_000)
                        hurry = false
                    }
                }
            }
        } finally { connecting = false }
    }

    fun disconnect() {
        dir?.close(); dir = null
        p2p?.close(); p2p = null
        links.values.forEach { it.close() }
        links.keys.toList().forEach { n -> links.remove(n); rooms.remove(n); Calls.linkDown(n) }
        ui { online = false; status = "offline"; chats.values.forEach { it.link = LinkState.NONE } }
    }

    /** To another server; what was asked on the old one does not count there. */
    fun reconnect() { disconnect(); asks.clear(); goOnline() }

    private val writer = Executors.newSingleThreadExecutor()

    /** Queue a directory packet; writes happen in order on one background thread. */
    fun send(packet: JSONObject) {
        val d = dir ?: throw IOException("directory is offline")
        writer.execute { try { Frames.send(d, packet) } catch (e: Exception) { Log.w(TAG, "directory write: ${e.message}"); d.close() } }
    }

    private fun trySend(packet: JSONObject) = try { send(packet); true } catch (e: Exception) { ui { notice = "Not connected to the server." }; false }

    private fun serverLoop(tls: TlsStream) {
        try {
            while (true) {
                val p = Frames.recv(tls)
                try { onServer(p) } catch (e: Exception) { Log.w(TAG, "server packet ${p.optString("type")}: $e") }
            }
        } catch (e: Exception) {
            Log.i(TAG, "directory closed: ${e.message}")
        }
        if (dir === tls) {
            dir = null
            asks.directoryLost()
            // A request the server never answered would otherwise block asking again after the reconnect.
            ui { online = false; status = "offline"; chats.values.filter { it.link == LinkState.ASKING }.forEach { it.link = LinkState.NONE } }
            if (wantOnline) pool.execute { Thread.sleep(1500); connect() }
        }
    }

    private fun onServer(p: JSONObject) {
        when (p.optString("type")) {
            "friends" -> {
                val list = p.optJSONArray("users") ?: JSONArray()
                val fs = (0 until list.length()).map { list.getJSONObject(it) }.map { Friend(it.getString("name"), it.optBoolean("online"), it.optBoolean("dnd")) }
                val reqs = p.optJSONArray("requests")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
                ui { friends.clear(); friends.addAll(fs.sortedBy { it.name.lowercase() }); friendRequests.clear(); friendRequests.addAll(reqs); resumeChats() }
            }
            "friend_request" -> p.optString("from").takeIf { it.isNotEmpty() }?.let { n -> ui { if (n !in friendRequests) friendRequests.add(n) } }
            "friend_added", "friend_removed", "friend_declined" -> { ui { notice = when (p.optString("type")) {
                "friend_added" -> "You and ${p.optString("name")} are now friends."
                "friend_removed" -> "Removed ${p.optString("name")}."
                else -> "${p.optString("name")} declined." } }
                trySend(JSONObject().put("type", "friends_list")) }
            "friend_request_sent" -> ui { notice = "Friend request sent to ${p.optString("to")}." }
            "discover" -> {
                val list = p.optJSONArray("users") ?: JSONArray()
                val fs = (0 until list.length()).map { list.getJSONObject(it) }.map { Friend(it.getString("name"), it.optBoolean("online"), false) }
                ui { discover.clear(); discover.addAll(fs.filter { !it.name.equals(me?.name, true) }) }
            }
            "request" -> {
                val name = p.getString("from")
                verifyDirectoryPeer(name, p.getString("public"), p.optString("sign_public"), p.optString("identity_signature"))
                ui {
                    val auto = store.autoAccept && friends.any { it.name.equals(name, true) }
                    // The desktops take a call only in a chat, so whoever is in our call gets one.
                    if (auto || asks.wanted(name) || Calls.includes(name)) acceptChat(ChatRequest(name, p))
                    else { chatRequests.removeAll { it.name.equals(name, true) }; chatRequests.add(ChatRequest(name, p)) }
                }
            }
            "waiting" -> asks.waiting(p.optString("to"))
            "accepted" -> {
                val name = p.getString("name")
                if (!asks.agreed(name)) {
                    if (name.lowercase() !in rooms) ui { notice = "Ignored a chat with $name: you did not ask for it." }
                    return
                }
                ui { chatRequests.removeAll { it.name.equals(name, true) } }
                pool.execute { openRoom(name, p.getString("public"), p.getString("sign_public"), p.getString("identity_signature")) }
            }
            "p2p_signal" -> p.optString("from").takeIf { it.isNotEmpty() }?.let { p2p?.handleSignal(it, p) }
            "group_list" -> {
                val list = p.optJSONArray("groups") ?: JSONArray()
                ui { for (i in 0 until list.length()) { val g = list.getJSONObject(i); groups[g.getString("name").lowercase()] = g; chatFor("group:" + g.getString("name")) }
                    val waiting = groupsWanted.toList(); groupsWanted.clear(); waiting.forEach { it() } }
            }
            "group_left", "group_kicked" -> ui {
                val g = p.optString("group").lowercase(); groups.remove(g)
                notice = if (p.optString("type") == "group_left") "Left the group." else "You were removed from $g."
            }
            "group_invite" -> ui { groupInvites.removeAll { it.group.equals(p.optString("group"), true) }; groupInvites.add(GroupInvite(p.optString("group"), p.optString("from"))) }
            "error" -> {
                val msg = p.optString("message", "error")
                asks.error(msg)
                ui {
                    notice = msg.replaceFirstChar { it.uppercase() }
                    if (msg.contains("offline")) chats.values.filter { it.link == LinkState.ASKING }.forEach { it.link = LinkState.NONE; Calls.unreachable(it.key.substringAfter(':')) }
                }
            }
            "share_offer", "share_answer", "share_stop", "sync_state", "sync_saved", "identity_backup_saved", "pong", "status", "server_stats" -> {}
        }
    }

    /** verify_directory_peer: the directory vouches for name -> keys; then TOFU like desktop contacts. */
    private fun verifyDirectoryPeer(name: String, pub: String, signPub: String, signature: String): ByteArray {
        val key = dirKey ?: throw IOException("directory identity is not authenticated")
        val pubB = unb64(pub); val signB = unb64(signPub)
        if (pubB.size != 32 || signB.size != 32) throw IOException("directory sent an invalid peer identity")
        if (!WireCrypto.verify(key, unb64(signature), WireCrypto.directoryIdentity(name, pubB, signB))) throw IOException("bad directory signature for $name")
        verifyPeerIdentity(name, pubB, signB)
        return pubB
    }

    private fun verifyPeerIdentity(name: String, pub: ByteArray, signPub: ByteArray) {
        val known = store.peerIdentity(name)
        if (known != null && (known.first != b64(pub) || known.second != b64(signPub))) {
            ui { notice = "SAFETY WARNING: $name's identity key changed; connection refused." }
            throw IOException("SAFETY WARNING: $name's identity key changed")
        }
        if (known == null) store.savePeerIdentity(name, b64(pub), b64(signPub))
    }

    // ===================================================================== P2P links
    private val groupsWanted = ArrayList<() -> Unit>()

    /** The server does not say when members come online, so ask who is there now. [then] runs in any case. Main thread. */
    fun refreshGroups(then: () -> Unit = {}) {
        groupsWanted.add(then)
        val late = { if (groupsWanted.remove(then)) then() }
        if (!online || runCatching { send(JSONObject().put("type", "group_list")) }.isFailure) late() else main.postDelayed({ late() }, 2_000)
    }

    private fun groupMember(name: String): JSONObject? {
        for (g in groups.values) { val m = g.optJSONArray("members") ?: continue
            for (i in 0 until m.length()) { val o = m.getJSONObject(i); if (o.optString("name").equals(name, true)) return o } }
        return null
    }

    private fun p2pAllowed(name: String) = expected.containsKey(name.lowercase()) || groupMember(name) != null

    private fun expect(name: String, pub: ByteArray): Expected {
        val e = expected[name.lowercase()]
        if (e != null && e.pub.contentEquals(pub)) return e
        return Expected(pub).also { expected[name.lowercase()] = it }
    }

    private fun p2pReady(name: String, stream: DataChannelStream) {
        try {
            var entry = expected[name.lowercase()]
            if (entry == null) {
                val m = groupMember(name) ?: throw IOException("unexpected peer-to-peer connection")
                entry = expect(name, verifyDirectoryPeer(name, m.optString("public"), m.optString("sign_public"), m.optString("identity_signature")))
            }
            val id = me ?: throw IOException("signed out")
            val session = Handshake.run(id, stream, name, entry.pub)
            verifyPeerIdentity(session.peerName, session.peerPub, session.peerSignPub)
            val link = PeerLink(session.peerName, stream, session)
            // A link made for a group is no chat, unless there was one that this connection replaces.
            if (asks.opened(name)) rooms.add(name.lowercase())
            links.put(name.lowercase(), link)?.close()
            stream.onDatagram = { onDatagram(link, it) }
            stream.onClosed = { onLinkClosed(link) }
            if (stream.closed) { onLinkClosed(link); return }
            expected.remove(name.lowercase(), entry)
            dropped.remove(name.lowercase())
            entry.event.countDown()
            val chat = chatFor(dmKey(session.peerName))
            val path = {
                ui { if (links[link.name.lowercase()] === link) { chat.route = stream.obs.route; chat.interrupted = stream.obs.interrupted } }
                if (stream.obs.interrupted) main.postDelayed({ dropInterrupted() }, 8_000)
                Unit
            }
            if (stream.offerer && Session.CAP_VOICE in session.caps) stream.openVoice()
            stream.obs.onPath = path
            path()
            Thread({ readLoop(link) }, "wire-peer-$name").start()
            // Loading the chat puts messages from before a restart back in the outbox.
            ui { loadMessages(chat); if (name.lowercase() in rooms) { chat.link = LinkState.OPEN; flushOutbox(link) }; Calls.linkUp(link.name) }
        } catch (e: Exception) {
            Log.w(TAG, "p2p with $name refused: ${e.message}")
            stream.close()
        }
    }

    private fun onLinkClosed(link: PeerLink) {
        link.alive = false
        if (links.remove(link.name.lowercase(), link)) {
            val chat = chats[dmKey(link.name)]
            if (link.stream.obs.interrupted) dropped.add(link.name.lowercase())
            rooms.remove(link.name.lowercase())
            ui { chat?.link = LinkState.NONE; chat?.interrupted = false; Calls.linkDown(link.name); resumeChats() }
            shareOffers.entries.filter { it.value.first.equals(link.name, true) }.forEach { (id, _) ->
                shareOffers.remove(id)
                ui { chat?.let { endShareLines(it, id, "${link.name}'s screen share ended (connection lost).") }; ShareSession.stopped(id) }
            }
            inFiles.values.filter { it.peer.equals(link.name, true) && it.att.state == Att.RECEIVING }.forEach { f -> ui { f.att.state = Att.PAUSED; f.att.detail = "Paused: connection lost" } }
            outFiles.values.filter { it.chat.key == dmKey(link.name) && it.att.state == Att.SENDING }.forEach { f -> ui { f.att.state = Att.PAUSED; f.att.detail = "Paused: waiting for them to resume" } }
        }
    }

    private fun openRoom(name: String, pub: String, signPub: String, sig: String) {
        val chat = chatFor(dmKey(name))
        try {
            val pubB = verifyDirectoryPeer(name, pub, signPub, sig)
            val link = links[name.lowercase()]
            if (link != null && link.alive && !link.stream.obs.interrupted) {
                rooms.add(name.lowercase())
                // They may have dropped this connection already and make a new one; that is then the chat as well.
                val again = expect(name, pubB)
                main.postDelayed({ expected.remove(name.lowercase(), again); asks.opened(name) }, P2P_CONNECT_SECONDS * 1000L)
                ui { chat.link = LinkState.OPEN; loadMessages(chat); flushOutbox(link) }; return
            }
            ui { chat.link = LinkState.CONNECTING }
            val e = expect(name, pubB)
            val c = p2p ?: return
            if (c.offersTo(name)) pool.execute { dial(name) }
            if (!e.event.await(P2P_CONNECT_SECONDS, TimeUnit.SECONDS)) {
                expected.remove(name.lowercase(), e); asks.failed(name)
                ui { if (chat.link != LinkState.OPEN) { chat.link = LinkState.NONE; notice = "Could not reach $name peer-to-peer."; Calls.retry(name) } }
            }
        } catch (ex: Exception) {
            ui { chat.link = LinkState.NONE; notice = ex.message }
        }
    }

    private fun dial(name: String) {
        try { val s = p2p?.connect(name) ?: return; p2pReady(name, s) } catch (e: Exception) { Log.w(TAG, "dial $name: ${e.message}") }
    }

    /** ensure_link: a direct channel to a group member without the room request. */
    private fun ensureLink(member: JSONObject): PeerLink {
        val name = member.getString("name")
        links[name.lowercase()]?.takeIf { it.alive }?.let { return it }
        val c = p2p ?: throw IOException("directory is offline")
        val e = expect(name, verifyDirectoryPeer(name, member.optString("public"), member.optString("sign_public"), member.optString("identity_signature")))
        if (c.offersTo(name)) dial(name) else c.ring(name)
        e.event.await(P2P_CONNECT_SECONDS, TimeUnit.SECONDS)
        return links[name.lowercase()]?.takeIf { it.alive } ?: run { expected.remove(name.lowercase(), e); throw IOException("could not reach $name peer-to-peer") }
    }

    /** After a network change the old path never comes back; start over instead of waiting for ICE to give up. */
    private fun dropInterrupted() {
        if (online) links.values.filter { it.stream.obs.interrupted }.forEach { l -> pool.execute { l.close(); onLinkClosed(l) } }
    }

    private fun box(peer: String) = outbox.getOrPut(peer.lowercase()) { Outbox() }

    private fun flushOutbox(link: PeerLink) {
        runCatching { link.ordered.execute {
            for ((id, text) in box(link.name).take(link)) try { link.send(link.session.message(text, id)) } catch (e: Exception) { Log.w(TAG, "message to ${link.name} held: ${e.message}"); break }
        } }
    }

    /** Ask again for chats that dropped: the one on screen, and any with messages the other side hasn't got. Main thread. */
    private fun resumeChats() {
        if (!online) return
        val now = System.currentTimeMillis()
        val open = visibleChat?.takeIf { foreground && it.startsWith("dm:") }?.substringAfter(':')?.takeIf { it in dropped }
        val waiting = outbox.filterValues { !it.isEmpty() }.keys
        for (peer in (waiting + listOfNotNull(open)).toSet()) {
            if (friends.none { it.name.equals(peer, true) && it.online } || chats[dmKey(peer)]?.link != LinkState.NONE) continue
            if (now - (lastAsk[peer] ?: 0L) < 20_000) continue
            openDirect(peer)
        }
    }

    // ===================================================================== chats
    fun dmKey(name: String) = "dm:" + name.lowercase()

    fun chatFor(key: String, title: String? = null): Chat {
        chats[key]?.let { return it }
        val t = title ?: key.substringAfter(':')
        val c = Chat(key, displayName(key, t))
        if (Looper.myLooper() == Looper.getMainLooper()) chats[key] = c else {
            val latch = CountDownLatch(1); main.post { if (chats[key] == null) chats[key] = c; latch.countDown() }; latch.await(2, TimeUnit.SECONDS)
        }
        return chats[key] ?: c
    }

    private fun displayName(key: String, fallback: String): String {
        if (key.startsWith("group:")) return groups[key.substringAfter(':')]?.optString("name") ?: fallback
        return friends.firstOrNull { it.name.equals(fallback, true) }?.name ?: fallback
    }

    fun loadMessages(chat: Chat) {
        if (chat.loaded) return
        chat.loaded = true
        val arr = store.loadHistory(chat.key)
        val list = (0 until arr.length()).mapNotNull { runCatching { Msg.fromJson(arr.getJSONObject(it)) }.getOrNull() }
        chat.messages.addAll(0, list.filter { m -> chat.messages.none { it.id == m.id } })
        if (!chat.group) chat.messages.filter { it.mine && it.pending && !it.deleted }.forEach { box(chat.key.substringAfter(':')).add(it.id, it.text) }
    }

    private fun loadChatIndex() {
        val idx = store.chatIndex()
        for (k in idx.keys()) { val o = idx.getJSONObject(k); chats[k] = Chat(k, o.optString("title", k.substringAfter(':'))).apply { lastActivity = o.optLong("last") } }
    }

    fun persist(chat: Chat) {
        val snapshot = chat.messages.toList()
        pool.execute {
            synchronized(chat) {
                val arr = JSONArray(); snapshot.takeLast(2000).forEach { arr.put(it.toJson()) }
                store.saveHistory(chat.key, arr)
                val idx = store.chatIndex(); idx.put(chat.key, JSONObject().put("title", chat.title).put("last", chat.lastActivity)); store.saveChatIndex(idx)
            }
        }
    }

    private fun add(chat: Chat, msg: Msg) = ui {
        loadMessages(chat)
        // Sent once more after a reconnect: they had not heard that it is here.
        if (chat.messages.any { it.id == msg.id }) return@ui
        chat.messages.add(msg)
        chat.lastActivity = msg.time
        if (!msg.mine && visibleChat != chat.key) chat.unread++
        if (!msg.mine && !msg.system) Notify.message(chat, msg)
        persist(chat)
    }

    fun system(chat: Chat, text: String) = add(chat, Msg(WireCrypto.newId(), "", text, System.currentTimeMillis(), false, system = true))

    fun openDirect(name: String) {
        val chat = chatFor(dmKey(name), name)
        if (linkOpen(chat)) { chat.link = LinkState.OPEN; return }
        if (chat.link == LinkState.ASKING || chat.link == LinkState.CONNECTING) return
        lastAsk[name.lowercase()] = System.currentTimeMillis()
        if (ask(name)) chat.link = LinkState.ASKING
    }

    /** Asks somebody for a chat; only then can one open. */
    private fun ask(name: String): Boolean { asks.open(name); return trySend(JSONObject().put("type", "open").put("to", name)).also { if (!it) asks.directoryLost() } }

    fun acceptChat(req: ChatRequest) {
        chatRequests.removeAll { it.name.equals(req.name, true) }
        chatFor(dmKey(req.name), req.name).let { if (it.link != LinkState.OPEN) it.link = LinkState.CONNECTING }
        asks.accept(req.name)
        trySend(JSONObject().put("type", "accept").put("from", req.name))
    }

    /** Somebody whose call was answered may chat as well. Main thread. */
    fun acceptWaiting(name: String) { chatRequests.firstOrNull { it.name.equals(name, true) }?.let(::acceptChat) }

    fun sendText(chat: Chat, text: String) {
        val body = text.trim()
        if (body.isEmpty()) return
        if (body.length > FileTransfer.MAX_MESSAGE_CHARS) { notice = "Message is too long."; return }
        val id = WireCrypto.newId()
        val name = me?.name ?: return
        add(chat, Msg(id, name, body, System.currentTimeMillis(), true).apply { pending = !chat.group })
        if (chat.group) {
            val g = groups[chat.key.substringAfter(':')] ?: return
            val frame = JSONObject().put("kind", "group_message").put("group", g.getString("name")).put("id", id).put("text", body)
            fanOut(g, frame)
        } else {
            val peer = chat.key.substringAfter(':')
            box(peer).add(id, body)
            val link = links[peer]
            if (link != null && linkOpen(chat)) { flushOutbox(link); return }
            // Held until the channel opens; the directory has no offline queue, so nothing leaves the phone before then.
            if (!online) notice = "You're offline. The message sends when you're both back."
            else if (chat.link == LinkState.NONE) { openDirect(peer); notice = "Asking ${chat.title} to connect; the message sends once they accept." }
        }
    }

    private fun fanOut(group: JSONObject, frame: JSONObject) {
        val members = group.optJSONArray("members") ?: return
        for (i in 0 until members.length()) {
            val m = members.getJSONObject(i)
            if (m.optString("name").equals(me?.name, true) || !m.optBoolean("online")) continue
            pool.execute { try { ensureLink(m).control(frame) } catch (e: Exception) { Log.w(TAG, "group send to ${m.optString("name")}: ${e.message}") } }
        }
    }

    fun typing(chat: Chat) {
        if (chat.group || System.currentTimeMillis() - lastTypingSent < 3000) return
        lastTypingSent = System.currentTimeMillis()
        val link = links[chat.key.substringAfter(':')] ?: return
        pool.execute { runCatching { link.control(JSONObject().put("kind", "typing")) } }
    }

    fun editMessage(chat: Chat, msg: Msg, text: String) {
        msg.text = text; msg.edited = true; persist(chat)
        outbox[chat.key.substringAfter(':')]?.edit(msg.id, text)
        val link = links[chat.key.substringAfter(':')] ?: return
        runCatching { link.ordered.execute { runCatching { link.control(JSONObject().put("kind", "message_edit").put("id", msg.id).put("text", text)) } } }
    }

    fun deleteMessage(chat: Chat, msg: Msg) {
        msg.deleted = true; msg.text = ""; msg.pending = false; persist(chat)
        outbox[chat.key.substringAfter(':')]?.confirmed(msg.id)
        val link = links[chat.key.substringAfter(':')] ?: return
        runCatching { link.ordered.execute { runCatching { link.control(JSONObject().put("kind", "message_delete").put("id", msg.id)) } } }
    }

    fun react(chat: Chat, msg: Msg, reaction: String) {
        msg.reactions = msg.reactions.filterNot { it.startsWith("${me?.name}:") } + "${me?.name}:$reaction"
        val link = links[chat.key.substringAfter(':')] ?: return
        pool.execute { runCatching { link.control(JSONObject().put("kind", "message_react").put("id", msg.id).put("reaction", reaction)) } }
    }

    fun safety(chat: Chat): Pair<String, String>? {
        val id = me ?: return null
        val known = store.peerIdentity(chat.key.substringAfter(':')) ?: return null
        val pub = unb64(known.first); val sign = unb64(known.second)
        return WireCrypto.safetyNumber(id.xPub, id.edPub, pub, sign) to WireCrypto.fingerprint(pub)
    }

    fun linkOpen(chat: Chat) = chat.key.substringAfter(':').let { it in rooms && links[it]?.alive == true }

    // ===================================================================== incoming packets
    private fun readLoop(link: PeerLink) {
        try {
            while (link.alive) {
                val p = Frames.recv(link.stream)
                val type = p.optString("type")
                if (type in setOf("control", "image", "voice", "audio", "file_relay", "file_bin", "msg") && !link.session.acceptNonce(p.opt("nonce"))) continue
                try { onPeer(link, p) } catch (e: Exception) { Log.w(TAG, "drop $type from ${link.name}: $e") }
            }
        } catch (e: Exception) {
            Log.i(TAG, "link ${link.name} closed: ${e.message}")
        }
        link.close(); onLinkClosed(link)
    }

    /** The voice channel carries nothing but sound. */
    private fun onDatagram(link: PeerLink, data: ByteArray) {
        try {
            val p = JSONObject(String(data))
            if (p.optString("type") == "audio" && link.session.acceptNonce(p.opt("nonce"))) Calls.sound(link.name, link.session.open(p, Session.AAD_AUDIO))
        } catch (e: Exception) { Log.w(TAG, "drop voice packet from ${link.name}: $e") }
    }

    private val signals = Executors.newSingleThreadExecutor()

    /** Call signals leave in order. */
    fun voiceSignal(peer: String, signal: Signal) {
        val link = links[peer.lowercase()] ?: return
        signals.execute { try { link.send(link.session.voice(signal.frame())) } catch (e: Exception) { Log.w(TAG, "call signal to $peer: ${e.message}") } }
    }
    fun voiceSound(peer: String, piece: ByteArray) { links[peer.lowercase()]?.takeIf { it.alive }?.audio(piece) }
    fun linked(peer: String) = links[peer.lowercase()]?.alive == true

    /** A direct connection for a call, and the agreement to chat that the desktop wants for it. Main thread. */
    fun connectForCall(peer: String) {
        val member = groupMember(peer)
        if (links[peer.lowercase()]?.alive == true) {
            if (!roomFor(peer)) ask(member?.optString("name") ?: peer)
            return
        }
        if (!online) return // Calls.online() asks again
        if (member == null) { openDirect(friends.firstOrNull { it.name.equals(peer, true) }?.name ?: peer); return }
        pool.execute {
            try {
                // Ask for the chat first: a desktop that has just started does not know its groups yet and lets nobody
                // connect on their account, but it does show this request.
                if (!roomFor(peer)) ask(member.getString("name"))
                ensureLink(member)
            } catch (e: Exception) { Log.w(TAG, "call to $peer: ${e.message}"); ui { Calls.retry(peer) } }
        }
    }

    private fun onPeer(link: PeerLink, p: JSONObject) {
        val s = link.session
        if (p.optString("type") == "audio") { Calls.sound(link.name, s.open(p, Session.AAD_AUDIO)); return }
        val chat = chatFor(dmKey(link.name), link.name)
        when (p.optString("type")) {
            "msg" -> {
                val text = String(s.open(p, Session.AAD_MESSAGE))
                if (text.length > FileTransfer.MAX_MESSAGE_CHARS) return
                val id = p.optString("id").takeIf { FileTransfer.validId(it) } ?: WireCrypto.newId()
                val replyTo = p.optString("reply_to").takeIf { FileTransfer.validId(it) }
                add(chat, Msg(id, link.name, text, System.currentTimeMillis(), false, replyTo = replyTo))
                ui { chat.typingUntil = 0 }
                Receipts.forIncoming(id).forEach { link.control(it) }
            }
            "control" -> onControl(link, chat, JSONObject(String(s.open(p, Session.AAD_CONTROL))))
            "image" -> onImage(link, chat, JSONObject(String(s.open(p, Session.AAD_IMAGE))))
            "file_relay" -> onFileFrame(link, JSONObject(String(s.open(p, Session.AAD_FILE))))
            "file_bin" -> { val (head, data) = s.openFileBin(p.get("blob") as ByteArray); if (head.optString("kind") == "chunk") onFileFrame(link, head, data) }
            "voice" -> Signal.read(JSONObject(String(s.open(p, Session.AAD_VOICE))))?.let { Calls.received(link.name, it) }
        }
    }

    private fun onControl(link: PeerLink, chat: Chat, c: JSONObject) {
        val id = c.optString("id")
        when (c.optString("kind")) {
            "typing" -> ui { chat.typingUntil = System.currentTimeMillis() + 5000 }
            "message_delivered", "message_read" -> ui {
                outbox[link.name.lowercase()]?.confirmed(id)
                chat.messages.firstOrNull { it.id == id && it.mine }?.let { it.delivered = true; it.pending = false; if (c.optString("kind") == "message_read") it.read = true; persist(chat) }
            }
            "message_edit" -> ui { chat.messages.firstOrNull { it.id == id && !it.mine && it.from.equals(link.name, true) }?.let {
                val t = c.optString("text"); if (t.length <= FileTransfer.MAX_MESSAGE_CHARS) { it.text = t; it.edited = true; persist(chat) } } }
            "message_delete" -> ui { chat.messages.firstOrNull { it.id == id && !it.mine && it.from.equals(link.name, true) }?.let { it.deleted = true; it.text = ""; persist(chat) } }
            "message_react" -> ui { chat.messages.firstOrNull { it.id == id }?.let { m ->
                val r = c.optString("reaction"); if (r.isNotEmpty() && r.length <= 24) m.reactions = m.reactions.filterNot { it.startsWith("${link.name}:") } + "${link.name}:$r" } }
            "group_message" -> {
                val g = groups[c.optString("group").lowercase()] ?: return
                val members = g.optJSONArray("members") ?: return
                val isMember = (0 until members.length()).any { members.getJSONObject(it).optString("name").equals(link.name, true) }
                val text = c.optString("text")
                if (!isMember || text.length > FileTransfer.MAX_MESSAGE_CHARS || id.isEmpty()) return
                add(chatFor("group:" + g.getString("name")), Msg(id, link.name, text, System.currentTimeMillis(), false))
            }
            "file_offer" -> c.optJSONObject("offer")?.let { onFileOffer(link, chat, it) }
            "file_relay_accept" -> {
                val st = outFiles[id] ?: return
                val offset = c.optLong("offset", 0)
                if (st.chat.key != chat.key || offset < 0 || offset > st.att.size) return
                pool.execute { sendFileWorker(link, st, offset) }
            }
            "file_relay_decline" -> outFiles.remove(id)?.let { ui { it.att.state = Att.DECLINED; it.att.detail = "Declined"; persist(chat) } }
            "file_relay_complete" -> outFiles.remove(id)?.let { ui { it.att.state = Att.DONE; it.att.progress = 1f; it.att.detail = "Sent and verified"; persist(chat) }; it.file?.delete() }
            "file_relay_abort" -> inFiles.remove(id)?.let { it.temp.delete(); ui { it.att.state = Att.FAILED; it.att.detail = "Stopped by ${link.name}" } }
            "image_abort" -> inFiles.remove(id)?.let { it.temp.delete(); ui { it.att.state = Att.FAILED; it.att.detail = "Stopped by ${link.name}" } }
            "webrtc_offer" -> {
                val offer = c.optJSONObject("offer") ?: return
                if (!FileTransfer.validId(id) || offer.optString("id") != id || !offer.optString("sdp").startsWith("v=0")) return
                shareOffers[id] = link.name to offer
                val res = offer.optJSONArray("resolution")
                val msg = Msg(WireCrypto.newId(), "", ShareLines.offered(link.name, res?.optInt(0), res?.optInt(1)),
                    System.currentTimeMillis(), false, system = true).apply { shareId = id }
                add(chat, msg)
            }
            "webrtc_answer" -> c.optJSONObject("answer")?.let { PhoneShare.answered(id, it) }
            "webrtc_decline" -> PhoneShare.remoteEnded(id, declined = true)
            "webrtc_stop" -> { PhoneShare.remoteEnded(id, declined = false); shareOffers.remove(id); ui { endShareLines(chat, id, ShareLines.ended(link.name)) }; ShareSession.stopped(id) }
        }
    }

    // ===================================================================== screen share (receive only)
    fun shareOffer(id: String): Pair<String, JSONObject>? = shareOffers[id]

    fun answerShare(id: String, accept: Boolean): Boolean {
        val (peer, _) = shareOffers[id] ?: return false
        val link = links[peer.lowercase()] ?: run { notice = "Not connected to $peer."; return false }
        if (!accept) {
            shareOffers.remove(id)
            pool.execute { runCatching { link.control(JSONObject().put("kind", "webrtc_decline").put("id", id)) } }
        }
        return true
    }

    /** A share offer line stops offering "View" and says the share is over (not "wants to share"). */
    internal fun endShareLines(chat: Chat, id: String, text: String) {
        val lines = chat.messages.filter { it.shareId == id }
        lines.forEach { it.shareId = null; it.text = text }
        if (lines.isNotEmpty()) persist(chat)
    }

    fun sendShareControl(peer: String, frame: JSONObject) {
        val link = links[peer.lowercase()] ?: throw IOException("not connected to $peer")
        link.control(frame)
    }

    fun shareEnded(id: String) {
        val (peer, _) = shareOffers.remove(id) ?: return
        chats[dmKey(peer)]?.let { endShareLines(it, id, ShareLines.ended(peer)) }
        pool.execute { runCatching { sendShareControl(peer, JSONObject().put("kind", "webrtc_stop").put("id", id)) } }
    }

    // ===================================================================== attachments: sending
    fun sendAttachment(chat: Chat, uri: Uri) {
        if (chat.group) { notice = "Files go to one person at a time; open a direct chat."; return }
        val peer = chat.key.substringAfter(':')
        pool.execute {
            var shown: Attachment? = null
            try {
                var (name, size) = describe(uri)
                name = FileTransfer.safeName(name)
                var source: File? = null
                val image = FileTransfer.isImage(name)
                if (image && store.webp && FileTransfer.ext(name) !in setOf("gif", "webp") && size >= FileTransfer.WEBP_MIN_BYTES) {
                    webpCopy(uri, name)?.let { f -> if (f.length() <= size * 0.9) { source = f; name = name.substringBeforeLast('.') + ".webp"; size = f.length() } else f.delete() }
                }
                if (image && size > FileTransfer.MAX_IMAGE_BYTES) throw IOException("Images must be 20 MB or smaller.")
                if (size > FileTransfer.MAX_FILE_BYTES) throw IOException("Files must be 500 MB or smaller.")
                val sha = (source?.inputStream() ?: ctx.contentResolver.openInputStream(uri)!!).use { inp ->
                    val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(1 shl 16)
                    while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) }; WireCrypto.hex(md.digest()) }
                val id = WireCrypto.newId()
                val att = Attachment(id, name, size, image, true, Att.WAITING, uri.toString()).apply { detail = "Waiting for them to accept" }
                val offer = JSONObject().put("id", id).put("name", name).put("size", size).put("sha256", sha)
                val st = OutFile(att, chat, uri, source, offer, image)
                outFiles[id] = st
                add(chat, Msg(WireCrypto.newId(), me!!.name, "", System.currentTimeMillis(), true, att))
                shown = att
                val link = awaitLink(chat, peer, att)
                if (image) link.send(link.session.image(JSONObject(offer.toString()).put("kind", "offer")))
                else link.control(JSONObject().put("kind", "file_offer").put("offer", JSONObject(offer.toString())
                    .put("token", WireCrypto.hex(WireCrypto.randomBytes(32))).put("contents", JSONArray())))
            } catch (e: Exception) {
                val failed = shown?.also { outFiles.remove(it.id) }
                ui { notice = e.message ?: "Could not send the file."; failed?.let { it.state = Att.FAILED; it.detail = "Not sent"; persist(chat) } }
            }
        }
    }

    /** Choosing a file puts another app in front, and Android may drop our connections meanwhile: get the chat back first. */
    private fun awaitLink(chat: Chat, peer: String, att: Attachment): PeerLink {
        val until = System.currentTimeMillis() + 60_000
        while (true) {
            links[peer]?.takeIf { peer in rooms && it.alive && !it.stream.obs.interrupted }?.let { ui { att.detail = "Waiting for them to accept" }; return it }
            if (System.currentTimeMillis() > until) throw IOException("Not connected to ${chat.title}, so the file was not sent.")
            ui {
                att.detail = "Waiting for the connection"
                if (online && chat.link == LinkState.NONE && System.currentTimeMillis() - (lastAsk[peer] ?: 0L) > 15_000) openDirect(peer)
            }
            Thread.sleep(500)
        }
    }

    private fun describe(uri: Uri): Pair<String, Long> {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) return (c.getString(0) ?: "file") to c.getLong(1)
        }
        return (uri.lastPathSegment ?: "file") to -1L
    }

    /** webp_copy(): lossless for PNG/BMP, quality 90 otherwise. */
    private fun webpCopy(uri: Uri, name: String): File? = try {
        val bmp = ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) } ?: null
        bmp?.let {
            val lossless = FileTransfer.ext(name) in setOf("png", "bmp")
            val f = File(ctx.cacheDir, "out-${WireCrypto.newId()}.webp")
            val (fmt, quality) = FileTransfer.webpFormat(Build.VERSION.SDK_INT, lossless)
            val format = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                    if (fmt == "WEBP_LOSSLESS") Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
                else -> @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            }
            f.outputStream().use { o -> it.compress(format, quality, o) }
            f
        }
    } catch (e: Exception) { null }

    private fun open(st: OutFile) = st.file?.inputStream() ?: ctx.contentResolver.openInputStream(st.uri) ?: throw IOException("file is gone")

    private fun sendFileWorker(link: PeerLink, st: OutFile, offset: Long) {
        val att = st.att; val id = att.id
        ui { att.state = Att.SENDING; att.detail = "Sending" }
        try {
            link.send(link.session.file(JSONObject().put("kind", "start").put("id", id).put("name", att.name).put("size", att.size)
                .put("sha256", st.offer.getString("sha256")).put("offset", offset)))
            var sent = offset; var last = 0L
            open(st).use { inp ->
                var skip = offset; while (skip > 0) { val k = inp.skip(skip); if (k <= 0) break; skip -= k }
                while (true) {
                    val chunk = FileTransfer.readUpTo(inp, FileTransfer.CHUNK_BYTES)
                    if (chunk.isEmpty()) break
                    val head = JSONObject().put("kind", "chunk").put("id", id).put("offset", sent).put("sha256", FileTransfer.sha256Hex(chunk))
                    if (link.session.binaryFiles) link.sendBinary(link.session.fileBin(head, chunk))
                    else link.send(link.session.file(head.put("data", b64(chunk))))
                    sent += chunk.size
                    if (System.currentTimeMillis() - last > 250) { last = System.currentTimeMillis(); val p = sent.toFloat() / att.size; ui { att.progress = p } }
                }
            }
            link.send(link.session.file(JSONObject().put("kind", "end").put("id", id).put("size", sent)))
            ui { att.progress = 1f; att.detail = "Verifying" }
        } catch (e: Exception) {
            ui { att.state = Att.PAUSED; att.detail = "Paused: waiting for them to resume" }
        }
    }

    private fun sendImageWorker(link: PeerLink, st: OutFile) {
        val att = st.att; val id = att.id
        ui { att.state = Att.SENDING; att.detail = "Sending" }
        try {
            link.send(link.session.image(JSONObject().put("kind", "start").put("id", id).put("name", att.name).put("size", att.size).put("sha256", st.offer.getString("sha256"))))
            var index = 0; var sent = 0L
            open(st).use { inp ->
                while (true) {
                    val chunk = FileTransfer.readUpTo(inp, FileTransfer.IMAGE_CHUNK_BYTES)
                    if (chunk.isEmpty()) break
                    link.send(link.session.image(JSONObject().put("kind", "chunk").put("id", id).put("index", index++).put("data", b64(chunk))))
                    sent += chunk.size; val p = sent.toFloat() / att.size; ui { att.progress = p }
                }
            }
            link.send(link.session.image(JSONObject().put("kind", "end").put("id", id)))
            outFiles.remove(id); st.file?.delete()
            ui { att.state = Att.DONE; att.progress = 1f; att.detail = "Sent"; persist(st.chat) }
        } catch (e: Exception) {
            runCatching { link.control(JSONObject().put("kind", "image_abort").put("id", id)) }
            ui { att.state = Att.FAILED; att.detail = "Stopped: ${e.message}" }
        }
    }

    // ===================================================================== attachments: receiving
    private fun partialDir() = File(ctx.noBackupFilesDir, "partial").apply { mkdirs() }

    private fun onFileOffer(link: PeerLink, chat: Chat, offer: JSONObject) {
        val id = offer.optString("id"); val name = FileTransfer.safeName(offer.optString("name")); val size = offer.optLong("size", -1)
        if (!FileTransfer.validId(id) || size !in 0..FileTransfer.MAX_FILE_BYTES || !FileTransfer.validSha(offer.optString("sha256")) || inFiles.containsKey(id)) return
        val att = Attachment(id, name, size, false, false, Att.INCOMING).apply { detail = "Wants to send you this file" }
        inFiles[id] = InFile(att, chat, link.name, JSONObject(offer.toString()).put("name", name), File(partialDir(), "$id.part"), false)
        add(chat, Msg(WireCrypto.newId(), link.name, "", System.currentTimeMillis(), false, att))
    }

    private fun onImage(link: PeerLink, chat: Chat, f: JSONObject) {
        val id = f.optString("id")
        if (!FileTransfer.validId(id)) return
        when (f.optString("kind")) {
            "offer" -> {
                val name = FileTransfer.safeName(f.optString("name", "image")); val size = f.optLong("size", -1)
                if (!FileTransfer.isImage(name) || size !in 0..FileTransfer.MAX_IMAGE_BYTES || !FileTransfer.validSha(f.optString("sha256")) || inFiles.containsKey(id)) return
                val att = Attachment(id, name, size, true, false, Att.INCOMING).apply { detail = "Photo" }
                inFiles[id] = InFile(att, chat, link.name, JSONObject(f.toString()).put("name", name), File(partialDir(), "$id.part"), true)
                add(chat, Msg(WireCrypto.newId(), link.name, "", System.currentTimeMillis(), false, att))
                if (store.autoImages) accept(att)
            }
            "accept" -> outFiles[id]?.takeIf { it.image && it.chat.key == chat.key }?.let { st -> pool.execute { sendImageWorker(link, st) } }
            "decline" -> outFiles.remove(id)?.let { ui { it.att.state = Att.DECLINED; it.att.detail = "Declined"; persist(chat) } }
            "start" -> {
                val st = inFiles[id] ?: return
                if (!st.image || f.optLong("size") != st.att.size || f.optString("sha256") != st.offer.optString("sha256")) return
                st.temp.writeBytes(ByteArray(0)); st.written = 0; st.index = 0; st.hasher = MessageDigest.getInstance("SHA-256"); st.started = true
                ui { st.att.state = Att.RECEIVING; st.att.detail = "Receiving" }
            }
            "chunk" -> {
                val st = inFiles[id]?.takeIf { it.image && it.started } ?: return
                if (f.optInt("index", -1) != st.index) return
                val data = unb64(f.optString("data"))
                if (st.written + data.size > st.att.size) return
                st.temp.appendBytes(data); st.hasher.update(data); st.written += data.size; st.index++
                val p = st.written.toFloat() / maxOf(1, st.att.size); ui { st.att.progress = p }
            }
            "end" -> {
                val st = inFiles.remove(id)?.takeIf { it.image } ?: return
                if (st.written != st.att.size || WireCrypto.hex(st.hasher.digest()) != st.offer.optString("sha256")) {
                    st.temp.delete(); ui { st.att.state = Att.FAILED; st.att.detail = "Failed verification" }; return
                }
                finishDownload(st, chat)
            }
        }
    }

    private fun onFileFrame(link: PeerLink, f: JSONObject, raw: ByteArray? = null) {
        val id = f.optString("id")
        val st = inFiles[id]?.takeIf { !it.image && it.peer.equals(link.name, true) } ?: return
        try {
            when (f.optString("kind")) {
                "start" -> {
                    if (f.optString("name") != st.offer.optString("name") && FileTransfer.safeName(f.optString("name")) != st.att.name) throw IOException("sender changed the file offer")
                    if (f.optLong("size") != st.att.size || f.optString("sha256") != st.offer.optString("sha256")) throw IOException("sender changed the file offer")
                    if (f.optLong("offset", 0) != st.written) throw IOException("sender resumed at the wrong place")
                    if (st.written == 0L) st.temp.writeBytes(ByteArray(0))
                    ui { st.att.state = Att.RECEIVING; st.att.detail = "Receiving" }
                }
                "chunk" -> {
                    val data = raw ?: unb64(f.optString("data"))
                    if (data.isEmpty() || data.size > FileTransfer.CHUNK_BYTES || st.written + data.size > st.att.size || f.optLong("offset", -1) != st.written)
                        throw IOException("invalid file chunk")
                    if (!MessageDigest.isEqual(FileTransfer.sha256Hex(data).toByteArray(), f.optString("sha256").toByteArray())) throw IOException("file chunk failed verification")
                    st.temp.appendBytes(data); st.hasher.update(data); st.written += data.size
                    val p = st.written.toFloat() / maxOf(1, st.att.size); ui { st.att.progress = p }
                }
                "end" -> {
                    if (f.optLong("size") != st.written || st.written != st.att.size || WireCrypto.hex(st.hasher.digest()) != st.offer.optString("sha256"))
                        throw IOException("file failed verification")
                    inFiles.remove(id)
                    finishDownload(st, st.chat)
                    link.control(JSONObject().put("kind", "file_relay_complete").put("id", id))
                }
            }
        } catch (e: Exception) {
            inFiles.remove(id); st.temp.delete()
            ui { st.att.state = Att.FAILED; st.att.detail = "Failed: ${e.message}" }
        }
    }

    /** Move a verified download into Downloads/Wire where the gallery and other apps can open it. */
    private fun finishDownload(st: InFile, chat: Chat) {
        val mime = mime(st.att.name)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, st.att.name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Wire"); put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("could not save")
        resolver.openOutputStream(uri)!!.use { o -> st.temp.inputStream().use { it.copyTo(o) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        st.temp.delete()
        ui { st.att.uri = uri.toString(); st.att.state = Att.DONE; st.att.progress = 1f; st.att.detail = "Saved to Downloads/Wire"; persist(chat) }
    }

    fun mime(name: String): String = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(FileTransfer.ext(name)) ?: "application/octet-stream"

    fun accept(att: Attachment) {
        val st = inFiles[att.id] ?: return
        val link = links[st.peer.lowercase()] ?: run { notice = "Not connected to ${st.peer}."; return }
        att.state = Att.WAITING; att.detail = "Starting"
        pool.execute {
            runCatching {
                if (st.image) link.send(link.session.image(JSONObject().put("kind", "accept").put("id", att.id)))
                else link.control(JSONObject().put("kind", "file_relay_accept").put("id", att.id))
            }
        }
    }

    fun decline(att: Attachment) {
        val st = inFiles.remove(att.id) ?: return
        att.state = Att.DECLINED; att.detail = "Declined"
        val link = links[st.peer.lowercase()] ?: return
        pool.execute {
            runCatching {
                if (st.image) link.send(link.session.image(JSONObject().put("kind", "decline").put("id", att.id)))
                else link.control(JSONObject().put("kind", "file_relay_decline").put("id", att.id))
            }
        }
        persist(st.chat)
    }

    /** resume_p2p_file: re-hash what we already have and ask the sender to continue from there. */
    fun resume(att: Attachment) {
        val st = inFiles[att.id] ?: return
        val link = links[st.peer.lowercase()] ?: run { openDirect(st.peer); notice = "Reconnecting to ${st.peer}; tap Resume again once connected."; return }
        pool.execute {
            val md = MessageDigest.getInstance("SHA-256"); var n = 0L
            if (st.temp.exists()) st.temp.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val r = i.read(b); if (r < 0) break; md.update(b, 0, r); n += r } }
            if (n > st.att.size) { st.temp.delete(); n = 0; md.reset() }
            st.written = n; st.hasher = md
            ui { att.state = Att.WAITING; att.detail = "Resuming" }
            runCatching { link.control(JSONObject().put("kind", "file_relay_accept").put("id", att.id).put("offset", n)) }
        }
    }

    // ===================================================================== social
    fun addFriend(name: String) = trySend(JSONObject().put("type", "friend_request").put("to", name.trim()))
    fun answerFriend(name: String, accept: Boolean) { friendRequests.remove(name); trySend(JSONObject().put("type", if (accept) "friend_accept" else "friend_decline").put("from", name)) }
    fun removeFriend(name: String) = trySend(JSONObject().put("type", "friend_remove").put("name", name))
    fun search(query: String) = trySend(JSONObject().put("type", "discover").put("query", query.trim()))
    fun createGroup(name: String, members: List<String>) = trySend(JSONObject().put("type", "group_create").put("name", name.trim()).put("members", JSONArray(members)))
    fun inviteToGroup(group: String, member: String) = trySend(JSONObject().put("type", "group_invite").put("group", group).put("member", member.trim()))
    fun answerInvite(inv: GroupInvite, accept: Boolean) {
        groupInvites.remove(inv)
        if (accept) trySend(JSONObject().put("type", "group_accept_invite").put("group", inv.group))
    }
    fun leaveGroup(group: String) = trySend(JSONObject().put("type", "group_leave").put("group", group))
    fun syncPreferences() = trySend(JSONObject().put("type", "preferences").put("dnd", store.dnd).put("allow_group_invites", store.groupInvites))
}
