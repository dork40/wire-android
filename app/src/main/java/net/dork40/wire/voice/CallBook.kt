package net.dork40.wire.voice

/** Where the call with one person stands. */
enum class Phase { CONNECTING, CALLING, TALKING, RECONNECTING }

fun callTime(seconds: Long): String =
    if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)

/**
 * Who is in the call, who is asked and who asks. Speaks the desktop's call signals (handle_voice in wire.py, voice.rs):
 * everybody in a call talks to everybody else directly. Knows neither Android nor the network; one thread only.
 * Names are lower case.
 */
class CallBook(private val me: () -> String, private val now: () -> Long, private val out: Out) {
    interface Out {
        fun signal(peer: String, signal: Signal)
        /** Bring a direct connection about; [linkUp] or [unreachable] follows. */
        fun connect(peer: String)
        fun linked(peer: String): Boolean
        /** Their sound on or off. The microphone is open exactly while somebody has joined. */
        fun join(peer: String, opus: Boolean)
        fun leave(peer: String)
        /** For the chat history. */
        fun line(peer: String, text: String)
    }

    class Leg(var phase: Phase, var since: Long, val mesh: Boolean) {
        var talkedFrom: Long? = null
        /** The other side has the lower name and calls first; we call only when that does not happen. */
        var offerAt: Long? = null
        /** Connected again after a break, and asked once more: a desktop has forgotten the call by then, somebody has to answer there. */
        var askedAgain = false
    }
    class Offer(val opus: Boolean, val mesh: Boolean, val at: Long)

    val legs = LinkedHashMap<String, Leg>()
    val offers = LinkedHashMap<String, Offer>()
    /** Named by somebody in our call, so they may join without asking. */
    private val named = HashSet<String>()
    /** Why the last call is over; null during a call. */
    var ended: String? = null; private set
    var startedAt: Long? = null; private set
    /** A normal phone call is going on. */
    var busy = false
    private var rosterAt: Long? = null
    val active get() = legs.isNotEmpty()

    fun call(names: List<String>) {
        if (names.isEmpty()) return
        ended = null
        for (name in names) {
            if (name in legs) continue
            if (name in offers) { accept(name); continue }
            legs[name] = Leg(Phase.CONNECTING, now(), false)
            out.connect(name)
            if (out.linked(name)) offer(name)
        }
    }

    private fun offer(name: String) {
        val leg = legs[name] ?: return
        leg.offerAt = null
        if (leg.phase == Phase.CONNECTING) leg.phase = Phase.CALLING
        leg.askedAgain = leg.phase == Phase.RECONNECTING
        val others = legs.any { (n, l) -> n != name && l.phase == Phase.TALKING }
        out.signal(name, Signal.Offer(mesh = leg.mesh || (leg.phase == Phase.RECONNECTING && others)))
    }

    fun accept(name: String) {
        val offer = offers.remove(name) ?: return
        ended = null
        out.signal(name, Signal.Accept())
        talk(name, offer.opus)
    }

    fun decline(name: String) { if (offers.remove(name) != null) out.signal(name, Signal.End) }

    fun hangUp(why: String = "Call ended") {
        for (name in legs.keys.toList()) { out.signal(name, Signal.End); drop(name, why, quiet = true) }
    }

    /** The connection to this person is there (again). */
    fun linkUp(name: String) {
        val leg = legs[name] ?: return
        when (leg.phase) {
            Phase.CONNECTING -> if (leg.mesh && me().lowercase() > name) leg.offerAt = now() + OTHERS_FIRST else offer(name)
            Phase.RECONNECTING -> offer(name)
            else -> {}
        }
    }

    fun linkDown(name: String) {
        if (offers.remove(name) != null) out.line(name, MISSED)
        val leg = legs[name] ?: return
        leg.askedAgain = false
        when (leg.phase) {
            Phase.TALKING -> { out.leave(name); leg.phase = Phase.RECONNECTING; leg.since = now(); out.connect(name) }
            Phase.CALLING -> { leg.phase = Phase.CONNECTING; out.connect(name) }
            else -> {}
        }
    }

    fun unreachable(name: String, why: String) { if (legs[name]?.phase == Phase.CONNECTING) drop(name, why) }

    fun signal(name: String, signal: Signal) {
        val leg = legs[name]
        when (signal) {
            is Signal.Offer -> {
                val offer = Offer(signal.opus, signal.mesh, now())
                when {
                    // They have pressed "call" as well, or were in this call a moment ago, or someone in it has named them.
                    leg != null || (signal.mesh && active && name in named) -> { offers[name] = offer; accept(name) }
                    busy -> { out.signal(name, Signal.End); out.line(name, "$MISSED (you were on the phone)") }
                    else -> offers[name] = offer
                }
            }
            is Signal.Accept -> when (leg?.phase) {
                Phase.CALLING, Phase.RECONNECTING -> talk(name, signal.opus)
                Phase.TALKING -> {}
                else -> out.signal(name, Signal.End) // not asked, or not any more
            }
            Signal.End -> {
                if (offers.remove(name) != null) out.line(name, MISSED)
                when (leg?.phase) {
                    null -> {}
                    Phase.CONNECTING, Phase.CALLING -> drop(name, "$name declined")
                    else -> drop(name, "Call ended")
                }
            }
            is Signal.Roster -> if (leg?.phase == Phase.TALKING) complete(signal.names)
            is Signal.Ping -> if (leg?.phase == Phase.TALKING) out.signal(name, Signal.Pong(signal.t))
            is Signal.Pong, is Signal.Report -> {}
        }
    }

    /** Everyone shall hear everyone, not only the one who added them. */
    private fun complete(names: List<String>) {
        val mine = me().lowercase()
        for (name in names) {
            if (name == mine) continue
            named += name
            if (name in legs) continue
            if (offers[name]?.mesh == true) { accept(name); continue }
            legs[name] = Leg(Phase.CONNECTING, now(), true)
            if (out.linked(name)) linkUp(name) else out.connect(name)
        }
    }

    private fun talk(name: String, opus: Boolean) {
        val leg = legs.getOrPut(name) { Leg(Phase.TALKING, now(), false) }
        if (leg.phase == Phase.TALKING && leg.talkedFrom != null) out.leave(name) // they start over
        leg.phase = Phase.TALKING; leg.offerAt = null; leg.askedAgain = false
        if (leg.talkedFrom == null) leg.talkedFrom = now()
        if (startedAt == null) startedAt = now()
        out.join(name, opus)
        // The new one hears it first. The others call them as soon as they read it, and would be a stranger until then.
        if (roster(name)) rosterAt = now() + ROSTER_LATER
    }

    private fun roster(vararg to: String): Boolean {
        val all = legs.filterValues { it.phase == Phase.TALKING }.keys
        if (all.size < 2) return false
        val names = Signal.Roster((all + me().lowercase()).sorted())
        (if (to.isEmpty()) all else to.toSet()).forEach { out.signal(it, names) }
        return true
    }

    private fun drop(name: String, why: String, quiet: Boolean = false) {
        val leg = legs.remove(name) ?: return
        if (leg.phase == Phase.TALKING) out.leave(name)
        val from = leg.talkedFrom
        if (from != null) out.line(name, "Voice call, ${callTime((now() - from) / 1000)}")
        else if (!quiet && !leg.mesh) out.line(name, if (why.endsWith(" declined")) "$why the call" else why)
        // People somebody else has added are no reason to stay when that somebody has gone.
        if (legs.values.all { it.mesh && it.talkedFrom == null }) {
            legs.filterValues { it.phase == Phase.CALLING }.keys.forEach { out.signal(it, Signal.End) }; legs.clear() }
        if (legs.isEmpty()) { ended = why; startedAt = null; rosterAt = null; named.clear() }
    }

    /** About once a second. */
    fun tick() {
        val t = now()
        if (rosterAt?.let { t >= it } == true) { rosterAt = null; roster() }
        for ((name, offer) in offers.entries.toList()) if (t - offer.at > ANSWER) { offers.remove(name); out.line(name, MISSED) }
        for ((name, leg) in legs.entries.toList()) {
            if (leg.offerAt?.let { t >= it } == true) offer(name)
            when (leg.phase) {
                Phase.CONNECTING, Phase.CALLING -> if (t - leg.since > WAIT) {
                    if (leg.phase == Phase.CALLING) out.signal(name, Signal.End)
                    drop(name, if (leg.phase == Phase.CALLING) "$name did not answer" else "Could not reach $name")
                }
                Phase.RECONNECTING -> if (t - leg.since > RETURN) drop(name, "Connection to $name lost")
                Phase.TALKING -> {}
            }
        }
    }

    companion object {
        /** As on the desktop: a caller waits 90 s; an answer must come a little earlier to be in time. */
        const val WAIT = 90_000L
        const val ANSWER = 85_000L
        const val RETURN = 60_000L
        private const val OTHERS_FIRST = 3_000L
        private const val ROSTER_LATER = 400L
        private const val MISSED = "Missed voice call"
    }
}
