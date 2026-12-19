package com.kitakkun.jetwhale.plugins.soil.host

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilCacheCoverage
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilCacheSnapshot
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntriesChanged
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntry
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryAction
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryActionResult
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryKind
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryValue
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEvent
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessagingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** How many mutations Soil has dropped stay listed; the oldest goes first. */
private const val GONE_MUTATION_LIMIT = 50

/** How many events the timeline keeps; the oldest goes first. */
private const val EVENT_LIMIT = 1_000

/**
 * How many times a snapshot meant to make up for a missing event is taken again when newer events
 * overtake it; the agent's revision only grows, so one more is normally enough.
 */
private const val RECOVERY_SNAPSHOT_RETAKE_LIMIT = 3

internal data class SoilBrowserStatus(val message: String, val isError: Boolean)

/**
 * An entry as the host lists it.
 *
 * @property isGone Marks a mutation Soil no longer holds. A mutation lives only as long as the
 *   screen that runs it, so its last state is kept to stay visible after a short run.
 */
internal data class ListedSoilEntry(val entry: SoilEntry, val isGone: Boolean)

/** The selected entry's value, as far as it has been read from the app. */
internal sealed interface SoilValueLoad {
    data object Loading : SoilValueLoad

    data class Loaded(val value: SoilEntryValue) : SoilValueLoad

    data class Failed(val message: String) : SoilValueLoad
}

/** What the inspector's UI does with the cache. */
internal interface SoilInspectorActions {
    fun reloadSnapshot()

    /** Shows the entry [handle] names in the detail pane and reads its value. */
    fun selectEntry(handle: String)

    fun reloadSelectedValue()

    fun runActionOnSelected(action: SoilEntryAction)

    /** Marks the event [sequence] numbers as the one looked at, and selects its entry if Soil still holds it. */
    fun selectEvent(sequence: Long)

    /** Empties the timeline; events that arrive later still show. */
    fun clearEvents()

    fun dismissBrowserStatus()
}

/**
 * The app's Soil cache as the host has been told about it: a snapshot taken on connect, kept
 * current by the agent's change events. Every call to the app goes through [client] on [scope], and
 * a failure to reach it lands in [browserStatus] rather than being thrown. Staleness is judged by the
 * app's clock, estimated from [clock] and the agent's timestamps.
 */
@Stable
internal class SoilCacheBrowser(
    private val client: SoilCacheClient,
    private val scope: CoroutineScope,
    private val clock: Clock,
) : SoilInspectorActions {
    var coverage: SoilCacheCoverage? by mutableStateOf(null)
        private set

    /** In the order the agent first reported them. */
    var listedEntries: List<ListedSoilEntry> by mutableStateOf(emptyList())
        private set

    var selectedHandle: String? by mutableStateOf(null)
        private set

    /** Null while nothing is selected. */
    var selectedValueLoad: SoilValueLoad? by mutableStateOf(null)
        private set

    var browserStatus: SoilBrowserStatus? by mutableStateOf(null)
        private set

    /** What happened to the entries, oldest first, since the timeline was last cleared. */
    var events: List<SoilEvent> by mutableStateOf(emptyList())
        private set

    var selectedEventSequence: Long? by mutableStateOf(null)
        private set

    /** When each entry last had an event, by the app's clock; clearing the timeline keeps these. */
    var lastActivityEpochMillisByHandle: Map<String, Long> by mutableStateOf(emptyMap())
        private set

    val selectedEntry: ListedSoilEntry?
        get() = listedEntries.firstOrNull { it.entry.handle == selectedHandle }

    private val adoptionLock = Any()
    private var appliedRevision = -1L
    private var agentClockOffsetMillis = 0L
    private var valueRequestNumber = 0L

    /** How many more snapshots may be taken to make up for a change event that never arrived. */
    private var recoverySnapshotRetakesLeft = 0

    /** The last event the user cleared from the timeline; it and older ones do not come back. */
    private var clearedThroughSequence = 0L

    /** The app's clock now, in epoch milliseconds, as far as the agent's last timestamp tells. */
    fun agentNowEpochMillis(): Long = clock.now().toEpochMilliseconds() + agentClockOffsetMillis

    suspend fun loadSnapshot() {
        adoptSnapshot(client.takeSnapshot())
    }

    /**
     * Takes [snapshot] as the whole cache, unless change events newer than it were already
     * applied — a reload's reply can arrive after them. A snapshot meant to make up for a missing
     * event that arrives too late for that is taken again.
     */
    fun adoptSnapshot(snapshot: SoilCacheSnapshot) {
        synchronized(adoptionLock) {
            if (snapshot.revision < appliedRevision) {
                if (recoverySnapshotRetakesLeft > 0) {
                    recoverySnapshotRetakesLeft--
                    launchReportingFailures(::loadSnapshot)
                }
                return
            }
            recoverySnapshotRetakesLeft = 0
            appliedRevision = snapshot.revision
            agentClockOffsetMillis = snapshot.agentEpochMillis - clock.now().toEpochMilliseconds()
            coverage = snapshot.coverage
            val previousSelection = selectedEntry
            val reportedHandles = snapshot.entries.mapTo(mutableSetOf(), SoilEntry::handle)
            val droppedMutations = listedEntries.filter { it.entry.handle !in reportedHandles && it.entry.kind == SoilEntryKind.MUTATION }
            replaceListedEntries(snapshot.entries.map { ListedSoilEntry(entry = it, isGone = false) } + droppedMutations.map { it.copy(isGone = true) })
            reloadSelectedValueIfOutdated(previousSelection)
            appendEvents(snapshot.recentEvents)
        }
    }

    /**
     * Applies [changes] unless the snapshot or an event already covered them. Each change on the
     * agent bumps the revision by one, so a revision further ahead means an event never arrived,
     * and a fresh snapshot is taken to make up for it.
     */
    fun adoptChanges(changes: SoilEntriesChanged) {
        synchronized(adoptionLock) {
            if (changes.revision <= appliedRevision) return
            val isEventMissing = changes.revision > appliedRevision + 1
            appliedRevision = changes.revision
            agentClockOffsetMillis = changes.agentEpochMillis - clock.now().toEpochMilliseconds()
            val upsertsByHandle = changes.upserts.associateBy(SoilEntry::handle)
            val removedHandles = changes.removedHandles.toSet()
            val updated = listedEntries.mapNotNull { listed ->
                val handle = listed.entry.handle
                when {
                    handle in upsertsByHandle -> ListedSoilEntry(entry = upsertsByHandle.getValue(handle), isGone = false)
                    handle !in removedHandles -> listed
                    listed.entry.kind == SoilEntryKind.MUTATION -> listed.copy(isGone = true)
                    else -> null
                }
            }
            val listedHandles = updated.mapTo(mutableSetOf()) { it.entry.handle }
            val previousSelection = selectedEntry
            replaceListedEntries(updated + changes.upserts.filter { it.handle !in listedHandles }.map { ListedSoilEntry(entry = it, isGone = false) })
            reloadSelectedValueIfOutdated(previousSelection)
            appendEvents(changes.events)
            if (isEventMissing) {
                recoverySnapshotRetakesLeft = RECOVERY_SNAPSHOT_RETAKE_LIMIT
                launchReportingFailures(::loadSnapshot)
            }
        }
    }

    override fun reloadSnapshot() = launchReportingFailures {
        loadSnapshot()
        browserStatus = SoilBrowserStatus(message = "Reloaded from the app.", isError = false)
    }

    override fun selectEntry(handle: String) {
        if (handle == selectedHandle) return
        if (events.firstOrNull { it.sequence == selectedEventSequence }?.handle != handle) selectedEventSequence = null
        selectedHandle = handle
        selectedValueLoad = SoilValueLoad.Loading
        loadSelectedValue(handle)
    }

    override fun reloadSelectedValue() {
        selectedHandle?.let(::loadSelectedValue)
    }

    override fun runActionOnSelected(action: SoilEntryAction) {
        val entry = selectedEntry?.entry ?: return
        scope.launch {
            val result = try {
                runAction(entry.handle, action)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SoilEntryActionResult(error = "unexpected error: $e")
            }
            browserStatus = when (val error = result.error) {
                null -> SoilBrowserStatus(message = "${action.label} ${entry.id.namespace}: done.", isError = false)
                else -> SoilBrowserStatus(message = "${action.label} ${entry.id.namespace}: $error", isError = true)
            }
        }
    }

    override fun selectEvent(sequence: Long) {
        val event = events.firstOrNull { it.sequence == sequence } ?: return
        selectedEventSequence = sequence
        if (listedEntries.any { it.entry.handle == event.handle }) selectEntry(event.handle)
    }

    override fun clearEvents() {
        synchronized(adoptionLock) {
            clearedThroughSequence = events.lastOrNull()?.sequence ?: clearedThroughSequence
            events = emptyList()
            selectedEventSequence = null
        }
    }

    override fun dismissBrowserStatus() {
        browserStatus = null
    }

    /** Runs [action] on the entry [handle] names; the MCP commands wait on it directly. */
    suspend fun runAction(handle: String, action: SoilEntryAction): SoilEntryActionResult = try {
        client.runAction(handle, action)
    } catch (e: JetWhaleMessagingException) {
        SoilEntryActionResult(error = "failed to reach the app: ${e.message}")
    }

    /** Reads the value of the entry [handle] names; the MCP commands wait on it directly. */
    suspend fun readValue(handle: String): SoilValueLoad = try {
        SoilValueLoad.Loaded(client.readValue(handle))
    } catch (e: JetWhaleMessagingException) {
        SoilValueLoad.Failed("Failed to reach the app: ${e.message}")
    }

    private fun replaceListedEntries(entries: List<ListedSoilEntry>) {
        val goneMutations = entries.filter(ListedSoilEntry::isGone)
        val evictedHandles = goneMutations.take((goneMutations.size - GONE_MUTATION_LIMIT).coerceAtLeast(0)).mapTo(mutableSetOf()) { it.entry.handle }
        listedEntries = entries.filter { it.entry.handle !in evictedHandles }
        val listedHandles = listedEntries.mapTo(mutableSetOf()) { it.entry.handle }
        lastActivityEpochMillisByHandle = lastActivityEpochMillisByHandle.filterKeys(listedHandles::contains)
        if (selectedHandle != null && selectedEntry == null) {
            selectedHandle = null
            selectedValueLoad = null
        }
        val goneValue = SoilValueLoad.Loaded(SoilEntryValue.EntryGone)
        if (selectedEntry?.isGone == true && selectedValueLoad != goneValue) {
            valueRequestNumber++
            selectedValueLoad = goneValue
        }
    }

    /**
     * Adds the [newEvents] not in the timeline yet, in sequence order. A snapshot taken to make up for
     * a dropped change event brings that event's events too, older than some already shown.
     */
    private fun appendEvents(newEvents: List<SoilEvent>) {
        val knownSequences = events.mapTo(HashSet(), SoilEvent::sequence)
        val unseen = newEvents.filter { it.sequence > clearedThroughSequence && it.sequence !in knownSequences }
        if (unseen.isEmpty()) return
        events = (events + unseen).sortedBy(SoilEvent::sequence).takeLast(EVENT_LIMIT)
        val listedHandles = listedEntries.mapTo(mutableSetOf()) { it.entry.handle }
        val unseenActivityEpochMillisByHandle = unseen.filter { it.handle in listedHandles }.groupBy(SoilEvent::handle).mapValues { (_, eventsOfHandle) -> eventsOfHandle.maxOf(SoilEvent::atEpochMillis) }
        lastActivityEpochMillisByHandle = lastActivityEpochMillisByHandle + unseenActivityEpochMillisByHandle.mapValues { (handle, atEpochMillis) -> maxOf(atEpochMillis, lastActivityEpochMillisByHandle[handle] ?: atEpochMillis) }
        if (selectedEventSequence != null && events.none { it.sequence == selectedEventSequence }) selectedEventSequence = null
    }

    /** Reads the selected entry's value again when its reply changed or the entry came back after Soil dropped it. */
    private fun reloadSelectedValueIfOutdated(previousSelection: ListedSoilEntry?) {
        val currentSelection = selectedEntry ?: return
        if (previousSelection == null) return
        val isReplyChanged = currentSelection.entry.replyRevision != previousSelection.entry.replyRevision
        if (isReplyChanged || (previousSelection.isGone && !currentSelection.isGone)) loadSelectedValue(currentSelection.entry.handle)
    }

    private fun loadSelectedValue(handle: String) {
        val requestNumber = synchronized(adoptionLock) { ++valueRequestNumber }
        scope.launch {
            val load = try {
                readValue(handle)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SoilValueLoad.Failed("Unexpected error: $e")
            }
            synchronized(adoptionLock) {
                if (requestNumber == valueRequestNumber && handle == selectedHandle) selectedValueLoad = load
            }
        }
    }

    private fun launchReportingFailures(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: JetWhaleMessagingException) {
                browserStatus = SoilBrowserStatus(message = "Failed to reach the app: ${e.message}", isError = true)
            } catch (e: Exception) {
                browserStatus = SoilBrowserStatus(message = "Unexpected error: $e", isError = true)
            }
        }
    }
}
