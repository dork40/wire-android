package net.dork40.wire.proto

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileBinTest {
    private class Pipe : ByteStream {
        val buf = java.io.ByteArrayOutputStream(); var pos = 0
        override var timeoutMs = 0L
        override fun write(data: ByteArray) = buf.write(data)
        override fun read(max: Int): ByteArray { val all = buf.toByteArray(); val n = minOf(max, all.size - pos); return all.copyOfRange(pos, pos + n).also { pos += n } }
        override fun close() {}
    }

    @Test fun binaryChunkRoundTrip() {
        val s = Session("p", ByteArray(32), ByteArray(32), WireCrypto.randomBytes(32), setOf("file-bin"))
        assertTrue(s.binaryFiles)
        val chunk = WireCrypto.randomBytes(FileTransfer.CHUNK_BYTES)
        val pipe = Pipe()
        pipe.write(Frames.encodeBinary(s.fileBin(JSONObject().put("kind", "chunk").put("offset", 7), chunk)))
        assertTrue("overhead ${pipe.buf.size() - chunk.size}", pipe.buf.size() - chunk.size < 100)
        Frames.send(pipe, JSONObject().put("type", "msg"))
        val p = Frames.recv(pipe)
        assertEquals("file_bin", p.getString("type"))
        assertTrue(s.acceptNonce(p.opt("nonce")))
        val (head, data) = s.openFileBin(p.get("blob") as ByteArray)
        assertEquals(7, head.getInt("offset"))
        assertArrayEquals(chunk, data)
        assertEquals("msg", Frames.recv(pipe).getString("type"))
    }
}
