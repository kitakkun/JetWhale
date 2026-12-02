package com.kitakkun.jetwhale.host.appqa.report

import kotlin.test.Test
import kotlin.test.assertEquals

class FindingCategoryTextTest {
    private val findingCategoryText = FindingCategoryText(mapOf("bug" to "type: Bug", "spec-mismatch" to "kind/spec-mismatch", "ux-concern" to "design", "unspecified-behavior" to "unspecified-behavior: payments"))

    @Test
    fun `a category without a label reads as itself`() {
        assertEquals("spec-outdated", findingCategoryText.textOf("spec-outdated"))
    }

    @Test
    fun `a label that is the category after a namespace is left out`() {
        assertEquals("bug", findingCategoryText.textOf("bug"))
        assertEquals("spec-mismatch", findingCategoryText.textOf("spec-mismatch"))
    }

    @Test
    fun `a label that says more than its category is named as the label`() {
        assertEquals("ux-concern (label: design)", findingCategoryText.textOf("ux-concern"))
        assertEquals("unspecified-behavior (label: unspecified-behavior: payments)", findingCategoryText.textOf("unspecified-behavior"))
    }
}
