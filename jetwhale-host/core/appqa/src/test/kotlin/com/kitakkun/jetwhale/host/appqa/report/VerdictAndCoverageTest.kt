package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.config.PlatformRule
import com.kitakkun.jetwhale.host.appqa.record.CoverageSection
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.HunkCoverage
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.scenario.Scenario
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioSource
import kotlin.test.Test
import kotlin.test.assertEquals

class VerdictAndCoverageTest {
    @Test
    fun `any failed item makes the run failed`() {
        assertEquals(OverallVerdict.Failed, runRecord(ItemOutcome.Passed, ItemOutcome.Failed, ItemOutcome.Blocked).overallVerdict())
    }

    @Test
    fun `a blocked or stopped item makes the run incomplete`() {
        assertEquals(OverallVerdict.Incomplete, runRecord(ItemOutcome.Passed, ItemOutcome.Stopped).overallVerdict())
        assertEquals(OverallVerdict.Incomplete, runRecord(ItemOutcome.Passed, ItemOutcome.Blocked).overallVerdict())
    }

    @Test
    fun `a closed run with an item that never finished is incomplete, not verified`() {
        assertEquals(OverallVerdict.Incomplete, runRecord(ItemOutcome.Passed, ItemOutcome.Pending).overallVerdict())
        assertEquals(OverallVerdict.Incomplete, runRecord(ItemOutcome.Passed, ItemOutcome.Running).overallVerdict())
    }

    @Test
    fun `an uncovered hunk makes an all-passing run incomplete`() {
        val uncovered = coverage(uncovered = listOf(HunkCoverage("a.kt:1-2", "no item cites it")))

        assertEquals(OverallVerdict.Incomplete, runRecord(ItemOutcome.Passed, ItemOutcome.Flaky).copy(coverage = uncovered).overallVerdict())
    }

    @Test
    fun `passing items with every hunk covered are verified, and say so when coverage was not checked`() {
        assertEquals(OverallVerdict.Verified, runRecord(ItemOutcome.Passed, ItemOutcome.Skipped).copy(coverage = coverage(uncovered = emptyList())).overallVerdict())
        assertEquals(OverallVerdict.VerifiedCoverageNotChecked, runRecord(ItemOutcome.Passed).overallVerdict())
    }

    @Test
    fun `a hunk counts as covered only by an item run on a platform its source set runs on`() {
        val diffCoverage = DiffCoverage(exclusions = emptyList(), platformRules = PLATFORM_RULES)
        val hunks = parseUnifiedDiff(diffOf("lib/src/iosMain/kotlin/Share.kt", "lib/src/commonMain/kotlin/Order.kt"))
        val items = listOf(itemRecord("ios-share", ItemOutcome.Passed, platforms = listOf("android")), itemRecord("order", ItemOutcome.Passed, platforms = listOf("android")))
        val scenario = scenario("ios-share" to "lib/src/iosMain/kotlin/Share.kt", "order" to "lib/src/commonMain/kotlin/Order.kt")

        val section = diffCoverage.coverageOf(hunks, items, listOf(scenario), diffBase = "main")

        assertEquals(listOf("lib/src/commonMain/kotlin/Order.kt:1-3"), section.covered.map(HunkCoverage::hunk))
        assertEquals(listOf("lib/src/iosMain/kotlin/Share.kt:1-3"), section.uncovered.map(HunkCoverage::hunk))
    }

    @Test
    fun `a hunk cited only by a skipped item stays uncovered`() {
        val diffCoverage = DiffCoverage(exclusions = emptyList(), platformRules = PLATFORM_RULES)
        val hunks = parseUnifiedDiff(diffOf("app/Order.kt"))

        val section = diffCoverage.coverageOf(hunks, listOf(itemRecord("order", ItemOutcome.Skipped, platforms = emptyList())), listOf(scenario("order" to "app/Order.kt")), diffBase = null)

        assertEquals(1, section.uncovered.size)
    }

    @Test
    fun `a code source covers the hunks of its file that its lines overlap, or all of them when it gives no lines`() {
        val diffCoverage = DiffCoverage(exclusions = emptyList(), platformRules = PLATFORM_RULES)
        val hunks = parseUnifiedDiff("--- a/app/Cart.kt\n+++ b/app/Cart.kt\n@@ -1 +1 @@\n-a\n+b\n@@ -40 +40 @@\n-c\n+d\n--- a/app/Dialog.kt\n+++ b/app/Dialog.kt\n@@ -5 +5 @@\n-e\n+f\n@@ -60 +60 @@\n-g\n+h")
        val scenario = scenarioWithSources("place-order" to ScenarioSource.CodeLocation("app/Cart.kt", 38..42), "close-dialog" to ScenarioSource.CodeLocation("app/Dialog.kt", null))
        val items = listOf(itemRecord("place-order", ItemOutcome.Passed, platforms = listOf("desktop")), itemRecord("close-dialog", ItemOutcome.Failed, platforms = listOf("desktop")))

        val section = diffCoverage.coverageOf(hunks, items, listOf(scenario), diffBase = null)

        assertEquals(listOf("app/Cart.kt:40-40", "app/Dialog.kt:5-5", "app/Dialog.kt:60-60"), section.covered.map(HunkCoverage::hunk))
        assertEquals(listOf("app/Cart.kt:1-1"), section.uncovered.map(HunkCoverage::hunk))
    }

    @Test
    fun `an excluded hunk is listed with the rule that excluded it`() {
        val diffCoverage = DiffCoverage(exclusions = listOf("docs/**"), platformRules = PLATFORM_RULES)

        val section = diffCoverage.coverageOf(parseUnifiedDiff(diffOf("docs/guide.md")), emptyList(), emptyList(), diffBase = null)

        assertEquals(listOf(HunkCoverage("docs/guide.md:1-3", "excluded by 'docs/**'")), section.excluded)
    }

    @Test
    fun `a file the change deletes counts its old lines as a hunk to cover, on the platform its path maps to`() {
        val diffCoverage = DiffCoverage(exclusions = emptyList(), platformRules = PLATFORM_RULES)
        val deletedPath = "lib/src/iosMain/kotlin/Legacy.kt"
        val hunks = parseUnifiedDiff("diff --git a/$deletedPath b/$deletedPath\ndeleted file mode 100644\n--- a/$deletedPath\n+++ /dev/null\n@@ -1,3 +0,0 @@\n-a\n-b\n-c")
        val citingScenario = scenario("legacy" to deletedPath)

        val coverageWithoutCitingItem = diffCoverage.coverageOf(hunks, emptyList(), emptyList(), diffBase = null)
        val coverageVerifiedOnAndroid = diffCoverage.coverageOf(hunks, listOf(itemRecord("legacy", ItemOutcome.Passed, platforms = listOf("android"))), listOf(citingScenario), diffBase = null)
        val coverageVerifiedOnIos = diffCoverage.coverageOf(hunks, listOf(itemRecord("legacy", ItemOutcome.Passed, platforms = listOf("ios"))), listOf(citingScenario), diffBase = null)

        assertEquals(listOf(HunkCoverage("$deletedPath:1-3", "the change deletes this file, and no item cites its old lines")), coverageWithoutCitingItem.uncovered)
        assertEquals(listOf("$deletedPath:1-3"), coverageVerifiedOnAndroid.uncovered.map(HunkCoverage::hunk))
        assertEquals(listOf("$deletedPath:1-3"), coverageVerifiedOnIos.covered.map(HunkCoverage::hunk))
    }

    @Test
    fun `a changed line that starts like a file header stays part of its hunk`() {
        val diff = "--- a/db/notes.sql\n+++ b/db/notes.sql\n@@ -1,2 +1,2 @@\n--- old note\n+++ new note\n select 1;\n@@ -10 +10 @@\n-a\n+b"

        assertEquals(listOf("db/notes.sql:1-2", "db/notes.sql:10-10"), parseUnifiedDiff(diff).map(DiffHunk::label))
    }

    @Test
    fun `a path git writes in quotes with escapes, or ends with a tab, is read as the path itself`() {
        val escapedJapanesePath = "docs/\\346\\227\\245\\346\\234\\254\\350\\252\\236.md"
        val diff = "--- \"a/$escapedJapanesePath\"\n+++ \"b/$escapedJapanesePath\"\n@@ -1 +1 @@\n-a\n+b\n" +
            "--- a/app/my screen.kt\t\n+++ b/app/my screen.kt\t\n@@ -1 +1 @@\n-a\n+b\n" +
            "--- \"a/app/tab\\there.kt\"\n+++ /dev/null\n@@ -1 +0,0 @@\n-a"

        assertEquals(listOf("docs/日本語.md:1-1", "app/my screen.kt:1-1", "app/tab\there.kt:1-1"), parseUnifiedDiff(diff).map(DiffHunk::label))
    }

    private fun diffOf(vararg paths: String) = paths.joinToString("\n") { path -> "--- a/$path\n+++ b/$path\n@@ -0,0 +1,3 @@\n+a\n+b\n+c" }

    private fun scenario(vararg itemSourcePaths: Pair<String, String>) = scenarioWithSources(*itemSourcePaths.map { (id, path) -> id to ScenarioSource.DiffHunk(path, 1..3) }.toTypedArray())

    private fun scenarioWithSources(vararg itemSources: Pair<String, ScenarioSource>) = Scenario(
        id = "s",
        title = "s",
        actors = emptyMap(),
        items = itemSources.map { (id, source) ->
            ScenarioItem(id = id, title = id, intent = id, hypothesis = null, sources = listOf(source), given = emptyList(), requires = emptyList(), skip = null, steps = emptyList(), cleanup = emptyList())
        },
        coveredByTests = emptyList(),
        unitTestCandidates = emptyList(),
    )

    private fun coverage(uncovered: List<HunkCoverage>) = CoverageSection(
        checked = true,
        diffBase = "main",
        covered = emptyList(),
        uncovered = uncovered,
        excluded = emptyList(),
        coveredByTests = emptyList(),
        specSectionsUncovered = emptyList(),
    )

    private fun runRecord(vararg outcomes: ItemOutcome) = RunRecord(
        schemaVersion = 1,
        runId = "r",
        phase = RunPhase.Done,
        startedAtEpochMillis = 0,
        finishedAtEpochMillis = 1,
        scenarios = emptyList(),
        environment = EnvironmentSection(hostVersion = "0", actors = emptyMap(), capabilities = emptyList(), guard = ""),
        features = FeaturesSection(disabled = emptyList(), budgetsHit = emptyList()),
        preflight = emptyList(),
        items = outcomes.mapIndexed { index, outcome -> itemRecord("item-$index", outcome, platforms = emptyList()) },
        actorRebinds = emptyList(),
        videos = emptyList(),
        hostChanges = emptyList(),
        aborted = null,
        revision = null,
        coverage = null,
        unitTestCandidates = emptyList(),
    )

    private fun itemRecord(id: String, outcome: ItemOutcome, platforms: List<String>) = ItemRecord(
        scenarioId = "s",
        id = id,
        title = id,
        intent = id,
        hypothesis = null,
        sources = emptyList(),
        actors = emptyList(),
        platforms = platforms,
        plan = emptyList(),
        outcome = outcome,
        attempts = emptyList(),
        cleanup = emptyList(),
        skipReason = null,
        skipNeeds = null,
        blockedReason = null,
        itemSha256 = "",
        sourceFileSha256 = emptyMap(),
    )
}

private val PLATFORM_RULES = listOf(
    PlatformRule("**/src/commonMain/**", setOf("*")),
    PlatformRule("**/src/iosMain/**", setOf("ios")),
    PlatformRule("**", setOf("*")),
)
