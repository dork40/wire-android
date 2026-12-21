package net.dork40.wire.proto

import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer

/** A reliable byte stream: a TLS socket to the directory or a WebRTC data channel. */
interface ByteStream {
    fun write(data: ByteArray)
    /** Read up to [max] bytes; blocks; returns empty array at end of stream. */
    fun read(max: Int): ByteArray
    fun close()
    var timeoutMs: Long
}

/** Length-prefixed compact JSON frames, the same as send_frame/recv_frame in wire.py. */
object Frames {
    const val MAX_FRAME = 4_000_000
    /** Top bit of the length marks a binary "file_bin" frame: 12-byte nonce + sealed bytes (BINARY_FRAME_FLAG in wire.py). */
    const val BINARY_FLAG = 0x80000000.toInt()

    fun encode(packet: JSONObject): ByteArray {
        val raw = packet.toString().toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(4 + raw.size).putInt(raw.size).put(raw).array()
    }

    fun send(stream: ByteStream, packet: JSONObject) = stream.write(encode(packet))

    fun encodeBinary(body: ByteArray): ByteArray = ByteBuffer.allocate(4 + body.size).putInt(BINARY_FLAG or body.size).put(body).array()

    fun readExact(stream: ByteStream, size: Int): ByteArray {
        val out = ByteArray(size)
        var have = 0
        while (have < size) {
            val piece = stream.read(size - have)
            if (piece.isEmpty()) throw IOException("peer disconnected")
            System.arraycopy(piece, 0, out, have, piece.size)
            have += piece.size
        }
        return out
    }

    fun recv(stream: ByteStream): JSONObject {
        var size = ByteBuffer.wrap(readExact(stream, 4)).int
        if (size and BINARY_FLAG != 0) {
            size = size and BINARY_FLAG.inv()
            if (size <= 12 + 16 || size > MAX_FRAME) throw IOException("invalid packet size")
            val body = readExact(stream, size)
            return JSONObject().put("type", "file_bin").put("nonce", WireCrypto.b64(body.copyOf(12))).put("blob", body)
        }
        if (size < 0 || size > MAX_FRAME) throw IOException("invalid packet size")
        return JSONObject(String(readExact(stream, size), Charsets.UTF_8))
    }
}
