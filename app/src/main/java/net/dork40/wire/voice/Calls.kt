package net.dork40.wire.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.dork40.wire.CallService
import net.dork40.wire.Chat
import net.dork40.wire.Notify
import net.dork40.wire.Wire
import net.dork40.wire.ui.clock
import java.util.concurrent.Executors
import kotlin.math.round

private const val TAG = "wire.voice"

/** What the screens show of a call. */
data class CallView(
    val people: List<Person> = emptyList(), val incoming: List<String> = emptyList(), val startedAt: Long? = null, val ended: String? = null,
    val group: String? = null, val muted: Boolean = false, val deafened: Boolean = false, val held: Boolean = false, val silenced: Boolean = false,
    val output: Output? = null, val outputs: List<Output> = emptyList(),
) {
    data class Person(val name: String, val phase: Phase, val interrupted: Boolean, val speaking: Boolean)
    val active get() = people.isNotEmpty()
    /** There is a choice between the loudspeaker and something at or in the ear. */
    val hasSpeaker get() = Output.SPEAKER in outputs && outputs.size > 1
    val onSpeaker get() = output == Output.SPEAKER
    /** Somebody can hear us right now. */
    val talking get() = people.any { it.phase == Phase.TALKING && !it.interrupted }

    /** One plain line: what is going on. [now] is SystemClock.elapsedRealtime(). */
    fun state(now: Long): String = when {
        !active -> ended ?: ""
        held -> "On hold: phone call"
        startedAt != null && talking -> callTime((now - startedAt) / 1000) + if (muted || deafened) " · muted" else ""
        people.any { it.phase == Phase.RECONNECTING || it.phase == Phase.TALKING } -> "Reconnecting…"
        people.any { it.phase == Phase.CALLING } -> "Ringing…"
        else -> "Connecting…"
    }
}

/** The one call of this phone. Main thread only, except [sound]. */
@android.annotation.SuppressLint("StaticFieldLeak") // only the application context
object Calls : CallBook.Out {
    var view by mutableStateOf(CallView()); private set
    private val main = Handler(Looper.getMainLooper())
    private val book = CallBook({ Wire.me?.name ?: "" }, SystemClock::elapsedRealtime, this)
    private val ctx: Context get() = Wire.ctx
    private val audio by lazy { ctx.getSystemService(AudioManager::class.java) }

    /** Opens and closes the devices in order, off the main thread. */
    private val devices = Executors.newSingleThreadExecutor()
    @Volatile private var engine: VoiceEngine? = null
    private var card: SoundCard? = null
    private var cardOpen = false
    private var muted = false
    private var deafened = false
    private var held = false
    private var focusLost = false
    private var wish: Output? = null
    private var output: Output? = null
    private var group: String? = null
    private var began: Long? = null
    private var ticks = 0
    private var endedAt = 0L
    private var awake: PowerManager.WakeLock? = null
    private var ear: PowerManager.WakeLock? = null
    private val names = HashMap<String, String>()
    private fun shown(key: String) = names[key] ?: key
    private fun key(name: String) = name.lowercase().also { names[it] = name }

    // ---------------------------------------------------------------- what the user does
    /** The microphone permission is there and the app is on screen. */
    fun start(chat: Chat) { if (chat.group) Wire.refreshGroups { begin(chat) } else begin(chat) }

    private fun begin(chat: Chat) {
        val people: List<String>
        if (chat.group) {
            val g = Wire.groups[chat.key.substringAfter(':')] ?: return
            val members = g.optJSONArray("members") ?: return
            people = (0 until members.length()).map { members.getJSONObject(it) }
                .filter { it.optBoolean("online") && !it.optString("name").equals(Wire.me?.name, true) }.map { it.getString("name") }
            if (people.isEmpty()) { Wire.notice = "Nobody else in ${chat.title} is online."; return }
            if (!book.active) group = chat.key
        } else {
            people = listOf(chat.title.ifEmpty { chat.key.substringAfter(':') })
            if (!Wire.linked(people[0]) && Wire.friends.any { it.name.equals(people[0], true) && !it.online }) { Wire.notice = "${people[0]} is offline."; return }
        }
        if (!Wire.online && people.none { Wire.linked(it) }) { Wire.notice = "You're offline."; return }
        if (phoneBusy()) { Wire.notice = "You are on the phone."; return }
        if (!service()) return
        Wire.notice = null
        book.call(people.map(::key)); changed()
    }

    /** Microphone permission as in [start]. */
    fun answer(name: String) { if (name in book.offers && service()) { book.accept(name); changed() } }
    fun decline(name: String) { book.decline(name); changed() }
    fun hangUp() { book.hangUp(); changed() }
    fun mute(on: Boolean) { muted = on; if (!on) deafened = false; apply(); changed() }
    fun deafen(on: Boolean) { deafened = on; apply(); changed() }
    /** Stays for the whole call, also when the connection was gone for a while. */
    fun choose(o: Output) { wish = o; route(); changed() }
    fun speaker(on: Boolean) { Outputs.speaker(there().toSet(), on)?.let(::choose) }
    fun signedOut() { if (Looper.myLooper() == Looper.getMainLooper()) { book.offers.keys.toList().forEach { book.decline(it) }; hangUp() } }
    private fun apply() { engine?.let { it.muted = muted; it.deafened = deafened } }

    // ---------------------------------------------------------------- what the connection reports, any thread
    fun received(from: String, signal: Signal) = Wire.ui {
        val name = key(from)
        when (signal) {
            is Signal.Pong -> engine?.roundTrip(name, SystemClock.elapsedRealtimeNanos() / 1e6 - signal.t * 1000)
            is Signal.Report -> engine?.measured(name, signal.loss, signal.jitter)
            is Signal.Ping -> book.signal(name, signal)
            else -> { Log.i(TAG, "${signal.javaClass.simpleName} received"); book.busy = phoneBusy(); book.signal(name, signal); changed() }
        }
    }
    fun sound(from: String, piece: ByteArray) { engine?.received(from.lowercase(), piece) }
    fun linkUp(name: String) = Wire.ui { book.linkUp(key(name)); changed() }
    fun linkDown(name: String) = Wire.ui { book.linkDown(key(name)); changed() }
    fun unreachable(name: String) = Wire.ui {
        if (book.legs[name.lowercase()]?.talkedFrom != null) retry(name) else { book.unreachable(name.lowercase(), "${shown(name.lowercase())} is offline"); changed() }
    }
    private fun waiting(name: String) = book.legs[name]?.phase.let { it == Phase.CONNECTING || it == Phase.RECONNECTING }
    fun retry(name: String) { main.postDelayed({ if (waiting(name.lowercase()) && !Wire.linked(name)) Wire.connectForCall(name) }, 3000) }
    /** Back on the server: go on with whom we were connecting. */
    fun online() = Wire.ui { book.legs.keys.filter { waiting(it) }.forEach { Wire.connectForCall(it) } }
    /** The app came to the front or left it. */
    fun visible() = Wire.ui { changed() }

    // ---------------------------------------------------------------- CallBook.Out
    override fun signal(peer: String, signal: Signal) = Wire.voiceSignal(peer, signal)
    override fun connect(peer: String) = Wire.connectForCall(peer)
    override fun linked(peer: String) = Wire.linked(peer)
    override fun join(peer: String, opus: Boolean) {
        val e = engine ?: try { VoiceEngine(Wire::voiceSound).also { engine = it; apply() } } catch (t: Throwable) {
            Log.e(TAG, "no voice engine", t); main.post { book.hangUp("Voice calls do not work on this phone"); changed() }; return }
        e.add(peer, opus)
    }
    override fun leave(peer: String) { engine?.remove(peer) }
    override fun line(peer: String, text: String) {
        val missed = text.startsWith("Missed")
        if (group != null && !missed) return // one line for all when it is over
        val words = if (text.startsWith(peer)) shown(peer) + text.removePrefix(peer) else text
        Wire.system(Wire.chatFor(Wire.dmKey(peer), shown(peer)), "$words · ${clock(System.currentTimeMillis())}")
        if (missed) Notify.missedCall(ctx, shown(peer))
    }

    // ---------------------------------------------------------------- keeping everything in step
    private fun changed() {
        val talking = book.legs.values.any { it.phase == Phase.TALKING }
        if (talking && awake == null) begin()
        devices(talking && !held)
        if (!book.active && (awake != null || group != null || muted || deafened)) end()
        if (book.startedAt != null) began = book.startedAt
        val ringing = book.offers.isNotEmpty() && !Wire.store.dnd && !book.active && !phoneBusy()
        Ringer.ring(ctx, ringing)
        Notify.incomingCall(ctx, book.offers.keys.lastOrNull()?.takeIf { !Wire.foreground && !Wire.store.dnd }?.let(::shown), adding = book.active)
        if (book.active) CallService.update(ctx) else CallService.stop(ctx)
        show()
        main.removeCallbacks(ticker)
        if (book.active || book.offers.isNotEmpty() || view.ended != null) main.postDelayed(ticker, 1000 - SystemClock.elapsedRealtime().minus(book.startedAt ?: 0) % 1000)
    }

    private fun show() {
        val speaking = engine?.stats()?.filter { it.speaking }?.map { it.name }?.toSet() ?: emptySet()
        if (book.active) endedAt = 0 else if (book.ended != null && endedAt == 0L) endedAt = SystemClock.elapsedRealtime()
        val fresh = endedAt != 0L && SystemClock.elapsedRealtime() - endedAt < 6000
        view = CallView(
            book.legs.map { (n, l) -> CallView.Person(shown(n), l.phase, Wire.chats[Wire.dmKey(n)]?.interrupted == true, n in speaking) },
            book.offers.keys.toList(), book.startedAt, book.ended?.takeIf { fresh }?.let { e -> names.entries.firstOrNull { e.contains(it.key) }?.let { e.replace(it.key, it.value) } ?: e },
            group?.let { Wire.chats[it]?.title }, muted, deafened, held, cardOpen && !muted && !deafened && (card?.silenced == true || engine?.watch?.dead == true), output, there())
    }

    private val ticker = object : Runnable { override fun run() {
        book.tick()
        hold()
        if (book.active && ++ticks % 2 == 0) engine?.let { e ->
            val stats = e.stats()
            for (s in stats) {
                Wire.voiceSignal(s.name, Signal.Ping(SystemClock.elapsedRealtimeNanos() / 1e9))
                Wire.voiceSignal(s.name, Signal.Report(round(s.loss * 100) / 100, round(s.jitterMs * 10) / 10))
            }
            if (ticks % 10 == 0) for (s in stats) Log.i(TAG, "received ${s.received}, loss %.1f%%, jitter %.1f ms, buffer %.0f ms, repaired ${s.repaired}, concealed ${s.concealed}, dropped ${s.dropped}, late ${s.late}, round trip %.0f ms; sent ${e.sentPackets}, microphone %.0f dB, ${card?.describe()}"
                .format(s.loss, s.jitterMs, s.bufferMs, s.roundTripMs ?: -1.0, e.microphoneDb))
        }
        changed()
    } }

    private fun devices(on: Boolean) {
        if (on == cardOpen) return
        cardOpen = on
        val e = engine ?: return
        if (on) {
            route()
            val c = card ?: SoundCard(e) { main.post { if (book.active) { book.hangUp("The microphone could not be opened"); changed() } } }.also { card = it }
            devices.execute { c.open() }
        } else card?.let { c -> devices.execute { c.close() } }
    }

    // ---------------------------------------------------------------- the phone around the call
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener({ change ->
            Log.i(TAG, "audio focus $change")
            focusLost = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
            hold(); changed()
        }, main).build()

    private val plugged = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            // Somebody who puts a headset on wants to use it.
            if (awake != null && added.any { Outputs.of(it.type).let { o -> o == Output.BLUETOOTH || o == Output.WIRED } }) wish = null
            if (awake != null) { route(); show() }
        }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { if (awake != null) { route(); show() } }
    }

    private fun phoneBusy() = audio.mode == AudioManager.MODE_IN_CALL || (audio.mode == AudioManager.MODE_RINGTONE)

    private fun hold() {
        val now = awake != null && Outputs.hold(audio.mode, focusLost)
        if (now != held) { held = now; Log.i(TAG, if (now) "on hold" else "going on"); if (!now) { audio.mode = AudioManager.MODE_IN_COMMUNICATION; route() } }
    }

    private fun begin() {
        val power = ctx.getSystemService(PowerManager::class.java)
        awake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wire:call").apply { setReferenceCounted(false); acquire(12 * 3600_000L) }
        if (power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK))
            ear = power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "wire:ear").apply { setReferenceCounted(false) }
        focusLost = false
        audio.requestAudioFocus(focus)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        audio.registerAudioDeviceCallback(plugged, main)
    }

    private fun end() {
        val e = engine; engine = null; val c = card; card = null
        devices.execute { c?.close(); e?.close() }
        if (awake != null) {
            audio.unregisterAudioDeviceCallback(plugged)
            if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice()
            else @Suppress("DEPRECATION") { audio.isSpeakerphoneOn = false; audio.stopBluetoothSco(); audio.isBluetoothScoOn = false }
            audio.mode = AudioManager.MODE_NORMAL
            audio.abandonAudioFocusRequest(focus)
            awake?.release(); ear?.release()
        }
        group?.let { g -> began?.let { Wire.system(Wire.chatFor(g), "Voice call, ${callTime((SystemClock.elapsedRealtime() - it) / 1000)} · ${clock(System.currentTimeMillis())}") } }
        awake = null; ear = null; cardOpen = false; muted = false; deafened = false; held = false; focusLost = false; wish = null; output = null
        group = null; began = null
    }

    private fun infos(): List<AudioDeviceInfo> =
        if (Build.VERSION.SDK_INT >= 31) audio.availableCommunicationDevices else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
    private fun there(): List<Output> = if (awake == null) emptyList() else infos().mapNotNull { Outputs.of(it.type) }.distinct().sorted()

    private fun route() {
        if (awake == null) return
        val o = Outputs.choose(there().toSet(), wish) ?: return
        output = o
        if (Build.VERSION.SDK_INT >= 31) infos().firstOrNull { Outputs.of(it.type) == o }?.let { if (audio.communicationDevice?.id != it.id) audio.setCommunicationDevice(it) }
        else @Suppress("DEPRECATION") {
            audio.isSpeakerphoneOn = o == Output.SPEAKER
            if (o == Output.BLUETOOTH) { audio.startBluetoothSco(); audio.isBluetoothScoOn = true } else { audio.isBluetoothScoOn = false; audio.stopBluetoothSco() }
        }
        // At the ear the screen goes dark, so that the cheek presses nothing.
        ear?.let { if (o == Output.EARPIECE) it.acquire(12 * 3600_000L) else it.release() }
    }

    /** Android lets the microphone service start only while the app is on screen. */
    private fun service(): Boolean = book.active || try { CallService.start(ctx); true } catch (e: Exception) {
        Log.w(TAG, "call service: $e"); Wire.notice = "Open wire to start or answer a call."; false
    }
}

/** The phone's own ringtone and vibration while somebody calls; silent and Do Not Disturb are respected by Android. */
private object Ringer {
    private var tone: android.media.Ringtone? = null
    private var on = false

    fun ring(ctx: Context, ring: Boolean) {
        if (ring == on) return
        on = ring
        @Suppress("DEPRECATION") val vibrator = ctx.getSystemService(Vibrator::class.java)
        if (!ring) { runCatching { tone?.stop() }; tone = null; vibrator?.cancel(); return }
        val use = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        tone = runCatching { RingtoneManager.getRingtone(ctx, RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_RINGTONE))?.apply { audioAttributes = use; isLooping = true; play() } }.getOrNull()
        if (ctx.getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_SILENT)
            runCatching { vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 1200), 0), use) }
    }
}
