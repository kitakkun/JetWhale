package com.kitakkun.jetwhale.host.appqa.screen

import com.kitakkun.jetwhale.host.appqa.runs.AppQaExportFormat
import java.nio.file.Path

sealed interface AppQaScreenAction {
    data class SelectRun(val runDirectory: String) : AppQaScreenAction

    /** @property itemId The item to show in detail; null shows the end sections. */
    data class SelectItem(val itemId: String?) : AppQaScreenAction

    /** A folder the user picked: a run's, a runs directory, or one inside a project. */
    data class OpenRunFolder(val folder: Path) : AppQaScreenAction

    data class Export(val format: AppQaExportFormat, val destination: Path) : AppQaScreenAction

    /** Opens the HTML report in the browser, at a step when [stepIndex] is given. */
    data class OpenReport(val itemId: String?, val attempt: Int?, val stepIndex: Int?) : AppQaScreenAction

    data class ShowImage(val image: AppQaImageUiState?) : AppQaScreenAction

    data object DismissMessage : AppQaScreenAction
}

/** What the screen hands to the desktop once the presenter has it ready. */
sealed interface AppQaScreenActionResult {
    /** A page the default browser opens. */
    data class ReportPageWritten(val page: Path) : AppQaScreenActionResult
}
