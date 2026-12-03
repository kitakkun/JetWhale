package com.kitakkun.jetwhale.host.appqa.runs

import com.kitakkun.jetwhale.host.appqa.record.RUN_RECORD_JSON
import com.kitakkun.jetwhale.host.appqa.report.HtmlReportWriter
import com.kitakkun.jetwhale.host.appqa.report.MarkdownReport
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
import kotlin.io.path.createTempDirectory

/** What the App QA screen writes a run out as. */
enum class AppQaExportFormat {
    /** The HTML report as a folder: `index.html`, its data and its media. */
    HtmlFolder,

    /** The HTML report folder zipped as `report/`. */
    HtmlZip,

    Markdown,

    /** The run record itself, `run.json`. */
    RunJson,
}

/** @property destination The file to write, or for [AppQaExportFormat.HtmlFolder] the folder to create. */
data class AppQaExportRequest(val runDirectory: Path, val format: AppQaExportFormat, val destination: Path)

/** Writes a run, live or past, out in a chosen format; returns what it wrote. */
interface ExportAppQaRunMutationKey : MutationKey<Path, AppQaExportRequest>

@ContributesBinding(AppScope::class, binding<ExportAppQaRunMutationKey>())
@Inject
class DefaultExportAppQaRunMutationKey(
    private val runReader: AppQaRunReader,
) : ExportAppQaRunMutationKey,
    MutationKey<Path, AppQaExportRequest> by buildMutationKey(
        id = MutationId("exportAppQaRun"),
        mutate = { request: AppQaExportRequest ->
            withContext(Dispatchers.IO) {
                val snapshot = checkNotNull(runReader.readSnapshot(request.runDirectory)) { "no run in ${request.runDirectory}" }
                val htmlWriter = HtmlReportWriter(snapshot.config.labels, snapshot.config.masking)
                when (request.format) {
                    AppQaExportFormat.HtmlFolder -> htmlWriter.write(snapshot.runDirectory, snapshot.record, snapshot.agentSections, request.destination).directory

                    AppQaExportFormat.HtmlZip -> {
                        val exportDirectory = createTempDirectory("app-qa-export")
                        try {
                            htmlWriter.writeZip(htmlWriter.write(snapshot.runDirectory, snapshot.record, snapshot.agentSections, exportDirectory.resolve("report")), request.destination)
                        } finally {
                            exportDirectory.toFile().deleteRecursively()
                        }
                        request.destination
                    }

                    AppQaExportFormat.Markdown -> Files.writeString(request.destination, MarkdownReport(snapshot.config.labels).render(snapshot.record, snapshot.agentSections.evaluation, snapshot.agentSections.judgment, snapshot.agentSections.disputes))

                    AppQaExportFormat.RunJson -> Files.writeString(request.destination, RUN_RECORD_JSON.encodeToString(snapshot.record))
                }
            }
        },
    )
