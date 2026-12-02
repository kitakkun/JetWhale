package com.kitakkun.jetwhale.plugins.customviews.host

import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/** Asks the user where to write an exported bundle and which bundle to import, through the system file dialog. */
internal class BundleFileChooser {
    fun chooseExportFile(suggestedName: String): File? = chooseFile(title = "Export views", mode = FileDialog.SAVE, initialFileName = suggestedName)

    fun chooseImportFile(): File? = chooseFile(title = "Import views", mode = FileDialog.LOAD, initialFileName = "*.json")

    private fun chooseFile(title: String, mode: Int, initialFileName: String): File? {
        val dialog = FileDialog(null as Frame?, title, mode)
        dialog.file = initialFileName
        dialog.isVisible = true
        val name = dialog.file ?: return null
        return File(dialog.directory, name)
    }
}
