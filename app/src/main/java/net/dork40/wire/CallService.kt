package net.dork40.wire

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import net.dork40.wire.voice.CallView
import net.dork40.wire.voice.Calls

/**
 * Foreground service of type microphone. It runs exactly while there is a call, from the first ring on: Android lets it
 * start only while the app is on screen, and the other side may answer after you have left the app.
 */
class CallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Wire.init(this); Notify.channels(this)
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(ID, notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(ID, notification(this))
        } catch (e: Exception) { // Android refuses the microphone service: no call without it
            android.util.Log.w("wire.voice", "call service: $e")
            Calls.hangUp(); stopSelf(); return START_NOT_STICKY
        }
        running = this
        // The call was over before the service had started.
        if (!starting && !Calls.view.active) stopSelf()
        starting = false
        return START_NOT_STICKY
    }

    override fun onDestroy() { running = null; if (Calls.view.active) Calls.hangUp(); super.onDestroy() }

    companion object {
        private const val ID = 3
        private var running: CallService? = null
        private var starting = false
        private var shown: Any? = null

        fun start(ctx: Context) { starting = true; shown = null; ctx.startForegroundService(Intent(ctx, CallService::class.java)) }
        fun stop(ctx: Context) { starting = false; if (running != null) { running = null; shown = null; ctx.stopService(Intent(ctx, CallService::class.java)) } }

        fun update(ctx: Context) {
            val v = Calls.view
            val now = listOf(v.people.map { it.name }, v.startedAt, words(v))
            if (running == null || now == shown) return
            shown = now
            runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID, notification(ctx)) }
        }

        private fun words(v: CallView) = when {
            v.held -> "On hold: phone call"
            v.startedAt == null || v.state(v.startedAt) == "Reconnecting…" -> v.state(SystemClock.elapsedRealtime()).ifEmpty { "Connecting…" }
            v.muted || v.deafened -> "Voice call, muted"
            else -> "Voice call"
        }

        private fun notification(ctx: Context): Notification {
            val v = Calls.view
            val who = v.group ?: v.people.joinToString { it.name }.ifEmpty { "wire" }
            val open = PendingIntent.getActivity(ctx, 30, Intent(ctx, MainActivity::class.java).putExtra("call", true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val end = PendingIntent.getBroadcast(ctx, 31, Intent(ctx, CallReceiver::class.java).setAction("hangup"), PendingIntent.FLAG_IMMUTABLE)
            val b = Notification.Builder(ctx, Notify.CALL_CHANNEL).setSmallIcon(R.drawable.ic_stat).setOngoing(true).setContentTitle(who).setContentText(words(v))
                .setContentIntent(open).setCategory(Notification.CATEGORY_CALL).setOnlyAlertOnce(true)
            v.startedAt?.let { b.setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - it)).setShowWhen(true).setUsesChronometer(true) }
            if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setStyle(Notification.CallStyle.forOngoingCall(Person.Builder().setName(who).setImportant(true).build(), end))
            else b.addAction(Notification.Action.Builder(null, "Hang up", end).build())
            return b.build()
        }
    }
}

/** Buttons of the call notifications that do not need the app on screen. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Wire.init(context)
        when (intent.action) {
            "hangup" -> Calls.hangUp()
            "decline" -> intent.getStringExtra("name")?.let { Calls.decline(it.lowercase()) }
        }
    }
}
