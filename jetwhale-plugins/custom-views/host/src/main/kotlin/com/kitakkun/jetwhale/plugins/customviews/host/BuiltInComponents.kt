package com.kitakkun.jetwhale.plugins.customviews.host

internal val TONE_NAMES = listOf("neutral", "accent", "success", "warning", "error", "info")
internal val TEXT_STYLE_NAMES = listOf("title", "subtitle", "body", "bodySmall", "label", "code")
internal val VALUE_FORMATS = listOf("text", "json", "datetime", "duration", "bytes")
internal val GAP_NAMES = listOf("none", "small", "medium", "large")
internal val ICON_NAMES = listOf("ChevronDown", "ChevronRight", "Close", "Search", "MoreHorizontal", "Copy", "Check")

/** The `visible` prop that every component takes, built-in or JSON-defined. */
internal val VISIBLE_PROP_SPEC = PropSpec("visible", PropType.Condition, required = false, description = "Shown only while this condition holds.", perItem = false)

/** The components every host has, each wrapping a `jetwhale-host-ui` component. */
internal val BUILT_IN_COMPONENTS: List<ComponentSpec> = listOf(
    component("Column", "Lays its children out top to bottom.", itemsPropName = null, fillsSpace = false) {
        required("children", PropType.Children, "The components, top to bottom.")
        optional("gap", PropType.Choice(GAP_NAMES), "Space between children; medium by default.")
        optional("padding", PropType.Choice(GAP_NAMES), "Space around the children; none by default.")
    },
    component("Row", "Lays its children out left to right.", itemsPropName = null, fillsSpace = false) {
        required("children", PropType.Children, "The components, left to right.")
        optional("gap", PropType.Choice(GAP_NAMES), "Space between children; medium by default.")
    },
    component("SplitPane", "Two panes side by side, or one above the other, with a draggable divider.", itemsPropName = null, fillsSpace = true) {
        required("first", PropType.Child, "The left or top pane.")
        required("second", PropType.Child, "The right or bottom pane.")
        optional("orientation", PropType.Choice(listOf("horizontal", "vertical")), "horizontal by default.")
    },
    component("Tabs", "One tab of content at a time.", itemsPropName = null, fillsSpace = true) {
        required(
            "tabs",
            PropType.ObjectList(
                listOf(
                    PropSpec("title", PropType.Text, required = true, description = "The tab's label.", perItem = false),
                    PropSpec("content", PropType.Child, required = true, description = "What the tab shows.", perItem = false),
                ),
            ),
            "The tabs, in order.",
        )
    },
    component("Panel", "A bordered group with an optional title.", itemsPropName = null, fillsSpace = false) {
        optional("title", PropType.Text, "The panel's title.")
        required("children", PropType.Children, "The components inside, top to bottom.")
    },
    component("Toolbar", "A bar with a title and controls at its end.", itemsPropName = null, fillsSpace = false) {
        optional("title", PropType.Text, "The toolbar's title.")
        optional("children", PropType.Children, "Controls at the toolbar's end, such as buttons.")
    },
    component("Divider", "A hairline across its parent.", itemsPropName = null, fillsSpace = false) {},
    component("Text", "A line or paragraph of text.", itemsPropName = null, fillsSpace = false) {
        required("text", PropType.Text, "The text; a non-string value is shown as JSON.")
        optional("style", PropType.Choice(TEXT_STYLE_NAMES), "body by default.")
        optional("format", PropType.Choice(VALUE_FORMATS), "How to show the value; text by default.")
    },
    component("SectionHeader", "The heading of a section, with an optional count.", itemsPropName = null, fillsSpace = false) {
        required("title", PropType.Text, "The heading.")
        optional("count", PropType.Number, "A count shown beside it.")
    },
    component("KeyValueList", "Key and value rows, from an object or an array of {key, value}.", itemsPropName = null, fillsSpace = false) {
        required("entries", PropType.Value, "An object, or an array of objects with key and value.")
    },
    component("Table", "Rows of an array in columns; scrolls, and renders only the rows on screen.", itemsPropName = "rows", fillsSpace = true) {
        required("rows", PropType.Value, "The array of rows.")
        required(
            "columns",
            PropType.ObjectList(
                listOf(
                    PropSpec("title", PropType.Text, required = true, description = "The column's header.", perItem = false),
                    PropSpec("value", PropType.Value, required = true, description = "The cell's value, usually a \$. path.", perItem = true),
                    PropSpec("format", PropType.Choice(VALUE_FORMATS), required = false, description = "How to show the value; text by default.", perItem = false),
                    PropSpec("width", PropType.Number, required = false, description = "The column's share of the width; 1 by default.", perItem = false),
                ),
            ),
            "The columns, left to right.",
        )
        optional(
            "filter",
            PropType.Object(
                listOf(
                    PropSpec("text", PropType.Text, required = true, description = "Rows are kept whose fields contain this text, ignoring case.", perItem = false),
                    PropSpec("columns", PropType.Value, required = true, description = "The row fields searched, as an array of field names.", perItem = false),
                ),
            ),
            "Keeps only the rows that match.",
        )
        optional("selected", PropType.Value, "The row equal to this value is highlighted.")
        perItem("onSelect", PropType.Action, required = false, description = "Runs when a row is clicked, with \$. as the row.")
        optional("empty", PropType.Text, "Shown when there are no rows.")
    },
    component("Tree", "Items with children, expanded and collapsed by the user.", itemsPropName = "items", fillsSpace = true) {
        required("items", PropType.Value, "The array of top-level items.")
        perItem("text", PropType.Text, required = true, description = "An item's label.")
        perItem("children", PropType.Value, required = false, description = "An item's children, as an array; usually \$.children.")
        optional("selected", PropType.Value, "The item equal to this value is highlighted.")
        perItem("onSelect", PropType.Action, required = false, description = "Runs when an item is clicked, with \$. as the item.")
    },
    component("List", "Items of an array, one per line; scrolls.", itemsPropName = "items", fillsSpace = true) {
        required("items", PropType.Value, "The array of items.")
        perItem("text", PropType.Text, required = true, description = "An item's text.")
        perItem("supportingText", PropType.Text, required = false, description = "A second, quieter line.")
        optional("selected", PropType.Value, "The item equal to this value is highlighted.")
        perItem("onSelect", PropType.Action, required = false, description = "Runs when an item is clicked, with \$. as the item.")
        optional("empty", PropType.Text, "Shown when there are no items.")
    },
    component("CodeBlock", "A value as monospace text; objects and arrays are pretty-printed JSON.", itemsPropName = null, fillsSpace = false) {
        required("value", PropType.Value, "The value to show.")
        optional("wrap", PropType.Bool, "Wrap long lines; false by default.")
    },
    component("Tag", "A short label in a pill.", itemsPropName = null, fillsSpace = false) {
        required("text", PropType.Text, "The label.")
        optional("tone", PropType.ChoiceOrPath(TONE_NAMES), "neutral by default.")
    },
    component("StatusDot", "A colored dot with an optional label.", itemsPropName = null, fillsSpace = false) {
        required("tone", PropType.ChoiceOrPath(TONE_NAMES), "The dot's color.")
        optional("text", PropType.Text, "A label beside the dot.")
    },
    component("CountBadge", "A number in a badge.", itemsPropName = null, fillsSpace = false) {
        required("count", PropType.Number, "The number.")
        optional("tone", PropType.ChoiceOrPath(TONE_NAMES), "neutral by default.")
    },
    component("Banner", "A message across the view.", itemsPropName = null, fillsSpace = false) {
        required("text", PropType.Text, "The message.")
        optional("tone", PropType.ChoiceOrPath(TONE_NAMES), "info by default.")
    },
    component("EmptyState", "A centered message for when there is nothing to show.", itemsPropName = null, fillsSpace = true) {
        required("title", PropType.Text, "The message.")
        optional("description", PropType.Text, "More detail below it.")
    },
    component("ProgressIndicator", "A spinner.", itemsPropName = null, fillsSpace = false) {},
    component("Button", "A button that runs an action.", itemsPropName = null, fillsSpace = false) {
        required("label", PropType.Text, "The button's text.")
        required("onClick", PropType.Action, "Runs when it is clicked.")
        optional("style", PropType.Choice(listOf("primary", "secondary", "text")), "secondary by default.")
        optional("tone", PropType.ChoiceOrPath(TONE_NAMES), "accent by default.")
        optional("enabled", PropType.Condition, "Clickable only while this condition holds; true by default.")
    },
    component("IconButton", "A small button with an icon and a tooltip.", itemsPropName = null, fillsSpace = false) {
        required("icon", PropType.Choice(ICON_NAMES), "The icon.")
        required("tooltip", PropType.Text, "What the button does; also its accessible name.")
        required("onClick", PropType.Action, "Runs when it is clicked.")
        optional("enabled", PropType.Condition, "Clickable only while this condition holds; true by default.")
    },
    component("TextField", "A one-line text input.", itemsPropName = null, fillsSpace = false) {
        required("value", PropType.LocalTarget, "The local value it shows and writes as the user types.")
        optional("label", PropType.Text, "A label above it.")
        optional("placeholder", PropType.Text, "Shown while it is empty.")
        optional("enabled", PropType.Condition, "Editable only while this condition holds; true by default.")
        optional("onChange", PropType.Action, "Runs after the value changes.")
    },
    component("Checkbox", "A labeled checkbox.", itemsPropName = null, fillsSpace = false) {
        required("value", PropType.LocalTarget, "The local boolean it shows and writes.")
        required("label", PropType.Text, "The label.")
        optional("enabled", PropType.Condition, "Clickable only while this condition holds; true by default.")
        optional("onChange", PropType.Action, "Runs after the value changes.")
    },
    component("Switch", "A labeled on/off switch.", itemsPropName = null, fillsSpace = false) {
        required("value", PropType.LocalTarget, "The local boolean it shows and writes.")
        required("label", PropType.Text, "The label.")
        optional("enabled", PropType.Condition, "Clickable only while this condition holds; true by default.")
        optional("onChange", PropType.Action, "Runs after the value changes.")
    },
    component("Dropdown", "A button that opens a list of options.", itemsPropName = null, fillsSpace = false) {
        required("value", PropType.LocalTarget, "The local value of the chosen option.")
        required("options", PropType.Value, "An array of strings, or of objects with label and value.")
        optional("label", PropType.Text, "Shown when no option is chosen.")
        optional("enabled", PropType.Condition, "Clickable only while this condition holds; true by default.")
        optional("onChange", PropType.Action, "Runs after the value changes.")
    },
    component("SegmentedButtons", "A row of options, one chosen.", itemsPropName = null, fillsSpace = false) {
        required("value", PropType.LocalTarget, "The local value of the chosen option.")
        required("options", PropType.Value, "An array of strings, or of objects with label and value.")
        optional("enabled", PropType.Condition, "Clickable only while this condition holds; true by default.")
        optional("onChange", PropType.Action, "Runs after the value changes.")
    },
)

internal val BUILT_IN_COMPONENTS_BY_NAME: Map<String, ComponentSpec> = BUILT_IN_COMPONENTS.associateBy(ComponentSpec::name)

private fun component(name: String, description: String, itemsPropName: String?, fillsSpace: Boolean, declareProps: PropSpecListBuilder.() -> Unit): ComponentSpec = ComponentSpec(
    name = name,
    description = description,
    props = PropSpecListBuilder().apply(declareProps).props + VISIBLE_PROP_SPEC,
    itemsPropName = itemsPropName,
    fillsSpace = fillsSpace,
)

private class PropSpecListBuilder {
    val props = mutableListOf<PropSpec>()

    fun required(name: String, type: PropType, description: String) {
        props += PropSpec(name, type, required = true, description = description, perItem = false)
    }

    fun optional(name: String, type: PropType, description: String) {
        props += PropSpec(name, type, required = false, description = description, perItem = false)
    }

    fun perItem(name: String, type: PropType, required: Boolean, description: String) {
        props += PropSpec(name, type, required = required, description = description, perItem = true)
    }
}
