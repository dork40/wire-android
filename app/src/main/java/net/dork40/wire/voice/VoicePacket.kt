package net.dork40.wire.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder

const val RATE = 48_000
/** 20 ms. */
const val FRAME = 960
const val FRAME_MS = 20.0

/** Plaintext of an `audio` frame (rust/PROTOCOL.md section 10): A5 57 32, u16 number, u32 frame index, u8 flags, Opus. */
class VoicePacket(val number: Int, val time: Long, val flags: Int, val opus: ByteArray) {
    sealed interface Received {
        class Opus(val packet: VoicePacket) : Received
        /** From clients without Opus. */
        class Raw(val sound: ShortArray) : Received
    }

    fun write(): ByteArray = ByteBuffer.allocate(HEADER + opus.size).put(MAGIC).putShort(number.toShort()).putInt(time.toInt())
        .put(flags.toByte()).put(opus).array()

    companion object {
        const val SPEECH = 1
        /** Last packet of a talk spurt: nothing is missing after it. */
        const val END = 2
        private val MAGIC = byteArrayOf(0xA5.toByte(), 0x57, 0x32)
        private const val HEADER = 10

        fun read(data: ByteArray): Received? {
            if (data.size == FRAME * 2) return Received.Raw(ShortArray(FRAME).also { ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) })
            if (data.size < HEADER || (0..2).any { data[it] != MAGIC[it] }) return null
            val b = ByteBuffer.wrap(data, 3, data.size - 3)
            return Received.Opus(VoicePacket(b.short.toInt() and 0xffff, b.int.toLong() and 0xffffffffL, b.get().toInt() and 0xff, data.copyOfRange(HEADER, data.size)))
        }

        fun raw(sound: ShortArray): ByteArray = ByteBuffer.allocate(sound.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(sound) }.array()
    }
}
