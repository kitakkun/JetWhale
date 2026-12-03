package com.kitakkun.jetwhale.host.appqa.screen

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.record.AttemptRecord
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.EvidenceRecord
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StepRecord
import com.kitakkun.jetwhale.host.appqa.report.AgentSections
import com.kitakkun.jetwhale.host.appqa.report.Disputes
import com.kitakkun.jetwhale.host.appqa.report.Evaluation
import com.kitakkun.jetwhale.host.appqa.runs.AppQaRunSnapshot
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Path

internal val FIXTURE_RUN_DIRECTORY: Path = Path.of("/project/.jetwhale/app-qa/runs/20261203-120000-000")

internal fun runSnapshot(record: RunRecord, evaluation: Evaluation?, disputes: Disputes?) = AppQaRunSnapshot(
    runDirectory = FIXTURE_RUN_DIRECTORY,
    record = record,
    agentSections = AgentSections(evaluation = evaluation, judgment = null, disputes = disputes),
    config = checkNotNull(AppQaConfigReader().read(JsonObject(mapOf("formatVersion" to JsonPrimitive(1), "labels" to JsonObject(mapOf("bug" to JsonPrimitive("type: bug"), "ux-concern" to JsonPrimitive("design")))))).value),
    live = false,
)

internal fun runRecord(phase: RunPhase, items: List<ItemRecord>) = RunRecord(
    schemaVersion = 1,
    runId = "20261203-120000-000",
    phase = phase,
    startedAtEpochMillis = 1_000_000L,
    finishedAtEpochMillis = if (phase == RunPhase.Done) 1_010_000L else null,
    scenarios = emptyList(),
    environment = EnvironmentSection(hostVersion = "test", actors = emptyMap(), capabilities = emptyList(), guard = "environment guard: on"),
    features = FeaturesSection(disabled = emptyList(), budgetsHit = emptyList()),
    preflight = emptyList(),
    items = items,
    videos = emptyList(),
    hostChanges = emptyList(),
    aborted = null,
    revision = null,
    coverage = null,
    unitTestCandidates = emptyList(),
    actorRebinds = emptyList(),
)

internal fun itemRecord(id: String, outcome: ItemOutcome, steps: List<StepRecord>, hypothesis: String?) = ItemRecord(
    scenarioId = "orders",
    id = id,
    title = "Item $id",
    intent = "What $id checks.",
    hypothesis = hypothesis,
    sources = emptyList(),
    actors = listOf("alice", "bob"),
    platforms = emptyList(),
    plan = emptyList(),
    outcome = outcome,
    attempts = listOf(AttemptRecord(attempt = 1, startedAtEpochMillis = 1_001_000L, endedAtEpochMillis = 1_002_000L, states = emptyList(), steps = steps)),
    cleanup = emptyList(),
    skipReason = null,
    skipNeeds = null,
    blockedReason = null,
    itemSha256 = "",
    sourceFileSha256 = emptyMap(),
)

internal fun stepRecord(evidence: List<EvidenceRecord>) = StepRecord(
    index = 0,
    on = "alice",
    sentence = "alice taps [tag=send]",
    actionSentence = "alice taps [tag=send]",
    startedAtEpochMillis = 1_001_000L,
    endedAtEpochMillis = 1_001_500L,
    outcome = StepOutcome.Failed,
    failures = listOf("expected bob shows \"hello\""),
    stop = null,
    captured = emptyMap(),
    operations = emptyList(),
    evidence = evidence,
    judgedByCoordinates = false,
    localeSensitive = false,
    uiSettle = null,
    noVisibleResponseWithinMillis = null,
)

internal fun evidenceRecord(actor: String, providerId: String, mediaType: String, path: String?) = EvidenceRecord(
    actor = actor,
    providerId = providerId,
    providerVersion = null,
    kind = "screen",
    title = "$actor $providerId",
    description = "",
    mediaType = mediaType,
    path = path,
    json = null,
    text = if (path == null) "log line" else null,
)
