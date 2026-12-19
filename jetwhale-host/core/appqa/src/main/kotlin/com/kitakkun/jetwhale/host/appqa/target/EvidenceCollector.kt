package com.kitakkun.jetwhale.host.appqa.target

import com.kitakkun.jetwhale.host.model.McpPermissionsRepository
import com.kitakkun.jetwhale.host.model.McpToolPermission
import com.kitakkun.jetwhale.host.model.PluginFactoryRepository
import com.kitakkun.jetwhale.host.model.PluginInstanceService
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidence
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidenceProvider
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidenceRequest
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Collects evidence from every enabled plugin instance that provides it. */
interface EvidenceCollector {
    suspend fun collect(
        sessionIds: List<String>,
        deviceIds: List<String>,
        fromEpochMillis: Long,
        toEpochMillis: Long,
        outputDirectory: Path,
    ): List<CollectedEvidence>
}

private const val PROVIDER_TIMEOUT_MILLIS = 10_000L

/**
 * Asks each [JetWhaleEvidenceProvider] among the loaded plugin instances of the given sessions whose
 * plugin AI agents may inspect: evidence shows what the plugin's own screen shows, so it is held to
 * the same "UI → Inspect" permission. A provider that throws or takes too long gives nothing for
 * that step, and a file it hands that cannot be copied is left out; neither fails the step.
 */
@Inject
@ContributesBinding(AppScope::class)
class PluginEvidenceCollector(
    private val pluginInstanceService: PluginInstanceService,
    private val pluginFactoryRepository: PluginFactoryRepository,
    private val permissionsRepository: McpPermissionsRepository,
) : EvidenceCollector {
    private val logger = LoggerFactory.getLogger(PluginEvidenceCollector::class.java)

    override suspend fun collect(
        sessionIds: List<String>,
        deviceIds: List<String>,
        fromEpochMillis: Long,
        toEpochMillis: Long,
        outputDirectory: Path,
    ): List<CollectedEvidence> {
        val permissions = permissionsRepository.permissionsFlow.value
        val providerInstances = pluginInstanceService.getLoadedPluginInstances().filter {
            it.sessionId in sessionIds && it.plugin is JetWhaleEvidenceProvider && permissions.allows(McpToolPermission.PluginInspect, it.pluginId)
        }
        return providerInstances.flatMap { instance ->
            val provider = instance.plugin as JetWhaleEvidenceProvider
            val providerVersion = pluginFactoryRepository.loadedPlugins[instance.pluginId]?.manifest?.version
            val providerDirectory = Files.createDirectories(outputDirectory.resolve(instance.pluginId))
            val request = JetWhaleEvidenceRequest(
                fromEpochMillis = fromEpochMillis,
                toEpochMillis = toEpochMillis,
                deviceIds = deviceIds,
                outputDirectory = providerDirectory.toFile(),
            )
            val entries = try {
                withTimeoutOrNull(PROVIDER_TIMEOUT_MILLIS) { provider.provideEvidence(request) }.orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (
                // A provider is any plugin's code; whatever it throws must cost only its own evidence.
                @Suppress("KOTRAIL_CATCH_TOO_BROAD") e: Exception,
            ) {
                logger.warn("Evidence provider ${instance.pluginId} failed", e)
                emptyList()
            }
            entries.mapNotNull { entry ->
                try {
                    entry.toCollectedEvidence(instance.pluginId, providerVersion, providerDirectory)
                } catch (e: IOException) {
                    logger.warn("Evidence '${entry.title}' of ${instance.pluginId} could not be copied", e)
                    null
                }
            }
        }
    }

    private fun JetWhaleEvidence.toCollectedEvidence(providerId: String, providerVersion: String?, providerDirectory: Path): CollectedEvidence = when (this) {
        is JetWhaleEvidence.Json -> buildCollectedEvidence(providerId, providerVersion, mediaType = "application/json", json = json, text = null, file = null)

        is JetWhaleEvidence.Text -> buildCollectedEvidence(providerId, providerVersion, mediaType = "text/plain", json = null, text = text, file = null)

        is JetWhaleEvidence.FileContent -> {
            val source = file.toPath()
            val destination = if (source.parent == providerDirectory) source else Files.copy(source, providerDirectory.resolve(source.fileName), StandardCopyOption.REPLACE_EXISTING)
            buildCollectedEvidence(providerId, providerVersion, mediaType = mediaType, json = null, text = null, file = destination)
        }
    }

    private fun JetWhaleEvidence.buildCollectedEvidence(providerId: String, providerVersion: String?, mediaType: String, json: JsonElement?, text: String?, file: Path?) = CollectedEvidence(
        providerId = providerId,
        providerVersion = providerVersion,
        kind = kind,
        title = title,
        description = description,
        mediaType = mediaType,
        json = json,
        text = text,
        file = file,
    )
}
