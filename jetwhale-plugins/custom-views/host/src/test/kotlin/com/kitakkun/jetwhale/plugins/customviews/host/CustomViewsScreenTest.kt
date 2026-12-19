package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.host.ui.JwTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class CustomViewsScreenTest {
    @Test
    fun `a definition longer than its JSON tab scrolls vertically`() = runComposeUiTest {
        val browser = CustomViewsBrowser(FakeTopicClient(shopCatalog, replies = emptyMap()), InMemoryPluginStorage(), CoroutineScope(Dispatchers.Unconfined), FixedClock(0))
        val texts = (1..100).joinToString { """{"type": "Text", "text": "line $it"}""" }
        runBlocking {
            browser.loadCatalog()
            browser.putComponent(json("""{"component": "Long", "root": {"type": "Column", "children": [$texts]}}"""))
        }

        setContent {
            JwTheme(darkTheme = false) {
                Box(Modifier.size(800.dp, 600.dp)) { CustomViewsScreenRoot(browser) }
            }
        }
        waitForIdle()

        val verticalRanges = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNodes().map { it.config[SemanticsProperties.VerticalScrollAxisRange] }
        assertTrue(verticalRanges.any { it.maxValue() > 0f }, "the definition's JSON is taller than the tab, so it scrolls")
    }
}
