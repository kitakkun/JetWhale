package com.kitakkun.jetwhale.host.appqa.runs

import com.kitakkun.jetwhale.host.appqa.record.RUN_JSON_FILE_NAME
import com.kitakkun.jetwhale.host.appqa.report.DISPUTES_FILE_NAME
import com.kitakkun.jetwhale.host.appqa.report.EVALUATION_FILE_NAME
import com.kitakkun.jetwhale.host.appqa.report.JUDGMENT_FILE_NAME
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import soil.query.SubscriptionId
import soil.query.SubscriptionKey
import soil.query.buildSubscriptionKey
import java.nio.file.Files
import java.nio.file.Path

/** One run as the App QA screen shows it, kept current while it runs and while agents add to it. */
typealias AppQaRunSnapshotSubscriptionKey = SubscriptionKey<AppQaRunSnapshot>

/** Creates the key for the run in a directory; the screen asks for one run at a time. */
fun interface AppQaRunSnapshotSubscriptionKeyFactory {
    fun create(runDirectory: Path): AppQaRunSnapshotSubscriptionKey
}

/**
 * Follows a run: a live one through its record, and every run through its directory, re-read when
 * `run.json` or one of the agents' files changes, since agents write theirs after the runner is done.
 */
@Inject
@ContributesBinding(AppScope::class)
class DefaultAppQaRunSnapshotSubscriptionKeyFactory(
    private val runReader: AppQaRunReader,
) : AppQaRunSnapshotSubscriptionKeyFactory {
    override fun create(runDirectory: Path): AppQaRunSnapshotSubscriptionKey = buildSubscriptionKey(
        id = SubscriptionId("app_qa_run:$runDirectory"),
        subscribe = {
            val liveRecordChanges = runReader.liveRecordFlowOf(runDirectory)?.map { }
            val fileChanges = watchedFileChanges(runDirectory)
            (if (liveRecordChanges != null) merge(liveRecordChanges, fileChanges) else fileChanges)
                .map { runReader.readSnapshot(runDirectory) }
                .filterNotNull()
                .distinctUntilChanged()
                .flowOn(Dispatchers.IO)
        },
    )

    private fun watchedFileChanges(runDirectory: Path): Flow<Unit> = flow {
        var lastStamps: List<Long>? = null
        while (true) {
            val stamps = WATCHED_FILE_NAMES.map { name -> runDirectory.resolve(name).takeIf(Files::exists)?.let { Files.getLastModifiedTime(it).toMillis() } ?: -1L }
            if (stamps != lastStamps) emit(Unit)
            lastStamps = stamps
            delay(POLL_INTERVAL_MILLIS)
        }
    }
}

private val WATCHED_FILE_NAMES = listOf(RUN_JSON_FILE_NAME, EVALUATION_FILE_NAME, JUDGMENT_FILE_NAME, DISPUTES_FILE_NAME)

private const val POLL_INTERVAL_MILLIS = 1_000L
