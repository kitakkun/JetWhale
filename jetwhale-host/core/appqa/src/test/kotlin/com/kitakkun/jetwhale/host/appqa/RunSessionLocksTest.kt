package com.kitakkun.jetwhale.host.appqa

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RunSessionLocksTest {
    @Test
    fun `a run cannot hold a session another run holds, and holds none of its sessions then`() {
        val locks = RunSessionLocks()
        assertTrue(locks.tryHold(listOf("session-a"), runId = "run-1"))

        assertFalse(locks.tryHold(listOf("session-b", "session-a"), runId = "run-2"))

        assertFalse(locks.isHeldByAnotherRun("session-b", runId = "run-1"))
        assertTrue(locks.isHeldByAnotherRun("session-a", runId = "run-2"))
    }

    @Test
    fun `a session is free for another run once its run releases it`() {
        val locks = RunSessionLocks()
        locks.tryHold(listOf("session-a"), runId = "run-1")

        locks.release("run-1")

        assertTrue(locks.tryHold(listOf("session-a"), runId = "run-2"))
    }
}
