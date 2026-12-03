package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.EvidenceSettings
import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
import java.nio.file.Path

/** The parts a run's steps share, for a project whose config defines no ops, states, masking or allowed hosts. */
class UnconfiguredRunParts(private val runDirectory: Path) {
    private val resolver = TemplateResolver(environmentVariables = emptyMap(), accounts = emptyMap())
    private val masker = EvidenceMasker(MaskingRules(headers = emptySet(), jsonFields = emptySet(), jsonPointers = emptyList(), patterns = emptyList()), resolver::resolvedSecrets)
    private val guard = EnvironmentGuard(allowedHosts = null, enabled = false)
    private val services = ExternalServices(runDirectory.toFile())
    private val operationRunner = OperationRunner(ops = emptyMap(), services = services, resolver = resolver, masker = masker, guard = guard, commandsAllowed = false, defaultTimeoutMillis = 1_000)

    fun stepExecutor(evidenceSettings: EvidenceSettings, uiQuietMillis: Long, feedbackMillis: Long): StepExecutor = StepExecutor(
        operationRunner = operationRunner,
        resolver = resolver,
        masker = masker,
        plan = ScenarioPlanRenderer(includesActorNames = false),
        guard = guard,
        evidenceSettings = evidenceSettings,
        defaultTimeoutMillis = 1_000,
        uiQuietMillis = uiQuietMillis,
        feedbackMillis = feedbackMillis,
        runDirectory = runDirectory,
    )

    fun itemRunnerWithFlakyRetry(stepExecutor: StepExecutor): ItemRunner = ItemRunner(
        stepExecutor = stepExecutor,
        stateReacher = StateReacher(states = emptyMap(), operationRunner = operationRunner, stepExecutor = stepExecutor, resolver = resolver, masker = masker, services = services, commandsAllowed = false),
        operationRunner = operationRunner,
        flakyRetry = true,
        supervisorEnabled = true,
        itemWallMillis = 60_000,
    )
}
