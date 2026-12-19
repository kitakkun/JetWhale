package com.kitakkun.jetwhale.host.data.plugin

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.model.AiOperatedUiTargetsService
import com.kitakkun.jetwhale.host.model.DynamicPluginBridgeProvider
import com.kitakkun.jetwhale.host.model.HostSession
import com.kitakkun.jetwhale.host.model.PluginComposeScene
import com.kitakkun.jetwhale.host.model.PluginComposeSceneService
import com.kitakkun.jetwhale.host.model.PluginInstanceService
import com.kitakkun.jetwhale.host.model.WindowInfoUpdater
import com.kitakkun.jetwhale.host.model.isComposeSceneClosedException
import com.kitakkun.jetwhale.host.sdk.InternalJetWhaleHostApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginUi
import com.kitakkun.jetwhale.host.sdk.LocalAiOperatedUiTargets
import com.kitakkun.jetwhale.host.sdk.LocalIsMcpCapture
import com.kitakkun.jetwhale.host.sdk.LocalJetWhalePluginStorage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(InternalComposeUiApi::class, InternalJetWhaleHostApi::class, ExperimentalJetWhaleApi::class)
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class DefaultPluginComposeSceneService(
    private val pluginBridgeProvider: DynamicPluginBridgeProvider,
    private val pluginInstanceService: PluginInstanceService,
    private val aiOperatedUiTargetsService: AiOperatedUiTargetsService,
) : PluginComposeSceneService {
    /** A scene together with the plugin instance it composes, so a replaced instance invalidates it. */
    private class CachedScene(
        val pluginInstance: JetWhaleHostPlugin,
        val scene: PluginComposeScene,
    )

    private data class SceneKey(val pluginId: String, val sessionId: String)

    private val pluginScenes = mutableMapOf<SceneKey, CachedScene>()

    private var hostDensity: Density = Density(1f)

    override fun updateHostDensity(density: Density) {
        hostDensity = density
    }

    override suspend fun getOrCreatePluginScene(
        pluginId: String,
        sessionId: String,
    ): PluginComposeScene {
        val pluginInstance = pluginInstanceService.getPluginInstanceForSession(
            pluginId = pluginId,
            sessionId = sessionId,
        ) ?: run {
            error("Plugin instance not found for pluginId=$pluginId, sessionId=$sessionId")
        }
        return withContext(Dispatchers.Main) {
            val sceneKey = SceneKey(pluginId, sessionId)
            val cached = pluginScenes[sceneKey]
            if (cached != null && cached.pluginInstance === pluginInstance && cached.scene.failure.value == null) return@withContext cached.scene
            cached?.scene?.composeScene?.close()

            val windowUpdatableContext = DynamicWindowInfoPlatformContext()
            val failure = mutableStateOf<Throwable?>(null)
            val composeScene = CanvasLayersComposeScene(
                density = hostDensity,
                // Dispatchers.Unconfined is the scene's default context. An exception the plugin
                // throws while recomposing or in an effect fails a coroutine here instead of
                // leaving render(); without a handler it would reach the thread's
                // uncaught-exception handler and leave the plugin UI frozen.
                coroutineContext = Dispatchers.Unconfined + CoroutineExceptionHandler { _, throwable ->
                    if (!throwable.isComposeSceneClosedException()) failure.value = throwable
                },
                platformContext = windowUpdatableContext,
            )
            val isMcpCapture = mutableStateOf(false)
            val operatedUiTargetsFlow = aiOperatedUiTargetsService.operatedUiTargetsFlow(pluginId = sceneKey.pluginId, sessionId = sceneKey.sessionId)

            composeScene.setContent {
                val operatedUiTargets by operatedUiTargetsFlow.collectAsState(initial = emptySet())
                CompositionLocalProvider(
                    LocalJetWhalePluginStorage provides pluginInstance.boundStorageForRuntime(),
                    LocalIsMcpCapture provides isMcpCapture.value,
                    LocalAiOperatedUiTargets provides operatedUiTargets,
                ) {
                    pluginBridgeProvider.PluginEntryPoint {
                        val ui = pluginInstance as? JetWhaleHostPluginUi ?: return@PluginEntryPoint
                        ui.Content()
                    }
                }
            }

            val scene = PluginComposeScene(
                composeScene = composeScene,
                windowInfoUpdater = windowUpdatableContext,
                semanticsOwners = windowUpdatableContext.semanticsOwners,
                isMcpCapture = isMcpCapture,
                pointerIcon = windowUpdatableContext.pointerIcon,
                failure = failure,
            )
            pluginScenes[sceneKey] = CachedScene(pluginInstance, scene)
            scene
        }
    }

    override fun disposePluginSceneForSession(sessionId: String) {
        val keysToRemove = pluginScenes.keys.filter { it.sessionId == sessionId }
        for (key in keysToRemove) {
            pluginScenes[key]?.scene?.composeScene?.close()
            pluginScenes.remove(key)
        }
    }

    override fun disposePluginScenesForPlugin(pluginId: String) {
        val keysToRemove = pluginScenes.keys.filter { it.pluginId == pluginId }
        for (key in keysToRemove) {
            pluginScenes[key]?.scene?.composeScene?.close()
            pluginScenes.remove(key)
        }
    }

    override fun disposeAppSessionPluginScenes() {
        val keysToRemove = pluginScenes.keys.filterNot { HostSession.isHost(it.sessionId) }
        for (key in keysToRemove) {
            pluginScenes[key]?.scene?.composeScene?.close()
            pluginScenes.remove(key)
        }
    }
}

@OptIn(InternalComposeUiApi::class)
private class DynamicWindowInfoPlatformContext(
    private val baseContext: PlatformContext = PlatformContext.Empty(),
) : PlatformContext by baseContext,
    WindowInfoUpdater {
    private var windowInfoOverride: WindowInfo? by mutableStateOf(null)
    override val windowInfo: WindowInfo get() = windowInfoOverride ?: baseContext.windowInfo

    val semanticsOwners = mutableSetOf<SemanticsOwner>()
    override val semanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
        override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
            semanticsOwners.add(semanticsOwner)
        }

        override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
            semanticsOwners.remove(semanticsOwner)
        }

        override fun onSemanticsChange(semanticsOwner: SemanticsOwner) = Unit
        override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) = Unit
    }

    // A nested ComposeScene owns no window, and PlatformContext.setPointerIcon is a no-op by
    // default, so Modifier.pointerHoverIcon inside a plugin would otherwise never reach a cursor.
    // Publish the request instead; the renderer applies it to the window it does own.
    val pointerIcon: MutableState<PointerIcon> = mutableStateOf(PointerIcon.Default)
    override fun setPointerIcon(pointerIcon: PointerIcon) {
        this.pointerIcon.value = pointerIcon
    }

    override val currentIntSize: IntSize get() = windowInfo.containerSize
    override val currentDpSize: DpSize get() = windowInfo.containerDpSize

    override fun updateWindowSize(intSize: IntSize, dpSize: DpSize) {
        // LocalWindowInfo is a static composition local: a new WindowInfo, even an equal one,
        // recomposes the whole plugin UI.
        if (intSize == currentIntSize && dpSize == currentDpSize) return
        windowInfoOverride = object : WindowInfo by baseContext.windowInfo {
            override val containerSize: IntSize = intSize
            override val containerDpSize: DpSize = dpSize
        }
    }
}
