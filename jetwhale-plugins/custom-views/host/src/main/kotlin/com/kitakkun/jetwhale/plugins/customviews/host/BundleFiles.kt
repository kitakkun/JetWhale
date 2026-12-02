package com.kitakkun.jetwhale.plugins.customviews.host

import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/** Asks the user where to write an exported bundle and which bundle to import, through the system file dialog. */
internal class BundleFiles {
    fun chooseExportFile(suggestedName: String): File? = choose(title = "Export views", mode = FileDialog.SAVE, file = suggestedName)

    fun chooseImportFile(): File? = choose(title = "Import views", mode = FileDialog.LOAD, file = "*.json")

    private fun choose(title: String, mode: Int, file: String): File? {
        val dialog = FileDialog(null as Frame?, title, mode)
        dialog.file = file
        dialog.isVisible = true
        val name = dialog.file ?: return null
        return File(dialog.directory, name)
    }
}
