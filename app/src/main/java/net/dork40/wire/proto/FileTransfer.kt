package net.dork40.wire.proto

import java.io.InputStream
import java.security.MessageDigest

/** Attachment constants and hashing shared with desktop wire.py 1.6.0. */
object FileTransfer {
    const val CHUNK_BYTES = 128 * 1024          // P2P_FILE_CHUNK_BYTES
    const val IMAGE_CHUNK_BYTES = 40 * 1024     // IMAGE_CHUNK_BYTES
    const val MAX_FILE_BYTES = 500L * 1024 * 1024
    const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
    const val WEBP_MIN_BYTES = 256 * 1024
    const val MAX_MESSAGE_CHARS = 32_000
    val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp")
    val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v")
    private val ID = Regex("[0-9a-f]{32}")
    private val SHA = Regex("[0-9a-f]{64}")

    fun validId(value: Any?) = value is String && ID.matches(value)
    fun validSha(value: Any?) = value is String && SHA.matches(value)
    fun ext(name: String) = name.substringAfterLast('.', "").lowercase()
    fun isImage(name: String) = ext(name) in IMAGE_EXTENSIONS
    fun isVideo(name: String) = ext(name) in VIDEO_EXTENSIONS

    /** Which Bitmap.CompressFormat webp_copy() may use: WEBP_LOSSLESS/WEBP_LOSSY only exist on
     *  API 30+, touching them on 29 throws NoSuchFieldError. Older phones get the legacy WEBP
     *  (lossless at quality 100). Returns the enum name and quality. */
    fun webpFormat(sdk: Int, lossless: Boolean): Pair<String, Int> = when {
        sdk >= 30 -> if (lossless) "WEBP_LOSSLESS" to 80 else "WEBP_LOSSY" to 90
        else -> "WEBP" to (if (lossless) 100 else 90)
    }

    /** Strip any path so a peer can never choose where a download lands. */
    fun safeName(value: String): String =
        value.substringAfterLast('/').substringAfterLast('\\').filter { it.code >= 32 && it !in ":*?\"<>|" }
            .trim().trimStart('.').ifEmpty { "file" }.take(180)

    fun sha256Hex(data: ByteArray) = WireCrypto.hex(MessageDigest.getInstance("SHA-256").digest(data))

    /** Fill up to [n] bytes (fewer only at end of stream). */
    fun readUpTo(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var have = 0
        while (have < n) {
            val r = input.read(buf, have, n - have)
            if (r < 0) break
            have += r
        }
        return if (have == n) buf else buf.copyOf(have)
    }

    /** Per-chunk hashes (as sent in each "chunk" frame) and the whole-file hash. */
    fun chunkHashes(input: InputStream, chunk: Int = CHUNK_BYTES): Pair<List<String>, String> {
        val whole = MessageDigest.getInstance("SHA-256")
        val out = ArrayList<String>()
        input.use {
            while (true) {
                val buf = readUpTo(it, chunk)
                if (buf.isEmpty()) break
                whole.update(buf); out.add(sha256Hex(buf))
            }
        }
        return out to WireCrypto.hex(whole.digest())
    }
}
