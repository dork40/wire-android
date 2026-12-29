package net.dork40.wire.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.VibrationEffect
import android.os.Vibrator
import net.dork40.wire.Sounds

/**
 * The ringtone and the vibration while somebody calls. It always comes out of the loudspeaker, also in the middle of a call
 * at the ear or with a headset on. How loud is up to the phone's own ring volume; silent, vibrate and Do Not Disturb count.
 */
internal object Ringer {
    private var player: MediaPlayer? = null
    private var on = false

    fun ring(ctx: Context, ring: Boolean) {
        if (ring == on) return
        on = ring
        @Suppress("DEPRECATION") val vibrator = ctx.getSystemService(Vibrator::class.java)
        if (!ring) { player?.let { runCatching { it.stop() }; it.release() }; player = null; vibrator?.cancel(); return }
        val mode = ctx.getSystemService(AudioManager::class.java).ringerMode
        if (mode == AudioManager.RINGER_MODE_NORMAL) player = Sounds.ring(ctx)
        val use = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        if (mode != AudioManager.RINGER_MODE_SILENT) runCatching { vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 1200), 0), use) }
    }
}
