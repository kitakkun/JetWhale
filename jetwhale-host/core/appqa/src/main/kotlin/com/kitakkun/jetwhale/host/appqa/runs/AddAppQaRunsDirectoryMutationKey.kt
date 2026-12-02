package com.kitakkun.jetwhale.host.appqa.runs

import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.record.RUN_JSON_FILE_NAME
import com.kitakkun.jetwhale.host.model.AppQaPreferencesRepository
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import soil.query.MutationId
import soil.query.MutationKey
import soil.query.buildMutationKey
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Adds the runs directory behind a folder the user picked to the ones the App QA screen lists: a
 * run's directory, a runs directory, or anything inside a project with `.jetwhale/app-qa`. Returns
 * the run directory when a run's own was picked, so the screen can open it; null otherwise.
 *
 * @throws IllegalArgumentException when the folder leads to no runs directory.
 */
interface AddAppQaRunsDirectoryMutationKey : MutationKey<Path?, Path>

@ContributesBinding(AppScope::class, binding<AddAppQaRunsDirectoryMutationKey>())
@Inject
class DefaultAddAppQaRunsDirectoryMutationKey(
    private val appQaPreferencesRepository: AppQaPreferencesRepository,
) : AddAppQaRunsDirectoryMutationKey,
    MutationKey<Path?, Path> by buildMutationKey(
        id = MutationId("addAppQaRunsDirectory"),
        mutate = { picked: Path ->
            val folder = picked.toAbsolutePath().normalize()
            val pickedRunDirectory = folder.takeIf { it.resolve(RUN_JSON_FILE_NAME).isRegularFile() }
            val runsDirectory = pickedRunDirectory?.parent
                ?: folder.takeIf { it.fileName?.toString() == "runs" && it.isDirectory() }
                ?: AppQaProject.containing(folder)?.runsDirectory
            requireNotNull(runsDirectory) { "$folder holds no app QA runs" }
            appQaPreferencesRepository.addRunsDirectory(runsDirectory.toString())
            pickedRunDirectory
        },
    )
