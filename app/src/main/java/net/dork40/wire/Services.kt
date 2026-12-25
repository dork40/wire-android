package net.dork40.wire

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.dork40.wire.net.PcObserver
import net.dork40.wire.net.Rtc
import net.dork40.wire.net.Sdp
import net.dork40.wire.proto.FrameGaps
import org.json.JSONObject
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack

/** Viewing a desktop screen share: the desktop offers over the encrypted room; we answer with WebRTC video. */
object ShareSession {
    var id by mutableStateOf<String?>(null)
    var peer by mutableStateOf("")
    var state by mutableStateOf("")
    var track by mutableStateOf<VideoTrack?>(null)
    var relayed by mutableStateOf(false)
    private var pc: PeerConnection? = null

    fun start(shareId: String) {
        val (from, offer) = Wire.shareOffer(shareId) ?: return
        if (!Wire.answerShare(shareId, true)) return
        stopLocal()
        id = shareId; peer = from; state = "Connecting"; relayed = false
        val gaps = FrameGaps()
        Thread {
            try {
                val obs = object : PcObserver() {
                    override fun onTrack(transceiver: RtpTransceiver?) {
                        val t = transceiver?.receiver?.track()
                        if (t is VideoTrack && t.kind() == MediaStreamTrack.VIDEO_TRACK_KIND) {
                            t.addSink { gaps.frame(SystemClock.elapsedRealtime()) }
                            Wire.ui { track = t; state = "Live" }
                        }
                    }
                    override fun onConnectionChange(state: PeerConnection.PeerConnectionState?) {
                        if (state == PeerConnection.PeerConnectionState.FAILED || state == PeerConnection.PeerConnectionState.CLOSED)
                            Wire.ui { if (id == shareId) this@ShareSession.state = "Ended" }
                    }
                }
                val conn = Rtc.factory.createPeerConnection(Rtc.config(), obs) ?: throw IllegalStateException("WebRTC unavailable")
                obs.onPath = { Wire.ui { if (id == shareId) relayed = obs.route == net.dork40.wire.proto.Route.RELAY } }
                pc = conn
                Sdp.setRemote(conn, SessionDescription(SessionDescription.Type.fromCanonicalForm(offer.optString("type", "offer")), offer.getString("sdp")))
                val answer = Sdp.localComplete(conn, obs, offer = false)
                Wire.sendShareControl(from, JSONObject().put("kind", "webrtc_answer").put("id", shareId)
                    .put("answer", JSONObject().put("sdp", answer).put("type", "answer")))
                logStats(conn, gaps)
            } catch (e: Exception) {
                Log.w("wire.share", "share failed: $e")
                Wire.ui { state = "Could not open the share: ${e.message}" }
            }
        }.start()
    }

    /** One line now and then in logcat: what really arrives, which decoder shows it and what holds it up. */
    private fun logStats(conn: PeerConnection, gaps: FrameGaps) {
        while (pc === conn) {
            Thread.sleep(5000)
            if (pc !== conn) return
            val (fps, longest) = gaps.take(SystemClock.elapsedRealtime())
            runCatching { conn.getStats { r ->
                val s = r.statsMap.values.firstOrNull { it.type == "inbound-rtp" && it.members["kind"] == "video" }?.members ?: return@getStats
                val pair = r.statsMap.values.firstOrNull { it.type == "candidate-pair" && it.members["nominated"] == true }?.members
                val local = r.statsMap[pair?.get("localCandidateId")]?.members
                val held = (s["jitterBufferDelay"] as? Double ?: 0.0) * 1000 / maxOf(1L, (s["jitterBufferEmittedCount"] as? java.math.BigInteger)?.toLong() ?: 1L)
                Log.i("wire.share", "watching %sx%s %.1f fps, longest gap %d ms (arrived %s, decoded %s, dropped %s, jitter %s s), %s bytes, lost %s, repeats asked %s, keyframes asked %s, got %s, buffer %.0f ms, round trip %s s, over %s, decoder %s".format(
                    s["frameWidth"], s["frameHeight"], fps, longest, s["framesReceived"], s["framesDecoded"], s["framesDropped"], s["jitter"], s["bytesReceived"], s["packetsLost"], s["nackCount"], s["pliCount"], s["keyFramesDecoded"], held,
                    pair?.get("currentRoundTripTime"), local?.get("networkType"), s["decoderImplementation"]))
            } }
        }
    }

    private fun stopLocal() {
        val old = pc; pc = null; track = null
        old?.let { Thread { runCatching { it.close() } }.start() }
    }

    /** User closed the viewer. */
    fun stop() {
        val current = id ?: return
        stopLocal(); id = null
        Wire.shareEnded(current)
    }

    /** The sharer stopped. */
    fun stopped(shareId: String) = Wire.ui { if (id == shareId) { stopLocal(); state = "${peer} stopped sharing" } }
}

/** Message notifications: only while "Stay online" is on and the app is not on screen. */
object Notify {
    private const val CHANNEL = "messages"
    private const val OWN_CHANNEL = "messages_wire"
    private val messages get() = if (Sounds.message != null && Wire.store.wireSounds) OWN_CHANNEL else CHANNEL
    private const val SERVICE_CHANNEL = "online"
    const val CALL_CHANNEL = "call"
    private const val RING_CHANNEL = "ring"
    private const val RING_ID = 4
    private var ringing: String? = null
    /** Only our own notification may answer a call: other apps can start the activity, but do not know this. */
    val answerToken: String = net.dork40.wire.proto.WireCrypto.newId()

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH))
        // Android never changes the sound of a channel that exists, so wire's own sound has a channel of its own.
        Sounds.message?.let { nm.createNotificationChannel(NotificationChannel(OWN_CHANNEL, "Messages, wire's sound", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(Sounds.uri(ctx, it), android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build()) }) }
        nm.createNotificationChannel(NotificationChannel(CALL_CHANNEL, "Running call", NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) })
        // wire plays the phone's ringtone itself, so that it stops the moment somebody answers.
        nm.createNotificationChannel(NotificationChannel(RING_CHANNEL, "Incoming calls", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null); enableVibration(false) })
        nm.createNotificationChannel(NotificationChannel(SERVICE_CHANNEL, "Staying online", NotificationManager.IMPORTANCE_MIN))
    }

    fun message(chat: Chat, msg: Msg) {
        if (Wire.foreground || !Wire.store.stayOnline || Wire.store.dnd) return
        val ctx = Wire.ctx
        val open = PendingIntent.getActivity(ctx, chat.key.hashCode(), Intent(ctx, MainActivity::class.java).putExtra("chat", chat.key)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val body = msg.attachment?.let { "Sent ${it.name}" } ?: msg.text
        val n = Notification.Builder(ctx, messages).setSmallIcon(R.drawable.ic_stat).setContentTitle(if (chat.group) "${chat.title} · ${msg.from}" else chat.title)
            .setContentText(body.take(200)).setAutoCancel(true).setContentIntent(open).build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(chat.key.hashCode(), n) }
    }

    /** Somebody calls while wire is not on screen; null takes the notification away. */
    fun incomingCall(ctx: Context, name: String?, adding: Boolean) {
        if (name == ringing) return
        ringing = name
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (name == null) { nm.cancel(RING_ID); return }
        channels(ctx)
        fun open(code: Int, more: Intent.() -> Unit) = PendingIntent.getActivity(ctx, code, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).apply(more),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val show = open(40) {}
        val answer = open(41) { putExtra("answer", name).putExtra("token", answerToken) }
        val decline = PendingIntent.getBroadcast(ctx, 42, Intent(ctx, CallReceiver::class.java).setAction("decline").putExtra("name", name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(ctx, RING_CHANNEL).setSmallIcon(R.drawable.ic_stat).setContentTitle(name).setContentText(if (adding) "wants to join your call" else "Voice call")
            .setOngoing(true).setCategory(Notification.CATEGORY_CALL).setContentIntent(show).setFullScreenIntent(show, true).setTimeoutAfter(90_000)
        if (Build.VERSION.SDK_INT >= 31) b.setStyle(Notification.CallStyle.forIncomingCall(android.app.Person.Builder().setName(name).setImportant(true).build(), decline, answer))
        else b.addAction(Notification.Action.Builder(null, "Decline", decline).build()).addAction(Notification.Action.Builder(null, "Answer", answer).build())
        runCatching { nm.notify(RING_ID, b.build()) }.onFailure { Log.w("wire.voice", "call notification: $it") }
    }

    fun missedCall(ctx: Context, name: String) {
        if (Wire.foreground || Wire.store.dnd) return
        val key = Wire.dmKey(name)
        val open = PendingIntent.getActivity(ctx, key.hashCode(), Intent(ctx, MainActivity::class.java).putExtra("chat", key)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(key.hashCode(), Notification.Builder(ctx, messages).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(name).setContentText("Missed voice call").setAutoCancel(true).setContentIntent(open).build()) }
    }

    fun clear(chat: Chat) = runCatching { Wire.ctx.getSystemService(NotificationManager::class.java).cancel(chat.key.hashCode()) }

    fun serviceNotification(ctx: Context): Notification = Notification.Builder(ctx, SERVICE_CHANNEL).setSmallIcon(R.drawable.ic_stat)
        .setContentTitle("wire is online").setContentText("Friends can reach you directly.")
        .setContentIntent(PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
}

/** Keeps the directory session and peer channels alive while the app is in the background (opt-in). */
class OnlineService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Wire.init(this)
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, Notify.serviceNotification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        else startForeground(1, Notify.serviceNotification(this))
        Wire.goOnline()
        return START_STICKY
    }

    companion object {
        fun sync(ctx: Context) {
            val i = Intent(ctx, OnlineService::class.java)
            if (Wire.store.stayOnline && Wire.me != null) ctx.startForegroundService(i) else ctx.stopService(i)
        }
    }
}
