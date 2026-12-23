package net.dork40.wire.voice

/** libopus through src/main/cpp/opus_jni.c. 48 kHz mono, 20 ms. */
internal object Opus {
    init { System.getProperty("wire.opus")?.let { System.load(it) } ?: System.loadLibrary("wireopus") }
    external fun encoder(complexity: Int): Long
    external fun tune(encoder: Long, bitrate: Int, loss: Int)
    external fun encode(encoder: Long, sound: ShortArray): ByteArray?
    external fun freeEncoder(encoder: Long)
    external fun decoder(): Long
    external fun decode(decoder: Long, packet: ByteArray?, repair: Boolean, out: ShortArray): Int
    external fun freeDecoder(decoder: Long)
}
