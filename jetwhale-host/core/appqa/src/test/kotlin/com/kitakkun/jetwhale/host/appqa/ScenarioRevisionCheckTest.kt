package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScenarioRevisionCheckTest {
    private val original = """
        {"items": [{"id": "a", "source": [{"spec": "s#1"}], "given": ["home"],
          "steps": [{"do": {"node": {"text": "Go"}, "action": "Click"}, "expect": [{"node": {"testTag": "done"}}]}]}]}
    """.trimIndent()

    private val originalWithUntil = """
        {"items": [{"id": "a", "source": [{"spec": "s#1"}], "given": ["home"],
          "steps": [{"do": {"node": {"text": "Go"}, "action": "Click"}, "until": {"node": {"testTag": "status"}, "has": {"text": "Ready"}},
                     "expect": [{"node": {"testTag": "done"}}]}]}]}
    """.trimIndent()

    private val check = ScenarioRevisionCheck()

    @Test
    fun `changing a selector, a wait and inserting a navigation step is allowed`() {
        val revised = """
            {"items": [{"id": "a", "source": [{"spec": "s#1"}], "given": ["home"],
              "steps": [{"do": {"node": {"testTag": "list"}, "action": "ScrollToIndex", "index": 3}},
                        {"do": {"node": {"testTag": "go"}, "action": "Click"}, "timeoutMillis": 9000, "expect": [{"node": {"testTag": "done"}}]}]}]}
        """.trimIndent()

        assertEquals(emptyList(), check.problemsOf(Json.parseToJsonElement(original), Json.parseToJsonElement(revised)))
    }

    @Test
    fun `an item whose selector alone the revision changed is among the changed items, and an item it left as it was is not`() {
        val twoItems = """
            {"items": [{"id": "a", "source": [{"spec": "s#1"}], "steps": [{"do": {"node": {"text": "Go"}, "action": "Click"}, "expect": [{"node": {"testTag": "done"}}]}]},
                       {"id": "b", "source": [{"spec": "s#2"}], "steps": [{"expect": [{"node": {"testTag": "b"}}]}]}]}
        """.trimIndent()
        val revised = twoItems.replace("{\"text\": \"Go\"}", "{\"testTag\": \"go\"}")

        assertEquals(listOf("a"), check.changedItemIds(Json.parseToJsonElement(twoItems), Json.parseToJsonElement(revised)))
    }

    @Test
    fun `changing the device an actor binds to is rejected`() {
        val withActor = original.replace("{\"items\":", "{\"actors\": {\"app\": {\"deviceName\": \"Pixel 7\"}}, \"items\":")
        val revised = withActor.replace("Pixel 7", "Pixel 9")

        assertEquals(listOf("/actors"), check.problemsOf(Json.parseToJsonElement(withActor), Json.parseToJsonElement(revised)).map(DocumentProblem::at))
    }

    @Test
    fun `removing an action, or changing what it does, is rejected`() {
        val withoutTheClick = original.replace("{\"do\": {\"node\": {\"text\": \"Go\"}, \"action\": \"Click\"}, \"expect\"", "{\"expect\"")
        val longClickInstead = original.replace("\"action\": \"Click\"", "\"action\": \"LongClick\"")

        for (revised in listOf(withoutTheClick, longClickInstead)) {
            val problems = check.problemsOf(Json.parseToJsonElement(original), Json.parseToJsonElement(revised))

            assertTrue(problems.any { "an action ('do')" in it.message }, "$revised: $problems")
        }
    }

    @Test
    fun `changing a tap's node selector is allowed, and moving a tap at fixed coordinates is rejected`() {
        val tapOnNode = original.replace("{\"node\": {\"text\": \"Go\"}, \"action\": \"Click\"}", "{\"tap\": {\"node\": {\"text\": \"Go\"}}}")
        val tapWithChangedSelector = tapOnNode.replace("{\"tap\": {\"node\": {\"text\": \"Go\"}}}", "{\"tap\": {\"node\": {\"testTag\": \"go\"}}}")
        val tapAtPoint = original.replace("{\"node\": {\"text\": \"Go\"}, \"action\": \"Click\"}", "{\"tap\": {\"x\": 10, \"y\": 20}}")

        assertEquals(emptyList(), check.problemsOf(Json.parseToJsonElement(tapOnNode), Json.parseToJsonElement(tapWithChangedSelector)))
        assertTrue(check.problemsOf(Json.parseToJsonElement(tapAtPoint), Json.parseToJsonElement(tapAtPoint.replace("\"y\": 20", "\"y\": 40"))).any { "an action ('do')" in it.message })
    }

    @Test
    fun `moving an expect ahead of the action it followed is rejected`() {
        val expectThenClick = """
            {"items": [{"id": "a", "source": [{"spec": "s#1"}], "given": ["home"],
              "steps": [{"expect": [{"node": {"testTag": "done"}}]}, {"do": {"node": {"text": "Go"}, "action": "Click"}}]}]}
        """.trimIndent()

        val problems = check.problemsOf(Json.parseToJsonElement(original), Json.parseToJsonElement(expectThenClick))

        assertEquals(listOf("a revision cannot move an 'expect' of item 'a' before or after a 'do' or 'until' it followed or preceded"), problems.map(DocumentProblem::message))
    }

    @Test
    fun `changing the selector of a node an expect looks at is allowed`() {
        val originalExpectingText = original.replace("{\"node\": {\"testTag\": \"done\"}}", "{\"node\": {\"testTag\": \"done\"}, \"has\": {\"text\": \"Done\"}, \"hold\": 500}")
        val revised = originalExpectingText.replace("\"testTag\": \"done\"", "\"testTag\": \"done-label\"")

        assertEquals(emptyList(), check.problemsOf(Json.parseToJsonElement(originalExpectingText), Json.parseToJsonElement(revised)))
    }

    @Test
    fun `changing what an expect expects of its node, or its kind of condition, is rejected`() {
        val expectingText = original.replace("{\"node\": {\"testTag\": \"done\"}}", "{\"node\": {\"testTag\": \"done\"}, \"has\": {\"text\": \"Done\"}}")
        val expectingRequest = original.replace("{\"node\": {\"testTag\": \"done\"}}", "{\"request\": {\"urlContains\": \"/done\"}}")

        for (revised in listOf(expectingText, expectingRequest)) {
            val problems = check.problemsOf(Json.parseToJsonElement(original), Json.parseToJsonElement(revised))

            assertEquals(listOf("/items/0/steps"), problems.map(DocumentProblem::at), revised)
        }
    }

    @Test
    fun `changing the selector of a node an expect expects absent is rejected`() {
        val originalExpectingAbsent = original.replace("{\"node\": {\"testTag\": \"done\"}}", "{\"node\": {\"testTag\": \"error\"}, \"absent\": true}")
        val revised = originalExpectingAbsent.replace("\"testTag\": \"error\"", "\"testTag\": \"no-such-node\"")

        val problems = check.problemsOf(Json.parseToJsonElement(originalExpectingAbsent), Json.parseToJsonElement(revised))

        assertEquals(listOf("/items/0/steps"), problems.map(DocumentProblem::at))
    }

    @Test
    fun `moving a step to another actor is rejected when its expectations follow the step`() {
        val originalWithTwoActors = original.replace("{\"items\"", "{\"actors\": {\"alice\": {}, \"bob\": {}}, \"items\"").replace("\"steps\": [{\"do\"", "\"steps\": [{\"on\": \"alice\", \"do\"")
        val revised = originalWithTwoActors.replace("\"on\": \"alice\"", "\"on\": \"bob\"")

        val problems = check.problemsOf(Json.parseToJsonElement(originalWithTwoActors), Json.parseToJsonElement(revised))

        assertTrue(problems.any { "an 'expect'" in it.message }, problems.toString())
    }

    @Test
    fun `moving a step to another actor is rejected when an op it expects calls a tool there`() {
        val originalWithOp = original.replace("{\"items\"", "{\"actors\": {\"alice\": {}, \"bob\": {}}, \"items\"")
            .replace("\"steps\": [{\"do\"", "\"steps\": [{\"on\": \"alice\", \"do\"")
            .replace("{\"node\": {\"testTag\": \"done\"}}", "{\"op\": \"itemCount\", \"path\": \"/count\", \"equals\": 1}")
        val revised = originalWithOp.replace("\"on\": \"alice\"", "\"on\": \"bob\"")

        val problems = check.problemsOf(Json.parseToJsonElement(originalWithOp), Json.parseToJsonElement(revised))

        assertTrue(problems.any { "an 'expect'" in it.message }, problems.toString())
    }

    @Test
    fun `moving a step to another actor is rejected when what its until waits for follows the step`() {
        val originalWithTwoActors = originalWithUntil.replace("{\"items\"", "{\"actors\": {\"alice\": {}, \"bob\": {}}, \"items\"")
            .replace("\"steps\": [{\"do\"", "\"steps\": [{\"on\": \"alice\", \"do\"")
            .replace("\"expect\": [{\"node\"", "\"expect\": [{\"on\": \"alice\", \"node\"")
        val revised = originalWithTwoActors.replace("\"on\": \"alice\", \"do\"", "\"on\": \"bob\", \"do\"")

        val problems = check.problemsOf(Json.parseToJsonElement(originalWithTwoActors), Json.parseToJsonElement(revised))

        assertTrue(problems.any { "what an 'until'" in it.message }, problems.toString())
    }

    @Test
    fun `naming the only actor a step already runs on is allowed, and renaming that actor is rejected`() {
        val originalWithOneActor = original.replace("{\"items\"", "{\"actors\": {\"alice\": {}}, \"items\"")
        val revisedNamingTheActor = originalWithOneActor.replace("\"steps\": [{\"do\"", "\"steps\": [{\"on\": \"alice\", \"do\"")
        val revisedRenamingTheActor = originalWithOneActor.replace("\"alice\"", "\"bob\"")

        assertEquals(emptyList(), check.problemsOf(Json.parseToJsonElement(originalWithOneActor), Json.parseToJsonElement(revisedNamingTheActor)))
        assertTrue(check.problemsOf(Json.parseToJsonElement(originalWithOneActor), Json.parseToJsonElement(revisedRenamingTheActor)).any { "an 'expect'" in it.message })
    }

    @Test
    fun `changing source or given is rejected`() {
        val revised = original.replace("s#1", "s#2").replace("\"home\"", "\"elsewhere\"")

        val problems = check.problemsOf(Json.parseToJsonElement(original), Json.parseToJsonElement(revised))

        assertEquals(setOf("/items/0/source", "/items/0/given"), problems.map(DocumentProblem::at).toSet())
    }

    @Test
    fun `adding a skip or a requirement, which keeps the item from running, is rejected`() {
        val revised = original.replace("\"given\": [\"home\"],", "\"given\": [\"home\"], \"requires\": [\"hardware:nfc\"], \"skip\": {\"reason\": \"time-dependent\", \"needs\": \"a clock\"},")

        val problems = check.problemsOf(Json.parseToJsonElement(original), Json.parseToJsonElement(revised))

        assertEquals(setOf("/items/0/requires", "/items/0/skip"), problems.map(DocumentProblem::at).toSet())
    }

    @Test
    fun `adding or removing an item is rejected`() {
        val revised = """{"items": [{"id": "b"}]}"""

        val messages = check.problemsOf(Json.parseToJsonElement(original), Json.parseToJsonElement(revised)).map(DocumentProblem::message)

        assertTrue(messages.any { it.contains("cannot add item 'b'") }, messages.toString())
        assertTrue(messages.any { it.contains("cannot remove item 'a'") }, messages.toString())
    }

    @Test
    fun `changing what an until waits for is rejected`() {
        val revised = originalWithUntil.replace("\"Ready\"", "\"Anything\"")

        val problems = check.problemsOf(Json.parseToJsonElement(originalWithUntil), Json.parseToJsonElement(revised))

        assertTrue(problems.any { "what an 'until'" in it.message }, problems.toString())
    }

    @Test
    fun `dropping an until is rejected`() {
        val revised = originalWithUntil.replace(", \"until\": {\"node\": {\"testTag\": \"status\"}, \"has\": {\"text\": \"Ready\"}}", "")

        val problems = check.problemsOf(Json.parseToJsonElement(originalWithUntil), Json.parseToJsonElement(revised))

        assertTrue(problems.any { "what an 'until'" in it.message }, problems.toString())
    }

    @Test
    fun `adding an until to a step that expects is rejected`() {
        val revised = original.replace("\"action\": \"Click\"}, \"expect\"", "\"action\": \"Click\"}, \"until\": {\"node\": {\"testTag\": \"spinner\"}, \"absent\": true}, \"expect\"")

        val problems = check.problemsOf(Json.parseToJsonElement(original), Json.parseToJsonElement(revised))

        assertTrue(problems.any { "what an 'until'" in it.message }, problems.toString())
    }

    @Test
    fun `changing an until's selector, or a navigation step waiting for something new, is allowed`() {
        val revised = originalWithUntil.replace("\"testTag\": \"status\"", "\"testTag\": \"order-status\"")
            .replace("\"steps\": [", "\"steps\": [{\"do\": {\"node\": {\"testTag\": \"list\"}, \"action\": \"ScrollToIndex\", \"index\": 3}, \"until\": {\"node\": {\"testTag\": \"go\"}}}, ")

        assertEquals(emptyList(), check.problemsOf(Json.parseToJsonElement(originalWithUntil), Json.parseToJsonElement(revised)))
    }
}
