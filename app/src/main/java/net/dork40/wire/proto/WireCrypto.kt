package net.dork40.wire.proto

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.SCrypt
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Byte-exact ports of the primitives in desktop wire.py (1.6.0). */
object WireCrypto {
    val random = SecureRandom()

    fun b64(raw: ByteArray): String = Base64.getEncoder().encodeToString(raw)
    fun unb64(value: String): ByteArray = Base64.getDecoder().decode(value)
    fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }
    fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run { parts.forEach { update(it) }; digest() }
    fun hex(raw: ByteArray) = raw.joinToString("") { "%02x".format(it) }
    fun newId(): String = hex(randomBytes(16))

    private fun cat(vararg parts: ByteArray): ByteArray =
        ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()
    private fun utf(s: String) = s.toByteArray(Charsets.UTF_8)
    private val Z = byteArrayOf(0)

    // -- keys -------------------------------------------------------------
    fun x25519Public(priv: ByteArray): ByteArray = X25519PrivateKeyParameters(priv, 0).generatePublicKey().encoded
    fun ed25519Public(priv: ByteArray): ByteArray = Ed25519PrivateKeyParameters(priv, 0).generatePublicKey().encoded
    fun newX25519(): ByteArray = X25519PrivateKeyParameters(random).encoded
    fun newEd25519(): ByteArray = Ed25519PrivateKeyParameters(random).encoded

    fun x25519(priv: ByteArray, pub: ByteArray): ByteArray {
        val out = ByteArray(32)
        X25519Agreement().apply { init(X25519PrivateKeyParameters(priv, 0)) }
            .calculateAgreement(X25519PublicKeyParameters(pub, 0), out, 0)
        return out
    }

    fun sign(priv: ByteArray, message: ByteArray): ByteArray = Ed25519Signer().run {
        init(true, Ed25519PrivateKeyParameters(priv, 0)); update(message, 0, message.size); generateSignature()
    }

    fun verify(pub: ByteArray, signature: ByteArray, message: ByteArray): Boolean = try {
        Ed25519Signer().run {
            init(false, Ed25519PublicKeyParameters(pub, 0)); update(message, 0, message.size); verifySignature(signature)
        }
    } catch (_: Exception) { false }

    // -- signed byte strings ---------------------------------------------
    fun loginProof(name: String, nonce: ByteArray) = cat(utf("wire-login-v1"), Z, utf(name.lowercase()), Z, nonce)
    fun directoryProof(name: String, pub: ByteArray, signPub: ByteArray, nonce: ByteArray) =
        cat(utf("wire-directory-v1"), Z, utf(name.lowercase()), Z, pub, signPub, nonce)
    fun directoryIdentity(name: String, pub: ByteArray, signPub: ByteArray) =
        cat(utf("wire-directory-identity-v1"), Z, utf(name.lowercase()), Z, pub, signPub)
    fun helloV3(name: String, pub: ByteArray, signPub: ByteArray, eph: ByteArray, nonce: ByteArray, ts: Long) =
        cat(utf("wire-peer-hello-v3"), Z, utf(name.lowercase()), Z, pub, signPub, eph, nonce,
            ByteBuffer.allocate(8).putLong(ts).array())

    private fun sortedConcat(items: List<ByteArray>): ByteArray =
        cat(*items.sortedWith { a, b -> compareUnsigned(a, b) }.toTypedArray())

    fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    fun hkdf(ikm: ByteArray, salt: ByteArray?, info: ByteArray, len: Int = 32): ByteArray {
        val g = HKDFBytesGenerator(SHA256Digest()); g.init(HKDFParameters(ikm, salt, info))
        return ByteArray(len).also { g.generateBytes(it, 0, len) }
    }

    fun sessionKey(staticShared: ByteArray, ephShared: ByteArray, nonces: List<ByteArray>, ephemerals: List<ByteArray>): ByteArray {
        val salt = sha256(cat(sortedConcat(nonces), sortedConcat(ephemerals)))
        return hkdf(cat(staticShared, ephShared), salt, utf("wire-v3-session"))
    }

    fun safetyNumber(pubA: ByteArray, signA: ByteArray, pubB: ByteArray, signB: ByteArray): String {
        val sides = listOf(cat(pubA, signA), cat(pubB, signB)).sortedWith { a, b -> compareUnsigned(a, b) }
        val d = sha256(utf("wire-safety-number-v1"), Z, sides[0], sides[1])
        return (0 until 30 step 5).joinToString(" ") { i ->
            var v = 0L
            for (j in 0 until 5) v = (v shl 8) or (d[i + j].toLong() and 0xff)
            "%05d".format(v % 100000)
        }
    }

    fun fingerprint(pub: ByteArray): String = hex(sha256(pub)).uppercase().chunked(4).joinToString(" ")

    // -- AEAD -------------------------------------------------------------
    fun seal(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: String): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)); updateAAD(utf(aad)); doFinal(plain)
        }

    fun open(key: ByteArray, nonce: ByteArray, data: ByteArray, aad: String): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)); updateAAD(utf(aad)); doFinal(data)
        }

    // -- password protection (identity backup compatible with desktop) ---
    fun scrypt(password: String, salt: ByteArray, n: Int, r: Int, p: Int): ByteArray =
        SCrypt.generate(utf(password), salt, n, r, p, 32)

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    /** cryptography.fernet with key = urlsafe_b64(secret32). */
    fun fernetEncrypt(secret: ByteArray, plain: ByteArray, time: Long = System.currentTimeMillis() / 1000,
                      iv: ByteArray = randomBytes(16)): String {
        val ct = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(secret.copyOfRange(16, 32), "AES"), IvParameterSpec(iv)); doFinal(plain)
        }
        val body = cat(byteArrayOf(0x80.toByte()), ByteBuffer.allocate(8).putLong(time).array(), iv, ct)
        return Base64.getUrlEncoder().encodeToString(cat(body, hmacSha256(secret.copyOfRange(0, 16), body)))
    }

    fun fernetDecrypt(secret: ByteArray, token: String): ByteArray {
        val raw = Base64.getUrlDecoder().decode(token)
        require(raw.size >= 57 && raw[0] == 0x80.toByte()) { "bad token" }
        val body = raw.copyOfRange(0, raw.size - 32)
        require(MessageDigest.isEqual(hmacSha256(secret.copyOfRange(0, 16), body), raw.copyOfRange(raw.size - 32, raw.size))) { "wrong password" }
        return Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(secret.copyOfRange(16, 32), "AES"), IvParameterSpec(raw.copyOfRange(9, 25)))
            doFinal(raw.copyOfRange(25, raw.size - 32))
        }
    }
}
