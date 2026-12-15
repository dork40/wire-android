package net.dork40.wire.proto

import net.dork40.wire.proto.WireCrypto.b64
import net.dork40.wire.proto.WireCrypto.unb64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Values produced by desktop wire.py (tools/make_vectors.py); every one must match byte for byte. */
class VectorsTest {
    private val v = JSONObject(javaClass.getResource("/vectors.json")!!.readText())
    private val alice = v.getJSONObject("alice")
    private val bob = v.getJSONObject("bob")
    private fun k(o: JSONObject, f: String) = unb64(o.getString(f))

    @Test fun publicKeysFromSeeds() {
        assertArrayEquals(k(alice, "x_pub"), WireCrypto.x25519Public(k(alice, "x_priv")))
        assertArrayEquals(k(alice, "ed_pub"), WireCrypto.ed25519Public(k(alice, "ed_priv")))
        assertArrayEquals(k(bob, "eph_pub"), WireCrypto.x25519Public(k(bob, "eph_priv")))
    }

    @Test fun helloTranscriptAndSignature() {
        val bytes = WireCrypto.helloV3("Alice", k(alice, "x_pub"), k(alice, "ed_pub"), k(alice, "eph_pub"),
            k(alice, "nonce"), v.getLong("timestamp"))
        assertEquals(v.getString("hello_bytes"), b64(bytes))
        assertEquals(v.getString("hello_signature"), b64(WireCrypto.sign(k(alice, "ed_priv"), bytes)))
        assertTrue(WireCrypto.verify(k(alice, "ed_pub"), k(v, "hello_signature"), bytes))
    }

    @Test fun sessionKeyBothSides() {
        val a = WireCrypto.sessionKey(WireCrypto.x25519(k(alice, "x_priv"), k(bob, "x_pub")),
            WireCrypto.x25519(k(alice, "eph_priv"), k(bob, "eph_pub")),
            listOf(k(alice, "nonce"), k(bob, "nonce")), listOf(k(alice, "eph_pub"), k(bob, "eph_pub")))
        val b = WireCrypto.sessionKey(WireCrypto.x25519(k(bob, "x_priv"), k(alice, "x_pub")),
            WireCrypto.x25519(k(bob, "eph_priv"), k(alice, "eph_pub")),
            listOf(k(bob, "nonce"), k(alice, "nonce")), listOf(k(bob, "eph_pub"), k(alice, "eph_pub")))
        assertEquals(v.getString("session_key"), b64(a))
        assertArrayEquals(a, b)
    }

    @Test fun frameEncryption() {
        val key = k(v, "session_key"); val nonce = k(v, "gcm_nonce")
        val frames = v.getJSONObject("frames")
        for (aad in frames.keys()) {
            val f = frames.getJSONObject(aad)
            assertEquals(f.getString("ct"), b64(WireCrypto.seal(key, nonce, f.getString("plain").toByteArray(), aad)))
            assertEquals(f.getString("plain"), String(WireCrypto.open(key, nonce, k(f, "ct"), aad)))
        }
    }

    @Test fun proofsSafetyFingerprint() {
        assertEquals(v.getString("login_proof"), b64(WireCrypto.loginProof("Alice", k(alice, "nonce"))))
        assertEquals(v.getString("directory_proof"), b64(WireCrypto.directoryProof("Alice", k(alice, "x_pub"), k(alice, "ed_pub"), k(alice, "nonce"))))
        assertEquals(v.getString("directory_identity"), b64(WireCrypto.directoryIdentity("Alice", k(alice, "x_pub"), k(alice, "ed_pub"))))
        assertEquals(v.getString("safety_number"), WireCrypto.safetyNumber(k(alice, "x_pub"), k(alice, "ed_pub"), k(bob, "x_pub"), k(bob, "ed_pub")))
        assertEquals(v.getString("safety_number"), WireCrypto.safetyNumber(k(bob, "x_pub"), k(bob, "ed_pub"), k(alice, "x_pub"), k(alice, "ed_pub")))
        assertEquals(v.getString("fingerprint"), WireCrypto.fingerprint(k(alice, "x_pub")))
    }

    @Test fun fileChunkHashes() {
        val f = v.getJSONObject("file")
        val data = ByteArray(256 * 512) { it.toByte() } + "tail".toByteArray()
        assertEquals(FileTransfer.CHUNK_BYTES, f.getInt("chunk_bytes"))
        val chunks = FileTransfer.chunkHashes(data.inputStream())
        assertEquals(f.getJSONArray("chunks").toList(), chunks.first)
        assertEquals(f.getString("sha256"), chunks.second)
    }

    @Test fun scryptFernetRecovery() {
        val s = v.getJSONObject("scrypt"); val kdf = s.getJSONObject("kdf")
        val secret = WireCrypto.scrypt(s.getString("password"), k(s, "salt"), kdf.getInt("n"), kdf.getInt("r"), kdf.getInt("p"))
        assertEquals(s.getString("secret"), b64(secret))
        val f = v.getJSONObject("fernet")
        assertEquals(f.getString("token"), WireCrypto.fernetEncrypt(secret, f.getString("plain").toByteArray(), f.getLong("time"), k(f, "iv")))
        assertEquals(f.getString("plain"), String(WireCrypto.fernetDecrypt(secret, f.getString("token"))))
        assertEquals(v.getString("recovery_verifier"), WireCrypto.hex(WireCrypto.hmacSha256(secret, "wire-v2-identity-recovery".toByteArray())))
    }

    @Test fun handshakeRoundTrip() {
        val a = Identity("Alice", k(alice, "x_priv"), k(alice, "ed_priv"))
        val b = Identity("bob", k(bob, "x_priv"), k(bob, "ed_priv"))
        val ha = Handshake(a); val hb = Handshake(b)
        val sa = ha.finish(hb.hello(), "Bob"); val sb = hb.finish(ha.hello(), null)
        assertArrayEquals(sa.key, sb.key)
        val packet = sa.message("hi", "a".repeat(32))
        assertTrue(sb.acceptNonce(packet.getString("nonce")))
        assertEquals("hi", String(sb.open(packet, Session.AAD_MESSAGE)))
        assertTrue(!sb.acceptNonce(packet.getString("nonce")))
    }
}
