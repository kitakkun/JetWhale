package com.kitakkun.jetwhale.host.appqa.report

/**
 * How a finding's category reads in a report: the category, and the project's label for it only
 * when the label says more than the category does. A label that is the category itself, or the
 * category after a namespace such as `type: bug` or `kind/bug`, is left out; one such as `design`
 * for `ux-concern`, or `bug: payments` for `bug`, is named as the label.
 *
 * @param labels The project's label for each finding category, from the config.
 */
class FindingCategoryText(private val labels: Map<String, String>) {
    fun textOf(category: String): String {
        val label = labels[category]?.takeUnless { it.substringAfterLast(':').substringAfterLast('/').trim().equals(category, ignoreCase = true) } ?: return category
        return "$category (label: $label)"
    }
}
