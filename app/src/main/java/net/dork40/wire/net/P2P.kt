package net.dork40.wire.net

import android.content.Context
import android.util.Log
import net.dork40.wire.proto.ByteStream
import net.dork40.wire.proto.Route
import org.json.JSONObject
import org.webrtc.CandidatePairChangeEvent
import org.webrtc.DataChannel
import org.webrtc.LowLatencyVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

private const val TAG = "wire.p2p"
const val PIECE_BYTES = 16 * 1024
const val HIGH_WATER = 1024L * 1024
const val CONNECT_TIMEOUT_S = 30L
/** Second channel for voice: unordered, nothing is sent again (VOICE_LABEL in wire_p2p.py). */
const val VOICE_LABEL = "wire-voice"
private const val MAX_DATAGRAM = 8 * 1024
/** About a third of a second of sound. More would only arrive too late. */
private const val VOICE_HIGH_WATER = 8L * 1024
private val SESSION_ID = Regex("[0-9a-f]{32}")

/** Shared libwebrtc factory. */
object Rtc {
    lateinit var factory: PeerConnectionFactory
    val egl: EglBase by lazy { EglBase.create() }
    @Volatile var turn: PeerConnection.IceServer? = null

    @Synchronized fun init(context: Context) {
        if (::factory.isInitialized) return
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions())
        factory = PeerConnectionFactory.builder()
            .setVideoDecoderFactory(LowLatencyVideoDecoderFactory(egl.eglBaseContext))
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .createPeerConnectionFactory()
    }

    /** Same servers as desktop ice_configuration(): Google STUN, plus the directory's short-lived TURN. */
    fun config(): PeerConnection.RTCConfiguration {
        val servers = mutableListOf(PeerConnection.IceServer.builder(listOf("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")).createIceServer())
        turn?.let { servers.add(it) }
        return PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
    }

    fun configureTurn(value: JSONObject?) {
        turn = null
        if (value == null) return
        val urls = value.optJSONArray("urls")?.let { a -> (0 until a.length()).map { a.getString(it) } }
            ?: value.optString("urls").takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: return
        if (urls.isEmpty() || urls.size > 4 || urls.any { !(it.startsWith("turn:") || it.startsWith("turns:")) }) return
        turn = PeerConnection.IceServer.builder(urls).setUsername(value.optString("username")).setPassword(value.optString("credential")).createIceServer()
    }
}

open class PcObserver : PeerConnection.Observer {
    val gathered = CountDownLatch(1)
    override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) { if (state == PeerConnection.IceGatheringState.COMPLETE) gathered.countDown() }
    override fun onIceCandidate(candidate: IceCandidate?) {}
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
    override fun onAddStream(stream: MediaStream?) {}
    override fun onRemoveStream(stream: MediaStream?) {}
    override fun onDataChannel(channel: DataChannel?) {}
    override fun onRenegotiationNeeded() {}
    override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
    override fun onTrack(transceiver: RtpTransceiver?) {}
    @Volatile var stream: DataChannelStream? = null
    /** Direct or relayed, kept current while ICE switches paths. */
    @Volatile var route = Route.UNKNOWN
    @Volatile var interrupted = false
    @Volatile var onPath: (() -> Unit)? = null
    override fun onSelectedCandidatePairChanged(event: CandidatePairChangeEvent?) {
        route = Route.of(event?.local?.sdp, event?.remote?.sdp); onPath?.invoke()
    }
    override fun onConnectionChange(state: PeerConnection.PeerConnectionState?) {
        val now = state == PeerConnection.PeerConnectionState.DISCONNECTED || state == PeerConnection.PeerConnectionState.FAILED
        if (now != interrupted) { interrupted = now; onPath?.invoke() }
        if (state == PeerConnection.PeerConnectionState.FAILED || state == PeerConnection.PeerConnectionState.CLOSED) stream?.markClosed()
    }
}

/** Blocking helpers around the async SDP API; aiortc does not trickle, so SDP must carry every candidate. */
object Sdp {
    private fun <T> await(block: (CompletableFuture<T>) -> Unit): T {
        val f = CompletableFuture<T>(); block(f)
        return try { f.get(15, TimeUnit.SECONDS) } catch (e: Exception) { throw IOException("WebRTC: ${e.cause?.message ?: e.message}") }
    }

    private class Obs(val f: CompletableFuture<Any?>) : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) { f.complete(desc) }
        override fun onSetSuccess() { f.complete(null) }
        override fun onCreateFailure(error: String?) { f.completeExceptionally(IOException(error)) }
        override fun onSetFailure(error: String?) { f.completeExceptionally(IOException(error)) }
    }

    fun create(pc: PeerConnection, offer: Boolean): SessionDescription = await<Any?> { f ->
        if (offer) pc.createOffer(Obs(f), MediaConstraints()) else pc.createAnswer(Obs(f), MediaConstraints())
    } as SessionDescription

    fun setLocal(pc: PeerConnection, d: SessionDescription) { await<Any?> { pc.setLocalDescription(Obs(it), d) } }
    fun setRemote(pc: PeerConnection, d: SessionDescription) { await<Any?> { pc.setRemoteDescription(Obs(it), d) } }

    /** setLocalDescription, wait for ICE gathering (bounded), return the full SDP. */
    fun localComplete(pc: PeerConnection, obs: PcObserver, offer: Boolean): String {
        setLocal(pc, create(pc, offer))
        obs.gathered.await(6, TimeUnit.SECONDS)
        return pc.localDescription.description
    }
}

/** A reliable ordered data channel presented as a blocking byte stream (DataChannelSocket in wire_p2p.py). */
class DataChannelStream(val pc: PeerConnection, val channel: DataChannel, val obs: PcObserver, val offerer: Boolean = false) : ByteStream {
    private val lock = Object()
    private val buffer = java.io.ByteArrayOutputStream()
    private var pending = ByteArray(0)
    private var pendingPos = 0
    @Volatile var closed = false
        private set
    @Volatile var opened = CountDownLatch(1)
    override var timeoutMs: Long = 0
    var onClosed: (() -> Unit)? = null

    init {
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) { synchronized(lock) { lock.notifyAll() } }
            override fun onStateChange() {
                when (channel.state()) {
                    DataChannel.State.OPEN -> opened.countDown()
                    DataChannel.State.CLOSED, DataChannel.State.CLOSING -> markClosed()
                    else -> {}
                }
            }
            override fun onMessage(b: DataChannel.Buffer) {
                val bytes = ByteArray(b.data.remaining()); b.data.get(bytes)
                synchronized(lock) { buffer.write(bytes); lock.notifyAll() }
            }
        })
        if (channel.state() == DataChannel.State.OPEN) opened.countDown()
    }

    fun markClosed() {
        val was: Boolean
        synchronized(lock) { was = closed; closed = true; lock.notifyAll() }
        if (!was) onClosed?.invoke()
    }

    override fun read(max: Int): ByteArray {
        synchronized(lock) {
            val deadline = if (timeoutMs > 0) System.currentTimeMillis() + timeoutMs else Long.MAX_VALUE
            while (pendingPos >= pending.size && buffer.size() == 0 && !closed) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) throw IOException("timed out")
                lock.wait(minOf(left, 1000))
            }
            if (pendingPos >= pending.size) {
                if (buffer.size() == 0) return ByteArray(0)
                pending = buffer.toByteArray(); pendingPos = 0; buffer.reset()
            }
            val n = minOf(max, pending.size - pendingPos)
            val out = pending.copyOfRange(pendingPos, pendingPos + n)
            pendingPos += n
            return out
        }
    }

    @Volatile private var voice: DataChannel? = null
    @Volatile var onDatagram: ((ByteArray) -> Unit)? = null

    /** Whoever offered the connection opens the voice channel, after the handshake: older clients take the first channel they see. */
    fun openVoice() {
        if (voice != null || closed) return
        bindVoice(pc.createDataChannel(VOICE_LABEL, DataChannel.Init().apply { ordered = false; maxRetransmits = 0 }) ?: return)
    }

    fun bindVoice(channel: DataChannel) {
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) {}
            override fun onStateChange() {}
            override fun onMessage(b: DataChannel.Buffer) {
                if (b.data.remaining() > MAX_DATAGRAM) return
                val bytes = ByteArray(b.data.remaining()); b.data.get(bytes)
                onDatagram?.invoke(bytes)
            }
        })
        voice = channel
    }

    /** False: there is no voice channel, use the reliable one. A full channel drops the packet. */
    fun sendDatagram(data: ByteArray): Boolean {
        val c = voice ?: return false
        if (closed) return true
        return try {
            if (c.state() != DataChannel.State.OPEN) return false
            if (c.bufferedAmount() <= VOICE_HIGH_WATER) c.send(DataChannel.Buffer(ByteBuffer.wrap(data), true))
            true
        } catch (_: IllegalStateException) { true } // disposed meanwhile
    }

    private val sendLock = Object()
    override fun write(data: ByteArray) {
        synchronized(sendLock) {
            var start = 0
            while (start < data.size) {
                if (closed || channel.state() != DataChannel.State.OPEN) throw IOException("peer disconnected")
                val end = minOf(data.size, start + PIECE_BYTES)
                if (!channel.send(DataChannel.Buffer(ByteBuffer.wrap(data, start, end - start).slice(), true))) throw IOException("peer disconnected")
                start = end
                synchronized(lock) {
                    while (channel.bufferedAmount() > HIGH_WATER && !closed) lock.wait(200)
                }
            }
        }
    }

    override fun close() {
        markClosed()
        Thread { try { channel.close(); pc.close() } catch (_: Exception) {} }.start()
    }
}

/**
 * Peer-to-peer connector (P2PConnector in wire_p2p.py). Only the alphabetically lower
 * username offers; the other side sends a "ring" asking to be called.
 */
class P2PConnector(
    private val me: String,
    private val sendSignal: (JSONObject) -> Unit,
    private val allow: (String) -> Boolean,
    private val onIncoming: (String, DataChannelStream) -> Unit,
) {
    private val answers = ConcurrentHashMap<String, Pair<String, CompletableFuture<String>>>()
    private val connecting = ConcurrentHashMap.newKeySet<String>()
    private val pool = Executors.newCachedThreadPool()
    @Volatile var closed = false

    fun offersTo(other: String) = me.lowercase() < other.lowercase()

    fun ring(other: String) = sendSignal(JSONObject().put("type", "p2p_signal").put("to", other)
        .put("id", UUID.randomUUID().toString().replace("-", "")).put("kind", "ring").put("sdp", ""))

    fun connect(other: String): DataChannelStream {
        val key = other.lowercase()
        if (!connecting.add(key)) throw IOException("a connection to that person is already starting")
        val session = UUID.randomUUID().toString().replace("-", "")
        val obs = PcObserver()
        val pc = Rtc.factory.createPeerConnection(Rtc.config(), obs) ?: throw IOException("WebRTC unavailable")
        try {
            val channel = pc.createDataChannel("wire", DataChannel.Init().apply { ordered = true })
            val stream = DataChannelStream(pc, channel, obs, offerer = true)
            obs.stream = stream
            val future = CompletableFuture<String>()
            answers[session] = key to future
            val sdp = Sdp.localComplete(pc, obs, offer = true)
            sendSignal(JSONObject().put("type", "p2p_signal").put("to", other).put("id", session).put("kind", "offer").put("sdp", sdp))
            val answer = try { future.get(CONNECT_TIMEOUT_S, TimeUnit.SECONDS) } catch (e: TimeoutException) { throw IOException("peer-to-peer connection timed out") }
            Sdp.setRemote(pc, SessionDescription(SessionDescription.Type.ANSWER, answer))
            if (!stream.opened.await(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)) throw IOException("peer-to-peer connection timed out")
            return stream
        } catch (e: Exception) {
            try { pc.close() } catch (_: Exception) {}
            throw if (e is IOException) e else IOException("peer-to-peer connection failed: ${e.message}")
        } finally {
            answers.remove(session); connecting.remove(key)
        }
    }

    fun handleSignal(sender: String, packet: JSONObject) {
        if (closed) return
        val kind = packet.optString("kind"); val session = packet.optString("id"); val sdp = packet.optString("sdp")
        if (kind !in listOf("offer", "answer", "ring") || !SESSION_ID.matches(session)) return
        if (kind != "ring" && !sdp.startsWith("v=0")) return
        if (kind == "answer") {
            val waiting = answers[session]
            if (waiting != null && waiting.first == sender.lowercase()) waiting.second.complete(sdp)
            return
        }
        if (!allow(sender)) return
        if (kind == "offer") pool.execute { answer(sender, session, sdp) }
        else if (offersTo(sender)) pool.execute {
            try { onIncoming(sender, connect(sender)) } catch (e: Exception) { Log.w(TAG, "ring answer failed: ${e.message}") }
        }
    }

    private fun answer(sender: String, session: String, sdp: String) {
        val ready = CompletableFuture<DataChannelStream>()
        lateinit var pc: PeerConnection
        val obs = object : PcObserver() {
            override fun onDataChannel(channel: DataChannel?) {
                channel ?: return
                this.stream?.let { if (channel.label() == VOICE_LABEL) it.bindVoice(channel); return }
                // Bind the receive buffer immediately: the caller's hello can arrive right behind "open".
                val stream = DataChannelStream(pc, channel, this)
                this.stream = stream
                Thread { if (stream.opened.await(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)) ready.complete(stream) }.start()
            }
        }
        pc = Rtc.factory.createPeerConnection(Rtc.config(), obs) ?: return
        try {
            Sdp.setRemote(pc, SessionDescription(SessionDescription.Type.OFFER, sdp))
            val local = Sdp.localComplete(pc, obs, offer = false)
            sendSignal(JSONObject().put("type", "p2p_signal").put("to", sender).put("id", session).put("kind", "answer").put("sdp", local))
            val stream = ready.get(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
            onIncoming(sender, stream)
        } catch (e: Exception) {
            Log.w(TAG, "answer failed: ${e.message}")
            try { pc.close() } catch (_: Exception) {}
        }
    }

    fun close() { closed = true; pool.shutdownNow() }
}
