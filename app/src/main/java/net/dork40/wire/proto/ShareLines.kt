package net.dork40.wire.proto

/** Chat lines for screen-share offers, which must not keep saying "wants to share" once the share is over. */
object ShareLines {
    private val offer = Regex("^(.+) wants to share their screen.*$")

    fun offered(peer: String, w: Int?, h: Int?) = "$peer wants to share their screen" + (if (w != null && h != null) " (${w}×${h})" else "") + "."
    fun ended(peer: String) = "$peer's screen share ended."

    /** A saved offer line loaded after a restart: the offer died with the old session. */
    fun staleOnLoad(text: String): String = offer.matchEntire(text)?.let { ended(it.groupValues[1]) } ?: text
}
