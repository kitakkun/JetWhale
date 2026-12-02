package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.serialization.json.JsonElement

/**
 * What the host holds of one event topic the app sends.
 *
 * @property history The last payloads, oldest first, when a data source asks for history.
 * @property droppedPayloadCount Payloads that were never kept: over the size cap, or with no room left.
 * @property evictedPayloadCount Kept payloads removed later to make room for newer ones.
 */
internal data class KeptTopic(
    val topic: String,
    val latest: JsonElement?,
    val history: List<JsonElement>,
    val declared: Boolean,
    val droppedPayloadCount: Int,
    val evictedPayloadCount: Int,
)

/**
 * The payloads of the event topics the app sends, kept for the app's session within one budget: a
 * cap per payload, and a total across topics, both counted in characters of the payloads' JSON.
 * When a payload would go over the total, the latest values of topics no open view reads go first,
 * least recently updated first; then the oldest history entries. An undeclared topic that would go
 * over the topic count is not added.
 *
 * Reads are Compose snapshot state, so a view showing a topic follows it.
 */
internal class KeptTopics(
    private val maxPayloadChars: Int,
    private val maxTopics: Int,
    private val maxTotalChars: Long,
) {
    private val entries = mutableStateMapOf<String, Entry>()
    private var updateCount = 0L
    private var totalChars = 0L
    private var historySizes: Map<String, Int> = emptyMap()

    /** Payloads of undeclared topics that were not kept because the topic count was reached. */
    var refusedPayloadCount: Int = 0
        private set

    /** Topics removed whole to make room for a new declared topic, their counts with them. */
    var evictedTopicCount: Int = 0
        private set

    operator fun get(topic: String): KeptTopic? = entries[topic]?.toKeptTopic()

    val topics: List<KeptTopic> get() = entries.values.map(Entry::toKeptTopic)

    /** Sets how many entries of history each topic keeps, trimming histories that now keep fewer. */
    @Synchronized
    fun updateHistorySizes(sizes: Map<String, Int>) {
        historySizes = sizes
        Snapshot.withMutableSnapshot {
            entries.values.toList().forEach { entry -> replace(entry, entry.copy(history = entry.history.takeLast(sizes[entry.topic] ?: 0))) }
        }
    }

    /**
     * Keeps [payload] as the latest value of [topic], and in its history when it has one.
     *
     * @param declared Whether the app's catalog lists the topic.
     * @param readTopics The topics an open view reads; their latest values are evicted last.
     */
    @Synchronized
    fun recordPayload(topic: String, payload: JsonElement, declared: Boolean, readTopics: Set<String>) = Snapshot.withMutableSnapshot {
        val existing = entries[topic]
        if (existing == null && entries.size >= maxTopics) {
            if (!declared || !evictLeastRecentUnreadTopic(readTopics, except = topic)) {
                refusedPayloadCount++
                return@withMutableSnapshot
            }
        }
        val entry = (existing ?: Entry(topic, declared = declared, latest = null, history = emptyList(), updatedAt = 0, droppedPayloadCount = 0, evictedPayloadCount = 0))
            .let { it.copy(declared = it.declared || declared) }
        val chars = payload.toString().length
        if (chars > maxPayloadChars) {
            replace(existing, entry.copy(droppedPayloadCount = entry.droppedPayloadCount + 1))
            return@withMutableSnapshot
        }
        val keptPayload = KeptPayload(payload, chars, sequence = ++updateCount)
        val historySize = historySizes[topic] ?: 0
        replace(existing, entry.copy(latest = keptPayload, history = if (historySize > 0) (entry.history + keptPayload).takeLast(historySize) else entry.history, updatedAt = keptPayload.sequence))
        while (totalChars > maxTotalChars) {
            if (evictLeastRecentUnreadLatest(readTopics, except = topic)) continue
            if (evictOldestHistoryPayload()) continue
            val current = entries.getValue(topic)
            replace(current, current.copy(latest = entry.latest, history = current.history.filterNot { it === keptPayload }, droppedPayloadCount = current.droppedPayloadCount + 1))
            break
        }
    }

    private fun evictLeastRecentUnreadLatest(readTopics: Set<String>, except: String): Boolean {
        val victim = entries.values.filter { it.topic != except && it.topic !in readTopics && it.latest != null }.minByOrNull(Entry::updatedAt) ?: return false
        replace(victim, victim.copy(latest = null, evictedPayloadCount = victim.evictedPayloadCount + 1))
        return true
    }

    private fun evictLeastRecentUnreadTopic(readTopics: Set<String>, except: String): Boolean {
        val victim = entries.values.filter { it.topic != except && it.topic !in readTopics }.minByOrNull(Entry::updatedAt) ?: return false
        replace(victim, null)
        evictedTopicCount++
        return true
    }

    private fun evictOldestHistoryPayload(): Boolean {
        val victim = entries.values.filter { it.history.isNotEmpty() }.minByOrNull { it.history.first().sequence } ?: return false
        replace(victim, victim.copy(history = victim.history.drop(1), evictedPayloadCount = victim.evictedPayloadCount + 1))
        return true
    }

    /** Puts [new] in the place of [old], either of which may be absent, keeping [totalChars] in step. */
    private fun replace(old: Entry?, new: Entry?) {
        totalChars += (new?.chars ?: 0) - (old?.chars ?: 0)
        val topic = new?.topic ?: old?.topic ?: return
        if (new == null) entries.remove(topic) else entries[topic] = new
    }

    private class KeptPayload(val payload: JsonElement, val chars: Int, val sequence: Long)

    private data class Entry(
        val topic: String,
        val declared: Boolean,
        val latest: KeptPayload?,
        val history: List<KeptPayload>,
        val updatedAt: Long,
        val droppedPayloadCount: Int,
        val evictedPayloadCount: Int,
    ) {
        // A payload that is both the latest value and a history entry is one object counted twice:
        // the history keeps it after the latest value is evicted.
        val chars: Long get() = (latest?.chars ?: 0).toLong() + history.sumOf { it.chars.toLong() }

        fun toKeptTopic(): KeptTopic = KeptTopic(
            topic = topic,
            latest = latest?.payload,
            history = history.map(KeptPayload::payload),
            declared = declared,
            droppedPayloadCount = droppedPayloadCount,
            evictedPayloadCount = evictedPayloadCount,
        )
    }
}
