package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.config.PlatformRule
import com.kitakkun.jetwhale.host.appqa.record.CoverageSection
import com.kitakkun.jetwhale.host.appqa.record.HunkCoverage
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.scenario.Scenario
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioSource
import com.kitakkun.jetwhale.host.appqa.scenario.TestCitation
import java.io.ByteArrayOutputStream

/**
 * A hunk of a unified diff, located by the lines it changes on the new side. A file the change deletes
 * has no new side, so its hunks are located by the deleted path and their old-side lines.
 */
data class DiffHunk(val path: String, val lines: IntRange, val isFileDeleted: Boolean) {
    val label: String get() = "$path:${lines.first}-${lines.last}"
}

/** Reads the hunks of a unified diff, as `git diff` writes it. */
fun parseUnifiedDiff(diffText: String): List<DiffHunk> = UnifiedDiffReader().apply { diffText.lineSequence().forEach(::readLine) }.hunks

/** Reads a unified diff line by line, keeping the file it is in and how much of the current hunk is left. */
private class UnifiedDiffReader {
    val hunks = mutableListOf<DiffHunk>()
    private var oldPath: String? = null
    private var newPath: String? = null
    private var oldLinesLeft = 0
    private var newLinesLeft = 0

    fun readLine(line: String) {
        when {
            // A line inside a hunk is content, even one that starts like a file header.
            oldLinesLeft > 0 || newLinesLeft > 0 -> when (line.firstOrNull()) {
                '-' -> oldLinesLeft--

                '+' -> newLinesLeft--

                // git's `\ No newline at end of file` marker belongs to neither side.
                '\\' -> Unit

                else -> {
                    oldLinesLeft--
                    newLinesLeft--
                }
            }

            line.startsWith("--- ") -> oldPath = headerPathOf(line.removePrefix("--- ")).takeUnless { it == "/dev/null" }?.removePrefix("a/")

            line.startsWith("+++ ") -> newPath = headerPathOf(line.removePrefix("+++ ")).takeUnless { it == "/dev/null" }?.removePrefix("b/")

            line.startsWith("@@") -> HUNK_HEADER.find(line)?.let(::startHunk)
        }
    }

    /**
     * The path a `---` or `+++` header names. git ends the header with a tab when the path holds a
     * space, and writes a path with other special characters, non-ASCII ones included, in double
     * quotes with C escapes, each byte of a multi-byte UTF-8 character as `\ooo`.
     */
    private fun headerPathOf(headerText: String): String {
        val path = headerText.substringBefore('\t')
        if (path.length < 2 || !path.startsWith('"') || !path.endsWith('"')) return path
        val decodedBytes = ByteArrayOutputStream()
        var index = 1
        while (index < path.length - 1) {
            val charAfterBackslash = path[index + 1].takeIf { path[index] == '\\' }
            when {
                charAfterBackslash == null -> {
                    decodedBytes.writeBytes(path[index].toString().toByteArray())
                    index += 1
                }

                charAfterBackslash in '0'..'7' -> {
                    decodedBytes.write(path.substring(index + 1, index + 4).toInt(8))
                    index += 4
                }

                else -> {
                    decodedBytes.write((C_ESCAPED_CHARS[charAfterBackslash] ?: charAfterBackslash).code)
                    index += 2
                }
            }
        }
        return decodedBytes.toString(Charsets.UTF_8)
    }

    private fun startHunk(header: MatchResult) {
        // git omits a count of 1.
        val oldStart = header.groupValues[1].toInt()
        oldLinesLeft = header.groupValues[2].ifEmpty { "1" }.toInt()
        val newStart = header.groupValues[3].toInt()
        newLinesLeft = header.groupValues[4].ifEmpty { "1" }.toInt()
        // A hunk that only removes lines has a new count of 0 and starts at the line before the
        // removal.
        hunks += newPath?.let { DiffHunk(it, newStart..(newStart + maxOf(newLinesLeft, 1) - 1), isFileDeleted = false) }
            ?: oldPath?.let { DiffHunk(it, oldStart..(oldStart + maxOf(oldLinesLeft, 1) - 1), isFileDeleted = true) }
            ?: return
    }
}

private val HUNK_HEADER = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@")

/** The C escapes git writes in a quoted path for characters that are not themselves after the backslash. */
private val C_ESCAPED_CHARS = mapOf('a' to '\u0007', 'b' to '\b', 'f' to '\u000c', 'n' to '\n', 'r' to '\r', 't' to '\t', 'v' to '\u000b')

/**
 * Decides, hunk by hunk, whether the run verified the change: a hunk is covered when an item that
 * cites it reached a verdict on a platform the hunk's code runs on. An item cites a hunk with a `diff`
 * source on lines of it, or with a `code` source on its file that gives no lines or lines of it. Hunks
 * the config's path rules exclude, and those an existing unit test covers, are listed apart with the
 * rule or the test. A deleted file's hunks count like any other: removing code changes behavior too.
 */
class DiffCoverage(
    private val exclusions: List<String>,
    private val platformRules: List<PlatformRule>,
) {
    fun coverageOf(hunks: List<DiffHunk>, items: List<ItemRecord>, scenarios: List<Scenario>, diffBase: String?): CoverageSection {
        val sourcesByItem = scenarios.flatMap { scenario -> scenario.items.map { "${scenario.id}/${it.id}" to it.sources } }.toMap()
        val citations = scenarios.flatMap(Scenario::coveredByTests)
        val hunkVerdicts = hunks.map { hunk -> hunk to classify(hunk, items, sourcesByItem, citations) }
        return CoverageSection(
            checked = true,
            diffBase = diffBase,
            covered = hunkVerdicts.filter { it.second.kind == HunkKind.Covered }.map { (hunk, verdict) -> HunkCoverage(hunk.label, verdict.note) },
            uncovered = hunkVerdicts.filter { it.second.kind == HunkKind.Uncovered }.map { (hunk, verdict) -> HunkCoverage(hunk.label, verdict.note) },
            excluded = hunkVerdicts.filter { it.second.kind == HunkKind.Excluded }.map { (hunk, verdict) -> HunkCoverage(hunk.label, verdict.note) },
            coveredByTests = hunkVerdicts.filter { it.second.kind == HunkKind.CoveredByTest }.map { (hunk, verdict) -> HunkCoverage(hunk.label, verdict.note) },
            specSectionsUncovered = emptyList(),
        )
    }

    private enum class HunkKind { Covered, Uncovered, Excluded, CoveredByTest }

    private class HunkVerdict(val kind: HunkKind, val note: String)

    private fun classify(hunk: DiffHunk, items: List<ItemRecord>, sourcesByItem: Map<String, List<ScenarioSource>>, citations: List<TestCitation>): HunkVerdict {
        exclusions.firstOrNull { globMatches(it, hunk.path) }?.let { return HunkVerdict(HunkKind.Excluded, "excluded by '$it'") }
        citations.firstOrNull { it.source.path == hunk.path && it.source.lines.overlaps(hunk.lines) }?.let { return HunkVerdict(HunkKind.CoveredByTest, it.test) }
        val citing = items.filter { item ->
            sourcesByItem[item.qualifiedId].orEmpty().any { source ->
                when (source) {
                    is ScenarioSource.DiffHunk -> source.path == hunk.path && source.lines.overlaps(hunk.lines)
                    is ScenarioSource.CodeLocation -> source.path == hunk.path && source.lines?.overlaps(hunk.lines) != false
                    is ScenarioSource.SpecSection, is ScenarioSource.PullRequestText -> false
                }
            }
        }
        val platforms = platformRules.first { globMatches(it.glob, hunk.path) }.platforms
        val verifying = citing.filter { it.outcome in VERDICT_OUTCOMES && ("*" in platforms || it.platforms.any(platforms::contains)) }
        return when {
            verifying.isNotEmpty() -> HunkVerdict(HunkKind.Covered, verifying.joinToString(transform = ItemRecord::qualifiedId))
            citing.isEmpty() -> HunkVerdict(HunkKind.Uncovered, if (hunk.isFileDeleted) "the change deletes this file, and no item cites its old lines" else "no item cites it")
            else -> HunkVerdict(HunkKind.Uncovered, "cited by ${citing.joinToString { "${it.qualifiedId} (${it.outcome.name.lowercase()}${it.platforms.takeIf(List<String>::isNotEmpty)?.joinToString(prefix = " on ").orEmpty()})" }}, none verified it" + if ("*" in platforms) "" else " on ${platforms.joinToString()}")
        }
    }
}

private val VERDICT_OUTCOMES = setOf(ItemOutcome.Passed, ItemOutcome.Flaky, ItemOutcome.Failed)

private fun IntRange.overlaps(other: IntRange): Boolean = first <= other.last && other.first <= last

/** Matches a path against a glob where `**` crosses directories and `*` does not. */
fun globMatches(glob: String, path: String): Boolean {
    val regex = buildString {
        var index = 0
        while (index < glob.length) {
            when {
                glob.startsWith("**/", index) -> append("(?:.*/)?").also { index += 3 }
                glob.startsWith("**", index) -> append(".*").also { index += 2 }
                glob[index] == '*' -> append("[^/]*").also { index += 1 }
                glob[index] == '?' -> append("[^/]").also { index += 1 }
                else -> append(Regex.escape(glob[index].toString())).also { index += 1 }
            }
        }
    }
    return Regex(regex).matches(path)
}
