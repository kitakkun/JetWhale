package com.kitakkun.jetwhale.host.appqa

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Which run drives which session, so two runs never drive one app at once: a run binds only sessions
 * no other run holds, and lets them go when it ends.
 */
@Inject
@SingleIn(AppScope::class)
class RunSessionLocks {
    private val holdingRunIdBySessionId = mutableMapOf<String, String>()

    @Synchronized
    fun isHeldByAnotherRun(sessionId: String, runId: String): Boolean = holdingRunIdBySessionId[sessionId].let { it != null && it != runId }

    /** Holds every one of [sessionIds] for [runId] unless another run holds any of them; returns whether it did. */
    @Synchronized
    fun tryHold(sessionIds: Collection<String>, runId: String): Boolean {
        if (sessionIds.any { isHeldByAnotherRun(it, runId) }) return false
        sessionIds.forEach { holdingRunIdBySessionId[it] = runId }
        return true
    }

    @Synchronized
    fun release(runId: String) {
        holdingRunIdBySessionId.values.removeAll { it == runId }
    }
}
