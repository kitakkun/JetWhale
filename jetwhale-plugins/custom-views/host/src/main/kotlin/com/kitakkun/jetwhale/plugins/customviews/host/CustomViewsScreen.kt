package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.ui.JwBanner
import com.kitakkun.jetwhale.host.ui.JwButton
import com.kitakkun.jetwhale.host.ui.JwButtonStyle
import com.kitakkun.jetwhale.host.ui.JwCodeBlock
import com.kitakkun.jetwhale.host.ui.JwCountBadge
import com.kitakkun.jetwhale.host.ui.JwDialog
import com.kitakkun.jetwhale.host.ui.JwEmptyState
import com.kitakkun.jetwhale.host.ui.JwListItem
import com.kitakkun.jetwhale.host.ui.JwSectionHeader
import com.kitakkun.jetwhale.host.ui.JwShapes
import com.kitakkun.jetwhale.host.ui.JwSpacing
import com.kitakkun.jetwhale.host.ui.JwSplitPane
import com.kitakkun.jetwhale.host.ui.JwStatusLine
import com.kitakkun.jetwhale.host.ui.JwTab
import com.kitakkun.jetwhale.host.ui.JwTabRow
import com.kitakkun.jetwhale.host.ui.JwTag
import com.kitakkun.jetwhale.host.ui.JwText
import com.kitakkun.jetwhale.host.ui.JwTheme
import com.kitakkun.jetwhale.host.ui.JwTone
import com.kitakkun.jetwhale.host.ui.JwToolbar
import com.kitakkun.jetwhale.host.ui.jwAiOperatingRingWhileOperated
import com.kitakkun.jetwhale.host.ui.rememberJwSplitPaneState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.time.ZoneId

/** One row of the views or components list. */
internal data class DefinitionListEntry(
    val selection: Selection,
    val title: String,
    val origin: DefinitionOrigin,
    val appHasNewerVersion: Boolean,
    val errorCount: Int,
)

/** Wires the browser to the screen: the lists, the selected definition, export and import. */
@Composable
internal fun CustomViewsScreenRoot(browser: CustomViewsBrowser) {
    val scope = rememberCoroutineScope()
    val files = remember { BundleFiles() }
    var bundleStatus by remember { mutableStateOf<BundleStatus?>(null) }
    val renderer = ComponentRenderer(browser.jsonComponents, remember { ValueFormatter(ZoneId.systemDefault()) })
    val checker = browser.checker(browser.jsonComponents)
    val definitions = browser.definitions
    CustomViewsScreen(
        views = definitions.views.map { it.toListEntry(Selection.View(it.id), checker.checkView(it.definition).errors.size) },
        components = definitions.components.map { it.toListEntry(Selection.Component(it.id), checker.checkComponent(it.definition).errors.size) },
        selection = browser.selection,
        bundleProblem = browser.bundleProblem,
        bundleStatus = bundleStatus,
        onSelect = browser::select,
        onExport = {
            scope.launch {
                val file = files.chooseExportFile("${browser.catalog?.namespace ?: "views"}.custom-views.json") ?: return@launch
                bundleStatus = try {
                    withContext(Dispatchers.IO) { file.writeText(prettyJson.encodeToString(JsonObject.serializer(), browser.exportBundle())) }
                    BundleStatus("Exported ${definitions.views.size} views and ${definitions.components.size} components to ${file.name}", JwTone.Success)
                } catch (e: IOException) {
                    BundleStatus("Could not write ${file.name}: ${e.message}", JwTone.Error)
                }
            }
        },
        onImport = {
            scope.launch {
                val file = files.chooseImportFile() ?: return@launch
                bundleStatus = try {
                    val bundle = withContext(Dispatchers.IO) { Json.parseToJsonElement(file.readText()) } as? JsonObject
                    if (bundle == null) BundleStatus("${file.name} is not a bundle", JwTone.Error) else browser.importBundle(bundle).toBundleStatus()
                } catch (e: IOException) {
                    BundleStatus("Could not read ${file.name}: ${e.message}", JwTone.Error)
                } catch (e: SerializationException) {
                    BundleStatus("${file.name} is not JSON: ${e.message}", JwTone.Error)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    BundleStatus("Could not import ${file.name}: ${e.message}", JwTone.Error)
                }
            }
        },
        onDismissBundleStatus = { bundleStatus = null },
        detail = { selection ->
            when (selection) {
                is Selection.View -> definitions.view(selection.id)?.let { stored ->
                    // Opened in an effect, not during composition: state the runtime creates inside a
                    // composition's snapshot does not see what its coroutines write until that applies.
                    val runtime by produceState<ViewRuntime?>(initialValue = null, stored.id, stored.definition) { value = browser.runtimeOf(stored.id) }
                    ViewDetail(
                        stored = stored,
                        runtime = runtime,
                        checkProblems = checker.checkView(stored.definition),
                        renderer = renderer,
                        onRevert = { scope.launch { browser.revertToAppVersion(selection) } },
                    )
                }

                is Selection.Component -> definitions.component(selection.name)?.let { stored ->
                    ComponentDetail(stored = stored, checkProblems = checker.checkComponent(stored.definition), onRevert = { scope.launch { browser.revertToAppVersion(selection) } })
                }
            }
        },
    )
}

/** A message about the last export or import. */
internal data class BundleStatus(val message: String, val tone: JwTone)

private fun ImportResult.toBundleStatus(): BundleStatus = when {
    imported -> BundleStatus("Imported: ${(added.map { "$it (new)" } + replaced.map { "$it (replaced)" }).joinToString().ifEmpty { "nothing" }}", JwTone.Success)

    else -> BundleStatus(
        (refusal ?: "Nothing was imported") + problems.filterValues { it.errors.isNotEmpty() }.entries.joinToString(prefix = ". ") { (definition, check) -> "$definition: ${check.errors.first().message}" }.takeIf { problems.values.any { it.errors.isNotEmpty() } }.orEmpty(),
        JwTone.Error,
    )
}

private fun StoredDefinition.toListEntry(selection: Selection, errorCount: Int) = DefinitionListEntry(
    selection = selection,
    title = (definition["title"] as? JsonPrimitive)?.contentOrNull ?: id,
    origin = origin,
    appHasNewerVersion = appHasNewerVersion,
    errorCount = errorCount,
)

/** The views and components of the app on the left, and the selected one on the right. */
@OptIn(ExperimentalJetWhaleApi::class)
@Composable
internal fun CustomViewsScreen(
    views: List<DefinitionListEntry>,
    components: List<DefinitionListEntry>,
    selection: Selection?,
    bundleProblem: String?,
    bundleStatus: BundleStatus?,
    onSelect: (Selection) -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onDismissBundleStatus: () -> Unit,
    detail: @Composable (Selection) -> Unit,
) {
    JwSplitPane(
        first = {
            Column(Modifier.fillMaxSize()) {
                JwToolbar(title = "Custom Views", actions = {
                    JwButton(text = "Import", onClick = onImport, style = JwButtonStyle.Text)
                    JwButton(text = "Export", onClick = onExport, style = JwButtonStyle.Text, enabled = views.isNotEmpty() || components.isNotEmpty())
                })
                bundleProblem?.let { JwBanner(text = it, tone = JwTone.Warning) }
                bundleStatus?.let { status ->
                    JwBanner(text = status.message, tone = status.tone, actions = { JwButton(text = "Dismiss", onClick = onDismissBundleStatus, style = JwButtonStyle.Text) })
                }
                if (views.isEmpty() && components.isEmpty()) {
                    JwEmptyState(
                        title = "No views yet",
                        modifier = Modifier.fillMaxSize(),
                        description = "Ask an AI agent to write one with the putView MCP tool; listTopics shows what this app offers. Views the app carries appear here on connect.",
                    )
                } else {
                    LazyColumn(Modifier.fillMaxSize().jwAiOperatingRingWhileOperated(CustomViewsUiTarget.ViewList, JwShapes.small)) {
                        item { JwSectionHeader(title = "Views", count = views.size) }
                        items(views, key = { it.selection.toString() }) { entry -> DefinitionRow(entry, selected = entry.selection == selection, onSelect = onSelect) }
                        if (components.isNotEmpty()) {
                            item { JwSectionHeader(title = "Components", count = components.size) }
                            items(components, key = { it.selection.toString() }) { entry -> DefinitionRow(entry, selected = entry.selection == selection, onSelect = onSelect) }
                        }
                    }
                }
            }
        },
        second = {
            Box(Modifier.fillMaxSize().jwAiOperatingRingWhileOperated(CustomViewsUiTarget.ViewPane, JwShapes.small)) {
                if (selection == null) {
                    JwEmptyState(title = "Select a view", modifier = Modifier.fillMaxSize(), description = "Its components show here, live, with the app's data.")
                } else {
                    detail(selection)
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
        state = rememberJwSplitPaneState(LIST_FRACTION),
    )
}

@Composable
private fun DefinitionRow(entry: DefinitionListEntry, selected: Boolean, onSelect: (Selection) -> Unit) {
    JwListItem(
        text = entry.title,
        selected = selected,
        onClick = { onSelect(entry.selection) },
        supportingText = entry.origin.label + if (entry.appHasNewerVersion) " · the app has a newer version" else "",
        trailingContent = if (entry.errorCount > 0) {
            { JwCountBadge(count = entry.errorCount, tone = JwTone.Error) }
        } else {
            null
        },
    )
}

@Composable
private fun ViewDetail(stored: StoredDefinition, runtime: ViewRuntime?, checkProblems: CheckResult, renderer: ComponentRenderer, onRevert: () -> Unit) {
    var tab by remember(stored.id) { mutableIntStateOf(0) }
    val problemCount = checkProblems.errors.size + checkProblems.warnings.size + (runtime?.problems?.size ?: 0)
    Column(Modifier.fillMaxSize()) {
        DetailToolbar(stored, onRevert, extraActions = { runtime?.let { JwButton(text = "Refresh", onClick = it::refresh, style = JwButtonStyle.Text) } })
        JwTabRow {
            JwTab(selected = tab == 0, text = "View", onClick = { tab = 0 })
            JwTab(selected = tab == 1, text = "Problems", onClick = { tab = 1 }, count = problemCount)
            JwTab(selected = tab == 2, text = "JSON", onClick = { tab = 2 })
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                0 -> if (runtime == null || !runtime.started) {
                    JwEmptyState(title = "Opening…", modifier = Modifier.fillMaxSize())
                } else {
                    LiveView(runtime, renderer)
                }

                1 -> ProblemList(checkProblems, runtime?.problems.orEmpty())

                else -> DefinitionJson(stored.definition)
            }
        }
    }
}

@Composable
private fun LiveView(runtime: ViewRuntime, renderer: ComponentRenderer) {
    Column(Modifier.fillMaxSize()) {
        if (runtime.actionErrors.isNotEmpty()) {
            JwBanner(text = runtime.actionErrors.last(), tone = JwTone.Error, actions = { JwButton(text = "Dismiss", onClick = runtime::dismissActionErrors, style = JwButtonStyle.Text) })
        }
        renderer.Node(runtime.definition["root"], runtime.rootScope, "/root", Modifier.weight(1f).fillMaxWidth().padding(JwSpacing.medium))
    }
    runtime.confirmation?.let { pending ->
        JwDialog(
            title = "Send ${pending.topic}?",
            closeLabel = "Cancel",
            onDismissRequest = { runtime.confirm(send = false) },
            confirmButton = { JwButton(text = "Send", onClick = { runtime.confirm(send = true) }, style = JwButtonStyle.Primary, tone = JwTone.Error) },
            dismissButton = { JwButton(text = "Cancel", onClick = { runtime.confirm(send = false) }) },
        ) {
            JwText("The app marks '${pending.topic}' as destructive: it changes or discards something that cannot be restored.")
            pending.description?.let { JwText(it, color = JwTheme.colors.textSecondary) }
        }
    }
}

@Composable
private fun ComponentDetail(stored: StoredDefinition, checkProblems: CheckResult, onRevert: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        DetailToolbar(stored, onRevert, extraActions = {})
        ProblemList(checkProblems, runtimeProblems = emptyList())
        Box(Modifier.weight(1f).fillMaxWidth()) { DefinitionJson(stored.definition) }
    }
}

@Composable
private fun DetailToolbar(stored: StoredDefinition, onRevert: () -> Unit, extraActions: @Composable () -> Unit) {
    JwToolbar(
        title = (stored.definition["title"] as? JsonPrimitive)?.contentOrNull ?: stored.id,
        actions = {
            JwTag(text = stored.origin.label, tone = if (stored.origin == DefinitionOrigin.CHANGED_HERE) JwTone.Warning else JwTone.Neutral)
            if (stored.appHasNewerVersion) JwTag(text = "app has a newer version", tone = JwTone.Info)
            if (stored.origin == DefinitionOrigin.CHANGED_HERE) JwButton(text = "Revert to the app's version", onClick = onRevert, style = JwButtonStyle.Text)
            extraActions()
        },
    )
}

@Composable
private fun ProblemList(check: CheckResult, runtimeProblems: List<CheckProblem>) {
    val rows = check.errors.map { it to JwTone.Error } + check.warnings.map { it to JwTone.Warning } + runtimeProblems.map { it to JwTone.Error }
    if (rows.isEmpty()) {
        JwStatusLine(text = "No problems", modifier = Modifier.padding(JwSpacing.medium), tone = JwTone.Success)
        return
    }
    LazyColumn(Modifier.fillMaxWidth().padding(JwSpacing.medium), verticalArrangement = Arrangement.spacedBy(JwSpacing.small)) {
        items(rows) { (problem, tone) ->
            Row(horizontalArrangement = Arrangement.spacedBy(JwSpacing.medium), verticalAlignment = Alignment.CenterVertically) {
                JwStatusLine(text = problem.message, modifier = Modifier.weight(1f), tone = tone)
                JwText(text = problem.at.ifEmpty { "/" }, style = JwTheme.textStyles.code, color = JwTheme.colors.textSecondary)
            }
        }
    }
}

@Composable
private fun DefinitionJson(definition: JsonObject) {
    JwCodeBlock(text = AnnotatedString(prettyJson.encodeToString(JsonObject.serializer(), definition)), modifier = Modifier.fillMaxSize().padding(JwSpacing.medium), copyLabel = "Copy")
}

private val prettyJson = Json { prettyPrint = true }

private const val LIST_FRACTION = 0.25f
