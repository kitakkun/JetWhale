package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.config.FINDING_CATEGORIES
import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import com.kitakkun.jetwhale.host.appqa.record.EvidenceRecord
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RUN_RECORD_JSON
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.VideoRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/** An HTML report on disk: the folder, and the page in it to open. */
data class HtmlReportBundle(val directory: Path, val indexFile: Path)

/**
 * Writes a run's HTML report into a folder. The page, its stylesheet and its script are the host's
 * fixed template, byte for byte the same for every run; only `data.js` (the run's data) and
 * `media/` (its evidence files) differ. The same record therefore always gives the same folder.
 *
 * Media go under `media/<item-id>/<nn>-<actor>-<kind>.<ext>`, numbered in step order within the
 * item, with a PNG thumbnail beside each image the JDK can decode; recordings go under `media/run/`.
 * The data names them by those paths, never by where the run kept them.
 *
 * @param labels The project's label for each finding category.
 * @param masking The project's masking rules, applied to the agents' prose. The record went through
 *   the runner's masking when the run wrote it, and is written as it is.
 */
class HtmlReportWriter(
    labels: Map<String, String>,
    masking: MaskingRules,
) {
    private val findingCategoryText = FindingCategoryText(labels)
    private val agentSectionsMasker = AgentSectionsMasker(masking)

    fun write(runDirectory: Path, record: RunRecord, agentSections: AgentSections, outputDirectory: Path): HtmlReportBundle = synchronized(outputDirectoryLockOf(outputDirectory)) {
        if (Files.exists(outputDirectory)) outputDirectory.toFile().deleteRecursively()
        Files.createDirectories(outputDirectory)
        TEMPLATE_FILE_NAMES.forEach { name ->
            val resource = checkNotNull(HtmlReportWriter::class.java.getResourceAsStream("template/$name")) { "the report template lacks $name" }
            resource.use { Files.copy(it, outputDirectory.resolve(name)) }
        }
        val media = BundledMedia(runDirectory, outputDirectory)
        val bundledRecord = record.copy(items = record.items.map(media::copyEvidenceOf), videos = record.videos.mapNotNull(media::copyRecording))
        val maskedAgentSections = agentSectionsMasker.mask(agentSections)
        val data = buildJsonObject {
            put("verdict", record.overallVerdict().label)
            put("categoryTexts", JsonObject(FINDING_CATEGORIES.associateWith { JsonPrimitive(findingCategoryText.textOf(it)) }))
            put("record", RUN_RECORD_JSON.encodeToJsonElement(bundledRecord))
            put("evaluation", maskedAgentSections.evaluation?.let { RUN_RECORD_JSON.encodeToJsonElement(it) } ?: JsonNull)
            put("judgment", maskedAgentSections.judgment?.let { RUN_RECORD_JSON.encodeToJsonElement(it) } ?: JsonNull)
            put("disputes", maskedAgentSections.disputes?.let { RUN_RECORD_JSON.encodeToJsonElement(it) } ?: JsonNull)
            put(
                "observations",
                JsonArray(
                    record.observations().map { observation ->
                        buildJsonObject {
                            put("id", observation.id)
                            put("scenarioId", observation.scenarioId)
                            put("actionSentence", observation.actionSentence)
                            put("observed", observation.observedText)
                            put("count", observation.occurrenceCount)
                            put("items", JsonArray(observation.qualifiedItemIds.map(::JsonPrimitive)))
                        }
                    },
                ),
            )
            put("thumbnails", JsonObject(media.thumbnails.mapValues { JsonPrimitive(it.value) }))
        }
        // A page opened from disk cannot fetch the files beside it, so the data is a script
        // index.html loads rather than JSON it fetches.
        Files.writeString(outputDirectory.resolve("data.js"), "window.JETWHALE_APP_QA_REPORT = ${DATA_JSON.encodeToString(JsonObject.serializer(), data)};\n")
        HtmlReportBundle(outputDirectory, outputDirectory.resolve("index.html"))
    }

    /**
     * Zips [bundle] as a `report/` folder. Entries are in path order with a fixed time, so the same
     * folder gives the same bytes.
     */
    fun writeZip(bundle: HtmlReportBundle, zipFile: Path): Unit = synchronized(outputDirectoryLockOf(bundle.directory)) {
        val files = Files.walk(bundle.directory).use { stream -> stream.filter(Files::isRegularFile).sorted().toList() }
        Files.createDirectories(zipFile.toAbsolutePath().parent)
        ZipOutputStream(Files.newOutputStream(zipFile)).use { zip ->
            files.forEach { file ->
                val entry = ZipEntry("report/" + bundle.directory.relativize(file).joinToString("/"))
                entry.timeLocal = ZIP_ENTRY_TIME
                zip.putNextEntry(entry)
                Files.copy(file, zip)
                zip.closeEntry()
            }
        }
    }
}

/**
 * Copies a run's evidence files and recordings into the report folder and rewrites their paths to
 * the copies, so the report's data names files inside the report rather than on the machine that
 * ran it. A JSON or text file small enough to read in the page is also put inline.
 */
private class BundledMedia(private val runDirectory: Path, private val outputDirectory: Path) {
    /** Each copied image's thumbnail, by the image's path in the report. */
    val thumbnails = linkedMapOf<String, String>()

    fun copyEvidenceOf(item: ItemRecord): ItemRecord {
        val itemDirectory = outputDirectory.resolve("media").resolve(fileNamePart(item.id))
        var fileNumber = 0
        return item.copy(
            attempts = item.attempts.map { attempt ->
                attempt.copy(
                    steps = attempt.steps.map { step ->
                        step.copy(evidence = step.evidence.map { entry -> if (entry.path == null) entry else copyEvidenceFile(entry, itemDirectory, ++fileNumber) })
                    },
                )
            },
        )
    }

    fun copyRecording(video: VideoRecord): VideoRecord? {
        val source = runDirectory.resolve(video.path).takeIf { it.isRegularFile() } ?: return null
        Files.copy(source, Files.createDirectories(outputDirectory.resolve("media/run")).resolve(source.name), StandardCopyOption.REPLACE_EXISTING)
        return video.copy(path = "media/run/${source.name}")
    }

    private fun copyEvidenceFile(entry: EvidenceRecord, itemDirectory: Path, fileNumber: Int): EvidenceRecord {
        val source = entry.path?.let(runDirectory::resolve)?.takeIf { it.isRegularFile() } ?: return entry.copy(path = null)
        val baseName = "%02d-%s-%s".format(fileNumber, fileNamePart(entry.actor), fileNamePart(entry.kind))
        val copied = Files.copy(source, Files.createDirectories(itemDirectory).resolve("$baseName.${source.extension.ifEmpty { "bin" }}"), StandardCopyOption.REPLACE_EXISTING)
        val bundlePath = outputDirectory.relativize(copied).joinToString("/")
        if (entry.mediaType.startsWith("image/")) {
            writeThumbnail(source, itemDirectory.resolve("$baseName-thumb.png"))?.let { thumbnails[bundlePath] = outputDirectory.relativize(it).joinToString("/") }
        }
        val inlineText = if (entry.json == null && entry.text == null && entry.isReadableInline() && Files.size(source) <= MAX_INLINE_BYTES) runCatching { Files.readString(source) }.getOrNull() else entry.text
        return entry.copy(path = bundlePath, text = inlineText)
    }

    private fun EvidenceRecord.isReadableInline(): Boolean = mediaType == "application/json" || mediaType.startsWith("text/")

    /**
     * A PNG [THUMBNAIL_WIDTH] wide, or null when the image is no wider than that already or the JDK
     * cannot decode it; the page then shows the image itself.
     */
    private fun writeThumbnail(source: Path, destination: Path): Path? {
        val image = runCatching { ImageIO.read(source.toFile()) }.getOrNull() ?: return null
        if (image.width <= THUMBNAIL_WIDTH) return null
        val height = (image.height.toLong() * THUMBNAIL_WIDTH / image.width).toInt().coerceAtLeast(1)
        val thumbnail = BufferedImage(THUMBNAIL_WIDTH, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = thumbnail.createGraphics()
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        graphics.drawImage(image, 0, 0, THUMBNAIL_WIDTH, height, null)
        graphics.dispose()
        ImageIO.write(thumbnail, "png", destination.toFile())
        return destination
    }

    private fun fileNamePart(text: String): String = text.replace(UNSAFE_FILE_NAME_CHARACTERS, "_")
}

/** JSON and text evidence up to this size is put inline, so the page shows it without fetching. */
private const val MAX_INLINE_BYTES = 256 * 1024L

private val TEMPLATE_FILE_NAMES = listOf("index.html", "report.css", "report.js")

/** The window's Open report and `renderScenarioReport` write a run's `report/` through writers of their own. */
private val OUTPUT_DIRECTORY_LOCKS = ConcurrentHashMap<Path, Any>()

private fun outputDirectoryLockOf(outputDirectory: Path): Any = OUTPUT_DIRECTORY_LOCKS.computeIfAbsent(outputDirectory.toAbsolutePath().normalize()) { Any() }

private const val THUMBNAIL_WIDTH = 480

/** The earliest time a zip entry can hold, as local time so the bytes do not depend on the time zone. */
private val ZIP_ENTRY_TIME: LocalDateTime = LocalDateTime.of(1980, 1, 1, 0, 0)

private val UNSAFE_FILE_NAME_CHARACTERS = Regex("[^A-Za-z0-9._-]")

private val DATA_JSON = Json { encodeDefaults = true }
