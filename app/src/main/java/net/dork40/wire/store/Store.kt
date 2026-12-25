package net.dork40.wire.store

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import net.dork40.wire.net.DEFAULT_PORT
import net.dork40.wire.net.DirectoryPins
import net.dork40.wire.proto.Identity
import net.dork40.wire.proto.WireCrypto.b64
import net.dork40.wire.proto.WireCrypto.unb64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Everything secret is sealed with an AES-256-GCM key that never leaves Android Keystore
 * (hardware-backed where the phone has it). No plaintext keys or messages touch disk.
 */
class Vault(context: Context) {
    private val alias = "wire-vault-v1"
    private val dir = File(context.noBackupFilesDir, "vault").apply { mkdirs() }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return gen.generateKey()
    }

    fun seal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        return c.iv + c.doFinal(plain)
    }

    fun open(sealed: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12))
        return c.doFinal(sealed, 12, sealed.size - 12)
    }

    fun write(name: String, plain: ByteArray) {
        val tmp = File(dir, "$name.tmp"); tmp.writeBytes(seal(plain)); tmp.renameTo(File(dir, name))
    }
    fun read(name: String): ByteArray? = File(dir, name).takeIf { it.exists() }?.let { runCatching { open(it.readBytes()) }.getOrNull() }
    fun delete(name: String) { File(dir, name).delete() }
    fun wipe() { dir.listFiles()?.forEach { it.delete() } }
}

class Store(context: Context) {
    val vault = Vault(context)
    private val prefs: SharedPreferences = context.getSharedPreferences("wire", Context.MODE_PRIVATE)

    // -- identity -----------------------------------------------------------
    class Account(val identity: Identity, val record: JSONObject?, val secret: ByteArray?)

    fun saveAccount(identity: Identity, record: JSONObject?, secret: ByteArray?) {
        vault.write("identity", JSONObject().apply {
            put("name", identity.name); put("x", b64(identity.xPriv)); put("ed", b64(identity.edPriv))
            record?.let { put("record", it) }; secret?.let { put("secret", b64(it)) }
        }.toString().toByteArray())
    }

    fun loadAccount(): Account? {
        val o = vault.read("identity")?.let { JSONObject(String(it)) } ?: return null
        return Account(Identity(o.getString("name"), unb64(o.getString("x")), unb64(o.getString("ed"))),
            o.optJSONObject("record"), o.optString("secret").takeIf { it.isNotEmpty() }?.let { unb64(it) })
    }

    fun signOut() { vault.wipe(); prefs.edit().remove("peers").apply() }

    // -- settings -----------------------------------------------------------
    var host: String
        get() = prefs.getString("host", DEFAULT_HOST)!!
        set(v) = prefs.edit().putString("host", v).apply()
    var port: Int
        get() = prefs.getInt("port", DEFAULT_PORT)
        set(v) = prefs.edit().putInt("port", v).apply()
    /** Phone screen share: "auto" (like desktop /share --quality auto) or "manual" (fixed 720p30). */
    var shareQuality: String
        get() = prefs.getString("share_quality", "auto")!!
        set(v) = prefs.edit().putString("share_quality", v).apply()
    var webp: Boolean
        get() = prefs.getBoolean("webp", true)
        set(v) = prefs.edit().putBoolean("webp", v).apply()
    var autoAccept: Boolean
        get() = prefs.getBoolean("auto_accept", true)
        set(v) = prefs.edit().putBoolean("auto_accept", v).apply()
    var autoImages: Boolean
        get() = prefs.getBoolean("auto_images", true)
        set(v) = prefs.edit().putBoolean("auto_images", v).apply()
    var dnd: Boolean
        get() = prefs.getBoolean("dnd", false)
        set(v) = prefs.edit().putBoolean("dnd", v).apply()
    var groupInvites: Boolean
        get() = prefs.getBoolean("group_invites", true)
        set(v) = prefs.edit().putBoolean("group_invites", v).apply()
    /** wire's own ringtone and message sound, or the phone's. */
    var wireRing: Boolean
        get() = prefs.getBoolean("wire_ring", true)
        set(v) = prefs.edit().putBoolean("wire_ring", v).apply()
    var wirePing: Boolean
        get() = prefs.getBoolean("wire_ping", true)
        set(v) = prefs.edit().putBoolean("wire_ping", v).apply()
    var stayOnline: Boolean
        get() = prefs.getBoolean("stay_online", false)
        set(v) = prefs.edit().putBoolean("stay_online", v).apply()
    var secureScreen: Boolean
        get() = prefs.getBoolean("secure_screen", false)
        set(v) = prefs.edit().putBoolean("secure_screen", v).apply()

    val pins = object : DirectoryPins {
        override fun get(endpoint: String): String? = prefs.getString("pin:$endpoint", null)
        override fun put(endpoint: String, key: String) { prefs.edit().putString("pin:$endpoint", key).apply() }
    }

    /** TOFU peer identities (contacts "identities" on desktop). Public keys only. */
    fun peerIdentity(name: String): Pair<String, String>? =
        prefs.getString("peer:${name.lowercase()}", null)?.split(" ")?.let { it[0] to it[1] }
    fun savePeerIdentity(name: String, pub: String, signPub: String) =
        prefs.edit().putString("peer:${name.lowercase()}", "$pub $signPub").apply()

    // -- history (sealed per chat) ---------------------------------------------
    fun loadHistory(chat: String): JSONArray =
        vault.read("h-" + fileKey(chat))?.let { JSONArray(String(it)) } ?: JSONArray()
    fun saveHistory(chat: String, records: JSONArray) = vault.write("h-" + fileKey(chat), records.toString().toByteArray())
    fun chatIndex(): JSONObject = vault.read("chats")?.let { JSONObject(String(it)) } ?: JSONObject()
    fun saveChatIndex(index: JSONObject) = vault.write("chats", index.toString().toByteArray())
    private fun fileKey(chat: String) = chat.lowercase().map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("")

    companion object {
        const val DEFAULT_HOST = "wirecmd.ddns.net"
    }
}
