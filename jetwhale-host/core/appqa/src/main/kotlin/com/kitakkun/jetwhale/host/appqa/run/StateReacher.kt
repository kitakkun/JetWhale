package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.RECIPE_ACTOR
import com.kitakkun.jetwhale.host.appqa.config.RecipeStep
import com.kitakkun.jetwhale.host.appqa.config.StateDefinition
import com.kitakkun.jetwhale.host.appqa.record.OpRunRecord
import com.kitakkun.jetwhale.host.appqa.record.StateRunRecord
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.BuiltIns
import com.kitakkun.jetwhale.host.appqa.scenario.Condition
import com.kitakkun.jetwhale.host.appqa.scenario.Expectation
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.StateRef
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * The outcome of reaching a state.
 *
 * @property unsupportedPlatformReason Set for a built-in state the actor's platform cannot reach, which
 *   skips the item rather than blocking it: what the state would need, worded to follow "needs".
 * @property guardViolation Set when the app called a host the guard does not allow while the state was
 *   being reached; the run stops.
 */
data class StateOutcome(val record: StateRunRecord, val unsupportedPlatformReason: String?, val guardViolation: String?)

/**
 * Reaches named states on an actor before an item runs, and on its own for a caller that only
 * wants an app in a given state. It runs only the state's recipe as the config wrote it.
 *
 * @param commandsAllowed Whether the "Run project commands" permission is granted; the built-in
 *   states run adb on the host, so without it they are not reached.
 */
class StateReacher(
    private val states: Map<String, StateDefinition>,
    private val operationRunner: OperationRunner,
    private val stepExecutor: StepExecutor,
    private val resolver: TemplateResolver,
    private val masker: EvidenceMasker,
    private val services: ExternalServices,
    private val commandsAllowed: Boolean,
) {
    suspend fun reach(ref: StateRef, targets: Map<String, ScenarioTarget>, bindings: Map<String, ActorBinding>, evidenceDirectory: Path): StateOutcome {
        val target = targets[ref.on] ?: return failed(ref, "actor '${ref.on}' is bound to no session", emptyList())
        if (ref.state in BuiltIns.states) return reachBuiltIn(ref, bindings[ref.on])
        val definition = states[ref.state] ?: return failed(ref, "state '${ref.state}' is not defined in config.json", emptyList())
        val scope = try {
            ResolutionScope(args = ref.args.mapValues { (_, value) -> resolver.resolve(value, ResolutionScope.Scenario) }, paramKinds = definition.params)
        } catch (e: UnresolvedReferenceException) {
            return failed(ref, e.message.orEmpty(), emptyList())
        }
        val context = RecipeContext(target, StepBinding(targets) { name -> if (name == RECIPE_ACTOR) ref.on else name }, scope, evidenceDirectory.resolve("state-${ref.state}"), mutableListOf())
        definition.recipe.forEachIndexed { index, step ->
            runRecipeStep(step, context)?.let { reason -> return failed(ref, "recipe step $index: $reason", context.operationRecords).copy(guardViolation = context.guardViolation) }
        }
        val check = definition.check
        val detail = if (check == null) "recipe ran" else checkState(check, context)
        return StateOutcome(
            record = StateRunRecord(on = ref.on, state = ref.state, reached = detail != null, detail = detail ?: "the recipe ran, but the state's check did not hold", operations = context.operationRecords),
            unsupportedPlatformReason = null,
            guardViolation = context.guardViolation,
        )
    }

    /** Checks a state's condition; returns how it was reached, or null when the check did not hold. */
    private suspend fun checkState(check: Condition, context: RecipeContext): String? {
        val checkStep = ScenarioStep(on = RECIPE_ACTOR, action = null, actionRunCount = 1, until = null, expectations = listOf(Expectation(check, holdMillis = null)), captures = emptyList(), timeoutMillis = null, note = null)
        val checked = stepExecutor.runStep(checkStep, index = 0, binding = context.binding, scope = context.scope, evidenceDirectory = context.evidenceDirectory.resolve("check"))
        checked.guardViolation?.let { context.guardViolation = it }
        return "reached and checked".takeIf { checked.record.outcome == StepOutcome.Passed && checked.guardViolation == null }
    }

    private class RecipeContext(
        val target: ScenarioTarget,
        val binding: StepBinding,
        val scope: ResolutionScope,
        val evidenceDirectory: Path,
        val operationRecords: MutableList<OpRunRecord>,
    ) {
        var guardViolation: String? = null
    }

    /** Runs one recipe step; returns why it failed, or null when it succeeded. */
    private suspend fun runRecipeStep(step: RecipeStep, context: RecipeContext): String? = when (step) {
        is RecipeStep.Command -> operationRunner.runCommand(step.command, context.scope, label = "command ${step.command.arguments.firstOrNull()?.template.orEmpty()}").let { outcome ->
            context.operationRecords += outcome.record
            outcome.blockedReason ?: "the command failed".takeUnless { outcome.succeeded }
        }

        is RecipeStep.RunOp -> operationRunner.runOp(step.call, context.scope, context.target).let { outcome ->
            context.operationRecords += outcome.record
            outcome.blockedReason ?: "op ${step.call.op} failed".takeUnless { outcome.succeeded }
        }

        is RecipeStep.CallTool -> when (val result = context.target.callTool(step.tool, resolver.resolve(step.arguments, context.scope) as JsonObject)) {
            is TargetResult.Done -> null
            is TargetResult.Refused -> "${step.tool} refused: ${result.message}"
        }

        is RecipeStep.Steps -> step.steps.withIndex().firstNotNullOfOrNull { (index, recipeStep) ->
            val result = stepExecutor.runStep(recipeStep, index, context.binding, context.scope, context.evidenceDirectory)
            result.guardViolation?.let { context.guardViolation = it }
            result.guardViolation?.let { "guard: $it" } ?: result.blockedReason ?: "step $index ${result.record.outcome.name.lowercase()}: ${result.record.failures.joinToString("; ")}${result.record.stop?.message.orEmpty()}"
                .takeUnless { result.record.outcome == StepOutcome.Passed }
        }
    }

    /** `jetwhale.clearAppData` and `jetwhale.launchApp`, on Android through adb. */
    private suspend fun reachBuiltIn(ref: StateRef, binding: ActorBinding?): StateOutcome {
        val serial = binding?.deviceSerial
        val androidPackage = binding?.androidPackage
        if (serial == null || androidPackage == null) {
            return StateOutcome(
                record = StateRunRecord(on = ref.on, state = ref.state, reached = false, detail = "needs an Android actor with 'deviceSerial' and 'androidPackage'", operations = emptyList()),
                unsupportedPlatformReason = "an Android actor that names 'deviceSerial' and 'androidPackage', the only kind ${ref.state} is implemented for",
                guardViolation = null,
            )
        }
        if (!commandsAllowed) {
            return failed(ref, "${ref.state} runs adb on the host, which needs the \"Run project commands\" permission; allow it in Settings → AI Agents → Permissions", emptyList())
        }
        val adbArguments = when (ref.state) {
            BuiltIns.CLEAR_APP_DATA_STATE -> listOf("adb", "-s", serial, "shell", "pm", "clear", androidPackage)
            else -> listOf("adb", "-s", serial, "shell", "monkey", "-p", androidPackage, "-c", "android.intent.category.LAUNCHER", "1")
        }
        val startedAt = System.currentTimeMillis()
        val result = services.runCommand(arguments = adbArguments, displayArguments = adbArguments, workingDirectory = null, timeoutMillis = ADB_TIMEOUT_MILLIS)
        val record = OpRunRecord(label = ref.state, startedAtEpochMillis = startedAt, endedAtEpochMillis = System.currentTimeMillis(), succeeded = result.succeeded, request = result.request, output = result.output)
        return StateOutcome(
            record = StateRunRecord(on = ref.on, state = ref.state, reached = result.succeeded, detail = if (result.succeeded) "done through adb" else "adb failed", operations = listOf(record)),
            unsupportedPlatformReason = null,
            guardViolation = null,
        )
    }

    private fun failed(ref: StateRef, detail: String, operationRecords: List<OpRunRecord>) = StateOutcome(
        record = StateRunRecord(on = ref.on, state = ref.state, reached = false, detail = masker.maskText(detail), operations = operationRecords),
        unsupportedPlatformReason = null,
        guardViolation = null,
    )
}

private const val ADB_TIMEOUT_MILLIS = 30_000L
