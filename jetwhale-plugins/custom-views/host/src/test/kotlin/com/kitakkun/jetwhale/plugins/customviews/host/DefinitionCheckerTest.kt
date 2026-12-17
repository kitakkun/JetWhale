package com.kitakkun.jetwhale.plugins.customviews.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DefinitionCheckerTest {
    private val checker = DefinitionChecker(shopCatalog, jsonComponents = emptyMap(), undeclaredTopics = setOf("debug/tick"))

    @Test
    fun `a view that uses only declared data, locals and topics has no problems`() {
        val result = checker.checkView(usersView)

        assertEquals(emptyList(), result.errors)
        assertEquals(emptyList(), result.warnings)
    }

    @Test
    fun `every problem is reported, each at the JSON Pointer of what is wrong`() {
        val result = checker.checkView(
            json(
                """
                {"id": "users", "data": {"users": {"request": "users/lst"}}, "local": {"query": ""},
                 "root": {"type": "Colum", "children": []},
                 "extra": true}
                """,
            ),
        )

        assertEquals(
            listOf(
                CheckProblem("/extra", "'extra' is not a field; expected one of id, title, data, local, root"),
                CheckProblem("/data/users/request", "'users/lst' is not a request the app answers; did you mean 'users/list'?"),
                CheckProblem("/root/type", "'Colum' is not a component; did you mean 'Column'?"),
            ),
            result.errors,
        )
    }

    @Test
    fun `a request data source's payload reads only local values`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "data": {"users": {"request": "users/list"}, "filtered": {"request": "users/list", "payload": {"after": "${'$'}data.users.items"}}},
                 "root": {"type": "Text", "text": "hi"}}
                """,
            ),
        )

        assertEquals(listOf(CheckProblem("/data/filtered/payload/after", "'${'$'}data.users.items': a data source's payload reads only ${'$'}local")), result.errors)
    }

    @Test
    fun `paths to data, locals and the current item must be declared and in place`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "data": {"users": {"request": "users/list"}}, "local": {"query": ""},
                 "root": {"type": "Column", "children": [
                   {"type": "Text", "text": "${'$'}data.user.items"},
                   {"type": "Text", "text": "${'$'}local.qeury"},
                   {"type": "Text", "text": "${'$'}.name"},
                   {"type": "Text", "text": "${'$'}params.user"}
                 ]}}
                """,
            ),
        )

        assertEquals(
            listOf("/root/children/0/text", "/root/children/1/text", "/root/children/2/text", "/root/children/3/text"),
            result.errors.map(CheckProblem::at),
        )
        assertTrue(result.errors[0].message.endsWith("'user' is not declared; declared data: users"), result.errors[0].message)
        assertTrue(result.errors[2].message.contains("used only in the per-item props"), result.errors[2].message)
    }

    @Test
    fun `a path into a reply with a schema must name fields the schema has, down to the row`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "data": {"users": {"request": "users/list"}},
                 "root": {"type": "Table", "rows": "${'$'}data.users.itemz",
                          "columns": [{"title": "Name", "value": "${'$'}.name"}]}}
                """,
            ),
        )
        val rowResult = checker.checkView(
            json(
                """
                {"id": "v", "data": {"users": {"request": "users/list"}},
                 "root": {"type": "Table", "rows": "${'$'}data.users.items",
                          "columns": [{"title": "Name", "value": "${'$'}.nmae"}]}}
                """,
            ),
        )

        assertEquals(listOf(CheckProblem("/root/rows", "'\$data.users.itemz': there is no field 'itemz'; did you mean 'items'?")), result.errors)
        assertEquals(listOf(CheckProblem("/root/columns/0/value", "'\$.nmae': there is no field 'nmae'; did you mean 'name'?")), rowResult.errors)
    }

    @Test
    fun `a send must name a request or an event the app receives, with a payload that fits`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "local": {"id": "u1"},
                 "root": {"type": "Column", "children": [
                   {"type": "Button", "label": "a", "onClick": {"send": "users/changed"}},
                   {"type": "Button", "label": "b", "onClick": {"send": "user/resetPassword", "payload": {"user": "${'$'}local.id"}}},
                   {"type": "Button", "label": "c", "onClick": {"send": "log/setLevel", "replyInto": "id"}},
                   {"type": "Button", "label": "d", "onClick": [{"set": "nothing", "value": 1}]}
                 ]}}
                """,
            ),
        )

        assertEquals(
            listOf(
                "/root/children/0/onClick/send",
                "/root/children/1/onClick/payload/user",
                "/root/children/1/onClick/payload",
                "/root/children/2/onClick/replyInto",
                "/root/children/3/onClick/0/set",
            ),
            result.errors.map(CheckProblem::at),
        )
    }

    @Test
    fun `an omitted payload is checked as the empty object that is sent`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "data": {"reset": {"request": "user/resetPassword"}},
                 "root": {"type": "Button", "label": "Reset", "onClick": {"send": "user/resetPassword"}}}
                """,
            ),
        )

        assertEquals(
            listOf("/data/reset/payload", "/root/onClick/payload"),
            result.errors.filter { it.message == "the payload needs 'userId'" }.map(CheckProblem::at),
        )
    }

    @Test
    fun `a destructive request is not a data source but an action the user confirms`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "data": {"reset": {"request": "user/resetPassword", "payload": {"userId": "u1"}}},
                 "root": {"type": "Divider"}}
                """,
            ),
        )

        assertEquals(
            listOf(CheckProblem("/data/reset/request", "'user/resetPassword' is destructive, so it is not a data source; a view sends it from an action ({\"send\": \"user/resetPassword\"}), where the user confirms it")),
            result.errors,
        )
    }

    @Test
    fun `a text field runs an action when its value changes`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "local": {"query": "", "edited": false},
                 "root": {"type": "TextField", "value": "${'$'}local.query", "onChange": {"set": "edited", "value": true}}}
                """,
            ),
        )

        assertEquals(emptyList(), result.errors)
    }

    @Test
    fun `an undeclared event and a component from a plugin this host lacks are warnings, not errors`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "data": {"ticks": {"event": "debug/tick", "keep": 10}},
                 "root": {"type": "com.example.charts/LineChart", "points": "${'$'}data.ticks"}}
                """,
            ),
        )

        assertEquals(emptyList(), result.errors)
        assertEquals(listOf("/data/ticks/event", "/root/type"), result.warnings.map(CheckProblem::at))
    }

    @Test
    fun `an input writes only to a declared local value`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "local": {"query": ""},
                 "root": {"type": "Column", "children": [
                   {"type": "TextField", "value": "${'$'}local.query.text"},
                   {"type": "TextField", "value": "query"}
                 ]}}
                """,
            ),
        )

        assertEquals(listOf("/root/children/0/value", "/root/children/1/value"), result.errors.map(CheckProblem::at))
    }

    @Test
    fun `a component sees only its parameters and locals, and an action parameter fires as an action`() {
        val card = json(
            """
            {"component": "UserCard", "params": {"user": {"type": "object"}, "onReset": {"type": "action"}}, "local": {"open": false},
             "root": {"type": "Panel", "children": [
               {"type": "Text", "text": "${'$'}params.user.name"},
               {"type": "Button", "label": "Reset", "onClick": "${'$'}params.onReset"},
               {"type": "Button", "label": "Toggle", "onClick": {"set": "open", "value": true}},
               {"type": "Text", "text": "${'$'}data.users"},
               {"type": "Button", "label": "Bad", "onClick": "${'$'}params.user"}
             ]}}
            """,
        )

        val result = DefinitionChecker(shopCatalog, mapOf("UserCard" to card), emptySet()).checkComponent(card)

        assertEquals(listOf("/root/children/3/text", "/root/children/4/onClick"), result.errors.map(CheckProblem::at))
    }

    @Test
    fun `a component that reaches itself through others is rejected, naming the cycle`() {
        val a = json("""{"component": "A", "root": {"type": "B"}}""")
        val b = json("""{"component": "B", "root": {"type": "Column", "children": [{"type": "A"}]}}""")

        val result = DefinitionChecker(shopCatalog, mapOf("A" to a, "B" to b), emptySet()).checkComponent(a)

        assertTrue(result.errors.any { it.message == "'A' uses itself through A → B → A" }, result.errors.toString())
    }

    @Test
    fun `visible and enabled take not and equals conditions, nested, and the paths in them are checked like any other`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "data": {"users": {"request": "users/list"}}, "local": {"selected": null},
                 "root": {"type": "Column", "children": [
                   {"type": "Text", "text": "Pick a user", "visible": {"not": "${'$'}local.selected"}},
                   {"type": "Button", "label": "a", "onClick": {"set": "selected", "value": null}, "enabled": {"not": {"equals": ["${'$'}local.selected.name", "Ada"]}}},
                   {"type": "Button", "label": "b", "onClick": {"set": "selected", "value": null}, "enabled": {"equals": ["${'$'}data.users.items", [{"id": "u1", "name": "Ada"}]]}},
                   {"type": "Text", "text": "c", "visible": {"not": "${'$'}local.selcted"}},
                   {"type": "Text", "text": "d", "visible": {"not": {"equals": [1, "${'$'}data.users.itemz"]}}}
                 ]}}
                """,
            ),
        )

        assertEquals(
            listOf(
                CheckProblem("/root/children/3/visible/not", "'\$local.selcted': 'selcted' is not declared; declared local values: selected"),
                CheckProblem("/root/children/4/visible/not/equals/1", "'\$data.users.itemz': there is no field 'itemz'; did you mean 'items'?"),
            ),
            result.errors,
        )
    }

    @Test
    fun `a condition is a path, a boolean, not or equals of two values, and only visible and enabled take one`() {
        val result = checker.checkView(
            json(
                """
                {"id": "v", "local": {"a": true, "b": false},
                 "root": {"type": "Column", "children": [
                   {"type": "Text", "text": "a", "visible": {"and": ["${'$'}local.a", "${'$'}local.b"]}},
                   {"type": "Text", "text": "b", "visible": {"not": "${'$'}local.a", "equals": ["${'$'}local.a", true]}},
                   {"type": "Text", "text": "c", "visible": {"equals": ["${'$'}local.a"]}},
                   {"type": "Text", "text": "d", "visible": {"not": "yes"}},
                   {"type": "Text", "text": {"not": "${'$'}local.a"}}
                 ]}}
                """,
            ),
        )

        assertEquals(
            listOf(
                "/root/children/0/visible/and",
                "/root/children/1/visible",
                "/root/children/2/visible/equals",
                "/root/children/3/visible/not",
                "/root/children/4/text",
            ),
            result.errors.map(CheckProblem::at),
        )
    }

    @Test
    fun `a misspelled condition operator is reported at its key with the operator it is closest to`() {
        val result = checker.checkView(json("""{"id": "v", "local": {"a": true}, "root": {"type": "Text", "text": "a", "visible": {"equal": ["${'$'}local.a", true]}}}"""))

        assertEquals(listOf(CheckProblem("/root/visible/equal", "'equal' is not a condition operator; did you mean 'equals'?")), result.errors)
    }

    @Test
    fun `a component cannot take the name of a built-in`() {
        val result = checker.checkComponent(json("""{"component": "Table", "root": {"type": "Divider"}}"""))

        assertEquals(listOf(CheckProblem("/component", "'Table' is a built-in component; choose another name")), result.errors)
    }

    private val usersView = json(
        """
        {"id": "users", "title": "Users",
         "data": {"users": {"request": "users/list", "refreshOn": ["users/changed"]}, "changes": {"event": "users/changed", "keep": 20}},
         "local": {"selected": null, "query": ""},
         "root": {"type": "SplitPane",
           "first": {"type": "Column", "children": [
             {"type": "TextField", "label": "Filter", "value": "${'$'}local.query"},
             {"type": "Table", "rows": "${'$'}data.users.items", "filter": {"text": "${'$'}local.query", "columns": ["name"]},
              "columns": [{"title": "Name", "value": "${'$'}.name"}, {"title": "Id", "value": "${'$'}.id", "width": 0.5}],
              "selected": "${'$'}local.selected", "onSelect": {"set": "selected", "value": "${'$'}."}}
           ]},
           "second": {"type": "Column", "visible": "${'$'}local.selected", "children": [
             {"type": "KeyValueList", "entries": "${'$'}local.selected"},
             {"type": "Button", "label": "Reset password", "onClick": {"send": "user/resetPassword", "payload": {"userId": "${'$'}local.selected.id"}}}
           ]}}}
        """,
    )
}
