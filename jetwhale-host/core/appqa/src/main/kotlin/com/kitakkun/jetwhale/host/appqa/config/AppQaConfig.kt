package com.kitakkun.jetwhale.host.appqa.config

import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.Condition
import com.kitakkun.jetwhale.host.appqa.scenario.HttpRequestTemplate
import com.kitakkun.jetwhale.host.appqa.scenario.OpCall
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import kotlinx.serialization.json.JsonObject

/**
 * The project's app QA config, `.jetwhale/app-qa/config.json`. Every feature is on unless the
 * config turns it off; [disabledFeatures] lists what it turned off, for the report's header.
 *
 * @property actors Default bindings for actors by name, which a scenario's own bindings extend.
 * @property launchCommandsByActor Per actor of [actors], the processes that start its app. A run
 *   starts them for an actor no session matches, when one of its items is to run, and again when
 *   the actor's session ends during the run.
 * @property sessionWaitMillis How long a headless run waits, after its setup, for the app of every
 *   actor without a launch to connect.
 * @property uiQuietMillis How long an actor's UI tree has to stay unchanged after a step's action
 *   before the step checks anything; 0 checks right after one look.
 * @property feedbackMillis How soon an action on an actor's UI has to change its UI tree; a step whose
 *   action changed nothing in that time is recorded as showing no visible response.
 * @property capabilities Capabilities this environment declares beyond the ones the runner detects,
 *   such as `platform:android`. A declared platform stands only for actors whose app reports none.
 * @property accounts Test accounts by name, each a map of fields whose values may reference secrets.
 * @property models Model aliases per agent role, for the skill that runs the agents.
 * @property setup Commands the command-line run starts before the app; it never runs them for an
 *   agent's MCP call, where the agent prepares the environment itself.
 */
data class AppQaConfig(
    val actors: Map<String, ActorBinding>,
    val launchCommandsByActor: Map<String, List<ProcessCommand>>,
    val sessionWaitMillis: Long,
    val stepTimeoutMillis: Long,
    val uiQuietMillis: Long,
    val feedbackMillis: Long,
    val capabilities: List<String>,
    val accounts: Map<String, Map<String, TemplatedText>>,
    val states: Map<String, StateDefinition>,
    val ops: Map<String, OpDefinition>,
    val preflight: PreflightSettings,
    val setup: List<ProcessCommand>,
    val teardown: List<ProcessCommand>,
    val features: FeatureSwitches,
    val evidence: EvidenceSettings,
    val masking: MaskingRules,
    val coverageExclusions: List<String>,
    val platformRules: List<PlatformRule>,
    val allowedHosts: List<String>?,
    val budgets: Budgets,
    val runsToKeep: Int,
    val report: ReportSettings,
    val models: Map<String, String>,
    val labels: Map<String, String>,
) {
    /** The features this config turned off, as `name: off (config)` lines. */
    val disabledFeatures: List<String>
        get() = buildList {
            features.asMap().filterValues { !it }.keys.forEach { add("$it: off (config)") }
            if (!evidence.enabled) add("evidence: off (config)")
            evidence.disabledProviderIds.forEach { add("evidence from $it: off (config)") }
            evidence.disabledKinds.forEach { add("evidence of kind $it: off (config)") }
            preflight.disabledChecks.forEach { add("preflight check $it: off (config)") }
        }
}

/** The opt-out switches, all on by default. */
data class FeatureSwitches(
    val progressScreen: Boolean,
    val video: Boolean,
    val supervisor: Boolean,
    val evaluator: Boolean,
    val judge: Boolean,
    val coverage: Boolean,
    val flakyRetry: Boolean,
    val environmentGuard: Boolean,
    val unitTestCandidates: Boolean,
    val scenarioPromotion: Boolean,
    val probes: Boolean,
) {
    fun asMap(): Map<String, Boolean> = mapOf(
        "progress screen" to progressScreen,
        "video" to video,
        "supervisor" to supervisor,
        "evaluator" to evaluator,
        "judge" to judge,
        "diff coverage" to coverage,
        "flaky retry" to flakyRetry,
        "environment guard" to environmentGuard,
        "unit-test candidates" to unitTestCandidates,
        "scenario promotion" to scenarioPromotion,
        "probes" to probes,
    )

    companion object {
        val AllOn = FeatureSwitches(
            progressScreen = true,
            video = true,
            supervisor = true,
            evaluator = true,
            judge = true,
            coverage = true,
            flakyRetry = true,
            environmentGuard = true,
            unitTestCandidates = true,
            scenarioPromotion = true,
            probes = true,
        )
    }
}

/**
 * @property disabledProviderIds Plugin ids whose evidence is not collected.
 * @property disabledKinds Evidence kinds not collected from any provider, such as `screenshot`.
 */
data class EvidenceSettings(
    val enabled: Boolean,
    val disabledProviderIds: Set<String>,
    val disabledKinds: Set<String>,
)

/**
 * Masking is not optional; these rules add to the secrets the run resolved, which are always masked.
 *
 * @property headers Header names whose values are masked, compared case-insensitively.
 * @property jsonFields Object keys whose values are masked wherever they appear.
 * @property jsonPointers Exact locations to mask in a provider's JSON, as `providerId#/pointer`.
 * @property patterns Regular expressions whose matches are masked in any text.
 */
data class MaskingRules(
    val headers: Set<String>,
    val jsonFields: Set<String>,
    val jsonPointers: List<String>,
    val patterns: List<Regex>,
)

/**
 * @property timeoutMillis How long preflight may spend, across all scenarios, on its fixes for actors
 *   no session matches and on waiting for their apps to connect after them. An actor still unbound
 *   then has its items skipped. An actor whose only fix is an `adb reverse` waits a short while of
 *   it, enough for an app already running to reconnect.
 * @property ops Project checks, such as a backend's health, run before any item.
 * @property disabledChecks Preflight checks turned off by name.
 */
data class PreflightSettings(
    val timeoutMillis: Long,
    val ops: List<OpCall>,
    val disabledChecks: Set<String>,
)

/** @property outputs Which reports a run writes: `html`, `markdown`, `zip`, `artifact`. */
@JvmInline
value class ReportSettings(val outputs: List<String>)

/** Which platforms a hunk in files matching [glob] runs on; the first matching rule wins. */
data class PlatformRule(val glob: String, val platforms: Set<String>)

/**
 * @property supervisorAttemptsPerItem How many revisions the supervisor may try on one item before it
 *   is blocked.
 * @property maxProbeItems How many probe items the writer may add for a change. The writer keeps to it;
 *   the runner runs whatever items it is given.
 * @property rebindMillis How long the run may take, each time an actor's session ends, to start the
 *   actor's app again with its launch and wait for the new session.
 */
data class Budgets(
    val supervisorAttemptsPerItem: Int,
    val maxProbeItems: Int,
    val itemWallMillis: Long,
    val runWallMillis: Long,
    val rebindMillis: Long,
)

/**
 * A named state the runner reaches before an item, on one actor.
 *
 * @property params The arguments it takes, by name, each of a [ParamKind].
 * @property check Holds once the state is reached; a recipe that runs but leaves it false blocks
 *   the item.
 */
data class StateDefinition(
    val description: String?,
    val params: Map<String, ParamKind>,
    val recipe: List<RecipeStep>,
    val check: Condition?,
)

enum class ParamKind(val wireName: String) {
    Text("text"),

    /** The name of an account; `${args.<param>.<field>}` reads the account's field. */
    Account("account"),
}

sealed interface RecipeStep {
    data class Command(val command: ProcessCommand) : RecipeStep

    data class RunOp(val call: OpCall) : RecipeStep

    /** Steps through the app, on the actor the state is reached on. */
    data class Steps(val steps: List<ScenarioStep>) : RecipeStep

    /** A tool of a plugin in the actor's session, such as an Actions action or a Network mock rule. */
    data class CallTool(val tool: String, val arguments: JsonObject) : RecipeStep
}

/** A named operation on a server or an external service, usable as an action and as a condition. */
data class OpDefinition(
    val description: String?,
    val params: Map<String, ParamKind>,
    val implementation: OpImplementation,
    val timeoutMillis: Long?,
)

sealed interface OpImplementation {
    data class Http(val request: HttpRequestTemplate) : OpImplementation

    data class Command(val command: ProcessCommand) : OpImplementation

    data class Tool(val tool: String, val arguments: JsonObject) : OpImplementation
}

/**
 * A process to run, as an argument list with no shell in between.
 *
 * @property background Keep it running while the run goes on; it is stopped at the end.
 * @property readyLine For a background process, a line its output prints once it is ready.
 */
data class ProcessCommand(
    val arguments: List<TemplatedText>,
    val workingDirectory: String?,
    val background: Boolean,
    val readyLine: String?,
    val timeoutMillis: Long,
)
