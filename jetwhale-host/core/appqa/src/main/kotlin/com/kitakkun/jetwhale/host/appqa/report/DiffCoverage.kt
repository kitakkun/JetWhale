package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.config.PlatformRule
import com.kitakkun.jetwhale.host.appqa.record.CoverageSection
import com.kitakkun.jetwhale.host.appqa.record.HunkCoverage
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.scenario.Scenario
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioSource
import com.kitakkun.jetwhale.host.appqa.scenario.TestCitation

/** A hunk on the new side of a unified diff. */
data class DiffHunk(val path: String, val lines: IntRange) {
    val label: String get() = "$path:${lines.first}-${lines.last}"
}

/** Reads the hunks of a unified diff, as `git diff` writes it. */
fun parseUnifiedDiff(diffText: String): List<DiffHunk> {
    var path: String? = null
    return diffText.lineSequence().mapNotNull { line ->
        when {
            line.startsWith("+++ ") -> {
                path = line.removePrefix("+++ ").removePrefix("b/").takeUnless { it == "/dev/null" }
                null
            }

            line.startsWith("@@") -> {
                val match = HUNK_HEADER.find(line)
                val currentPath = path
                if (match == null || currentPath == null) {
                    null
                } else {
                    val start = match.groupValues[1].toInt()
                    // git omits a count of 1; a hunk that only removes lines has count 0 and starts
                    // at the line before the removal, which stands in for it.
                    val count = match.groupValues[2].ifEmpty { "1" }.toInt()
                    DiffHunk(currentPath, start..(start + maxOf(count, 1) - 1))
                }
            }

            else -> null
        }
    }.toList()
}

private val HUNK_HEADER = Regex("^@@ -\\d+(?:,\\d+)? \\+(\\d+)(?:,(\\d+))? @@")

/**
 * Decides, hunk by hunk, whether the run verified the change: a hunk is covered when an item that
 * cites it reached a verdict on a platform the hunk's code runs on. Hunks the config's path rules
 * exclude, and those an existing unit test covers, are listed apart with the rule or the test.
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
        val citing = items.filter { item -> sourcesByItem[item.qualifiedId].orEmpty().any { it is ScenarioSource.DiffHunk && it.path == hunk.path && it.lines.overlaps(hunk.lines) } }
        val platforms = platformRules.first { globMatches(it.glob, hunk.path) }.platforms
        val verifying = citing.filter { it.outcome in VERDICT_OUTCOMES && ("*" in platforms || it.platforms.any(platforms::contains)) }
        return when {
            verifying.isNotEmpty() -> HunkVerdict(HunkKind.Covered, verifying.joinToString(transform = ItemRecord::qualifiedId))
            citing.isEmpty() -> HunkVerdict(HunkKind.Uncovered, "no item cites it")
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
