package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import com.kitakkun.jetwhale.host.appqa.run.EvidenceMasker

/**
 * Applies the project's masking patterns to the agents' prose: summaries, bases, risks, assumptions
 * and dispute reasons. Agents write it after the runner has masked what it recorded, and they quote
 * from the project as well as from the run. Ids and categories keep their values, and the JSON keys
 * and pointers the config masks in evidence do not apply to prose.
 */
class AgentSectionsMasker(maskingRules: MaskingRules) {
    private val masker = EvidenceMasker(maskingRules, secrets = { emptyList() })

    fun mask(agentSections: AgentSections): AgentSections = AgentSections(
        evaluation = agentSections.evaluation?.let { evaluation ->
            evaluation.copy(
                items = evaluation.items.map { it.copy(summary = masker.maskText(it.summary), basis = it.basis.map(masker::maskText)) },
                observations = evaluation.observations.map { it.copy(summary = masker.maskText(it.summary), basis = it.basis.map(masker::maskText)) },
                assumptions = evaluation.assumptions.map(masker::maskText),
            )
        },
        judgment = agentSections.judgment?.let { it.copy(summary = masker.maskText(it.summary), risks = it.risks.map(masker::maskText)) },
        disputes = agentSections.disputes?.let { disputes -> disputes.copy(items = disputes.items.map { it.copy(reason = masker.maskText(it.reason)) }) },
    )
}
