package net.dork40.wire

/**
 * Whom the user asked for a chat, or answered. Nobody else gets one, whatever the directory says: it passes an "accept" on
 * to anybody. Same rules as asks.rs in the desktop client. Any thread.
 */
class Asks {
    private class Ask(val refusals: Set<String>) {
        var refused = false
        /** The directory said that the other side wants it too; the connection is being made. */
        var agreed = false
    }

    /** By lower-case name, until that chat is open. */
    private val asked = HashMap<String, Ask>()
    /** The last question, until the directory has answered it. */
    private var unanswered: String? = null

    fun open(name: String) = ask(name, OPEN_FAILED)
    fun accept(name: String) = ask(name, ACCEPT_FAILED)

    @Synchronized private fun ask(name: String, refusals: Set<String>) {
        val key = name.lowercase()
        asked[key] = Ask(refusals); unanswered = key
    }

    /** The question was passed on. */
    @Synchronized fun waiting(name: String) { answered(name); asked[name.lowercase()]?.refused = false }

    private fun answered(name: String) { if (unanswered == name.lowercase()) unanswered = null }

    /** The directory reports an error, perhaps about something else. Then [waiting] still follows and puts this right. */
    @Synchronized fun error(message: String) { asked[unanswered]?.takeIf { message in it.refusals }?.refused = true }

    /** The directory is gone, and with it a question it had not answered. */
    @Synchronized fun directoryLost() { unanswered?.let { asked.remove(it) }; unanswered = null }

    /** We want this chat and it is not open yet, so a request from the other side needs no second question. */
    @Synchronized fun wanted(name: String) = asked[name.lowercase()]?.refused == false

    /** The directory says that a chat is agreed on. True if we asked for it. */
    @Synchronized fun agreed(name: String): Boolean {
        val ask = asked[name.lowercase()]?.takeIf { !it.refused } ?: return false
        ask.agreed = true; answered(name)
        return true
    }

    @Synchronized fun coming(name: String) = asked[name.lowercase()]?.agreed == true

    /** There is a connection. True if it is the chat that was agreed on, and not one made for a group. */
    @Synchronized fun opened(name: String): Boolean = coming(name).also { if (it) asked.remove(name.lowercase()) }

    /** The agreed connection did not come about. The question still stands. */
    @Synchronized fun failed(name: String) { asked[name.lowercase()]?.agreed = false }

    @Synchronized fun clear() { asked.clear(); unanswered = null }

    companion object {
        /** What the directory answers when it could not pass the question on. It does not say whom that is about. */
        val OPEN_FAILED = setOf("user is offline or does not exist", "cannot open a room with yourself")
        val ACCEPT_FAILED = setOf("requester is no longer online")
    }
}
