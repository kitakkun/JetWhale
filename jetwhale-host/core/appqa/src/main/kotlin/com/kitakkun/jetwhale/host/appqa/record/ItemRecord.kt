package com.kitakkun.jetwhale.host.appqa.record

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
enum class ItemOutcome {
    @SerialName("pending")
    Pending,

    @SerialName("running")
    Running,

    @SerialName("passed")
    Passed,

    @SerialName("failed")
    Failed,

    /** Failed once, then passed on the retry. */
    @SerialName("flaky")
    Flaky,

    /** The runner could not reach what the item checks: a node to act on was missing or ambiguous. */
    @SerialName("stopped")
    Stopped,

    /** Tried, and the environment failed: a state, a preflight check, the guard or a budget. */
    @SerialName("blocked")
    Blocked,

    /** Known in advance not to be verifiable here, with a reason from a fixed list. */
    @SerialName("skipped")
    Skipped,
}

/**
 * @property itemSha256 Of the item's JSON as run, so a later run can tell whether it changed.
 * @property sourceFileSha256 Of each file the item's diff sources point at, by path, as it was when
 *   the item ran.
 * @property hypothesis What the item probes: set for an item written to try to break the change.
 * @property plan The item rendered as sentences, one per step.
 * @property skipReason The fixed reason when [outcome] is skipped, and [skipNeeds] what it would take.
 * @property blockedReason Why the item was blocked, prefixed `preflight:`, `state:`, `guard:`,
 *   `budget:` or `session:`.
 */
@Serializable
data class ItemRecord(
    val scenarioId: String,
    val id: String,
    val title: String,
    val intent: String,
    val hypothesis: String?,
    val sources: List<String>,
    val actors: List<String>,
    val platforms: List<String>,
    val plan: List<String>,
    val outcome: ItemOutcome,
    val attempts: List<AttemptRecord>,
    val cleanup: List<OpRunRecord>,
    val skipReason: String?,
    val skipNeeds: String?,
    val blockedReason: String?,
    val itemSha256: String,
    val sourceFileSha256: Map<String, String>,
) {
    val qualifiedId: String get() = "$scenarioId/$id"
}

@Serializable
data class AttemptRecord(
    val attempt: Int,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long?,
    val states: List<StateRunRecord>,
    val steps: List<StepRecord>,
)

@Serializable
data class StateRunRecord(
    val on: String,
    val state: String,
    val reached: Boolean,
    val detail: String,
    val operations: List<OpRunRecord>,
)

@Serializable
enum class StepOutcome {
    @SerialName("running")
    Running,

    @SerialName("passed")
    Passed,

    @SerialName("failed")
    Failed,

    @SerialName("stopped")
    Stopped,

    @SerialName("blocked")
    Blocked,
}

/**
 * @property sentence The step as the plan renders it.
 * @property actionSentence The step's action alone, as [sentence] begins; null when the step takes none.
 * @property failures For a failed step, each expectation that did not hold: what it wanted and what
 *   it saw.
 * @property stop For a stopped step, why the runner could not go on.
 * @property judgedByCoordinates The step tapped or swiped at fixed points rather than at a node.
 * @property localeSensitive The step picks a node by text that changes with the app's language.
 * @property uiSettle How the step waited after its action for the actor's UI to stop changing; null
 *   when it took no action, or the actor's UI tree could not be read.
 * @property noVisibleResponseWithinMillis Set, to the config's `steps.feedbackMillis`, when the step's
 *   action on the actor's UI changed nothing in its UI tree within that time; null when it did, or the
 *   step took no such action.
 */
@Serializable
data class StepRecord(
    val index: Int,
    val on: String,
    val sentence: String,
    val actionSentence: String?,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long?,
    val outcome: StepOutcome,
    val failures: List<String>,
    val stop: StopRecord?,
    val captured: Map<String, String>,
    val operations: List<OpRunRecord>,
    val evidence: List<EvidenceRecord>,
    val judgedByCoordinates: Boolean,
    val localeSensitive: Boolean,
    val uiSettle: UiSettleRecord?,
    val noVisibleResponseWithinMillis: Long?,
)

/**
 * @property quietMillis How long the UI tree had to stay unchanged to count as settled.
 * @property waitedMillis How long the step waited after its action before it went on.
 * @property settled False when the step's timeout ran out first, so the step went on while the UI was
 *   still changing.
 */
@Serializable
data class UiSettleRecord(val quietMillis: Long, val waitedMillis: Long, val settled: Boolean)

@Serializable
data class StopRecord(
    val reason: StopReason,
    val message: String,
    val candidates: List<String>,
)

@Serializable
enum class StopReason(val wireName: String) {
    @SerialName("not-found")
    NotFound("not-found"),

    @SerialName("ambiguous")
    Ambiguous("ambiguous"),

    @SerialName("action-refused")
    ActionRefused("action-refused"),

    @SerialName("until-timeout")
    UntilTimeout("until-timeout"),
}

/** An op, HTTP request or command the run made on a server or service, masked. */
@Serializable
data class OpRunRecord(
    val label: String,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long,
    val succeeded: Boolean,
    val request: JsonElement?,
    val output: JsonElement?,
)

/**
 * @property path Relative to the run directory, for an entry written to a file.
 * @property json The entry itself, masked, for a JSON entry.
 */
@Serializable
data class EvidenceRecord(
    val actor: String,
    val providerId: String,
    val providerVersion: String?,
    val kind: String,
    val title: String,
    val description: String,
    val mediaType: String,
    val path: String?,
    val json: JsonElement?,
    val text: String?,
)
