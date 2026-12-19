package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.host.ui.JwBanner
import com.kitakkun.jetwhale.host.ui.JwButton
import com.kitakkun.jetwhale.host.ui.JwButtonStyle
import com.kitakkun.jetwhale.host.ui.JwCheckbox
import com.kitakkun.jetwhale.host.ui.JwCodeBlock
import com.kitakkun.jetwhale.host.ui.JwColumnWidth
import com.kitakkun.jetwhale.host.ui.JwCountBadge
import com.kitakkun.jetwhale.host.ui.JwDropdownButton
import com.kitakkun.jetwhale.host.ui.JwEmptyState
import com.kitakkun.jetwhale.host.ui.JwFormField
import com.kitakkun.jetwhale.host.ui.JwHorizontalDivider
import com.kitakkun.jetwhale.host.ui.JwIcon
import com.kitakkun.jetwhale.host.ui.JwIconButton
import com.kitakkun.jetwhale.host.ui.JwIcons
import com.kitakkun.jetwhale.host.ui.JwKeyValueRow
import com.kitakkun.jetwhale.host.ui.JwListItem
import com.kitakkun.jetwhale.host.ui.JwMenuItem
import com.kitakkun.jetwhale.host.ui.JwPanel
import com.kitakkun.jetwhale.host.ui.JwProgressIndicator
import com.kitakkun.jetwhale.host.ui.JwSectionHeader
import com.kitakkun.jetwhale.host.ui.JwSegmentedButtons
import com.kitakkun.jetwhale.host.ui.JwSpacing
import com.kitakkun.jetwhale.host.ui.JwSplitPane
import com.kitakkun.jetwhale.host.ui.JwStatusDot
import com.kitakkun.jetwhale.host.ui.JwStatusLine
import com.kitakkun.jetwhale.host.ui.JwSwitch
import com.kitakkun.jetwhale.host.ui.JwTab
import com.kitakkun.jetwhale.host.ui.JwTabRow
import com.kitakkun.jetwhale.host.ui.JwTable
import com.kitakkun.jetwhale.host.ui.JwTableColumn
import com.kitakkun.jetwhale.host.ui.JwTag
import com.kitakkun.jetwhale.host.ui.JwText
import com.kitakkun.jetwhale.host.ui.JwTextField
import com.kitakkun.jetwhale.host.ui.JwTheme
import com.kitakkun.jetwhale.host.ui.JwTone
import com.kitakkun.jetwhale.host.ui.JwToolbar
import com.kitakkun.jetwhale.host.ui.JwTooltip
import com.kitakkun.jetwhale.host.ui.JwTreeRow
import com.kitakkun.jetwhale.host.ui.rememberJwSplitPaneState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull

/**
 * Draws view and component definitions with the `jetwhale-host-ui` components. A component whose
 * props cannot be resolved draws an inline problem in its place and reports it to the view; the
 * components around it draw normally.
 *
 * @param jsonComponents The JSON-defined components a view can use, by name.
 */
internal class ComponentRenderer(
    private val jsonComponents: Map<String, JsonObject>,
    private val formatter: ValueFormatter,
) {
    @Composable
    fun Node(node: JsonElement?, scope: EvaluationScope, at: String, modifier: Modifier = Modifier) {
        val nodeObject = node as? JsonObject
        val type = (nodeObject?.get("type") as? JsonPrimitive)?.contentOrNull
        if (nodeObject?.get("visible")?.let(scope::isConditionMet) == false) return
        Box(modifier) {
            if (nodeObject == null || type == null) {
                InlineProblem(scope, at, "a component is an object with a type")
            } else {
                VisibleNode(type, NodeProps(nodeObject, scope, at, rootModifier = if (fillsSpace(nodeObject)) Modifier.fillMaxSize() else Modifier))
            }
        }
    }

    @Composable
    private fun VisibleNode(type: String, props: NodeProps) {
        val spec = BUILT_IN_COMPONENTS_BY_NAME[type] ?: jsonComponents[type]?.let(::jsonComponentSpec)
        props.node.keys
            .filter { name ->
                val prop = spec?.prop(name)
                val isResolvedWhereUsed = prop != null && (prop.perItem || prop.type == PropType.Action || prop.type == PropType.Condition)
                name != "type" && name != "visible" && !isResolvedWhereUsed
            }
            .forEach { name -> ReportWhenMissing(props.scope, "${props.at}/$name", name, props.resolve(name)) }
        when (type) {
            in LAYOUT_TYPES -> LayoutNode(type, props)
            in COLLECTION_TYPES -> CollectionNode(type, props)
            in INDICATOR_TYPES -> IndicatorNode(type, props)
            in INPUT_TYPES -> InputNode(type, props)
            else -> CustomNode(type, props)
        }
    }

    @Composable
    private fun LayoutNode(type: String, props: NodeProps) {
        val gap = gapOf(props.choice("gap"), JwSpacing.medium)
        when (type) {
            "Column" -> Column(props.rootModifier.padding(gapOf(props.choice("padding"), 0.dp)), verticalArrangement = Arrangement.spacedBy(gap)) { Children(props, "children") }

            "Row" -> Row(props.rootModifier, horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) { Children(props, "children") }

            "SplitPane" -> JwSplitPane(
                first = { Node(props.node["first"], props.scope, "${props.at}/first", Modifier.fillMaxSize()) },
                second = { Node(props.node["second"], props.scope, "${props.at}/second", Modifier.fillMaxSize()) },
                modifier = props.rootModifier,
                orientation = if (props.choice("orientation") == "vertical") Orientation.Vertical else Orientation.Horizontal,
                state = rememberJwSplitPaneState(0.5f),
            )

            "Tabs" -> Tabs(props)

            "Panel" -> JwPanel(modifier = props.rootModifier, title = props.text("title")) { Children(props, "children") }

            "Toolbar" -> JwToolbar(title = props.text("title"), actions = { Children(props, "children") })

            "Divider" -> JwHorizontalDivider()
        }
    }

    @Composable
    private fun CollectionNode(type: String, props: NodeProps) {
        when (type) {
            "KeyValueList" -> WithValue(props, "entries") { KeyValueList(it, props) }

            "Table" -> WithValue(props, "rows") { Table(it, props) }

            "Tree" -> WithValue(props, "items") { Tree(it, props) }

            "List" -> WithValue(props, "items") { ItemList(it, props) }

            "CodeBlock" -> WithValue(props, "value") {
                Box(Modifier.verticalScroll(rememberScrollState())) {
                    JwCodeBlock(text = AnnotatedString(formatter.formatBlock(it)), wrap = props.isTrue("wrap", default = false), copyLabel = "Copy")
                }
            }
        }
    }

    @Composable
    private fun KeyValueList(value: JsonElement, props: NodeProps) {
        val entries = when (value) {
            is JsonObject -> value.entries.map { (key, entry) -> key to entry }
            is JsonArray -> value.filterIsInstance<JsonObject>().map { it["key"].toDisplayText() to it["value"] }
            else -> return WrongType(props, "entries", "an object or an array of {key, value}", value)
        }
        Column {
            entries.forEach { (key, entry) -> JwKeyValueRow(key = key, value = formatter.format(entry, null)) }
        }
    }

    @Composable
    private fun Table(rows: JsonElement, props: NodeProps) {
        val items = rows as? JsonArray ?: return WrongType(props, "rows", "an array", rows)
        val columns = (props.node["columns"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val filter = props.node["filter"] as? JsonObject
        val filterText = filter?.let { props.scope.resolve(it["text"]).foundValue().toDisplayText() }.orEmpty()
        val filterFields = (filter?.let { props.scope.resolve(it["columns"]).foundValue() } as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val shown = if (filterText.isBlank()) items else items.filter { row -> filterFields.any { field -> (row as? JsonObject)?.get(field).toDisplayText().contains(filterText, ignoreCase = true) } }
        val selected = props.resolve("selected").foundValue()
        JwTable(
            items = shown,
            columns = columns.mapIndexed { index, column ->
                JwTableColumn(
                    header = props.scope.resolve(column["title"]).foundValue().toDisplayText(),
                    width = JwColumnWidth.Weight(columnWeight(column["width"], props.scope, "${props.at}/columns/$index/width")),
                ) { row ->
                    val cell = props.scope.withItem(row).resolve(column["value"])
                    ReportWhenMissing(props.scope, "${props.at}/columns/$index/value", "value", cell)
                    val text = formatter.formatOnOneLine(cell.foundValue(), (column["format"] as? JsonPrimitive)?.contentOrNull)
                    var isTextCut by remember { mutableStateOf(false) }
                    // JwTableCellText does not report whether it cut the text, so this draws the same
                    // one-line, Ellipsis-cut text itself to learn that. A view's columns use no other overflow.
                    JwTooltip(text = text.takeIf { isTextCut }) {
                        JwText(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = { isTextCut = it.hasVisualOverflow })
                    }
                }
            },
            modifier = props.rootModifier,
            isSelected = { it == selected },
            onClick = props.node["onSelect"]?.let { action -> { row -> props.scope.runtime.runAction(action, props.scope.withItem(row)) } },
            emptyContent = { JwEmptyState(title = props.text("empty") ?: if (items.isEmpty()) "No rows" else "No rows match '$filterText'") },
        )
    }

    @Composable
    private fun columnWeight(width: JsonElement?, scope: EvaluationScope, at: String): Float {
        if (width == null) return 1f
        val resolved = scope.resolve(width)
        ReportWhenMissing(scope, at, "width", resolved)
        val found = (resolved as? ResolvedValue.Found)?.value ?: return 1f
        val weight = (found as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.floatOrNull
        if (weight != null && weight.isFinite() && weight > 0f) return weight
        LaunchedEffect(at, found) { scope.runtime.reportProblem(at, "width is $found, expected a number above 0") }
        return 1f
    }

    @Composable
    private fun Tree(items: JsonElement, props: NodeProps) {
        val roots = items as? JsonArray ?: return WrongType(props, "items", "an array", items)
        val expanded = remember(props.at) { mutableStateMapOf<String, Boolean>() }
        val selected = props.resolve("selected").foundValue()
        val rows = buildList {
            fun visit(item: JsonElement, key: String, depth: Int) {
                val children = props.scope.withItem(item).resolve(props.node["children"]).foundValue() as? JsonArray
                add(TreeEntry(item, key, depth, children))
                if (children != null && expanded[key] == true) children.forEachIndexed { index, child -> visit(child, "$key/$index", depth + 1) }
            }
            roots.forEachIndexed { index, item -> visit(item, "$index", 0) }
        }
        LazyColumn(props.rootModifier) {
            itemsIndexed(rows, key = { _, row -> row.key }) { _, row ->
                val itemScope = props.scope.withItem(row.item)
                val resolvedText = itemScope.resolve(props.node["text"])
                ReportWhenMissing(props.scope, "${props.at}/text", "text", resolvedText)
                JwTreeRow(
                    text = resolvedText.foundValue().toDisplayText(),
                    depth = row.depth,
                    expandable = !row.children.isNullOrEmpty(),
                    expanded = expanded[row.key] == true,
                    selected = row.item == selected,
                    onClick = { props.node["onSelect"]?.let { props.scope.runtime.runAction(it, itemScope) } },
                    onToggleExpanded = { expanded[row.key] = expanded[row.key] != true },
                )
            }
        }
    }

    @Composable
    private fun ItemList(items: JsonElement, props: NodeProps) {
        val entries = items as? JsonArray ?: return WrongType(props, "items", "an array", items)
        val selected = props.resolve("selected").foundValue()
        if (entries.isEmpty()) {
            JwEmptyState(title = props.text("empty") ?: "No items", modifier = props.rootModifier)
            return
        }
        LazyColumn(props.rootModifier) {
            itemsIndexed(entries) { index, item ->
                val itemScope = props.scope.withItem(item)
                val resolvedText = itemScope.resolve(props.node["text"])
                ReportWhenMissing(props.scope, "${props.at}/text", "text", resolvedText)
                JwListItem(
                    text = resolvedText.foundValue().toDisplayText(),
                    selected = item == selected,
                    onClick = { props.node["onSelect"]?.let { props.scope.runtime.runAction(it, itemScope) } },
                    supportingText = props.node["supportingText"]?.let { itemScope.resolve(it).foundValue().toDisplayText() },
                )
            }
        }
    }

    @Composable
    private fun IndicatorNode(type: String, props: NodeProps) {
        when (type) {
            "Text" -> WithValue(props, "text") { JwText(text = formatter.format(it, props.choice("format")), style = textStyleOf(props.choice("style"))) }

            "SectionHeader" -> JwSectionHeader(title = props.text("title").orEmpty(), count = props.number("count")?.toInt())

            "Tag" -> JwTag(text = props.text("text").orEmpty(), tone = props.tone("tone", JwTone.Neutral))

            "StatusDot" -> Row(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small), verticalAlignment = Alignment.CenterVertically) {
                JwStatusDot(tone = props.tone("tone", JwTone.Neutral))
                props.text("text")?.let { JwText(it) }
            }

            "CountBadge" -> JwCountBadge(count = props.number("count")?.toInt() ?: 0, tone = props.tone("tone", JwTone.Neutral))

            "Banner" -> JwBanner(text = props.text("text").orEmpty(), tone = props.tone("tone", JwTone.Info))

            "EmptyState" -> JwEmptyState(title = props.text("title").orEmpty(), modifier = props.rootModifier, description = props.text("description"))

            "ProgressIndicator" -> JwProgressIndicator()
        }
    }

    @Composable
    private fun textStyleOf(name: String?): TextStyle = with(JwTheme.textStyles) {
        when (name) {
            "title" -> title
            "subtitle" -> subtitle
            "bodySmall" -> bodySmall
            "label" -> label
            "code" -> code
            else -> body
        }
    }

    @Composable
    private fun InputNode(type: String, props: NodeProps) {
        val enabled = props.node["enabled"]?.let(props.scope::isConditionMet) ?: true
        when (type) {
            "Button" -> JwButton(text = props.text("label").orEmpty(), onClick = { props.runAction("onClick") }, style = buttonStyleOf(props.choice("style")), tone = props.tone("tone", JwTone.Accent), enabled = enabled)

            "IconButton" -> JwIconButton(tooltip = props.text("tooltip"), onClick = { props.runAction("onClick") }, enabled = enabled) {
                JwIcon(imageVector = iconOf(props.choice("icon")), contentDescription = props.text("tooltip"))
            }

            "TextField" -> TextField(props, enabled)

            "Checkbox" -> JwCheckbox(checked = props.isTrue("value", default = false), label = props.text("label"), onCheckedChange = { props.writeLocalAndRunOnChange(JsonPrimitive(it)) }, enabled = enabled)

            "Switch" -> Row(horizontalArrangement = Arrangement.spacedBy(JwSpacing.medium), verticalAlignment = Alignment.CenterVertically) {
                JwSwitch(checked = props.isTrue("value", default = false), contentDescription = props.text("label").orEmpty(), onCheckedChange = { props.writeLocalAndRunOnChange(JsonPrimitive(it)) }, enabled = enabled)
                JwText(props.text("label").orEmpty())
            }

            "Dropdown" -> Dropdown(props, enabled)

            "SegmentedButtons" -> SegmentedButtons(props, enabled)
        }
    }

    @Composable
    private fun TextField(props: NodeProps, enabled: Boolean) {
        val field = @Composable {
            JwTextField(
                value = props.resolve("value").foundValue().toDisplayText(),
                onValueChange = { props.writeLocalAndRunOnChange(JsonPrimitive(it)) },
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                placeholder = props.text("placeholder"),
            )
        }
        val label = props.text("label")
        if (label == null) field() else JwFormField(label = label, content = field)
    }

    @Composable
    private fun Dropdown(props: NodeProps, enabled: Boolean) {
        val options = props.options()
        val selected = props.resolve("value").foundValue()
        var expanded by remember(props.at) { mutableStateOf(false) }
        JwDropdownButton(
            text = options.firstOrNull { it.value == selected }?.label ?: props.text("label") ?: "Choose…",
            expanded = expanded,
            onExpandedChange = { expanded = it },
            enabled = enabled,
        ) {
            options.forEach { option ->
                JwMenuItem(text = option.label, selected = option.value == selected, onClick = {
                    expanded = false
                    props.writeLocalAndRunOnChange(option.value)
                })
            }
        }
    }

    @Composable
    private fun SegmentedButtons(props: NodeProps, enabled: Boolean) {
        val options = props.options()
        val selected = props.resolve("value").foundValue()
        JwSegmentedButtons(
            options = options,
            selected = options.firstOrNull { it.value == selected } ?: options.firstOrNull() ?: Option("", JsonNull),
            onSelect = { props.writeLocalAndRunOnChange(it.value) },
            label = Option::label,
            enabled = enabled,
        )
    }

    private fun buttonStyleOf(name: String?): JwButtonStyle = when (name) {
        "primary" -> JwButtonStyle.Primary
        "text" -> JwButtonStyle.Text
        else -> JwButtonStyle.Secondary
    }

    private fun iconOf(name: String?): ImageVector = when (name) {
        "ChevronDown" -> JwIcons.ChevronDown
        "ChevronRight" -> JwIcons.ChevronRight
        "Close" -> JwIcons.Close
        "Search" -> JwIcons.Search
        "Copy" -> JwIcons.Copy
        "Check" -> JwIcons.Check
        else -> JwIcons.MoreHorizontal
    }

    @Composable
    private fun CustomNode(type: String, props: NodeProps) {
        val component = jsonComponents[type]
        when {
            component != null -> JsonComponent(type, component, props)
            '/' in type -> JwStatusLine(text = "'$type' comes from a plugin this host does not have", tone = JwTone.Warning)
            else -> InlineProblem(props.scope, "${props.at}/type", "'$type' is not a component")
        }
    }

    /** Whether [node] takes the space its parent leaves, so the parent gives it a weight. */
    fun fillsSpace(node: JsonElement?): Boolean = fillsSpace(node, expandingComponentNames = emptySet())

    private fun fillsSpace(node: JsonElement?, expandingComponentNames: Set<String>): Boolean {
        val nodeObject = node as? JsonObject ?: return false
        val type = (nodeObject["type"] as? JsonPrimitive)?.contentOrNull ?: return false
        BUILT_IN_COMPONENTS_BY_NAME[type]?.let { spec ->
            return spec.fillsSpace || (type in CONTAINER_TYPES && (nodeObject["children"] as? JsonArray).orEmpty().any { fillsSpace(it, expandingComponentNames) })
        }
        val component = jsonComponents[type] ?: return false
        return type !in expandingComponentNames && fillsSpace(component["root"], expandingComponentNames + type)
    }

    @Composable
    private fun ColumnScope.Children(props: NodeProps, name: String) {
        (props.node[name] as? JsonArray).orEmpty().forEachIndexed { index, child ->
            Node(child, props.scope, "${props.at}/$name/$index", if (fillsSpace(child)) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxWidth())
        }
    }

    /**
     * Lays out a Row's or a Toolbar's children at their natural width, so that a component that
     * fills whatever width it gets, such as a Dropdown, leaves room for the ones after it and for
     * the toolbar's title. A child that fills space or stretches across the row takes a share of
     * what is left instead, and so does one holding a lazy list or a split pane, anywhere inside
     * it: neither has a natural width, and measuring theirs throws.
     */
    @Composable
    private fun RowScope.Children(props: NodeProps, name: String) {
        (props.node[name] as? JsonArray).orEmpty().forEachIndexed { index, child ->
            val takesShareOfWidth = fillsSpace(child) || stretchesAcrossRow(child, expandingComponentNames = emptySet()) || containsComponentWithoutNaturalWidth(child, expandingComponentNames = emptySet())
            Node(child, props.scope, "${props.at}/$name/$index", if (takesShareOfWidth) Modifier.weight(1f) else Modifier.width(IntrinsicSize.Max))
        }
    }

    private fun containsComponentWithoutNaturalWidth(node: JsonElement?, expandingComponentNames: Set<String>): Boolean {
        val nodeObject = node as? JsonObject ?: return false
        val type = (nodeObject["type"] as? JsonPrimitive)?.contentOrNull ?: return false
        if (type in WITHOUT_NATURAL_WIDTH_TYPES) return true
        val component = jsonComponents[type] ?: return childNodesOf(nodeObject, BUILT_IN_COMPONENTS_BY_NAME::get).any { containsComponentWithoutNaturalWidth(it, expandingComponentNames) }
        return type !in expandingComponentNames && containsComponentWithoutNaturalWidth(component["root"], expandingComponentNames + type)
    }

    /** A text field takes the row's spare width rather than all of it, so the controls beside it stay in view. */
    private fun stretchesAcrossRow(node: JsonElement?, expandingComponentNames: Set<String>): Boolean {
        val type = ((node as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull ?: return false
        if (type == "TextField") return true
        val component = jsonComponents[type] ?: return false
        return type !in expandingComponentNames && stretchesAcrossRow(component["root"], expandingComponentNames + type)
    }

    @Composable
    private fun Tabs(props: NodeProps) {
        val tabs = (props.node["tabs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        var selectedTabIndex by remember(props.at) { mutableIntStateOf(0) }
        val shownTabIndex = selectedTabIndex.coerceIn(0, maxOf(tabs.lastIndex, 0))
        Column(props.rootModifier) {
            JwTabRow {
                tabs.forEachIndexed { index, tab ->
                    JwTab(selected = index == shownTabIndex, text = props.scope.resolve(tab["title"]).foundValue().toDisplayText(), onClick = { selectedTabIndex = index })
                }
            }
            tabs.getOrNull(shownTabIndex)?.let { tab -> Node(tab["content"], props.scope, "${props.at}/tabs/$shownTabIndex/content", Modifier.weight(1f).fillMaxWidth()) }
        }
    }

    @Composable
    private fun JsonComponent(type: String, component: JsonObject, props: NodeProps) {
        val expandingComponentNames = LocalExpandingComponentNames.current
        if (type in expandingComponentNames) return InlineProblem(props.scope, "${props.at}/type", "'$type' contains itself")
        val scope = props.scope
        val componentName = (component["component"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val params = (component["params"] as? JsonObject).orEmpty().mapValues { (paramName, declaration) ->
            val argument = props.node[paramName]
            when {
                ParamDeclaration.parse(declaration as? JsonObject).type == "action" && argument != null -> ParamValue.Action(argument, scope)
                argument == null -> ParamValue.Value(ResolvedValue.Found(JsonNull))
                else -> ParamValue.Value(scope.resolve(argument))
            }
        }
        val locals = scope.runtime.instanceLocals(props.at, (component["local"] as? JsonObject) ?: JsonObject(emptyMap()))
        val componentScope = EvaluationScope(scope.runtime, readsData = false, locals = locals, item = null, hasItem = false, params = params)
        CompositionLocalProvider(LocalExpandingComponentNames provides expandingComponentNames + type) {
            Node(component["root"], componentScope, "${props.at} → $componentName/root", props.rootModifier)
        }
    }

    /** Draws [content] with the value of [name], or the state that stands in for it: loading, failed or missing. */
    @Composable
    private fun WithValue(props: NodeProps, name: String, content: @Composable (JsonElement) -> Unit) {
        when (val resolved = props.resolve(name)) {
            is ResolvedValue.Found -> content(resolved.value)

            is ResolvedValue.Loading -> Row(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small), verticalAlignment = Alignment.CenterVertically) {
                JwProgressIndicator()
                JwText(text = resolved.message.replaceFirstChar(Char::uppercase) + "…", style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary)
            }

            is ResolvedValue.Failed -> JwStatusLine(text = resolved.message, tone = JwTone.Error)

            is ResolvedValue.Missing -> InlineProblem(props.scope, "${props.at}/$name", "$name: ${resolved.reason}")
        }
    }

    @Composable
    private fun WrongType(props: NodeProps, name: String, expected: String, found: JsonElement) {
        InlineProblem(props.scope, "${props.at}/$name", "$name is ${found.jsonTypeName()}, expected $expected")
    }

    @Composable
    private fun ReportWhenMissing(scope: EvaluationScope, at: String, name: String, resolved: ResolvedValue) {
        if (resolved is ResolvedValue.Missing) LaunchedEffect(at, resolved.reason) { scope.runtime.reportProblem(at, "$name: ${resolved.reason}") }
    }

    @Composable
    private fun InlineProblem(scope: EvaluationScope, at: String, message: String) {
        LaunchedEffect(at, message) { scope.runtime.reportProblem(at, message) }
        JwStatusLine(text = message, tone = JwTone.Error)
    }

    private class TreeEntry(val item: JsonElement, val key: String, val depth: Int, val children: JsonArray?)

    private companion object {
        val CONTAINER_TYPES = setOf("Column", "Row", "Panel")
        val LAYOUT_TYPES = setOf("Column", "Row", "SplitPane", "Tabs", "Panel", "Toolbar", "Divider")
        val COLLECTION_TYPES = setOf("KeyValueList", "Table", "Tree", "List", "CodeBlock")
        val WITHOUT_NATURAL_WIDTH_TYPES = setOf("Table", "Tree", "List", "SplitPane")
        val INDICATOR_TYPES = setOf("Text", "SectionHeader", "Tag", "StatusDot", "CountBadge", "Banner", "EmptyState", "ProgressIndicator")
        val INPUT_TYPES = setOf("Button", "IconButton", "TextField", "Checkbox", "Switch", "Dropdown", "SegmentedButtons")
        val LocalExpandingComponentNames = compositionLocalOf<Set<String>> { emptySet() }
    }
}

/** One choice of a Dropdown or SegmentedButtons. */
internal data class Option(val label: String, val value: JsonElement)

/**
 * A component's props as they resolve in its scope.
 *
 * @property rootModifier The modifier for the component's root: the whole space for a component that fills it.
 */
private class NodeProps(val node: JsonObject, val scope: EvaluationScope, val at: String, val rootModifier: Modifier) {
    fun resolve(name: String): ResolvedValue = scope.resolve(node[name])

    fun text(name: String): String? = (resolve(name) as? ResolvedValue.Found)?.value?.takeUnless { it is JsonNull }?.toDisplayText()

    fun number(name: String): Double? = ((resolve(name) as? ResolvedValue.Found)?.value as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.doubleOrNull

    fun choice(name: String): String? = (node[name] as? JsonPrimitive)?.contentOrNull

    fun isTrue(name: String, default: Boolean): Boolean = if (name !in node) default else resolve(name).isTruthyValue()

    fun tone(name: String, default: JwTone): JwTone {
        val text = text(name) ?: return default
        return JwTone.entries.firstOrNull { it.name.equals(text, ignoreCase = true) } ?: run {
            scope.runtime.reportProblem("$at/$name", "'$text' is not a tone; use one of ${TONE_NAMES.joinToString()}")
            default
        }
    }

    /** The options of a Dropdown or SegmentedButtons: strings, or objects with label and value. */
    fun options(): List<Option> = ((resolve("options") as? ResolvedValue.Found)?.value as? JsonArray).orEmpty().map { option ->
        val optionObject = option as? JsonObject
        val value = optionObject?.get("value") ?: option
        Option(label = (optionObject?.get("label") ?: value).toDisplayText(), value = value)
    }

    /** Writes [value] to the local value the `value` prop names, then runs `onChange`. */
    fun writeLocalAndRunOnChange(value: JsonElement) {
        val path = (node["value"]?.toPropValue() as? PropValue.Bound)?.path?.takeIf { it.root == PathRoot.LOCAL } ?: return
        scope.locals[path.name.orEmpty()] = value
        node["onChange"]?.let { scope.runtime.runAction(it, scope) }
    }

    fun runAction(name: String) {
        node[name]?.let { scope.runtime.runAction(it, scope) }
    }
}

private fun ResolvedValue.foundValue(): JsonElement? = (this as? ResolvedValue.Found)?.value

private fun ResolvedValue.isTruthyValue(): Boolean = (this as? ResolvedValue.Found)?.value.isTruthy()

private fun gapOf(name: String?, default: Dp): Dp = when (name) {
    "none" -> 0.dp
    "small" -> JwSpacing.small
    "medium" -> JwSpacing.medium
    "large" -> JwSpacing.large
    else -> default
}
