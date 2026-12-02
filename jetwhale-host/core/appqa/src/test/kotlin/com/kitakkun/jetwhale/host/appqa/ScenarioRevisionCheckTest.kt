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
    fun `changing an expect is rejected`() {
        val revised = original.replace("\"testTag\": \"done\"", "\"testTag\": \"anything\"")

        val problems = check.problemsOf(Json.parseToJsonElement(original), Json.parseToJsonElement(revised))

        assertEquals(listOf("/items/0/steps"), problems.map(DocumentProblem::at))
    }

    @Test
    fun `moving a step to another actor is rejected when its expectations follow the step`() {
        val originalWithTwoActors = original.replace("{\"items\"", "{\"actors\": {\"alice\": {}, \"bob\": {}}, \"items\"").replace("\"steps\": [{\"do\"", "\"steps\": [{\"on\": \"alice\", \"do\"")
        val revised = originalWithTwoActors.replace("\"on\": \"alice\"", "\"on\": \"bob\"")

        val problems = check.problemsOf(Json.parseToJsonElement(originalWithTwoActors), Json.parseToJsonElement(revised))

        assertEquals(listOf("/items/0/steps"), problems.map(DocumentProblem::at))
    }

    @Test
    fun `naming the only actor a step already runs on is allowed, and renaming that actor is rejected`() {
        val originalWithOneActor = original.replace("{\"items\"", "{\"actors\": {\"alice\": {}}, \"items\"")
        val revisedNamingTheActor = originalWithOneActor.replace("\"steps\": [{\"do\"", "\"steps\": [{\"on\": \"alice\", \"do\"")
        val revisedRenamingTheActor = originalWithOneActor.replace("\"alice\"", "\"bob\"")

        assertEquals(emptyList(), check.problemsOf(Json.parseToJsonElement(originalWithOneActor), Json.parseToJsonElement(revisedNamingTheActor)))
        assertEquals(listOf("/items/0/steps"), check.problemsOf(Json.parseToJsonElement(originalWithOneActor), Json.parseToJsonElement(revisedRenamingTheActor)).map(DocumentProblem::at))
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
}
