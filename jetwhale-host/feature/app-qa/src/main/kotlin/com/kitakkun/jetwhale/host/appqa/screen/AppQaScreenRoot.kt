package com.kitakkun.jetwhale.host.appqa.screen

import androidx.compose.runtime.Composable
import com.kitakkun.jetwhale.host.appqa.runs.AppQaExportFormat
import com.kitakkun.jetwhale.host.architecture.ActionResultEffect
import com.kitakkun.jetwhale.host.architecture.SoilDataBoundary
import com.kitakkun.jetwhale.host.architecture.rememberScreenChannel
import org.jetbrains.compose.resources.stringResource
import soil.query.compose.rememberSubscription
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.logging.Logger
import javax.swing.JFileChooser

@Composable
context(screenContext: AppQaScreenContext)
fun AppQaScreenRoot() {
    SoilDataBoundary(state = rememberSubscription(screenContext.runsSubscriptionKey)) { runs ->
        val screenChannel = rememberScreenChannel<AppQaScreenAction, AppQaScreenActionResult>()
        val uiState = context(screenContext.presenterContext) {
            appQaScreenPresenter(screenChannel = screenChannel, runs = runs)
        }
        ActionResultEffect(screenChannel) { result ->
            when (result) {
                is AppQaScreenActionResult.ReportPageWritten -> openOnDesktop { browse(result.page.toUri()) }
            }
        }
        val openFolderTitle = stringResource(Res.string.app_qa_open_run_folder_dialog_title)
        val exportTitle = stringResource(Res.string.app_qa_export_dialog_title)
        val exportFolderTitle = stringResource(Res.string.app_qa_export_folder_dialog_title)
        AppQaScreen(
            uiState = uiState,
            onSelectRun = { screenChannel.send(AppQaScreenAction.SelectRun(it)) },
            onSelectItem = { screenChannel.send(AppQaScreenAction.SelectItem(it)) },
            onOpenRunFolder = { chooseFolder(openFolderTitle)?.let { screenChannel.send(AppQaScreenAction.OpenRunFolder(it)) } },
            onExport = { format ->
                val runId = uiState.run?.runId ?: return@AppQaScreen
                chooseExportDestination(format = format, runId = runId, fileDialogTitle = exportTitle, folderDialogTitle = exportFolderTitle)?.let { screenChannel.send(AppQaScreenAction.Export(format, it)) }
            },
            onOpenReport = { place -> screenChannel.send(AppQaScreenAction.OpenReport(place.itemId, place.attempt, place.stepIndex)) },
            onOpenFile = { file -> openOnDesktop { open(File(file)) } },
            onShowImage = { screenChannel.send(AppQaScreenAction.ShowImage(it)) },
            onDismissMessage = { screenChannel.send(AppQaScreenAction.DismissMessage) },
        )
    }
}

/** A folder the user picks, or null when they cancel. */
private fun chooseFolder(title: String): Path? {
    val chooser = JFileChooser().apply {
        dialogTitle = title
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile?.toPath() else null
}

/**
 * Where to write the export: a folder to put the HTML report folder in, or a file to save. Null
 * when the user cancels.
 */
private fun chooseExportDestination(format: AppQaExportFormat, runId: String, fileDialogTitle: String, folderDialogTitle: String): Path? {
    if (format == AppQaExportFormat.HtmlFolder) return chooseFolder(folderDialogTitle)?.resolve("app-qa-report-$runId")
    val dialog = FileDialog(null as Frame?, fileDialogTitle, FileDialog.SAVE).apply {
        file = "app-qa-$runId.${EXPORT_EXTENSIONS.getValue(format)}"
        isVisible = true
    }
    val directory = dialog.directory ?: return null
    val file = dialog.file ?: return null
    return Path.of(directory, file)
}

private val EXPORT_EXTENSIONS = mapOf(
    AppQaExportFormat.HtmlZip to "zip",
    AppQaExportFormat.Markdown to "md",
    AppQaExportFormat.RunJson to "json",
)

private fun openOnDesktop(action: Desktop.() -> Unit) {
    try {
        Desktop.getDesktop().action()
    } catch (e: IOException) {
        logger.warning("Could not open it: ${e.message}")
    } catch (e: UnsupportedOperationException) {
        logger.warning("This desktop cannot open it: ${e.message}")
    } catch (e: IllegalArgumentException) {
        logger.warning("It does not exist: ${e.message}")
    }
}

private val logger: Logger = Logger.getLogger("com.kitakkun.jetwhale.host.appqa.screen.AppQaScreenRoot")
