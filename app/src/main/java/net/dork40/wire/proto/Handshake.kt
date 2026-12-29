package net.dork40.wire.proto

import net.dork40.wire.proto.WireCrypto.b64
import net.dork40.wire.proto.WireCrypto.unb64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.abs

/** Long-term identity: X25519 for key agreement, Ed25519 for signatures. */
class Identity(val name: String, val xPriv: ByteArray, val edPriv: ByteArray) {
    val xPub: ByteArray = WireCrypto.x25519Public(xPriv)
    val edPub: ByteArray = WireCrypto.ed25519Public(edPriv)

    companion object {
        fun generate(name: String) = Identity(name, WireCrypto.newX25519(), WireCrypto.newEd25519())
        fun validName(name: String) = name.length in 3..24 && name.all { it.isLetterOrDigit() && it.code < 128 }
    }
}

class HandshakeException(message: String) : IOException(message)

/** One finished v3 handshake: who the peer is and the per-connection AES key. */
class Session(val peerName: String, val peerPub: ByteArray, val peerSignPub: ByteArray, val key: ByteArray,
              val caps: Set<String> = emptySet()) {
    /** The peer takes raw file chunks; base64-in-JSON-in-base64 costs 1.78x the bytes. */
    val binaryFiles get() = CAP_FILE_BIN in caps
    private val seen = LinkedHashSet<String>()

    /** Replay filter identical to Peer.accept_nonce. */
    @Synchronized
    fun acceptNonce(encoded: Any?): Boolean {
        if (encoded !is String) return false
        val raw = try { unb64(encoded) } catch (_: Exception) { return false }
        if (raw.size != 12 || encoded in seen) return false
        seen.add(encoded)
        if (seen.size > 4096) seen.remove(seen.first())
        return true
    }

    fun seal(type: String, aad: String, plain: ByteArray, extra: JSONObject.() -> Unit = {}): JSONObject {
        val nonce = WireCrypto.randomBytes(12)
        return JSONObject().apply {
            put("type", type); extra()
            put("nonce", b64(nonce)); put("data", b64(WireCrypto.seal(key, nonce, plain, aad)))
        }
    }

    fun open(packet: JSONObject, aad: String): ByteArray =
        WireCrypto.open(key, unb64(packet.getString("nonce")), unb64(packet.getString("data")), aad)

    fun message(text: String, id: String, replyTo: String? = null) =
        seal("msg", AAD_MESSAGE, text.toByteArray()) { put("id", id); put("reply_to", replyTo ?: JSONObject.NULL) }
    fun control(frame: JSONObject) = seal("control", AAD_CONTROL, frame.toString().toByteArray())
    fun image(frame: JSONObject) = seal("image", AAD_IMAGE, frame.toString().toByteArray())
    fun voice(frame: JSONObject) = seal("voice", AAD_VOICE, frame.toString().toByteArray())
    /** One 20 ms piece of a voice call. */
    fun audio(sound: ByteArray) = seal("audio", AAD_AUDIO, sound)
    fun file(frame: JSONObject) = seal("file_relay", AAD_FILE, frame.toString().toByteArray())

    /** Body of a binary file frame: nonce + AES-GCM(header length u16 | header JSON | raw chunk). */
    fun fileBin(header: JSONObject, chunk: ByteArray): ByteArray {
        val h = header.toString().toByteArray()
        val plain = ByteBuffer.allocate(2 + h.size + chunk.size).putShort(h.size.toShort()).put(h).put(chunk).array()
        val nonce = WireCrypto.randomBytes(12)
        return nonce + WireCrypto.seal(key, nonce, plain, AAD_FILE_BIN)
    }

    fun openFileBin(body: ByteArray): Pair<JSONObject, ByteArray> {
        val plain = WireCrypto.open(key, body.copyOf(12), body.copyOfRange(12, body.size), AAD_FILE_BIN)
        val n = if (plain.size < 2) -1 else ByteBuffer.wrap(plain).short.toInt() and 0xffff
        if (n < 0 || 2 + n > plain.size) throw IOException("invalid file chunk")
        return JSONObject(String(plain, 2, n, Charsets.UTF_8)) to plain.copyOfRange(2 + n, plain.size)
    }

    companion object {
        const val AAD_MESSAGE = "wire-v1-message"
        const val AAD_CONTROL = "wire-v1-control"
        const val AAD_IMAGE = "wire-v1-image"
        const val AAD_FILE = "wire-v1-file-relay"
        const val AAD_VOICE = "wire-v1-voice"
        const val AAD_AUDIO = "wire-v1-audio"
        const val AAD_FILE_BIN = "wire-v1-file-bin"
        const val CAP_FILE_BIN = "file-bin"
        /** Voice on a channel of its own that never waits for lost packets. */
        const val CAP_VOICE = "voice-dc"
    }
}

/** Wire's signed v3 peer handshake (Wire.hello / Wire.make_peer). */
class Handshake(private val me: Identity, private val clock: () -> Long = { System.currentTimeMillis() / 1000 }) {
    val nonce: ByteArray = WireCrypto.randomBytes(16)
    private val ephPriv: ByteArray = WireCrypto.newX25519()
    val ephPub: ByteArray = WireCrypto.x25519Public(ephPriv)

    fun hello(): JSONObject {
        val ts = clock()
        val sig = WireCrypto.sign(me.edPriv, WireCrypto.helloV3(me.name, me.xPub, me.edPub, ephPub, nonce, ts))
        return JSONObject().apply {
            put("type", "hello"); put("name", me.name); put("public", b64(me.xPub)); put("sign_public", b64(me.edPub))
            put("ephemeral", b64(ephPub)); put("nonce", b64(nonce)); put("timestamp", ts); put("signature", b64(sig))
            put("caps", JSONArray().put(Session.CAP_VOICE).put(Session.CAP_FILE_BIN))
        }
    }

    /** Verify the other side's hello and derive the session. [expected] is the name we dialled. */
    fun finish(peerHello: JSONObject, expected: String?): Session {
        if (peerHello.optString("type") != "hello") throw HandshakeException("bad handshake")
        val name = peerHello.optString("name")
        if (name.isEmpty()) throw HandshakeException("bad handshake")
        if (expected != null && !name.equals(expected, ignoreCase = true)) throw HandshakeException("connected peer is $name, not $expected")
        val pub = unb64(peerHello.optString("public"))
        val signPub = unb64(peerHello.optString("sign_public"))
        val nonce = unb64(peerHello.optString("nonce"))
        val sig = unb64(peerHello.optString("signature"))
        val ts = peerHello.opt("timestamp")
        if (pub.size != 32 || signPub.size != 32 || nonce.size != 16 || ts !is Number || ts is Double || abs(clock() - ts.toLong()) > 120)
            throw HandshakeException("bad signed peer handshake")
        val eph = peerHello.optString("ephemeral").let { if (it.isEmpty()) throw HandshakeException("$name runs an older Wire; ask them to update to 1.6.0") else unb64(it) }
        if (eph.size != 32) throw HandshakeException("bad peer session key")
        if (!WireCrypto.verify(signPub, sig, WireCrypto.helloV3(name, pub, signPub, eph, nonce, ts.toLong())))
            throw HandshakeException("peer handshake signature is invalid")
        val key = WireCrypto.sessionKey(
            WireCrypto.x25519(me.xPriv, pub), WireCrypto.x25519(ephPriv, eph),
            listOf(nonce, this.nonce), listOf(eph, ephPub))
        ephPriv.fill(0)
        val caps = peerHello.optJSONArray("caps")?.let { a -> (0 until minOf(a.length(), 32)).mapNotNull { a.opt(it) as? String }.toSet() } ?: emptySet()
        return Session(name, pub, signPub, key, caps)
    }

    companion object {
        /** Both sides send first, then read: symmetric, as in Wire.p2p_handshake. */
        fun run(me: Identity, stream: ByteStream, expected: String?, expectedPub: ByteArray? = null): Session {
            val hs = Handshake(me)
            val old = stream.timeoutMs
            stream.timeoutMs = 20_000
            Frames.send(stream, hs.hello())
            val session = hs.finish(Frames.recv(stream), expected)
            stream.timeoutMs = old
            if (expectedPub != null && !MessageDigest.isEqual(expectedPub, session.peerPub))
                throw HandshakeException("peer key does not match the directory")
            return session
        }
    }
}
