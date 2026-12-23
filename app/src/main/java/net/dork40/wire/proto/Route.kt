package net.dork40.wire.proto

/** How the selected ICE candidate pair reaches the other device. */
enum class Route(val label: String) {
    UNKNOWN("connected"), DIRECT("connected directly"), RELAY("connected through the relay");

    companion object {
        private val typ = Regex("\\btyp (\\w+)")
        /** From the two candidate lines ("candidate:... typ relay ..."); one relayed end makes the whole path relayed. */
        fun of(local: String?, remote: String?): Route {
            val types = listOf(local, remote).map { c -> c?.let { typ.find(it)?.groupValues?.get(1) } }
            return if ("relay" in types) RELAY else if (null in types) UNKNOWN else DIRECT
        }
    }
}
