package com.kitakkun.jetwhale.host.appqa.screen

import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.report.OverallVerdict
import kotlinx.collections.immutable.persistentListOf

/** A run that found one failure and one disputed item, for the screen's previews. */
internal object AppQaPreviewUiStates {
    val failedStep = AppQaStepUiState(
        attempt = 1,
        index = 2,
        actor = "app",
        sentence = "taps [tag=cancel-order]",
        outcome = StepOutcome.Failed,
        durationMillis = 1_840,
        failures = persistentListOf("expected [tag=order-status] shows \"Cancelled\", saw \"Shipped\""),
        stop = null,
        candidates = persistentListOf(),
        judgedByCoordinates = false,
        localeSensitive = true,
        noVisibleResponseWithinMillis = null,
        evidence = persistentListOf(
            AppQaActorEvidenceUiState(
                actor = "app",
                providerEvidence = persistentListOf(
                    AppQaProviderEvidenceUiState(
                        providerIdWithVersion = "com.kitakkun.jetwhale.network 1.0.0",
                        images = persistentListOf(),
                        entries = persistentListOf(AppQaEvidenceEntryUiState(title = "POST /orders/A-1042/cancel", description = "409 Conflict", body = "{\"status\":409}", file = null)),
                    ),
                ),
            ),
        ),
    )

    val failedItem = AppQaItemUiState(
        itemId = "orders/cancel-order",
        title = "Cancelling an order shows it as cancelled",
        intent = "Cancelling an open order shows Cancelled and sends POST /orders/{id}/cancel.",
        hypothesis = null,
        outcome = ItemOutcome.Failed,
        sources = persistentListOf("diff app/src/main/kotlin/OrderScreen.kt:40-80"),
        category = "bug",
        severity = "major",
        evaluatorSummary = "The server refuses the cancel with 409 and the screen keeps the old status without saying why.",
        basis = persistentListOf("spec orders.md#cancel"),
        disputeReason = null,
        blockedReason = null,
        skipReason = null,
        skipNeeds = null,
        revisedBySupervisor = true,
        filmstrip = persistentListOf(AppQaImageUiState(file = "/nonexistent/01.png", caption = "#1 · app")),
        steps = persistentListOf(failedStep),
    )

    val endSections = AppQaEndSectionsUiState(
        evaluating = false,
        findings = persistentListOf(
            AppQaItemFindingUiState(itemId = failedItem.itemId, title = failedItem.title, outcome = ItemOutcome.Failed, category = "bug", severity = "major", disputeReason = null, hypothesis = null),
            AppQaItemFindingUiState(
                itemId = "orders/order-total",
                title = "The order total includes shipping",
                outcome = ItemOutcome.Stopped,
                category = "spec-outdated",
                severity = null,
                disputeReason = "The PR moves shipping to the checkout screen, so the total no longer includes it.",
                hypothesis = null,
            ),
        ),
        observations = persistentListOf(
            AppQaObservationUiState(observationId = "obs-1", scenarioId = "orders", actionSentence = "app taps [tag=cancel-order]", observedText = "no visible response; app's UI tree did not change within 500 ms", occurrenceCount = 2, itemIds = persistentListOf("orders/cancel-order", "orders/order-total"), evaluatedCategory = null, noFindingSummary = "The next step waits for the dialog, which comes after the request."),
        ),
        actorRebinds = persistentListOf(AppQaActorRebindUiState(actor = "app", itemId = "orders/order-total", rebound = true, failure = null)),
        coverageChecked = true,
        uncoveredHunks = persistentListOf("app/src/main/kotlin/OrderRepository.kt:12-30 — no item checks it on android"),
        skippedItems = persistentListOf("orders/pay-by-card (external-dependency): a payment sandbox"),
        unitTestCandidates = persistentListOf("Order totals round half up (spec orders.md#totals)"),
        assumptions = persistentListOf("The spec's \"cancel\" means the customer's cancel, not the shop's."),
        summary = "One failure: a refused cancel leaves the old status on screen.",
        risks = persistentListOf(),
    )

    val run = AppQaRunUiState(
        runDirectory = "/project/.jetwhale/app-qa/runs/20261203-120000-000",
        runId = "20261203-120000-000",
        phase = RunPhase.Done,
        verdict = OverallVerdict.Failed,
        elapsedMillis = 48_200,
        outcomeCounts = persistentListOf(AppQaOutcomeCount(ItemOutcome.Passed, 4), AppQaOutcomeCount(ItemOutcome.Failed, 1), AppQaOutcomeCount(ItemOutcome.Stopped, 1)),
        disabledFeatures = persistentListOf("video: off (config)"),
        abortReason = null,
        budgetsHit = persistentListOf(),
        hostChanges = persistentListOf(),
        preflightChecks = persistentListOf(AppQaPreflightCheckUiState(name = "actors:orders", passed = true, detail = "bound: app")),
        items = persistentListOf(
            AppQaItemRowUiState(itemId = "orders/open-orders", title = "The orders tab lists open orders", outcome = ItemOutcome.Passed, category = null, severity = null, disputed = false, isProbe = false),
            AppQaItemRowUiState(itemId = "orders/cancel-order", title = failedItem.title, outcome = ItemOutcome.Failed, category = "bug", severity = "major", disputed = false, isProbe = false),
            AppQaItemRowUiState(itemId = "orders/order-total", title = "The order total includes shipping", outcome = ItemOutcome.Stopped, category = "spec-outdated", severity = null, disputed = true, isProbe = false),
            AppQaItemRowUiState(itemId = "orders/cancel-twice", title = "Tapping Cancel twice cancels the order once", outcome = ItemOutcome.Passed, category = null, severity = null, disputed = false, isProbe = true),
        ),
        selectedItem = failedItem,
        endSections = endSections,
        recordings = persistentListOf(),
    )

    val screen = AppQaScreenUiState(
        runs = persistentListOf(
            AppQaRunRowUiState(runDirectory = run.runDirectory, runId = run.runId, scenarioTitles = "Orders", verdict = OverallVerdict.Failed, phase = RunPhase.Done, live = false),
        ),
        selectedRunDirectory = run.runDirectory,
        run = run,
        fullSizeImage = null,
        message = null,
    )
}
