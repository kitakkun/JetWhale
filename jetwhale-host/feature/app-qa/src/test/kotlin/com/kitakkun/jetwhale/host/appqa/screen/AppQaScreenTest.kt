package com.kitakkun.jetwhale.host.appqa.screen

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.kitakkun.jetwhale.host.ui.JwTheme
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class AppQaScreenTest {
    @Test
    fun `picking an item or the end sections reports which was picked`() = runComposeUiTest {
        val picked = mutableListOf<String?>()
        setContent {
            JwTheme(darkTheme = false) {
                AppQaScreen(
                    uiState = AppQaPreviewUiStates.screen,
                    onSelectRun = {},
                    onSelectItem = { picked += it },
                    onOpenRunFolder = {},
                    onExport = {},
                    onOpenReport = {},
                    onOpenFile = {},
                    onShowImage = {},
                    onDismissMessage = {},
                )
            }
        }

        onNodeWithText("The orders tab lists open orders").performClick()
        onNodeWithText("Findings, coverage and summary").performClick()

        assertEquals(listOf("orders/open-orders", null), picked)
    }

    @Test
    fun `the item list's last row and the end sections both say they are still to come while the run is evaluated`() = runComposeUiTest {
        val evaluatingRun = AppQaPreviewUiStates.run.copy(selectedItem = null, endSections = AppQaPreviewUiStates.endSections.copy(evaluating = true, summary = null))
        setContent {
            JwTheme(darkTheme = false) {
                AppQaRunPane(run = evaluatingRun, onSelectItem = {}, onOpenReport = {}, onOpenFile = {}, onShowImage = {})
            }
        }

        onAllNodesWithText("Evaluating…", useUnmergedTree = true).assertCountEquals(2)
    }

    @Test
    fun `picking a finding reports its item`() = runComposeUiTest {
        val picked = mutableListOf<String>()
        setContent {
            JwTheme(darkTheme = false) {
                AppQaEndSections(sections = AppQaPreviewUiStates.endSections, onSelectItem = { picked += it })
            }
        }

        onNodeWithText("Disputed: The PR moves shipping to the checkout screen, so the total no longer includes it.").performClick()

        assertEquals(listOf("orders/order-total"), picked)
    }

    @Test
    fun `opening a step in the report asks for that step of that item`() = runComposeUiTest {
        val opened = mutableListOf<AppQaReportPlaceUiState>()
        setContent {
            JwTheme(darkTheme = false) {
                AppQaItemDetail(item = AppQaPreviewUiStates.failedItem, onOpenReport = { opened += it }, onOpenFile = {}, onShowImage = {})
            }
        }

        onNodeWithContentDescription("Open this step in the report").performClick()
        assertEquals(AppQaReportPlaceUiState(itemId = "orders/cancel-order", attempt = 1, stepIndex = 2), opened.single())
    }

    @Test
    fun `an image file that does not decode shows its caption`() = runComposeUiTest {
        val undecodableFile = Files.createTempFile("app-qa-evidence", ".png").also { Files.writeString(it, "not an image") }
        setContent {
            JwTheme(darkTheme = false) {
                AppQaRunImage(image = AppQaImageUiState(file = undecodableFile.toString(), caption = "Screen after the step"), onClick = null)
            }
        }

        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Screen after the step").fetchSemanticsNodes().isNotEmpty() }
    }
}
