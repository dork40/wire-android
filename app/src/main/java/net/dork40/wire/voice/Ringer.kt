package net.dork40.wire.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import net.dork40.wire.Sounds
import net.dork40.wire.Wire

/**
 * The ringtone and the vibration while somebody calls. It always comes out of the loudspeaker, also in the middle of a call
 * at the ear or with a headset on. How loud is up to the phone's own ring volume; silent, vibrate and Do Not Disturb count.
 */
internal object Ringer {
    private const val TAG = "wire.voice"
    private var player: MediaPlayer? = null
    private var on = false

    fun ring(ctx: Context, ring: Boolean) {
        if (ring == on) return
        on = ring
        @Suppress("DEPRECATION") val vibrator = ctx.getSystemService(Vibrator::class.java)
        if (!ring) { player?.let { runCatching { it.stop() }; it.release() }; player = null; vibrator?.cancel(); return }
        val use = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val audio = ctx.getSystemService(AudioManager::class.java)
        if (audio.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
            val own = Sounds.ring?.takeIf { Wire.store.wireSounds }?.let { Sounds.uri(ctx, it) }
            // A ringtone of the phone can be gone or unreadable: then the next one.
            player = listOfNotNull(own, RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_RINGTONE),
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)).firstNotNullOfOrNull { start(ctx, audio, it, use) }
        }
        if (audio.ringerMode != AudioManager.RINGER_MODE_SILENT)
            runCatching { vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 1200), 0), use) }
    }

    private fun start(ctx: Context, audio: AudioManager, sound: Uri, use: AudioAttributes): MediaPlayer? {
        val p = MediaPlayer()
        return try {
            p.setAudioAttributes(use); p.setDataSource(ctx, sound); p.isLooping = true
            // Without this Android rings at the ear while a call is there.
            speaker(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList(), AudioDeviceInfo::getType)?.let { p.preferredDevice = it }
            p.prepare(); p.start(); p
        } catch (e: Exception) { Log.w(TAG, "ringtone: $e"); p.release(); null }
    }

    fun <T> speaker(outputs: List<T>, type: (T) -> Int): T? = outputs.firstOrNull { type(it) == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
}
