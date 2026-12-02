package com.kitakkun.jetwhale.host.appqa.run

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExternalServicesTest {
    @Test
    fun `a command that outlives its timeout is killed and answers as timed out`() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("jetwhale-external-services-test")
        val sleeperSourceFile = Files.writeString(directory.resolve("Sleeper.java"), "class Sleeper { public static void main(String[] args) throws Exception { Thread.sleep(60_000); } }")
        val javaExecutable = ProcessHandle.current().info().command().orElseThrow()
        val arguments = listOf(javaExecutable, sleeperSourceFile.toString())
        val startedAt = System.currentTimeMillis()

        val result = ExternalServices(directory.toFile()).runCommand(arguments = arguments, displayArguments = arguments, workingDirectory = null, timeoutMillis = 3_000)

        assertFalse(result.succeeded)
        assertEquals(JsonPrimitive("timed out after 3000 ms"), (result.output as JsonObject)["error"])
        assertTrue(System.currentTimeMillis() - startedAt < 30_000, "took ${System.currentTimeMillis() - startedAt} ms")
    }

    @Test
    fun `a command whose child keeps its output open after it exits answers as timed out at its timeout`() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("jetwhale-external-services-test")
        val sleeperSourceFile = Files.writeString(directory.resolve("Sleeper.java"), "class Sleeper { public static void main(String[] args) throws Exception { Thread.sleep(20_000); } }")
        val javaExecutable = ProcessHandle.current().info().command().orElseThrow()
        val spawnerSourceFile = Files.writeString(
            directory.resolve("Spawner.java"),
            "class Spawner { public static void main(String[] args) throws Exception { new ProcessBuilder(args).inheritIO().start(); } }",
        )
        val arguments = listOf(javaExecutable, spawnerSourceFile.toString(), javaExecutable, sleeperSourceFile.toString())
        val startedAt = System.currentTimeMillis()

        try {
            val result = ExternalServices(directory.toFile()).runCommand(arguments = arguments, displayArguments = arguments, workingDirectory = null, timeoutMillis = 5_000)

            assertEquals(JsonPrimitive("timed out after 5000 ms"), (result.output as JsonObject)["error"])
            assertTrue(System.currentTimeMillis() - startedAt < 15_000, "took ${System.currentTimeMillis() - startedAt} ms")
        } finally {
            ProcessHandle.allProcesses().filter { process -> process.info().arguments().orElse(emptyArray()).any { it == sleeperSourceFile.toString() } }.forEach(ProcessHandle::destroyForcibly)
        }
    }
}
