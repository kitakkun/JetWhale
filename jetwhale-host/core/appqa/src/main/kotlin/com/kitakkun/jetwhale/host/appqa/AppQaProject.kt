package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import com.kitakkun.jetwhale.host.appqa.run.LoadedScenario
import com.kitakkun.jetwhale.host.appqa.scenario.BuiltIns
import com.kitakkun.jetwhale.host.appqa.scenario.ProjectVocabulary
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioReader
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/** A problem in one file of a project, with the file it is in. */
data class FileProblem(val file: String, val problem: DocumentProblem)

/**
 * A project's `.jetwhale/app-qa/` directory: its config, its committed scenarios and its runs.
 *
 * @property projectDirectory The directory that holds `.jetwhale`, where commands run.
 */
class AppQaProject(val projectDirectory: Path) {
    val appQaDirectory: Path get() = projectDirectory.resolve(".jetwhale/app-qa")
    val configFile: Path get() = appQaDirectory.resolve(CONFIG_FILE_NAME)
    val scenariosDirectory: Path get() = appQaDirectory.resolve("scenarios")
    val runsDirectory: Path get() = appQaDirectory.resolve("runs")

    /** Reads the config; a project without one gets every default. */
    fun readConfig(): ProjectConfigReading = readConfigFile(configFile)

    /**
     * Copies the config into [runDirectory], so a report rendered later reads the run's scenario copies
     * against the config they ran with, not one changed since.
     */
    fun copyConfigInto(runDirectory: Path) {
        if (configFile.isRegularFile()) Files.copy(configFile, runDirectory.resolve(CONFIG_FILE_NAME))
    }

    /** Reads the config [copyConfigInto] left in [runDirectory]; null for a run that has none. */
    fun readConfigCopiedInto(runDirectory: Path): ProjectConfigReading? = runDirectory.resolve(CONFIG_FILE_NAME).takeIf { it.isRegularFile() }?.let(::readConfigFile)

    private fun readConfigFile(file: Path): ProjectConfigReading {
        val problems = mutableListOf<FileProblem>()
        val document = if (file.isRegularFile()) parse(file, problems) ?: return ProjectConfigReading(null, problems) else null
        val reading = AppQaConfigReader().read(document)
        return ProjectConfigReading(reading.value, reading.errors.map { FileProblem(file.toString(), it) })
    }

    /** What a scenario may refer to: the config's states, ops and accounts, and the built-ins. */
    fun vocabularyOf(config: AppQaConfig): ProjectVocabulary = ProjectVocabulary(
        states = config.states.mapValues { it.value.params.keys },
        ops = config.ops.mapValues { it.value.params.keys },
        accounts = config.accounts.mapValues { it.value.keys },
        nodeActions = ScenarioReader.APP_NODE_ACTIONS,
    )

    /** The vocabulary as an agent reads it before writing a scenario: names and parameters, no values. */
    fun describeVocabulary(config: AppQaConfig): JsonObject = buildJsonObject {
        put("states", JsonObject(config.states.mapValues { (_, state) -> definitionJson(state.description, state.params.mapValues { it.value.wireName }) }))
        put("ops", JsonObject(config.ops.mapValues { (_, op) -> definitionJson(op.description, op.params.mapValues { it.value.wireName }) }))
        put("accounts", JsonArray(config.accounts.keys.sorted().map(::JsonPrimitive)))
        put("builtInStates", JsonArray(BuiltIns.states.keys.sorted().map(::JsonPrimitive)))
        put("nodeActions", JsonArray(ScenarioReader.APP_NODE_ACTIONS.sorted().map(::JsonPrimitive)))
        put("actorsInConfig", JsonArray(config.actors.keys.sorted().map(::JsonPrimitive)))
        put(
            "probes",
            buildJsonObject {
                put("enabled", config.features.probes)
                put("maxItems", config.budgets.maxProbeItems)
            },
        )
    }

    private fun definitionJson(description: String?, params: Map<String, String>) = buildJsonObject {
        description?.let { put("description", it) }
        put("params", JsonObject(params.mapValues { JsonPrimitive(it.value) }))
    }

    /**
     * Reads the scenarios at [paths], each a file or a directory of `.json` files, checking each and the
     * uniqueness of scenario and item ids across them and the project's committed scenarios.
     *
     * @param previousRunDirectory The run a revision follows, or null. A file of [paths] outside
     *   `scenarios/` that this run kept a copy of under the same name is a revision of that copy: it
     *   stands in for every other file, committed or given, that holds a scenario of its id, so those
     *   neither run nor count toward the uniqueness of ids.
     */
    fun readScenarios(paths: List<Path>, config: AppQaConfig, previousRunDirectory: Path?): ScenarioReadings {
        val readings = readScenarioFiles(paths, config)
        val revisions = previousRunDirectory?.let { runDirectory ->
            readings.scenarios.filter { !it.path.startsWith(scenariosDirectory) && runDirectory.resolve("scenarios").resolve(it.path.fileName).isRegularFile() }
        }.orEmpty()
        val revisedScenarioIds = revisions.map { it.scenario.id }.toSet()
        val revisionFiles = revisions.map(LoadedScenario::path).toSet()
        val replacedFiles = (committedScenarioFiles() + readings.scenarios.map(LoadedScenario::path)).distinct()
            .filter { file -> file !in revisionFiles && scenarioIdOf(file, readings.scenarios) in revisedScenarioIds }.toSet()
        val scenarios = readings.scenarios.filterNot { it.path in replacedFiles }
        val problems = readings.problems + duplicateFileNameProblems(scenarios) + duplicateScenarioIdProblems(scenarios, replacedFiles) + duplicateItemIdProblems(scenarios, replacedFiles)
        return ScenarioReadings(scenarios.takeIf { problems.isEmpty() }.orEmpty(), problems, readings.warnings)
    }

    /**
     * Reads the copies of its scenarios a run keeps in [directory]. Their item ids repeat those of the
     * committed scenarios they were copied from, so they are not checked against the project's.
     */
    fun readScenarioCopies(directory: Path, config: AppQaConfig): ScenarioReadings {
        val readings = readScenarioFiles(listOf(directory), config)
        return ScenarioReadings(readings.scenarios.takeIf { readings.problems.isEmpty() }.orEmpty(), readings.problems, readings.warnings)
    }

    /** Every scenario at [paths] that reads, with the problems of those that do not; a file two paths reach is read once. */
    private fun readScenarioFiles(paths: List<Path>, config: AppQaConfig): ScenarioReadings {
        val files = paths.map { it.toAbsolutePath().normalize() }.flatMap { path ->
            if (path.isDirectory()) Files.list(path).use { stream -> stream.filter { it.extension == "json" }.sorted().toList() } else listOf(path)
        }.distinct()
        val reader = ScenarioReader(vocabularyOf(config))
        val problems = mutableListOf<FileProblem>()
        val warnings = mutableListOf<FileProblem>()
        val loadedScenarios = files.mapNotNull { file ->
            val document = parse(file, problems) ?: return@mapNotNull null
            val reading = reader.read(document)
            problems += reading.errors.map { FileProblem(file.toString(), it) }
            warnings += reading.warnings.map { FileProblem(file.toString(), it) }
            reading.value?.let { scenario ->
                val itemJson = ((document as JsonObject)["items"] as? JsonArray).orEmpty().associateBy { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.content.orEmpty() }
                LoadedScenario(scenario, file, sha256(Files.readAllBytes(file)), itemJson.mapValues { sha256(it.value.toString().toByteArray()) }, itemJson)
            }
        }
        return ScenarioReadings(loadedScenarios, problems, warnings)
    }

    /** A run keeps a copy of each scenario under its file name, so two files of one run cannot share a name. */
    private fun duplicateFileNameProblems(loadedScenarios: List<LoadedScenario>): List<FileProblem> = loadedScenarios.groupBy { it.path.fileName }.filterValues { it.size > 1 }.map { (fileName, sameNamedScenarios) ->
        FileProblem(sameNamedScenarios.first().path.toString(), DocumentProblem("", "$fileName is also the name of ${sameNamedScenarios.drop(1).joinToString { it.path.toString() }}; a run keeps its scenarios by file name, so rename one"))
    }

    /** @param replacedFiles Files a revision stands in for, which take no part. */
    private fun duplicateScenarioIdProblems(loadedScenarios: List<LoadedScenario>, replacedFiles: Set<Path>): List<FileProblem> {
        val scenarioIdByFile = ((committedScenarioFiles() + loadedScenarios.map(LoadedScenario::path)).distinct() - replacedFiles).associateWith { file -> scenarioIdOf(file, loadedScenarios) }
        return scenarioIdByFile.entries.mapNotNull { (file, id) -> id?.let { it to file } }.groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }.map { (id, files) ->
            FileProblem(files.first().toString(), DocumentProblem("/id", "scenario id '$id' is also used in ${files.drop(1).joinToString()}; scenario ids are unique across the project's scenarios"))
        }
    }

    /** @param replacedFiles Files a revision stands in for, which take no part. */
    private fun duplicateItemIdProblems(loadedScenarios: List<LoadedScenario>, replacedFiles: Set<Path>): List<FileProblem> {
        val idsByFile = ((committedScenarioFiles() + loadedScenarios.map(LoadedScenario::path)).distinct() - replacedFiles).associateWith { file ->
            loadedScenarios.firstOrNull { it.path == file }?.scenario?.items?.map(ScenarioItem::id)
                ?: parse(file, mutableListOf())?.let { ((it as? JsonObject)?.get("items") as? JsonArray).orEmpty().mapNotNull { item -> ((item as? JsonObject)?.get("id") as? JsonPrimitive)?.content } }.orEmpty()
        }
        return idsByFile.flatMap { (file, ids) -> ids.map { it to file } }.groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }.map { (id, files) ->
            FileProblem(files.first().toString(), DocumentProblem("/items", "item id '$id' is also used in ${files.drop(1).joinToString()}; ids are unique across the project's scenarios"))
        }
    }

    private fun scenarioIdOf(file: Path, loadedScenarios: List<LoadedScenario>): String? = loadedScenarios.firstOrNull { it.path == file }?.scenario?.id
        ?: ((parse(file, mutableListOf()) as? JsonObject)?.get("id") as? JsonPrimitive)?.content

    private fun committedScenarioFiles(): List<Path> = if (scenariosDirectory.isDirectory()) Files.list(scenariosDirectory).use { stream -> stream.filter { it.extension == "json" }.toList() } else emptyList()

    private fun parse(file: Path, problems: MutableList<FileProblem>): JsonElement? = try {
        Json.parseToJsonElement(file.readText())
    } catch (e: SerializationException) {
        problems += FileProblem(file.toString(), DocumentProblem("", "not JSON: ${e.message}"))
        null
    }

    companion object {
        /** The config's file name, in `.jetwhale/app-qa` and in the run directory that copies it. */
        const val CONFIG_FILE_NAME = "config.json"

        /** The project that holds [path]: the nearest directory, upwards, with a `.jetwhale/app-qa`. */
        fun containing(path: Path): AppQaProject? = generateSequence(path.toAbsolutePath().normalize(), Path::getParent)
            .firstOrNull { it.resolve(".jetwhale/app-qa").isDirectory() }
            ?.let(::AppQaProject)
    }
}

data class ProjectConfigReading(val config: AppQaConfig?, val problems: List<FileProblem>)

data class ScenarioReadings(val scenarios: List<LoadedScenario>, val problems: List<FileProblem>, val warnings: List<FileProblem>)

fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
