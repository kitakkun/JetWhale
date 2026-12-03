package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import com.kitakkun.jetwhale.host.appqa.record.AttemptRecord
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.EvidenceRecord
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StepRecord
import com.kitakkun.jetwhale.host.appqa.record.VideoRecord
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HtmlReportWriterTest {
    private val runDirectory: Path = createTempDirectory("app-qa-run").also { directory ->
        Files.createDirectories(directory.resolve("evidence/step-1"))
        ImageIO.write(BufferedImage(960, 540, BufferedImage.TYPE_INT_RGB), "png", directory.resolve("evidence/step-1/screen.png").toFile())
        Files.createDirectories(directory.resolve("videos"))
        Files.write(directory.resolve("videos/demo-app.mp4"), byteArrayOf(0, 1, 2, 3))
    }

    private val writer = HtmlReportWriter(
        labels = mapOf("bug" to "type: bug"),
        masking = MaskingRules(headers = emptySet(), jsonFields = setOf("password"), jsonPointers = emptyList(), patterns = listOf(Regex("sk-[a-z0-9]+"))),
    )

    @Test
    fun `JSON keys the config masks in evidence leave the record's structure whole`() {
        val itemsMaskingWriter = HtmlReportWriter(labels = emptyMap(), masking = MaskingRules(headers = emptySet(), jsonFields = setOf("items"), jsonPointers = emptyList(), patterns = emptyList()))

        val bundle = itemsMaskingWriter.write(runDirectory, record(), NO_AGENT_SECTIONS, createTempDirectory("structure").resolve("report"))

        assertTrue("\"items\":[{\"scenarioId\":\"orders\"" in bundle.directory.resolve("data.js").readText())
    }

    @Test
    fun `writers of their own writing the same folder at once each leave it whole`() {
        val outputDirectory = createTempDirectory("concurrent").resolve("report")
        val writers = List(4) { HtmlReportWriter(labels = emptyMap(), masking = MaskingRules(headers = emptySet(), jsonFields = emptySet(), jsonPointers = emptyList(), patterns = emptyList())) }

        repeat(10) {
            val startLatch = CountDownLatch(1)
            val failures = ConcurrentLinkedQueue<Throwable>()
            val threads = writers.map { ownWriter ->
                thread {
                    startLatch.await()
                    runCatching { ownWriter.write(runDirectory, record(), NO_AGENT_SECTIONS, outputDirectory) }.onFailure(failures::add)
                }
            }
            startLatch.countDown()
            threads.forEach(Thread::join)

            assertEquals(emptyList(), failures.toList())
            assertEquals(setOf("data.js", "index.html", "report.css", "report.js"), Files.list(outputDirectory).use { stream -> stream.map { it.fileName.toString() }.filter { it.contains('.') }.toList().toSet() })
        }
    }

    @Test
    fun `the data holds the run's observations, grouped as the Markdown report groups them`() {
        val record = record().let { it.copy(items = it.items.map { item -> item.copy(attempts = item.attempts.map { attempt -> attempt.copy(steps = attempt.steps.map { step -> step.copy(noVisibleResponseWithinMillis = 500L) }) }) }) }

        val bundle = writer.write(runDirectory, record, NO_AGENT_SECTIONS, createTempDirectory("observations").resolve("report"))

        assertTrue("\"observations\":[{\"id\":\"obs-1\",\"scenarioId\":\"orders\"" in bundle.directory.resolve("data.js").readText())
        assertTrue("\"count\":1,\"items\":[\"orders/open-orders\"]" in bundle.directory.resolve("data.js").readText())
    }

    @Test
    fun `the same record writes byte-identical folders and zips`() {
        val first = writer.write(runDirectory, record(), NO_AGENT_SECTIONS, createTempDirectory("first").resolve("report"))
        val second = writer.write(runDirectory, record(), NO_AGENT_SECTIONS, createTempDirectory("second").resolve("report"))

        assertEquals(filesOf(first.directory).keys, filesOf(second.directory).keys)
        filesOf(first.directory).forEach { (name, bytes) -> assertContentEquals(bytes, filesOf(second.directory).getValue(name), name) }
        writer.writeZip(first, first.directory.resolveSibling("a.zip"))
        writer.writeZip(second, second.directory.resolveSibling("b.zip"))
        assertContentEquals(first.directory.resolveSibling("a.zip").readBytes(), second.directory.resolveSibling("b.zip").readBytes())
    }

    @Test
    fun `the template files are the same for every run`() {
        val first = writer.write(runDirectory, record(), NO_AGENT_SECTIONS, createTempDirectory("first").resolve("report"))
        val other = writer.write(runDirectory, record().copy(runId = "another", items = emptyList()), NO_AGENT_SECTIONS, createTempDirectory("other").resolve("report"))

        listOf("index.html", "report.css", "report.js").forEach { name ->
            assertContentEquals(first.directory.resolve(name).readBytes(), other.directory.resolve(name).readBytes(), name)
        }
    }

    @Test
    fun `evidence is copied under the item with a thumbnail, and recordings under run`() {
        val bundle = writer.write(runDirectory, record(), NO_AGENT_SECTIONS, createTempDirectory("media").resolve("report"))

        assertTrue(Files.isRegularFile(bundle.directory.resolve("media/open-orders/01-app-screenshot.png")))
        val thumbnail = ImageIO.read(bundle.directory.resolve("media/open-orders/01-app-screenshot-thumb.png").toFile())
        assertEquals(480, thumbnail.width)
        assertTrue(Files.isRegularFile(bundle.directory.resolve("media/run/demo-app.mp4")))
        val data = bundle.directory.resolve("data.js").readText()
        assertTrue("\"path\":\"media/open-orders/01-app-screenshot.png\"" in data)
        assertTrue("\"media/open-orders/01-app-screenshot.png\":\"media/open-orders/01-app-screenshot-thumb.png\"" in data)
        assertTrue("\"path\":\"media/run/demo-app.mp4\"" in data)
    }

    @Test
    fun `the data names files in the report, never where the run kept them`() {
        val bundle = writer.write(runDirectory, record(), NO_AGENT_SECTIONS, createTempDirectory("paths").resolve("report"))

        assertFalse(runDirectory.toString() in bundle.directory.resolve("data.js").readText())
    }

    @Test
    fun `a JSON evidence file is put inline beside its copy`() {
        Files.writeString(runDirectory.resolve("evidence/step-1/tree.json"), "{\"nodes\":[]}")
        val treeEvidence = EvidenceRecord(
            actor = "app",
            providerId = "com.example.semantics",
            providerVersion = null,
            kind = "semantics-tree",
            title = "Tree",
            description = "",
            mediaType = "application/json",
            path = runDirectory.resolve("evidence/step-1/tree.json").toString(),
            json = null,
            text = null,
        )
        val record = record().let { it.copy(items = it.items.map { item -> item.copy(attempts = item.attempts.map { attempt -> attempt.copy(steps = attempt.steps.map { step -> step.copy(evidence = step.evidence + treeEvidence) }) }) }) }
        val bundle = writer.write(runDirectory, record, NO_AGENT_SECTIONS, createTempDirectory("inline").resolve("report"))

        val data = bundle.directory.resolve("data.js").readText()
        assertTrue("\"path\":\"media/open-orders/02-app-semantics-tree.json\"" in data)
        assertTrue("\"text\":\"{\\\"nodes\\\":[]}\"" in data)
    }

    @Test
    fun `a text evidence file that is not UTF-8 is copied and linked without its text`() {
        Files.write(runDirectory.resolve("evidence/step-1/log.txt"), "log".toByteArray(Charsets.UTF_16))
        val logEvidence = EvidenceRecord(
            actor = "app",
            providerId = "com.example.logs",
            providerVersion = null,
            kind = "log",
            title = "Log",
            description = "",
            mediaType = "text/plain",
            path = runDirectory.resolve("evidence/step-1/log.txt").toString(),
            json = null,
            text = null,
        )
        val record = record().let { it.copy(items = it.items.map { item -> item.copy(attempts = item.attempts.map { attempt -> attempt.copy(steps = attempt.steps.map { step -> step.copy(evidence = step.evidence + logEvidence) }) }) }) }

        val bundle = writer.write(runDirectory, record, NO_AGENT_SECTIONS, createTempDirectory("utf16").resolve("report"))

        assertTrue(Files.isRegularFile(bundle.directory.resolve("media/open-orders/02-app-log.txt")))
    }

    @Test
    fun `agent text is masked, and markup stays a JSON string`() {
        val evaluation = Evaluation(items = listOf(ItemEvaluation(id = "orders/open-orders", category = "bug", summary = "token sk-abc123 leaked <script>alert(1)</script>")))
        val disputes = Disputes(items = listOf(ItemDispute(id = "orders/open-orders", reason = "expects sk-def456 in the title")))
        val bundle = writer.write(runDirectory, record(), AgentSections(evaluation, Judgment(summary = "checked"), disputes), createTempDirectory("masked").resolve("report"))

        val data = bundle.directory.resolve("data.js").readText()
        assertFalse("sk-abc123" in data)
        assertFalse("sk-def456" in data)
        assertTrue("\"categoryTexts\":{\"bug\":\"bug\"" in data)
        assertTrue("expects *** in the title" in data)
        assertTrue("token *** leaked <script>alert(1)</script>" in data)
        assertTrue(data.startsWith("window.JETWHALE_APP_QA_REPORT = {"))
    }

    @Test
    fun `the zip holds the folder as report`() {
        val bundle = writer.write(runDirectory, record(), NO_AGENT_SECTIONS, createTempDirectory("zip").resolve("report"))
        val names = ZipInputStream(Files.newInputStream(bundle.directory.resolveSibling("report.zip").also { writer.writeZip(bundle, it) })).use { zip ->
            generateSequence { zip.nextEntry }.map(ZipEntry::getName).toList()
        }

        assertTrue("report/index.html" in names)
        assertTrue("report/data.js" in names)
        assertEquals(names.sorted(), names)
    }

    private fun filesOf(directory: Path): Map<String, ByteArray> = Files.walk(directory).use { stream ->
        stream.filter(Files::isRegularFile).toList().associate { directory.relativize(it).toString() to it.readBytes() }
    }

    private fun record() = RunRecord(
        schemaVersion = 1,
        runId = "20261203-120000-000",
        phase = RunPhase.Done,
        startedAtEpochMillis = 1_000_000L,
        finishedAtEpochMillis = 1_010_000L,
        scenarios = emptyList(),
        environment = EnvironmentSection(hostVersion = "test", actors = emptyMap(), capabilities = listOf("platform:desktop"), guard = "environment guard: on"),
        features = FeaturesSection(disabled = emptyList(), budgetsHit = emptyList()),
        preflight = emptyList(),
        items = listOf(failedItem()),
        videos = listOf(VideoRecord(actor = "app", path = "videos/demo-app.mp4", startedAtEpochMillis = 1_000_500L)),
        hostChanges = emptyList(),
        aborted = null,
        revision = null,
        coverage = null,
        unitTestCandidates = emptyList(),
        actorRebinds = emptyList(),
    )

    private fun failedItem() = ItemRecord(
        scenarioId = "orders",
        id = "open-orders",
        title = "Orders open",
        intent = "Opening the orders tab lists the orders.",
        hypothesis = null,
        sources = listOf("spec orders.md#list"),
        actors = listOf("app"),
        platforms = listOf("desktop"),
        plan = listOf("app taps [tag=orders]"),
        outcome = ItemOutcome.Failed,
        attempts = listOf(AttemptRecord(attempt = 1, startedAtEpochMillis = 1_001_000L, endedAtEpochMillis = 1_004_000L, states = emptyList(), steps = listOf(failedStep()))),
        cleanup = emptyList(),
        skipReason = null,
        skipNeeds = null,
        blockedReason = null,
        itemSha256 = "",
        sourceFileSha256 = emptyMap(),
    )

    private fun failedStep() = StepRecord(
        index = 1,
        on = "app",
        sentence = "app taps [tag=orders]",
        actionSentence = "app taps [tag=orders]",
        startedAtEpochMillis = 1_001_000L,
        endedAtEpochMillis = 1_003_000L,
        outcome = StepOutcome.Failed,
        failures = listOf("expected [tag=orders-list] shown, saw nothing"),
        stop = null,
        captured = emptyMap(),
        operations = emptyList(),
        evidence = listOf(
            EvidenceRecord(
                actor = "app",
                providerId = "com.example.mirror",
                providerVersion = "1.0.0",
                kind = "screenshot",
                title = "Screen",
                description = "The device screen after the step.",
                mediaType = "image/png",
                path = runDirectory.resolve("evidence/step-1/screen.png").toString(),
                json = null,
                text = null,
            ),
        ),
        judgedByCoordinates = false,
        localeSensitive = false,
        uiSettle = null,
        noVisibleResponseWithinMillis = null,
    )
}

private val NO_AGENT_SECTIONS = AgentSections(evaluation = null, judgment = null, disputes = null)
