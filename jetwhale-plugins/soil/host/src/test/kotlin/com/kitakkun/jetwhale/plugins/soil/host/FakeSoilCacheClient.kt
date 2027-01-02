package com.kitakkun.jetwhale.plugins.soil.host

import com.kitakkun.jetwhale.plugins.soil.protocol.SoilCacheCoverage
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilCacheSnapshot
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntry
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryAction
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryActionResult
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryId
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryKind
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryLocation
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryState
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEntryValue
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEvent
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilEventKind
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilFetchStatus
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilStatus
import com.kitakkun.jetwhale.plugins.soil.protocol.SoilValueEncoding
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Clock
import kotlin.time.Instant

internal const val HOST_NOW = 1_000L

internal val readableCoverage = SoilCacheCoverage(clientClassName = "SwrCache", isClientReadable = true, includesInactiveEntries = true, includesSubscriptions = false)

internal object FixedClock : Clock {
    override fun now(): Instant = Instant.fromEpochSeconds(HOST_NOW)
}

internal class FakeSoilCacheClient(
    var snapshot: SoilCacheSnapshot,
) : SoilCacheClient {
    var actionResult = SoilEntryActionResult(error = null)
    val valueRequestHandles = mutableListOf<String>()
    val actionRequests = mutableListOf<Pair<String, SoilEntryAction>>()

    var snapshotRequestCount = 0

    /** Answered before [snapshot], one per request. */
    val queuedSnapshots = ArrayDeque<SoilCacheSnapshot>()

    override suspend fun takeSnapshot(): SoilCacheSnapshot {
        snapshotRequestCount++
        return queuedSnapshots.removeFirstOrNull() ?: snapshot
    }

    override suspend fun readValue(handle: String): SoilEntryValue {
        valueRequestHandles += handle
        return SoilEntryValue.Json(encoding = SoilValueEncoding.CLASS_SERIALIZERS, json = JsonPrimitive("value of $handle"))
    }

    override suspend fun runAction(handle: String, action: SoilEntryAction): SoilEntryActionResult {
        actionRequests += handle to action
        return actionResult
    }
}

internal fun queryEntry(
    handle: String,
    namespace: String,
    location: SoilEntryLocation = SoilEntryLocation.ACTIVE,
    status: SoilStatus = SoilStatus.SUCCESS,
    replyUpdatedAt: Long = 900,
    staleAt: Long = 950,
    isObserved: Boolean = true,
) = SoilEntry(
    handle = handle,
    kind = SoilEntryKind.QUERY,
    location = location,
    id = SoilEntryId(className = "QueryId", namespace = namespace, tags = emptyList()),
    state = SoilEntryState.Query(
        status = status,
        hasReply = status == SoilStatus.SUCCESS,
        replyUpdatedAt = replyUpdatedAt,
        error = null,
        errorUpdatedAt = 0,
        staleAt = staleAt,
        fetchStatus = SoilFetchStatus.Idle,
        isInvalidated = false,
    ),
    isObserved = isObserved,
    options = emptyMap(),
    replyRevision = 0,
    inactiveSinceEpochMillis = null,
    inFlightSinceEpochMillis = null,
    chunkParams = null,
)

internal fun subscriptionEntry(handle: String, namespace: String) = SoilEntry(
    handle = handle,
    kind = SoilEntryKind.SUBSCRIPTION,
    location = SoilEntryLocation.ACTIVE,
    id = SoilEntryId(className = "SubscriptionId", namespace = namespace, tags = emptyList()),
    state = SoilEntryState.Subscription(status = SoilStatus.SUCCESS, hasReply = true, replyUpdatedAt = 999, error = null, errorUpdatedAt = 0, restartedAt = 0),
    isObserved = true,
    options = emptyMap(),
    replyRevision = 0,
    inactiveSinceEpochMillis = null,
    inFlightSinceEpochMillis = null,
    chunkParams = null,
)

internal fun mutationEntry(handle: String, namespace: String) = SoilEntry(
    handle = handle,
    kind = SoilEntryKind.MUTATION,
    location = SoilEntryLocation.ACTIVE,
    id = SoilEntryId(className = "MutationId", namespace = namespace, tags = emptyList()),
    state = SoilEntryState.Mutation(status = SoilStatus.SUCCESS, hasReply = true, replyUpdatedAt = 990, error = null, errorUpdatedAt = 0, mutatedCount = 1, submittedAt = 990),
    isObserved = false,
    options = emptyMap(),
    replyRevision = 0,
    inactiveSinceEpochMillis = null,
    inFlightSinceEpochMillis = null,
    chunkParams = null,
)

internal fun snapshotOf(vararg entries: SoilEntry, revision: Long = 1, agentEpochSeconds: Long = HOST_NOW, recentEvents: List<SoilEvent> = emptyList()) = SoilCacheSnapshot(
    coverage = readableCoverage,
    entries = entries.toList(),
    revision = revision,
    agentEpochMillis = agentEpochSeconds * 1000,
    recentEvents = recentEvents,
)

internal fun eventOf(sequence: Long, entry: SoilEntry, kind: SoilEventKind, atEpochMillis: Long = HOST_NOW * 1000) = SoilEvent(
    sequence = sequence,
    atEpochMillis = atEpochMillis,
    handle = entry.handle,
    entryKind = entry.kind,
    entryId = entry.id,
    kind = kind,
    durationMillis = null,
    detail = null,
)
