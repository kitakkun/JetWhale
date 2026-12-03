package com.kitakkun.jetwhale.host.appqa.screen

import com.kitakkun.jetwhale.host.appqa.runs.AddAppQaRunsDirectoryMutationKey
import com.kitakkun.jetwhale.host.appqa.runs.AppQaRunSnapshotSubscriptionKeyFactory
import com.kitakkun.jetwhale.host.appqa.runs.AppQaRunsSubscriptionKey
import com.kitakkun.jetwhale.host.appqa.runs.ExportAppQaRunMutationKey
import com.kitakkun.jetwhale.host.appqa.runs.WriteAppQaReportLinkMutationKey
import com.kitakkun.jetwhale.host.architecture.PresenterContext
import com.kitakkun.jetwhale.host.architecture.ScreenContext
import dev.zacsweers.metro.Inject
import kotlin.time.Clock

/**
 * The App QA screen's presenter follows the chosen run itself, so the run snapshot key factory is here
 * rather than a key in the screen context: which run to follow is the presenter's state.
 */
@Inject
class AppQaPresenterContext(
    val runSnapshotSubscriptionKeyFactory: AppQaRunSnapshotSubscriptionKeyFactory,
    val exportAppQaRunMutationKey: ExportAppQaRunMutationKey,
    val writeAppQaReportLinkMutationKey: WriteAppQaReportLinkMutationKey,
    val addAppQaRunsDirectoryMutationKey: AddAppQaRunsDirectoryMutationKey,
    val clock: Clock,
) : PresenterContext

@Inject
class AppQaScreenContext(
    val runsSubscriptionKey: AppQaRunsSubscriptionKey,
    val presenterContext: AppQaPresenterContext,
) : ScreenContext
