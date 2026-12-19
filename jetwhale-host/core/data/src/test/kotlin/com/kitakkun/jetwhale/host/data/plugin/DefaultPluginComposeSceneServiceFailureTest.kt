package com.kitakkun.jetwhale.host.data.plugin

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import com.kitakkun.jetwhale.host.data.server.DefaultAiOperatedUiTargetsService
import com.kitakkun.jetwhale.host.model.DynamicPluginBridgeProvider
import com.kitakkun.jetwhale.host.model.PluginComposeScene
import com.kitakkun.jetwhale.host.model.PluginInstanceService
import com.kitakkun.jetwhale.host.sdk.InternalJetWhaleHostApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginUi
import com.kitakkun.jetwhale.host.sdk.JetWhalePluginStorage
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.mock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.time.Clock

/**
 * A plugin UI that throws must not take the host's window down with it: the scene records the
 * exception, stops rendering, and is rebuilt the next time the plugin is opened.
 */
@OptIn(InternalComposeUiApi::class, InternalJetWhaleHostApi::class)
class DefaultPluginComposeSceneServiceFailureTest {
    private val pluginId = "com.example.plugin"
    private val sessionId = "session-1"

    @Test
    fun `a throw while drawing is recorded and rethrown to the renderer`() = runBlocking {
        val armed = mutableStateOf(false)
        val scene = sceneFor(ThrowingUiPlugin(armed, inDraw = true))
        render(scene)

        withContext(Dispatchers.Main) {
            armed.value = true
            Snapshot.sendApplyNotifications()
        }
        assertFailsWith<IllegalStateException> { render(scene) }

        assertEquals("draw boom", scene.failure.value?.message)
    }

    @Test
    fun `a throw while recomposing is recorded instead of escaping to the thread`() = runBlocking {
        val armed = mutableStateOf(false)
        val scene = sceneFor(ThrowingUiPlugin(armed, inDraw = false))
        render(scene)

        withContext(Dispatchers.Main) {
            armed.value = true
            Snapshot.sendApplyNotifications()
        }
        runCatching { render(scene) }

        assertEquals("composition boom", scene.failure.value?.message)
    }

    @Test
    fun `an effect that throws after the first frame marks the scene failedScene instead of freezing it`() = runBlocking {
        val armed = mutableStateOf(false)
        val scene = sceneFor(EffectThrowingUiPlugin(armed))
        render(scene)
        assertNull(scene.failure.value)

        withContext(Dispatchers.Main) {
            armed.value = true
            Snapshot.sendApplyNotifications()
        }
        runCatching { render(scene) }

        assertEquals("effect boom", scene.failure.value?.message)
    }

    @Test
    fun `a failedScene scene is not rendered again and is replaced on the next request`() = runBlocking {
        val armed = mutableStateOf(false)
        val plugin = ThrowingUiPlugin(armed, inDraw = true)
        val service = serviceFor(plugin)
        val failedScene = service.getOrCreatePluginScene(pluginId, sessionId)
        render(failedScene)
        withContext(Dispatchers.Main) {
            armed.value = true
            Snapshot.sendApplyNotifications()
        }
        runCatching { render(failedScene) }
        assertNotNull(failedScene.failure.value)
        withContext(Dispatchers.Main) {
            armed.value = false
            Snapshot.sendApplyNotifications()
        }

        assertEquals("draw boom", assertFailsWith<IllegalStateException> { render(failedScene) }.message)
        val freshScene = service.getOrCreatePluginScene(pluginId, sessionId)

        assertNotSame(failedScene, freshScene)
        assertNull(freshScene.failure.value)
    }

    private suspend fun sceneFor(plugin: JetWhaleHostPlugin): PluginComposeScene = serviceFor(plugin).getOrCreatePluginScene(pluginId, sessionId)

    private fun serviceFor(plugin: JetWhaleHostPlugin) = DefaultPluginComposeSceneService(
        pluginBridgeProvider = object : DynamicPluginBridgeProvider {
            @Composable
            override fun PluginEntryPoint(content: @Composable () -> Unit) = content()
        },
        pluginInstanceService = mock<PluginInstanceService> {
            every { getPluginInstanceForSession(pluginId, sessionId) } returns plugin.apply { bindStorage(mock<JetWhalePluginStorage>()) }
        },
        aiOperatedUiTargetsService = DefaultAiOperatedUiTargetsService(clock = Clock.System),
    )

    private suspend fun render(scene: PluginComposeScene) = withContext(Dispatchers.Main) {
        scene.composeScene.size = IntSize(SIZE, SIZE)
        scene.render(Canvas(ImageBitmap(SIZE, SIZE)))
    }

    private class ThrowingUiPlugin(
        private val armed: MutableState<Boolean>,
        private val inDraw: Boolean,
    ) : JetWhaleHostPlugin(),
        JetWhaleHostPluginUi {
        @Composable
        override fun Content() {
            if (!inDraw && armed.value) error("composition boom")
            Box(Modifier.fillMaxSize().drawBehind { if (inDraw && armed.value) error("draw boom") })
        }
    }

    private class EffectThrowingUiPlugin(
        private val armed: MutableState<Boolean>,
    ) : JetWhaleHostPlugin(),
        JetWhaleHostPluginUi {
        @Composable
        override fun Content() {
            LaunchedEffect(Unit) {
                snapshotFlow { armed.value }.first { it }
                error("effect boom")
            }
            Box(Modifier.fillMaxSize())
        }
    }

    private companion object {
        const val SIZE = 64
    }
}
