package com.kitakkun.jetwhale.host.appqa.runs

import com.kitakkun.jetwhale.host.appqa.report.HTML_REPORT_DIRECTORY_NAME
import com.kitakkun.jetwhale.host.appqa.report.HtmlReportWriter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import soil.query.MutationId
import soil.query.MutationKey
import soil.query.buildMutationKey
import java.nio.file.Files
import java.nio.file.Path

/**
 * A place in a run's HTML report: the run, or one item in it, or one step of an item's attempt.
 *
 * @property itemId The item's `scenario/item` id.
 */
data class AppQaReportPlace(val runDirectory: Path, val itemId: String?, val attempt: Int?, val stepIndex: Int?)

/**
 * Writes the run's HTML report as it stands into its `report/` folder and returns a page that opens
 * it at the place asked for, for the screen to hand to the browser.
 */
interface WriteAppQaReportLinkMutationKey : MutationKey<Path, AppQaReportPlace>

@ContributesBinding(AppScope::class, binding<WriteAppQaReportLinkMutationKey>())
@Inject
class DefaultWriteAppQaReportLinkMutationKey(
    private val runReader: AppQaRunReader,
) : WriteAppQaReportLinkMutationKey,
    MutationKey<Path, AppQaReportPlace> by buildMutationKey(
        id = MutationId("writeAppQaReportLink"),
        mutate = { place: AppQaReportPlace ->
            withContext(Dispatchers.IO) {
                val snapshot = checkNotNull(runReader.readSnapshot(place.runDirectory)) { "no run in ${place.runDirectory}" }
                HtmlReportWriter(snapshot.config.labels, snapshot.config.masking)
                    .write(snapshot.runDirectory, snapshot.record, snapshot.agentSections, snapshot.runDirectory.resolve(HTML_REPORT_DIRECTORY_NAME))
                // A browser the desktop opens on a file URL drops the URL's fragment, so a page
                // beside the report carries the anchor and forwards to it.
                val reportUrl = "$HTML_REPORT_DIRECTORY_NAME/index.html" + (anchorOf(place)?.let { "#$it" } ?: "")
                Files.writeString(snapshot.runDirectory.resolve(REPORT_LINK_FILE_NAME), "<!doctype html><meta charset=\"utf-8\"><meta http-equiv=\"refresh\" content=\"0; url=$reportUrl\">\n")
            }
        },
    )

private const val REPORT_LINK_FILE_NAME = ".report-link.html"

/** The element id `report.js` gives the item or step: its `itemAnchor` and `stepAnchor`. */
private fun anchorOf(place: AppQaReportPlace): String? {
    val itemId = place.itemId ?: return null
    return if (place.attempt != null && place.stepIndex != null) "step-$itemId-a${place.attempt}-s${place.stepIndex}" else "item-$itemId"
}
