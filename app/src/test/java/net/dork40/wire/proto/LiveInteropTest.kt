package net.dork40.wire.proto

import net.dork40.wire.net.DirectoryLogin
import net.dork40.wire.net.DirectoryPins
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

/**
 * Live interop with the desktop code: runs wire-server.py and a wire.Wire peer
 * (tools/peer_harness.py). Skipped unless WIRE_SRC points at a wire checkout with
 * a Python that has its requirements (WIRE_PYTHON, default WIRE_SRC/.venv/bin/python).
 */
class LiveInteropTest {
    private val src = System.getProperty("wire.src").orEmpty().ifEmpty { System.getenv("WIRE_SRC").orEmpty() }
    private val python = System.getenv("WIRE_PYTHON") ?: "$src/.venv/bin/python"
    private val tools = File(System.getProperty("user.dir")).resolve("../tools").canonicalFile

    private fun freePort() = ServerSocket(0).use { it.localPort }
    private fun start(vararg args: String, env: Map<String, String> = emptyMap()): Pair<Process, BufferedReader> {
        val pb = ProcessBuilder(python, *args).redirectErrorStream(true)
        pb.environment().putAll(env + ("WIRE_SRC" to src) + ("PYTHONUNBUFFERED" to "1"))
        val p = pb.start()
        return p to p.inputStream.bufferedReader()
    }
    private fun BufferedReader.waitFor(prefix: String): String {
        val seen = StringBuilder()
        while (true) { val line = readLine() ?: error("process ended before $prefix:\n$seen"); if (line.startsWith(prefix)) return line; seen.appendLine(line) }
    }

    private val pins = object : DirectoryPins {
        val map = HashMap<String, String>()
        override fun get(endpoint: String) = map[endpoint]
        override fun put(endpoint: String, key: String) { map[endpoint] = key }
    }

    @Test fun directoryLoginBackupAndRestore() {
        assumeTrue(src.isNotEmpty() && File(python).exists())
        val port = freePort()
        val state = Files.createTempDirectory("wire-state").toFile()
        val (server, out) = start("$src/wire-server.py", env = mapOf("WIRE_STATE" to state.path, "WIRE_HOST" to "127.0.0.1", "WIRE_PORT" to "$port"))
        try {
            repeat(50) { if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return@repeat; Thread.sleep(200) }
            val me = Identity.generate("Droid")
            val (tls, dirKey, ready) = DirectoryLogin.connect(me, "127.0.0.1", port, pins)
            assertEquals("ready", ready.getString("type"))
            assertEquals(32, dirKey.size)
            val salt = WireCrypto.randomBytes(16)
            val secret = WireCrypto.scrypt("pw for test", salt, 1 shl 14, 8, 5)
            Frames.send(tls, DirectoryLogin.backupPacket(DirectoryLogin.accountRecord(me, secret, salt), secret))
            var reply: JSONObject
            do { reply = Frames.recv(tls) } while (reply.optString("type") != "identity_backup_saved" && reply.optString("type") != "error")
            assertEquals("identity_backup_saved", reply.getString("type"))
            tls.close()
            val (account, secret2) = DirectoryLogin.fetchBackup("127.0.0.1", port, pins, "droid", "pw for test")
            val restored = DirectoryLogin.identityFromRecord(account, secret2)
            assertTrue(restored.xPub.contentEquals(me.xPub) && restored.edPub.contentEquals(me.edPub))
        } finally { server.destroy() }
    }

    @Test fun handshakeAndFramesWithDesktopPeer() {
        assumeTrue(src.isNotEmpty() && File(python).exists())
        val port = freePort()
        val (proc, out) = start("${tools.path}/peer_harness.py", "$port")
        try {
            out.waitFor("READY")
            val sock = Socket("127.0.0.1", port)
            val stream = object : ByteStream {
                override var timeoutMs: Long = 0
                    set(v) { field = v; sock.soTimeout = v.toInt() }
                override fun write(data: ByteArray) { sock.getOutputStream().write(data) }
                override fun read(max: Int): ByteArray { val b = ByteArray(max); val n = sock.getInputStream().read(b); return if (n <= 0) ByteArray(0) else b.copyOf(n) }
                override fun close() = sock.close()
            }
            val me = Identity.generate("Droid")
            val session = Handshake.run(me, stream, "desk")
            val safety = out.waitFor("SAFETY").removePrefix("SAFETY ")
            assertEquals(safety, WireCrypto.safetyNumber(me.xPub, me.edPub, session.peerPub, session.peerSignPub))
            val id = WireCrypto.newId()
            Frames.send(stream, session.message("hello desktop", id))
            assertEquals("GOT hello desktop", out.waitFor("GOT"))
            val echo = Frames.recv(stream)
            assertTrue(session.acceptNonce(echo.getString("nonce")))
            assertEquals("HELLO DESKTOP", String(session.open(echo, Session.AAD_MESSAGE)))
            assertEquals(id, echo.getString("id"))
            val control = JSONObject(String(session.open(Frames.recv(stream), Session.AAD_CONTROL)))
            assertEquals("message_read", control.getString("kind"))
            Frames.send(stream, session.file(JSONObject().put("kind", "end").put("id", id).put("size", 0)))
            assertTrue(out.waitFor("FILE").contains("\"kind\":\"end\""))
            assertTrue(session.binaryFiles)
            stream.write(Frames.encodeBinary(session.fileBin(JSONObject().put("kind", "chunk").put("id", id).put("offset", 0), "raw bytes".toByteArray())))
            assertEquals("BIN chunk raw bytes", out.waitFor("BIN"))
            stream.close()
        } finally { proc.destroy() }
    }
}
