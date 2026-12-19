package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import com.kitakkun.jetwhale.host.ui.JwTheme
import com.kitakkun.jetwhale.host.ui.JwTooltipDefaults
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ComponentRendererTest {
    private val client = FakeTopicClient(
        shopCatalog,
        replies = mapOf(
            "users/list" to TopicReply(json("""{"items": [{"id": "u1", "name": "Ada"}, {"id": "u2", "name": "Alan"}]}"""), error = null),
            "user/resetPassword" to TopicReply(JsonObject(emptyMap()), error = null),
        ),
    )

    @Test
    fun `a table shows the reply's rows, filters them as the user types, and a row click sets a local value`() = runComposeUiTest {
        val runtime = show(usersView, components = emptyMap())

        onNodeWithText("Alan").assertExists()
        onNode(hasSetTextAction()).performTextInput("ad")
        waitForIdle()
        onNodeWithText("Alan").assertDoesNotExist()

        onNodeWithText("Reset password").assertDoesNotExist()
        onNode(hasText("Ada") and hasClickAction()).performClick()
        waitForIdle()

        assertEquals(json("""{"id": "u1", "name": "Ada"}"""), runtime.localValues["selected"])
        onNodeWithText("Reset password").assertExists()
    }

    @Test
    fun `a destructive request waits for the user's confirmation, then goes out with its payload resolved`() = runComposeUiTest {
        val runtime = show(usersView, components = emptyMap())
        onNode(hasText("Ada") and hasClickAction()).performClick()
        waitForIdle()

        onNodeWithText("Reset password").performClick()
        waitForIdle()
        assertEquals("user/resetPassword", runtime.confirmation?.topic)
        assertEquals(listOf("users/list"), client.requests.map { it.first })

        runtime.answerConfirmation(send = true)
        waitForIdle()

        assertEquals(Triple("user/resetPassword", json("""{"userId": "u1"}""") as JsonElement, true), client.requests.last())
    }

    @Test
    fun `a path that resolves to nothing shows in place and is reported, while its neighbors draw`() = runComposeUiTest {
        val runtime = show(
            json(
                """
                {"id": "v", "local": {"user": {"name": "Ada"}},
                 "root": {"type": "Column", "children": [
                   {"type": "Text", "text": "${'$'}local.user.nmae"},
                   {"type": "Text", "text": "${'$'}local.user.name"}
                 ]}}
                """,
            ),
            components = emptyMap(),
        )

        onNodeWithText("Ada").assertExists()
        onNodeWithText("text: '\$local.user.nmae' resolves to nothing").assertExists()
        assertEquals(listOf(CheckProblem("/root/children/0/text", "text: '\$local.user.nmae' resolves to nothing")), runtime.problems.toList())
    }

    @Test
    fun `a component's action parameter runs the action its user wrote, in the user's scope`() = runComposeUiTest {
        val confirmComponent = json(
            """
            {"component": "Confirm", "params": {"label": {"type": "string"}, "onYes": {"type": "action"}}, "local": {"asked": false},
             "root": {"type": "Column", "children": [
               {"type": "Button", "label": "${'$'}params.label", "onClick": [{"set": "asked", "value": true}, "${'$'}params.onYes"]},
               {"type": "Text", "text": "asked", "visible": "${'$'}local.asked"}
             ]}}
            """,
        )
        val runtime = show(
            json("""{"id": "v", "local": {"done": false}, "root": {"type": "Confirm", "label": "Finish", "onYes": {"set": "done", "value": true}}}"""),
            components = mapOf("Confirm" to confirmComponent),
        )

        onNodeWithText("Finish").performClick()
        waitForIdle()

        assertEquals(JsonPrimitive(true), runtime.localValues["done"])
        onNodeWithText("asked").assertExists()
    }

    @Test
    fun `a component whose root is itself shows a problem instead of drawing itself without end`() = runComposeUiTest {
        val runtime = show(
            json("""{"id": "v", "root": {"type": "Loop"}}"""),
            components = mapOf("Loop" to json("""{"component": "Loop", "root": {"type": "Loop"}}""")),
        )

        onNodeWithText("'Loop' contains itself").assertExists()
        assertEquals(listOf(CheckProblem("/root → Loop/root/type", "'Loop' contains itself")), runtime.problems.toList())
    }

    @Test
    fun `a list's per-item text and a button's action parameter are not reported as missing`() = runComposeUiTest {
        val confirmComponent = json(
            """
            {"component": "Confirm", "params": {"onYes": {"type": "action"}},
             "root": {"type": "Button", "label": "Yes", "onClick": "${'$'}params.onYes"}}
            """,
        )
        val runtime = show(
            json(
                """
                {"id": "v", "local": {"users": [{"name": "Ada"}], "done": false},
                 "root": {"type": "Column", "children": [
                   {"type": "List", "items": "${'$'}local.users", "text": "${'$'}.name"},
                   {"type": "Confirm", "onYes": {"set": "done", "value": true}}
                 ]}}
                """,
            ),
            components = mapOf("Confirm" to confirmComponent),
        )

        onNodeWithText("Ada").assertExists()
        onNodeWithText("Yes").assertExists()
        assertEquals(emptyList(), runtime.problems.toList())
    }

    @Test
    fun `a hidden component reports nothing about the values it would show`() = runComposeUiTest {
        val runtime = show(
            json(
                """
                {"id": "v", "local": {"selected": null},
                 "root": {"type": "Column", "children": [
                   {"type": "Text", "text": "Shown"},
                   {"type": "Text", "text": "${'$'}local.selected.name", "visible": "${'$'}local.selected"}
                 ]}}
                """,
            ),
            components = emptyMap(),
        )

        onNodeWithText("Shown").assertExists()
        assertEquals(emptyList(), runtime.problems.toList())
    }

    @Test
    fun `a code block longer than its space scrolls vertically to its last line`() = runComposeUiTest {
        val lines = (1..200).joinToString(prefix = "[", postfix = "]") { "\"line $it\"" }
        show(
            json(
                """
                {"id": "v", "local": {"lines": $lines},
                 "root": {"type": "Column", "children": [
                   {"type": "Text", "text": "Header"},
                   {"type": "CodeBlock", "value": "${'$'}local.lines", "wrap": true}
                 ]}}
                """,
            ),
            components = emptyMap(),
        )

        val verticalRange = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(verticalRange.maxValue() > 0f, "the code block's content is taller than its space, so it scrolls")
    }

    @Test
    fun `a table's filter searches the row fields a local value names`() = runComposeUiTest {
        show(
            json(
                """
                {"id": "v", "local": {"rows": [{"name": "Ada"}, {"name": "Alan"}], "fields": ["name"], "query": "ad"},
                 "root": {"type": "Table", "rows": "${'$'}local.rows", "filter": {"text": "${'$'}local.query", "columns": "${'$'}local.fields"},
                          "columns": [{"title": "Name", "value": "${'$'}.name"}]}}
                """,
            ),
            components = emptyMap(),
        )

        onNodeWithText("Ada").assertExists()
        onNodeWithText("Alan").assertDoesNotExist()
    }

    @Test
    fun `a column width that is not above 0 is reported, and the column takes one share of the width`() = runComposeUiTest {
        val runtime = show(
            json(
                """
                {"id": "v", "local": {"rows": [{"name": "Ada"}]},
                 "root": {"type": "Table", "rows": "${'$'}local.rows", "columns": [{"title": "Name", "value": "${'$'}.name", "width": 0}]}}
                """,
            ),
            components = emptyMap(),
        )

        onNodeWithText("Ada").assertExists()
        assertEquals(listOf(CheckProblem("/root/columns/0/width", "width is 0, expected a number above 0")), runtime.problems.toList())
    }

    @Test
    fun `a component replaced with a new local shows that local's initial value in an open view`() = runComposeUiTest {
        val components = mutableStateOf(mapOf("Search" to json("""{"component": "Search", "root": {"type": "Text", "text": "no field yet"}}""")))
        val runtime = show(json("""{"id": "v", "root": {"type": "Search"}}"""), components)
        onNodeWithText("no field yet").assertExists()

        components.value = mapOf("Search" to json("""{"component": "Search", "local": {"query": "initial"}, "root": {"type": "TextField", "value": "${'$'}local.query"}}"""))
        waitForIdle()

        onNodeWithText("initial").assertExists()
        assertEquals(emptyList(), runtime.problems.toList())
    }

    @Test
    fun `a component replaced with fewer tabs than the one selected shows its first tab`() = runComposeUiTest {
        val twoTabComponentJson = """{"component": "Sections", "root": {"type": "Tabs", "tabs": [{"title": "One", "content": {"type": "Text", "text": "first"}}, {"title": "Two", "content": {"type": "Text", "text": "second"}}]}}"""
        val components = mutableStateOf(mapOf("Sections" to json(twoTabComponentJson)))
        show(json("""{"id": "v", "root": {"type": "Sections"}}"""), components)
        onNodeWithText("Two").performClick()
        onNodeWithText("second").assertExists()

        components.value = mapOf("Sections" to json("""{"component": "Sections", "root": {"type": "Tabs", "tabs": [{"title": "Only", "content": {"type": "Text", "text": "only"}}]}}"""))
        waitForIdle()

        onNodeWithText("only").assertExists()
    }

    @Test
    fun `a hint shows while nothing is selected, and a button is enabled only while the selected row's status equals a literal`() = runComposeUiTest {
        val runtime = show(
            json(
                """
                {"id": "v", "local": {"orders": [{"id": "A-1", "status": "PLACED"}, {"id": "A-2", "status": "SHIPPED"}], "selected": null},
                 "root": {"type": "Column", "children": [
                   {"type": "Table", "rows": "${'$'}local.orders", "columns": [{"title": "Id", "value": "${'$'}.id"}], "onSelect": {"set": "selected", "value": "${'$'}."}},
                   {"type": "Text", "text": "Pick an order", "visible": {"not": "${'$'}local.selected"}},
                   {"type": "Button", "label": "Cancel order", "enabled": {"equals": ["${'$'}local.selected.status", "PLACED"]}, "onClick": {"set": "selected", "value": null}},
                   {"type": "Button", "label": "Copy id", "enabled": "${'$'}local.selected.id", "onClick": {"set": "selected", "value": null}}
                 ]}}
                """,
            ),
            components = emptyMap(),
        )
        onNodeWithText("Pick an order").assertExists()
        onNodeWithText("Cancel order").assertIsNotEnabled()
        onNodeWithText("Copy id").assertIsNotEnabled()

        onNode(hasText("A-1") and hasClickAction()).performClick()
        waitForIdle()
        onNodeWithText("Pick an order").assertDoesNotExist()
        onNodeWithText("Cancel order").assertIsEnabled()

        onNode(hasText("A-2") and hasClickAction()).performClick()
        waitForIdle()
        onNodeWithText("Cancel order").assertIsNotEnabled()
        assertEquals(emptyList(), runtime.problems.toList())
    }

    @Test
    fun `a toolbar's title stays whole beside controls that would take every width they get`() = runComposeUiTest {
        val controls = listOf(
            """{"type": "Dropdown", "value": "${'$'}local.level", "options": ["debug", "info"]}""",
            """{"type": "TextField", "value": "${'$'}local.query"}""",
            """{"type": "Row", "children": [{"type": "TextField", "value": "${'$'}local.query"}, {"type": "Button", "label": "Go", "onClick": {"set": "query", "value": ""}}]}""",
            """{"type": "Banner", "text": "Note"}""",
            """{"type": "Column", "children": [{"type": "Text", "text": "Stacked"}]}""",
            """{"type": "Toolbar", "children": [{"type": "Table", "rows": [{"id": "1"}], "columns": [{"title": "Id", "value": "${'$'}.id"}]}]}""",
            """{"type": "Toolbar", "children": [{"type": "SplitPane", "first": {"type": "Text", "text": "Left"}, "second": {"type": "Text", "text": "Right"}}]}""",
        )
        val toolbars = controls.mapIndexed { index, control -> """{"type": "Toolbar", "title": "Title $index", "children": [$control]}""" }
        show(json("""{"id": "v", "local": {"level": "info", "query": ""}, "root": {"type": "Column", "children": [${toolbars.joinToString()}]}}"""), components = emptyMap())

        controls.indices.forEach { index -> assertFalse(onNodeWithText("Title $index").isTextCut(), "the title beside ${controls[index]} is cut") }
        val dropdownWidth = onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)).getUnclippedBoundsInRoot().width
        assertTrue(dropdownWidth < 200.dp, "the dropdown is $dropdownWidth wide")
    }

    @Test
    fun `a control in a row that would take every width it gets leaves room for the ones after it`() = runComposeUiTest {
        show(
            json(
                """
                {"id": "v", "local": {"level": "info"},
                 "root": {"type": "Row", "children": [
                   {"type": "Dropdown", "value": "${'$'}local.level", "options": ["debug", "info"]},
                   {"type": "Button", "label": "Apply", "onClick": {"set": "level", "value": "info"}}
                 ]}}
                """,
            ),
            components = emptyMap(),
        )

        assertFalse(onNodeWithText("Apply").isTextCut())
    }

    @Test
    fun `a cell cut short shows its whole value in a tooltip on hover, and a cell that fits shows none`() = runComposeUiTest {
        val longId = "A-1040-0001-XYZ"
        show(
            json(
                """
                {"id": "v", "local": {"rows": [{"id": "$longId", "n": "7"}]},
                 "root": {"type": "Table", "rows": "${'$'}local.rows", "columns": [{"title": "Id", "value": "${'$'}.id", "width": 0.05}, {"title": "N", "value": "${'$'}.n"}]}}
                """,
            ),
            components = emptyMap(),
        )
        assertTrue(onNodeWithText(longId).isTextCut())

        onNodeWithText(longId).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(JwTooltipDefaults.SHOW_DELAY_MILLIS * 2)
        assertEquals(2, onAllNodesWithText(longId).fetchSemanticsNodes().size)

        onNodeWithText("7").performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(JwTooltipDefaults.SHOW_DELAY_MILLIS * 2)
        assertEquals(1, onAllNodesWithText(longId).fetchSemanticsNodes().size)
        assertEquals(1, onAllNodesWithText("7").fetchSemanticsNodes().size)
    }

    @Test
    fun `a json cell shows its value on one line, and its tooltip shows all of it`() = runComposeUiTest {
        val compactJson = """{"sku":"A-1040","qty":2,"tags":["gift","express"]}"""
        show(
            json(
                """
                {"id": "v", "local": {"rows": [{"item": $compactJson}]},
                 "root": {"type": "Table", "rows": "${'$'}local.rows", "columns": [{"title": "Item", "value": "${'$'}.item", "format": "json", "width": 0.05}, {"title": "Note", "value": "fits"}]}}
                """,
            ),
            components = emptyMap(),
        )
        assertTrue(onNodeWithText(compactJson).isTextCut())

        onNodeWithText(compactJson).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(JwTooltipDefaults.SHOW_DELAY_MILLIS * 2)

        assertEquals(2, onAllNodesWithText(compactJson).fetchSemanticsNodes().size)
    }

    @Test
    fun `a cell of text with line breaks shows all of its lines on one line, and so does its tooltip`() = runComposeUiTest {
        show(
            json(
                """
                {"id": "v", "local": {"rows": [{"note": "first line\nsecond line\r\nthird line"}]},
                 "root": {"type": "Table", "rows": "${'$'}local.rows", "columns": [{"title": "Note", "value": "${'$'}.note", "width": 0.05}, {"title": "Other", "value": "fits"}]}}
                """,
            ),
            components = emptyMap(),
        )
        val oneLine = "first line second line third line"
        assertTrue(onNodeWithText(oneLine).isTextCut())

        onNodeWithText(oneLine).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(JwTooltipDefaults.SHOW_DELAY_MILLIS * 2)

        assertEquals(2, onAllNodesWithText(oneLine).fetchSemanticsNodes().size)
    }

    private fun SemanticsNodeInteraction.isTextCut(): Boolean {
        val layouts = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single().hasVisualOverflow
    }

    private fun ComposeUiTest.show(view: JsonObject, components: Map<String, JsonObject>): ViewRuntime = show(view, mutableStateOf(components))

    private fun ComposeUiTest.show(view: JsonObject, components: State<Map<String, JsonObject>>): ViewRuntime {
        lateinit var runtime: ViewRuntime
        setContent {
            val scope = rememberCoroutineScope()
            runtime = remember {
                val store = DefinitionStore(InMemoryPluginStorage(), namespace = "com.example.shop", clock = FixedClock(0))
                ViewRuntime("v", view, client, KeptTopics(maxPayloadChars = 1_000, maxTopics = 10, maxTotalChars = 10_000), store, scope) { shopCatalog }.also(ViewRuntime::start)
            }
            JwTheme(darkTheme = false) {
                Box(Modifier.size(800.dp, 600.dp)) {
                    if (runtime.started) ComponentRenderer(components.value, ValueFormatter(ZoneOffset.UTC)).Node(view["root"], runtime.rootScope, "/root", Modifier.size(800.dp, 600.dp))
                }
            }
        }
        waitForIdle()
        return runtime
    }

    private val usersView = json(
        """
        {"id": "users", "data": {"users": {"request": "users/list"}}, "local": {"selected": null, "query": ""},
         "root": {"type": "Column", "children": [
           {"type": "TextField", "value": "${'$'}local.query"},
           {"type": "Table", "rows": "${'$'}data.users.items", "filter": {"text": "${'$'}local.query", "columns": ["name"]},
            "columns": [{"title": "Name", "value": "${'$'}.name"}], "onSelect": {"set": "selected", "value": "${'$'}."}},
           {"type": "Row", "visible": "${'$'}local.selected", "children": [
             {"type": "Text", "text": "Selected: "},
             {"type": "Text", "text": "${'$'}local.selected.name"},
             {"type": "Button", "label": "Reset password", "onClick": {"send": "user/resetPassword", "payload": {"userId": "${'$'}local.selected.id"}}}
           ]}
         ]}}
        """,
    )
}
