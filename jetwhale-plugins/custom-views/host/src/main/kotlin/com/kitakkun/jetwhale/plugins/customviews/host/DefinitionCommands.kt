package com.kitakkun.jetwhale.plugins.customviews.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult
import com.kitakkun.jetwhale.plugins.customviews.protocol.CUSTOM_VIEWS_PLUGIN_ID
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal const val TOOL_PREFIX = CUSTOM_VIEWS_PLUGIN_ID

@OptIn(ExperimentalJetWhaleApi::class)
internal class PutViewCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.putView"
    override val description =
        "Checks a view definition and, when it has no errors, saves it for this app (creating or replacing the view with its id) and shows it in the plugin. The answer lists every error and warning, each located by a JSON Pointer into the definition; nothing is saved while there are errors. Call listTopics and listComponents first. After saving, take a screenshot and call getView for problems found while showing it."

    private val view by jsonObject("The view: {\"id\", \"title\"?, \"data\"?, \"local\"?, \"root\"}.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult = markingAiOperationOn(CustomViewsUiTarget.ViewPane) {
        val result = browser.putView(arguments[view])
        JetWhaleMcpResult.json(
            buildJsonObject {
                put("saved", result.saved)
                result.check.toJson().forEach { (key, value) -> put(key, value) }
            },
        )
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class GetViewCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.getView"
    override val description =
        "Returns a saved view: its definition, where it came from (written here, imported, sent by the app, or changed here from the app's version), the problems a check against the app's current topics finds, and the problems found while showing it, such as a path that resolves to nothing."

    private val id by string("The view's id, as listViews reports it.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val stored = browser.definitions.view(arguments[id]) ?: throw JetWhaleMcpArgumentException("no view has the id '${arguments[id]}'; call listViews")
        val runtime = browser.openViewRuntime(stored.id)
        return JetWhaleMcpResult.json(
            buildJsonObject {
                put("definition", stored.definition)
                put("origin", stored.origin.label)
                if (stored.appHasNewerVersion) put("appHasNewerVersion", true)
                put("check", browser.checker(browser.jsonComponents).checkView(stored.definition).toJson())
                putJsonArray("runtimeProblems") { runtime?.problems?.forEach { add(it.toJson()) } }
                putJsonArray("actionErrors") { runtime?.actionErrors?.forEach(::add) }
            },
        )
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class ListViewsCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.listViews"
    override val description = "Lists every view saved for this app: id, title, where it came from, when it last changed, and how many errors a check against the app's current topics finds."

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult = markingAiOperationOn(CustomViewsUiTarget.ViewList) {
        val checker = browser.checker(browser.jsonComponents)
        JetWhaleMcpResult.json(
            buildJsonObject {
                put("namespace", browser.catalog?.namespace.orEmpty())
                putJsonArray("views") {
                    browser.definitions.views.forEach { stored ->
                        addJsonObject {
                            put("id", stored.id)
                            (stored.definition["title"] as? JsonPrimitive)?.contentOrNull?.let { put("title", it) }
                            put("origin", stored.origin.label)
                            if (stored.appHasNewerVersion) put("appHasNewerVersion", true)
                            put("changedAtEpochMillis", stored.changedAtEpochMillis)
                            put("errors", checker.checkView(stored.definition).errors.size)
                        }
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class DeleteViewCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.deleteView"
    override val description = "Deletes a saved view and its saved local values. A view the app carries comes back from the app on its next connect."

    private val id by string("The view's id.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        if (!browser.deleteView(arguments[id])) throw JetWhaleMcpArgumentException("no view has the id '${arguments[id]}'; call listViews")
        return JetWhaleMcpResult.json(buildJsonObject { put("deleted", arguments[id]) })
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class PutComponentCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.putComponent"
    override val description =
        "Checks a JSON-defined component and, when it has no errors, saves it for this app, creating or replacing it by name; views that use it show the new version. Write one when a view repeats a subtree. It sees only its \$params and its own \$local. The answer lists every error and warning with its JSON Pointer; nothing is saved while there are errors."

    private val component by jsonObject("The component: {\"component\": Name, \"description\"?, \"params\"?, \"local\"?, \"root\"}.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val result = browser.putComponent(arguments[component])
        return JetWhaleMcpResult.json(
            buildJsonObject {
                put("saved", result.saved)
                result.check.toJson().forEach { (key, value) -> put(key, value) }
            },
        )
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class DeleteComponentCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.deleteComponent"
    override val description = "Deletes a JSON-defined component. A component still used by a view or another component is not deleted; the answer names its users."

    private val componentName by string("The component's name.", name = "name")

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val name = arguments[componentName]
        val users = browser.usersOf(name)
        if (users.isNotEmpty()) throw JetWhaleMcpArgumentException("'$name' is used by ${users.joinToString()}; change them first")
        if (!browser.deleteComponent(name)) throw JetWhaleMcpArgumentException("no component is named '$name'; call listComponents")
        return JetWhaleMcpResult.json(buildJsonObject { put("deleted", name) })
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class ExportBundleCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.exportBundle"
    override val description =
        "Returns every view and JSON-defined component saved for this app as one bundle: {\"format\": 1, \"namespace\", \"views\", \"components\"}. Local values are left out. importBundle takes it back on another computer, and an app can carry it with sendDefinitionsOnConnect."

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult = JetWhaleMcpResult.json(browser.exportBundle())
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class ImportBundleCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.importBundle"
    override val description =
        "Imports a bundle exportBundle produced for this app's namespace. Every definition in it is checked first; if any has errors, nothing is imported and the answer lists them. Otherwise the definitions are saved, replacing those with the same id, and the answer lists what was replaced and what was added."

    private val bundle by jsonObject("The bundle: {\"format\": 1, \"namespace\", \"views\", \"components\"}.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val result = browser.importBundle(arguments[bundle])
        return JetWhaleMcpResult.json(
            buildJsonObject {
                put("imported", result.imported)
                result.refusal?.let { put("refusal", it) }
                putJsonArray("replaced") { result.replaced.forEach(::add) }
                putJsonArray("added") { result.added.forEach(::add) }
                putJsonObject("problems") {
                    result.checkResults.filterValues { it.errors.isNotEmpty() || it.warnings.isNotEmpty() }.forEach { (definitionLabel, check) -> put(definitionLabel, check.toJson()) }
                }
            },
        )
    }
}

/** The parts of the plugin screen an MCP command can mark while it works on them. */
internal sealed interface CustomViewsUiTarget {
    data object ViewList : CustomViewsUiTarget

    data object ViewPane : CustomViewsUiTarget
}
