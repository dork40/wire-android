package net.dork40.wire.net

import net.dork40.wire.proto.ByteStream
import net.dork40.wire.proto.Frames
import net.dork40.wire.proto.Identity
import net.dork40.wire.proto.WireCrypto
import net.dork40.wire.proto.WireCrypto.b64
import net.dork40.wire.proto.WireCrypto.unb64
import org.bouncycastle.asn1.x509.Certificate
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

const val PROTOCOL_VERSION = "1.6.0"
const val DEFAULT_PORT = 47666

/** TLS stream to a Wire directory. The certificate is self-signed Ed25519, pinned by the caller. */
class TlsStream(val socket: SSLSocket) : ByteStream {
    private val input: InputStream = socket.inputStream
    private val output: OutputStream = socket.outputStream
    override var timeoutMs: Long = 0
        set(value) { field = value; socket.soTimeout = value.toInt() }

    @Synchronized override fun write(data: ByteArray) { output.write(data); output.flush() }
    override fun read(max: Int): ByteArray {
        val buf = ByteArray(minOf(max, 65536))
        val n = try { input.read(buf) } catch (e: SocketTimeoutException) { throw IOException("timed out") }
        return if (n <= 0) ByteArray(0) else buf.copyOf(n)
    }
    override fun close() { try { socket.close() } catch (_: Exception) {} }

    /** Raw Ed25519 key of the server certificate. */
    fun serverKey(): ByteArray {
        val cert = socket.session.peerCertificates[0]
        val spki = Certificate.getInstance(cert.encoded).subjectPublicKeyInfo
        val oid = spki.algorithm.algorithm.id
        if (oid != "1.3.101.112") throw IOException("directory TLS certificate uses an unsupported key")
        return spki.publicKeyData.bytes
    }

    companion object {
        private val provider by lazy { BouncyCastleJsseProvider(org.bouncycastle.jce.provider.BouncyCastleProvider()) }

        @android.annotation.SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
        fun open(host: String, port: Int, timeoutMs: Int = 8000): TlsStream {
            // No CA on purpose: the directory key is pinned trust-on-first-use (Ed25519 SPKI,
            // checked against DirectoryPins after the handshake), so chain validation would only add
            // a self-signed failure.
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            }
            val ctx = SSLContext.getInstance("TLS", provider)
            ctx.init(null, arrayOf(trustAll), SecureRandom())
            val raw = Socket()
            raw.connect(InetSocketAddress(host, port), timeoutMs)
            raw.soTimeout = timeoutMs
            val ssl = ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket
            ssl.enabledProtocols = ssl.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
            ssl.startHandshake()
            return TlsStream(ssl).also { it.timeoutMs = timeoutMs.toLong() }
        }
    }
}

/** Trust-on-first-use store for directory keys, keyed "host:port". */
interface DirectoryPins {
    fun get(endpoint: String): String?
    fun put(endpoint: String, key: String)
}

class DirectoryException(message: String) : IOException(message)

/**
 * Login to the directory: hello -> challenge (signed by the directory) -> prove -> ready.
 * Returns the authenticated stream, the directory's signing key and the "ready" packet.
 */
object DirectoryLogin {
    fun pin(pins: DirectoryPins, host: String, port: Int, key: ByteArray) {
        if (key.size != 32) throw DirectoryException("directory TLS identity is invalid")
        val endpoint = "${host.lowercase()}:$port"
        val known = pins.get(endpoint)
        if (known != null && known != b64(key)) throw DirectoryException("SAFETY WARNING: directory identity changed; connection refused")
        if (known == null) pins.put(endpoint, b64(key))
    }

    fun connect(me: Identity, host: String, port: Int, pins: DirectoryPins): Triple<TlsStream, ByteArray, JSONObject> {
        val tls = TlsStream.open(host, port)
        try {
            val tlsKey = tls.serverKey()
            pin(pins, host, port, tlsKey)
            Frames.send(tls, JSONObject().apply {
                put("type", "hello"); put("version", PROTOCOL_VERSION); put("name", me.name)
                put("public", b64(me.xPub)); put("sign_public", b64(me.edPub))
            })
            var reply = Frames.recv(tls)
            if (reply.optString("type") != "challenge") throw DirectoryException(reply.optString("message", "directory rejected login"))
            val nonce = unb64(reply.getString("nonce"))
            val serverPub = unb64(reply.optString("server_sign_public"))
            val serverSig = unb64(reply.optString("server_signature"))
            if (serverPub.size != 32 || serverSig.size != 64) throw DirectoryException("directory does not support authenticated connections")
            if (!WireCrypto.verify(serverPub, serverSig, WireCrypto.directoryProof(me.name, me.xPub, me.edPub, nonce)))
                throw DirectoryException("directory signature is invalid")
            if (!MessageDigest.isEqual(serverPub, tlsKey)) throw DirectoryException("directory TLS and signing identities do not match")
            Frames.send(tls, JSONObject().put("type", "prove").put("signature", b64(WireCrypto.sign(me.edPriv, WireCrypto.loginProof(me.name, nonce)))))
            reply = Frames.recv(tls)
            if (reply.optString("type") != "ready") throw DirectoryException(reply.optString("message", "directory rejected login"))
            tls.timeoutMs = 0
            return Triple(tls, serverPub, reply)
        } catch (e: Exception) {
            tls.close(); throw e
        }
    }

    /** identity_fetch: recover an account backed up by any Wire client, proving the password. */
    fun fetchBackup(host: String, port: Int, pins: DirectoryPins, name: String, password: String): Pair<JSONObject, ByteArray> {
        val tls = TlsStream.open(host, port, 15000)
        try {
            pin(pins, host, port, tls.serverKey())
            tls.timeoutMs = 60_000
            Frames.send(tls, JSONObject().put("type", "identity_fetch").put("name", name))
            var reply = Frames.recv(tls)
            if (reply.optString("type") != "identity_recovery_challenge") throw DirectoryException(reply.optString("message", "identity recovery is unavailable"))
            val salt = reply.getString("salt")
            val kdf = reply.optJSONObject("kdf")
            val secret = derive(password, unb64(salt), kdf)
            val verifier = WireCrypto.hmacSha256(secret, "wire-v2-identity-recovery".toByteArray())
            val proof = if (reply.has("challenge")) WireCrypto.hex(WireCrypto.hmacSha256(verifier, unb64(reply.getString("challenge"))))
                        else WireCrypto.hex(WireCrypto.hmacSha256(secret, "wire-v1-identity-recovery".toByteArray()))
            Frames.send(tls, JSONObject().put("type", "identity_fetch_prove").put("proof", proof))
            reply = Frames.recv(tls)
            val backup = reply.optJSONObject("backup") ?: throw DirectoryException("wrong password or no backup for that name")
            if (backup.optString("salt") != salt) throw DirectoryException("backup salt did not match")
            val account = JSONObject(String(WireCrypto.fernetDecrypt(secret, backup.getString("ciphertext"))))
            if (!account.optString("name").equals(name, true)) throw DirectoryException("backup does not match that username")
            return account to secret
        } finally { tls.close() }
    }

    fun derive(password: String, salt: ByteArray, kdf: JSONObject?): ByteArray {
        val n = kdf?.optInt("n", 1 shl 14) ?: (1 shl 14)
        val r = kdf?.optInt("r", 8) ?: 8
        val p = kdf?.optInt("p", 1) ?: 1
        if (n !in listOf(1 shl 14, 1 shl 15, 1 shl 16, 1 shl 17) || r != 8 || p !in 1..5) throw DirectoryException("unsupported password protection parameters")
        return WireCrypto.scrypt(password, salt, n, r, p)
    }

    /** Desktop-format account record (users.json entry), so a desktop can restore a phone-made account. */
    fun accountRecord(me: Identity, secret: ByteArray, salt: ByteArray): JSONObject = JSONObject().apply {
        put("name", me.name); put("salt", b64(salt))
        put("kdf", JSONObject().put("name", "scrypt").put("n", 1 shl 14).put("r", 8).put("p", 5))
        put("private", WireCrypto.fernetEncrypt(secret, me.xPriv)); put("public", b64(me.xPub))
        put("sign_private", WireCrypto.fernetEncrypt(secret, me.edPriv)); put("sign_public", b64(me.edPub))
    }

    fun identityFromRecord(account: JSONObject, secret: ByteArray): Identity {
        val x = WireCrypto.fernetDecrypt(secret, account.getString("private"))
        val ed = WireCrypto.fernetDecrypt(secret, account.getString("sign_private"))
        val id = Identity(account.getString("name"), x, ed)
        if (b64(id.xPub) != account.getString("public") || b64(id.edPub) != account.getString("sign_public"))
            throw DirectoryException("backup keys are inconsistent")
        return id
    }

    fun backupPacket(account: JSONObject, secret: ByteArray): JSONObject {
        val encrypted = WireCrypto.fernetEncrypt(secret, account.toString().toByteArray())
        return JSONObject().put("type", "identity_backup").put("backup", JSONObject().apply {
            put("salt", account.getString("salt")); put("kdf", account.opt("kdf") ?: JSONObject.NULL)
            put("ciphertext", encrypted)
            put("recovery_verifier", WireCrypto.hex(WireCrypto.hmacSha256(secret, "wire-v2-identity-recovery".toByteArray())))
            put("recovery_proof", WireCrypto.hex(WireCrypto.hmacSha256(secret, "wire-v1-identity-recovery".toByteArray())))
        })
    }
}
