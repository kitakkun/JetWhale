package com.kitakkun.jetwhale.host.appqa.record

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The version of `run.json`'s shape. Readers ignore sections they do not know. */
const val RUN_RECORD_SCHEMA_VERSION = 1

/**
 * `run.json`: everything a run did and saw, in named sections. The progress screen and the
 * Markdown report both render this one record, so a run in progress is a report partly filled in.
 * Agents add their own sections as sibling files (`evaluation.json`, `judgment.json`) rather than
 * editing this one.
 */
@Serializable
data class RunRecord(
    val schemaVersion: Int,
    val runId: String,
    val phase: RunPhase,
    val startedAtEpochMillis: Long,
    val finishedAtEpochMillis: Long?,
    val scenarios: List<ScenarioReference>,
    val environment: EnvironmentSection,
    val features: FeaturesSection,
    val preflight: List<PreflightCheckRecord>,
    val items: List<ItemRecord>,
    val videos: List<VideoRecord>,
    val hostChanges: List<String>,
    val aborted: String?,
    val revision: RevisionRecord?,
    val coverage: CoverageSection?,
    val unitTestCandidates: List<UnitTestCandidateRecord>,
)

@Serializable
enum class RunPhase {
    @SerialName("preflight")
    Preflight,

    @SerialName("running")
    Running,

    @SerialName("evaluating")
    Evaluating,

    @SerialName("done")
    Done,
}

/** @property sha256 Of the scenario file's bytes as run. */
@Serializable
data class ScenarioReference(val id: String, val title: String, val path: String, val sha256: String)

/**
 * @property actors Per actor: the session it bound to and what the target reported about it.
 * @property hostVersion The host that ran the scenario.
 * @property capabilities Everything the environment offered, declared and detected.
 * @property guard How network destinations were guarded, in a sentence.
 */
@Serializable
data class EnvironmentSection(
    val hostVersion: String,
    val actors: Map<String, JsonObject>,
    val capabilities: List<String>,
    val guard: String,
)

/** @property disabled What the config or the command line turned off, as `name: off (reason)`. */
@Serializable
data class FeaturesSection(
    val disabled: List<String>,
    val budgetsHit: List<String>,
)

@Serializable
data class PreflightCheckRecord(
    val name: String,
    val passed: Boolean,
    val detail: String,
    val fixAttempted: String?,
    val durationMillis: Long,
)

@Serializable
data class VideoRecord(val actor: String, val path: String, val startedAtEpochMillis: Long)

/** @property changedItems Items whose steps the revision changed compared with the previous run. */
@Serializable
data class RevisionRecord(val previousRunDirectory: String, val changedItems: List<String>)

/**
 * @property uncovered Hunks no item verified on a platform they apply to.
 * @property excluded Hunks left out by a config path rule, with the rule.
 * @property coveredByTests Hunks an existing unit test covers, with the test.
 */
@Serializable
data class CoverageSection(
    val checked: Boolean,
    val diffBase: String?,
    val covered: List<HunkCoverage>,
    val uncovered: List<HunkCoverage>,
    val excluded: List<HunkCoverage>,
    val coveredByTests: List<HunkCoverage>,
    val specSectionsUncovered: List<String>,
)

/** @property note The items that cover it, the rule that excluded it, or the test that covers it. */
@Serializable
data class HunkCoverage(val hunk: String, val note: String)

@Serializable
data class UnitTestCandidateRecord(val source: String, val expectation: String)
