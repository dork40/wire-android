package net.dork40.wire

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.ComponentCallbacks
import android.content.res.Configuration
import android.hardware.display.VirtualDisplay
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.dork40.wire.net.PcObserver
import net.dork40.wire.net.Rtc
import net.dork40.wire.net.Sdp
import net.dork40.wire.proto.WireCrypto
import org.json.JSONObject
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.RtpParameters
import net.dork40.wire.proto.ShareQuality
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

/**
 * Sharing this phone's screen with a desktop peer. Same signalling as desktop /share:
 * webrtc_offer {id, offer{id,sdp,type,resolution,fps,codec}} over the encrypted room,
 * the viewer answers with webrtc_answer; either side ends with webrtc_stop / webrtc_decline.
 */
object PhoneShare {
    var id by mutableStateOf<String?>(null)
    var peer by mutableStateOf("")
    var state by mutableStateOf("")
    private var pc: PeerConnection? = null
    private var capturer: ScreenCapturerAndroid? = null
    private var source: VideoSource? = null
    private var track: VideoTrack? = null
    private var helper: SurfaceTextureHelper? = null
    private var turned: ComponentCallbacks? = null

    /** Called by ShareService once it is in the foreground with the projection grant. */
    fun begin(ctx: Context, to: String, grant: Intent) {
        stopLocal()
        val shareId = WireCrypto.newId()
        Wire.ui { id = shareId; peer = to; state = "Waiting for $to to accept" }
        Thread {
            try {
                val dm = ctx.resources.displayMetrics
                val plan = ShareQuality.plan(Wire.store.shareQuality, dm.widthPixels, dm.heightPixels, onCellular(ctx))
                val w = plan.width; val h = plan.height; val fps = plan.fps
                Rtc.init(ctx)
                val cap = ScreenCapturerAndroid(grant, object : MediaProjection.Callback() {
                    override fun onStop() { stop() }
                })
                // libwebrtc never lowers the resolution of "screencast" sources, it only drops frames (2-3 fps on
                // mobile data), so auto sends ordinary video that may scale down; manual keeps every pixel.
                val src = Rtc.factory.createVideoSource(!plan.auto)
                val th = SurfaceTextureHelper.create("wire-screen", Rtc.egl.eglBaseContext)
                cap.initialize(th, ctx.applicationContext, src.capturerObserver)
                cap.startCapture(w, h, fps)
                val vt = Rtc.factory.createVideoTrack("screen", src)
                capturer = cap; source = src; helper = th; track = vt
                followRotation(ctx.applicationContext, cap, th, w, h)
                val obs = object : PcObserver() {
                    override fun onConnectionChange(s: PeerConnection.PeerConnectionState?) {
                        when (s) {
                            PeerConnection.PeerConnectionState.CONNECTED -> Wire.ui { if (id == shareId) state = "Live · $to is watching" }
                            PeerConnection.PeerConnectionState.FAILED -> stop(say = "Connection failed")
                            else -> {}
                        }
                    }
                }
                val conn = Rtc.factory.createPeerConnection(Rtc.config(), obs) ?: throw IllegalStateException("WebRTC unavailable")
                pc = conn
                val tr = conn.addTransceiver(vt, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY))
                // Auto lets WebRTC trade resolution and frame rate against bandwidth/CPU (BALANCED);
                // manual keeps the chosen resolution and drops frames instead.
                runCatching {
                    val p = tr.sender.parameters
                    p.degradationPreference = if (plan.auto) RtpParameters.DegradationPreference.BALANCED else RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
                    // Capture follows the display (up to 120 Hz); more than 60 only costs battery.
                    p.encodings.forEach { it.maxBitrateBps = plan.maxBitrate ?: ShareQuality.WIFI_MAX_BPS; it.maxFramerate = if (onCellular(ctx)) plan.fps else 60 }
                    tr.sender.parameters = p
                }
                // WebRTC starts at 300 kbps and a mostly still screen never sends enough to raise that, which left the
                // picture at 318x720 on good Wi-Fi: begin higher, it still backs off when the line is slower.
                conn.setBitrate(null, plan.startBitrate, plan.maxBitrate ?: ShareQuality.WIFI_MAX_BPS)
                val sdp = Sdp.localComplete(conn, obs, offer = true)
                Log.i("wire.share", "offering " + Regex("a=rtpmap:\\d+ (\\w+)/90000").findAll(sdp).map { it.groupValues[1] }.distinct().joinToString())
                val offer = JSONObject().put("id", shareId).put("sdp", sdp).put("type", "offer")
                    .put("resolution", org.json.JSONArray().put(w).put(h)).put("fps", fps).put("codec", "auto").put("quality", plan.name)
                Wire.sendShareControl(to, JSONObject().put("kind", "webrtc_offer").put("id", shareId).put("offer", offer))
                logStats(conn, shareId)
            } catch (e: Exception) {
                Log.w("wire.share", "phone share failed: $e")
                stop(notify = false, say = "Could not share: ${e.message}")
            }
        }.start()
    }

    /** One line now and then in logcat: what is really sent and what holds it back. */
    private fun logStats(conn: PeerConnection, shareId: String) {
        while (id == shareId && pc === conn) {
            Thread.sleep(5000)
            if (pc !== conn) return
            runCatching { conn.getStats { r ->
                val out = r.statsMap.values.firstOrNull { it.type == "outbound-rtp" }?.members ?: return@getStats
                val pair = r.statsMap.values.firstOrNull { it.type == "candidate-pair" && it.members["nominated"] == true }?.members
                Log.i("wire.share", "sending ${out["frameWidth"]}x${out["frameHeight"]} ${out["framesPerSecond"]} fps, target ${out["targetBitrate"]}, " +
                    "line ${pair?.get("availableOutgoingBitrate")}, held back by ${out["qualityLimitationReason"]}, encoder ${out["encoderImplementation"]}")
            } }
        }
    }

    private fun onCellular(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    }

    /** Turn the capture with the phone. ScreenCapturerAndroid.changeCaptureFormat makes a second virtual display,
     *  which Android 14+ refuses, so resize the one it has. */
    private fun followRotation(ctx: Context, cap: ScreenCapturerAndroid, th: SurfaceTextureHelper, w: Int, h: Int) {
        fun wide() = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val short = minOf(w, h); val long = maxOf(w, h)
        var last = w > h
        val cb = object : ComponentCallbacks {
            override fun onConfigurationChanged(c: Configuration) {
                val now = wide(); if (now == last) return
                last = now
                val nw = if (now) long else short; val nh = if (now) short else long
                th.handler.post { runCatching {
                    val f = ScreenCapturerAndroid::class.java.getDeclaredField("virtualDisplay").apply { isAccessible = true }
                    val vd = f.get(cap) as? VirtualDisplay ?: return@runCatching
                    th.setTextureSize(nw, nh); vd.resize(nw, nh, 400)
                }.onFailure { Log.w("wire.share", "rotate: $it") } }
            }
            @Deprecated("Deprecated in Java") override fun onLowMemory() {}
        }
        turned = cb; ctx.registerComponentCallbacks(cb)
    }

    fun answered(shareId: String, answer: JSONObject) {
        val conn = pc ?: return
        if (shareId != id) return
        Thread {
            try {
                Sdp.setRemote(conn, SessionDescription(SessionDescription.Type.ANSWER, answer.getString("sdp")))
                Wire.ui { if (id == shareId) state = "Connecting to $peer" }
            } catch (e: Exception) { stop(say = "Share failed: ${e.message}") }
        }.start()
    }

    /** The viewer declined or closed. */
    fun remoteEnded(shareId: String, declined: Boolean) {
        if (shareId != id) return
        val who = peer
        stop(notify = false, say = if (declined) "$who declined" else "$who stopped watching")
    }

    /** [say] stays in the chat until dismissed; nothing to say when you ended it yourself. */
    fun stop(notify: Boolean = true, say: String = "") {
        val current = id
        val to = peer
        if (current != null) Wire.ui { id = null; state = say }
        stopLocal()
        if (notify && current != null) Wire.pool.execute { runCatching { Wire.sendShareControl(to, JSONObject().put("kind", "webrtc_stop").put("id", current)) } }
        runCatching { Wire.ctx.stopService(Intent(Wire.ctx, ShareService::class.java)) }
    }

    private fun stopLocal() {
        turned?.let { runCatching { Wire.ctx.unregisterComponentCallbacks(it) } }; turned = null
        val c = pc; val cap = capturer; val src = source; val t = track; val th = helper
        pc = null; capturer = null; source = null; track = null; helper = null
        Thread {
            runCatching { cap?.stopCapture() }
            runCatching { c?.close() }
            runCatching { cap?.dispose() }
            runCatching { t?.dispose() }
            runCatching { src?.dispose() }
            runCatching { th?.dispose() }
        }.start()
    }
}

/** Foreground service of type mediaProjection; Android requires it before the projection starts. */
class ShareService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("share", "Screen sharing", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, ShareService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "share").setSmallIcon(R.drawable.ic_stat).setOngoing(true)
            .setContentTitle("Sharing your screen").setContentText(intent?.getStringExtra("peer")?.let { "with $it · end-to-end encrypted" } ?: "")
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
        startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) // minSdk 29
        if (intent?.action == "stop") { PhoneShare.stop(); return START_NOT_STICKY }
        val grant: Intent? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra("grant", Intent::class.java) else @Suppress("DEPRECATION") intent?.getParcelableExtra("grant")
        val peer = intent?.getStringExtra("peer")
        if (grant == null || peer == null) { stopSelf(); return START_NOT_STICKY }
        PhoneShare.begin(this, peer, grant)
        return START_NOT_STICKY
    }

    override fun onDestroy() { if (PhoneShare.id != null) PhoneShare.stop() ; super.onDestroy() }
}
