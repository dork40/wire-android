package net.dork40.wire

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import net.dork40.wire.voice.Outputs

/** What to play for a call and for a message: wire's own sounds (tools/sounds) or the ones set in Android. */
object Sounds {
    private const val TAG = "wire.sounds"
    private const val OLD = "messages"
    private const val WIRE = "messages_wire"
    private const val PHONE = "messages_phone"
    private val gate = PingGate()
    private val main = Handler(Looper.getMainLooper())
    private var sample: MediaPlayer? = null
    /** Held until it is over: a player nobody refers to is cleaned up in the middle of its sound. */
    private var ping: MediaPlayer? = null

    // By name: Android keeps the address in the notification channel, and numbers change with every version.
    private fun own(ctx: Context, name: Int): Uri = Uri.parse("android.resource://${ctx.packageName}/raw/${ctx.resources.getResourceEntryName(name)}")
    private val asRing = attributes(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
    private val asPing = attributes(AudioAttributes.USAGE_NOTIFICATION)
    private fun attributes(usage: Int) = AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    // ---------------------------------------------------------------- playing
    private fun ringtones(ctx: Context, wire: Boolean): List<Uri> = listOfNotNull(if (wire) own(ctx, R.raw.ring_morse) else null,
        RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_RINGTONE), RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))

    /** The ringtone, over and over, out of the loudspeaker; a sound that is gone or unreadable is skipped. */
    fun ring(ctx: Context): MediaPlayer? = ringtones(ctx, Wire.store.wireRing).firstNotNullOfOrNull { play(ctx, it, asRing, loop = true) }

    private fun play(ctx: Context, sound: Uri, use: AudioAttributes, loop: Boolean = false, done: (MediaPlayer) -> Unit = {}): MediaPlayer? {
        val p = MediaPlayer()
        return try {
            p.setAudioAttributes(use); p.setDataSource(ctx, sound); p.isLooping = loop
            // Without this Android rings at the ear while a call is there.
            if (use === asRing) Outputs.loudspeaker(ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList(), AudioDeviceInfo::getType)
                ?.let { p.preferredDevice = it }
            p.setOnCompletionListener(done)
            p.prepare(); p.start(); p
        } catch (e: Exception) { Log.w(TAG, "$sound: $e"); p.release(); null }
    }

    private val stop = Runnable { sample?.let { runCatching { it.stop() }; it.release() }; sample = null }

    /** Plays a choice in the settings once. */
    fun sample(ctx: Context, ring: Boolean, wire: Boolean) {
        main.removeCallbacks(stop); stop.run()
        sample = if (ring) ringtones(ctx, wire).firstNotNullOfOrNull { play(ctx, it, asRing) } else message(ctx, wire)?.let { play(ctx, it, asPing) }
        main.postDelayed(stop, 5_000) // some ringtones go on for minutes
    }

    private fun message(ctx: Context, wire: Boolean): Uri? = if (wire) own(ctx, R.raw.ping_w)
        else ctx.getSystemService(NotificationManager::class.java).getNotificationChannel(PHONE)?.sound ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

    // ---------------------------------------------------------------- messages
    /** One ping for several messages in a row. */
    fun mayPing() = gate.pass(SystemClock.elapsedRealtime())

    /** A message for another chat than the one on screen: no notification, only the sound. Follows what Android's settings say about ours. */
    fun ping(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java); val channel = nm.getNotificationChannel(channel(ctx)) ?: return
        val quiet = ctx.getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_NORMAL ||
            nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL || channel.importance < NotificationManager.IMPORTANCE_DEFAULT
        if (quiet || !mayPing()) return
        channel.sound?.let { ping?.release(); ping = play(ctx, it, asPing) { p -> p.release(); if (ping === p) ping = null } }
    }

    /**
     * The channel for messages. Android never changes the sound of a channel that exists, so each choice has its own. What the user
     * had set for the other one goes along: how important, vibration, silent.
     */
    fun channel(ctx: Context): String {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val old = nm.getNotificationChannel(OLD)
        // Somebody who has given messages a sound of their own in Android keeps it.
        if (old?.sound != null && old.sound != RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)) Wire.store.wirePing = false
        val id = if (Wire.store.wirePing) WIRE else PHONE
        if (nm.getNotificationChannel(id) == null) {
            val before = old ?: nm.getNotificationChannel(if (id == WIRE) PHONE else WIRE)
            nm.createNotificationChannel(NotificationChannel(id, "Messages", before?.importance ?: NotificationManager.IMPORTANCE_HIGH).apply {
                val sound = if (id == WIRE) own(ctx, R.raw.ping_w) else old?.sound ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                setSound(if (before != null && before.sound == null) null else sound, asPing)
                if (before != null) { enableVibration(before.shouldVibrate()); enableLights(before.shouldShowLights()); lockscreenVisibility = before.lockscreenVisibility }
            })
        }
        for (other in listOf(OLD, WIRE, PHONE)) if (other != id && nm.getNotificationChannel(other) != null) nm.deleteNotificationChannel(other)
        return id
    }
}

/** Lets the first ping through and then none for a few seconds. */
class PingGate(private val quietMs: Long = 4_000) {
    private var last: Long? = null
    fun pass(now: Long): Boolean { if (last?.let { now - it < quietMs } == true) return false; last = now; return true }
}

/** What a new message from somebody else does. */
enum class Alert { NOTHING, PING, NOTIFICATION;
    companion object {
        fun of(foreground: Boolean, chatOnScreen: Boolean, dnd: Boolean) = when {
            dnd || (foreground && chatOnScreen) -> NOTHING
            foreground -> PING
            else -> NOTIFICATION
        }
    }
}
