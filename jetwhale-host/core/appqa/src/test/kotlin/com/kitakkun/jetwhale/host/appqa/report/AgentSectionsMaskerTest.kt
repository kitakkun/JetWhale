package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import kotlin.test.Test
import kotlin.test.assertEquals

class AgentSectionsMaskerTest {
    private val masker = AgentSectionsMasker(MaskingRules(headers = emptySet(), jsonFields = setOf("items", "summary"), jsonPointers = emptyList(), patterns = listOf(Regex("sk-[a-z0-9]+"))))

    @Test
    fun `the evaluator's, judge's and supervisor's text is masked`() {
        val agentSections = AgentSections(
            evaluation = Evaluation(
                items = listOf(ItemEvaluation(id = "s/a", category = "bug", summary = "the request carried sk-abc123")),
                observations = listOf(ObservationEvaluation(id = "obs-1", category = "ux-concern", summary = "the toast showed sk-xyz789", basis = listOf("sk-xyz789 in the log"))),
            ),
            judgment = Judgment(summary = "checked", risks = listOf("sk-def456 may leak")),
            disputes = Disputes(items = listOf(ItemDispute(id = "s/a", reason = "the token sk-ghi789 is expected"))),
        )

        val masked = masker.mask(agentSections)

        assertEquals("the request carried ***", masked.evaluation?.items?.single()?.summary)
        assertEquals(listOf("the toast showed ***", "*** in the log"), masked.evaluation?.observations?.single()?.let { listOf(it.summary) + it.basis })
        assertEquals(listOf("*** may leak"), masked.judgment?.risks)
        assertEquals("the token *** is expected", masked.disputes?.items?.single()?.reason)
    }

    @Test
    fun `JSON keys the config masks in evidence leave the agents' files whole`() {
        val masked = masker.mask(AgentSections(evaluation = Evaluation(items = listOf(ItemEvaluation(id = "s/a", category = "bug", summary = "a summary"))), judgment = Judgment(summary = "checked"), disputes = null))

        assertEquals("s/a", masked.evaluation?.items?.single()?.id)
        assertEquals("a summary", masked.evaluation?.items?.single()?.summary)
        assertEquals("checked", masked.judgment?.summary)
    }
}
