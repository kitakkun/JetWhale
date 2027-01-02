package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.ProcessCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The outcome of one request or command, with its output shaped for a JSON Pointer to read. */
data class ServiceCallResult(
    val succeeded: Boolean,
    val request: JsonElement,
    val output: JsonElement,
)

/**
 * Makes the HTTP requests and runs the commands a run's ops, states and setup ask for, with their
 * references already filled in. Commands run as argument lists, never through a shell unless the
 * config itself names one.
 *
 * @param projectDirectory Where commands run unless they name another working directory.
 */
class ExternalServices(private val projectDirectory: File) {
    private val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    suspend fun sendHttp(method: String, url: String, headers: Map<String, String>, body: String?, timeoutMillis: Long): ServiceCallResult {
        val requestJson = buildJsonObject {
            put("method", method)
            put("url", url)
            put("headers", JsonObject(headers.mapValues { JsonPrimitive(it.value) }))
            body?.let { put("body", parseIfJson(it)) }
        }
        val request = runCatching {
            HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(timeoutMillis))
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build()
        }.getOrElse { return ServiceCallResult(succeeded = false, request = requestJson, output = errorOutput("invalid request: ${it.message}")) }
        return try {
            val response = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
            ServiceCallResult(
                succeeded = response.statusCode() in 200..399,
                request = requestJson,
                output = buildJsonObject {
                    put("status", response.statusCode())
                    put("headers", JsonObject(response.headers().map().mapValues { (_, values) -> JsonPrimitive(values.joinToString(", ")) }))
                    put("body", parseIfJson(response.body()))
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            ServiceCallResult(succeeded = false, request = requestJson, output = errorOutput("${e::class.simpleName}: ${e.message.orEmpty()}"))
        }
    }

    suspend fun runCommand(arguments: List<String>, displayArguments: List<String>, workingDirectory: String?, timeoutMillis: Long): ServiceCallResult {
        val requestJson = buildJsonObject {
            put("command", JsonArray(displayArguments.map(::JsonPrimitive)))
            workingDirectory?.let { put("workingDirectory", it) }
        }
        val directory = workingDirectory?.let { File(projectDirectory, it) } ?: projectDirectory
        val process = runCatching {
            ProcessBuilder(arguments).directory(directory).redirectErrorStream(false).start()
        }.getOrElse { return ServiceCallResult(succeeded = false, request = requestJson, output = errorOutput("could not start: ${it.message}")) }
        val stdout = process.inputStream.readTextOnOwnThread()
        val stderr = process.errorStream.readTextOnOwnThread()
        val finished: ProcessOutput? = try {
            withTimeoutOrNull(timeoutMillis) {
                val exitCode = runInterruptible(Dispatchers.IO) { process.waitFor() }
                ProcessOutput(exitCode = exitCode, stdout = stdout.await(), stderr = stderr.await())
            }
        } catch (e: CancellationException) {
            destroyProcessTreeForcibly(process)
            throw e
        }
        if (finished == null) {
            destroyProcessTreeForcibly(process)
            process.waitFor(5, TimeUnit.SECONDS)
            return ServiceCallResult(succeeded = false, request = requestJson, output = errorOutput("timed out after $timeoutMillis ms"))
        }
        return ServiceCallResult(
            succeeded = finished.exitCode == 0,
            request = requestJson,
            output = buildJsonObject {
                put("exitCode", finished.exitCode)
                put("stdout", parseIfJson(finished.stdout))
                put("stderr", finished.stderr)
            },
        )
    }

    private class ProcessOutput(val exitCode: Int, val stdout: String, val stderr: String)

    private fun destroyProcessTreeForcibly(process: Process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly)
        process.destroyForcibly()
    }

    /**
     * Starts a process that keeps running, and waits until its output prints [ProcessCommand.readyLine]
     * (or until it has run for a moment, without one). A wait that is cancelled stops the process.
     *
     * @param logFile Where the process's output goes, each line masked by [masker] before it is
     *   written, so the file never holds a secret.
     * @return The running process, or the reason it did not get ready.
     */
    suspend fun startBackground(command: ProcessCommand, arguments: List<String>, logFile: File, masker: EvidenceMasker): Result<Process> = withContext(Dispatchers.IO) {
        val directory = command.workingDirectory?.let { File(projectDirectory, it) } ?: projectDirectory
        val logWriter = logFile.bufferedWriter()
        val process = runCatching {
            ProcessBuilder(arguments).directory(directory).redirectErrorStream(true).start()
        }.getOrElse {
            logWriter.close()
            return@withContext Result.failure(it)
        }
        thread(isDaemon = true, name = "app-qa-process-log") {
            logWriter.use { writer ->
                process.inputStream.bufferedReader().forEachLine { line ->
                    writer.appendLine(masker.maskText(line))
                    writer.flush()
                }
            }
        }
        val readyLine = command.readyLine
        val ready = try {
            withTimeoutOrNull(command.timeoutMillis) {
                while (process.isAlive) {
                    if (readyLine == null || logFile.readText().contains(readyLine)) return@withTimeoutOrNull true
                    delay(BACKGROUND_POLL_MILLIS)
                }
                false
            }
        } catch (e: CancellationException) {
            stopBackground(process)
            throw e
        }
        when (ready) {
            true -> Result.success(process)

            false -> Result.failure(IllegalStateException("exited with ${process.exitValue()} before it was ready; see ${logFile.name}"))

            null -> {
                stopBackground(process)
                Result.failure(IllegalStateException("did not print \"$readyLine\" within ${command.timeoutMillis} ms; see ${logFile.name}"))
            }
        }
    }

    fun stopBackground(process: Process) {
        process.descendants().forEach(ProcessHandle::destroy)
        process.destroy()
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.descendants().forEach(ProcessHandle::destroyForcibly)
            process.destroyForcibly()
        }
    }

    private fun errorOutput(message: String): JsonElement = buildJsonObject { put("error", message) }
}

private const val BACKGROUND_POLL_MILLIS = 250L

/**
 * Reads the stream to its end on a thread of its own, while the process runs: a process blocks once
 * the OS pipe buffer of its output fills. A grandchild can hold the pipe open after the process exits,
 * so a caller that stops waiting leaves the read behind instead of waiting for it.
 */
private fun InputStream.readTextOnOwnThread(): CompletableFuture<String> {
    val text = CompletableFuture<String>()
    thread(isDaemon = true, name = "app-qa-command-output") { text.complete(runCatching { bufferedReader().use { it.readText() } }.getOrDefault("")) }
    return text
}

/** A body or stdout that parses as JSON is that JSON, so a JSON Pointer can reach inside it. */
fun parseIfJson(text: String): JsonElement {
    val candidateJson = text.trim()
    if (candidateJson.startsWith("{") || candidateJson.startsWith("[")) {
        runCatching { return Json.parseToJsonElement(candidateJson) }
    }
    return JsonPrimitive(text)
}
