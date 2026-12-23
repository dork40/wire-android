package net.dork40.wire.proto

/**
 * Chat messages to one person that they have not confirmed yet, oldest first. A message handed to a dying
 * connection is lost with it, so it stays here until the receipt arrives and is sent again on the next one.
 */
class Outbox {
    private val items = LinkedHashMap<String, String>()
    private var onLink: Any? = null
    private val sent = HashSet<String>()

    @Synchronized fun add(id: String, text: String) { items.putIfAbsent(id, text) }
    /** An edit made before the message got through changes what gets sent. */
    @Synchronized fun edit(id: String, text: String) { if (id in items) items[id] = text }
    @Synchronized fun confirmed(id: String) { items.remove(id); sent.remove(id) }
    @Synchronized fun isEmpty() = items.isEmpty()

    /** Everything not yet tried on this connection, in order; each message is handed out once per connection. */
    @Synchronized fun take(link: Any): List<Pair<String, String>> {
        if (onLink !== link) { onLink = link; sent.clear() }
        return items.filterKeys { sent.add(it) }.map { it.key to it.value }
    }
}
