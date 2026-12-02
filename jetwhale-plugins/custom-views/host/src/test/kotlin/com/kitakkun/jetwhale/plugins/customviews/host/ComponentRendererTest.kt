package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.host.ui.JwTheme
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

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

    private fun ComposeUiTest.show(view: JsonObject, components: Map<String, JsonObject>): ViewRuntime {
        lateinit var runtime: ViewRuntime
        setContent {
            val scope = rememberCoroutineScope()
            runtime = remember {
                val store = DefinitionStore(InMemoryPluginStorage(), namespace = "com.example.shop", clock = FixedClock(0))
                ViewRuntime("v", view, client, KeptTopics(maxPayloadChars = 1_000, maxTopics = 10, maxTotalChars = 10_000), store, scope) { shopCatalog }.also(ViewRuntime::start)
            }
            JwTheme(darkTheme = false) {
                Box(Modifier.size(800.dp, 600.dp)) {
                    if (runtime.started) ComponentRenderer(components, ValueFormatter(ZoneOffset.UTC)).Node(view["root"], runtime.rootScope, "/root", Modifier.size(800.dp, 600.dp))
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
