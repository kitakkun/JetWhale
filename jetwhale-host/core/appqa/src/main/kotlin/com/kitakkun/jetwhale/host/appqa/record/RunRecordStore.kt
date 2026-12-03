package com.kitakkun.jetwhale.host.appqa.record

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Holds a run's record while it runs and keeps `run.json` in its directory in step with it, so the
 * screen, the report and an agent reading the directory all see the same thing.
 */
class RunRecordStore(private val runDirectory: Path, initialRecord: RunRecord) {
    val recordFlow: StateFlow<RunRecord>
        field = MutableStateFlow(initialRecord)

    init {
        Files.createDirectories(runDirectory)
        writeRunJson(initialRecord)
    }

    fun update(transform: (RunRecord) -> RunRecord) {
        recordFlow.update(transform)
        writeRunJson(recordFlow.value)
    }

    /** Replaces one item's record, matched by scenario and item id. */
    fun updateItem(scenarioId: String, itemId: String, transform: (ItemRecord) -> ItemRecord) = update { record ->
        record.copy(items = record.items.map { if (it.scenarioId == scenarioId && it.id == itemId) transform(it) else it })
    }

    @Synchronized
    private fun writeRunJson(record: RunRecord) {
        val temporary = runDirectory.resolve("run.json.tmp")
        Files.writeString(temporary, RUN_RECORD_JSON.encodeToString(record))
        Files.move(temporary, runDirectory.resolve(RUN_JSON_FILE_NAME), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

const val RUN_JSON_FILE_NAME = "run.json"

/** How run records are written and read: readable, and tolerant of sections a later version adds. */
val RUN_RECORD_JSON = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
}
