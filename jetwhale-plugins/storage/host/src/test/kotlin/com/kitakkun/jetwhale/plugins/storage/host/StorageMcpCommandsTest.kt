package com.kitakkun.jetwhale.plugins.storage.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.AiOperatedUiTargetsReporter
import com.kitakkun.jetwhale.host.sdk.InternalJetWhaleHostApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.plugins.storage.protocol.KeyValueEntry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

@OptIn(ExperimentalJetWhaleApi::class)
class StorageMcpCommandsTest {
    private val binary = byteArrayOf(0x53, 0x51, 0x4C, 0x00, 0x01, 0x02)
    private val client = FakeStorageClient(
        directories = mutableMapOf(
            location("Files") to listOf(directoryEntry("datastore"), fileEntry("notes.txt", sizeBytes = 5)),
            location("Files", "datastore") to listOf(fileEntry("empty.preferences_pb", sizeBytes = 5)),
        ),
        files = mutableMapOf(
            location("Files", "notes.txt") to "hello".encodeToByteArray(),
            location("Files", "app.db") to binary,
            location("Files", "datastore", "empty.preferences_pb") to ByteArray(0),
        ),
        stores = mutableMapOf("settings" to listOf(KeyValueEntry(key = "onboarded", value = "true", type = "Boolean"))),
    )

    @Test
    fun `listDirectory splits the path into the segments below the root`() {
        val result = ListDirectoryCommand(client).run(
            buildJsonObject {
                put("root", "Files")
                put("path", "/datastore/")
            },
        )

        assertEquals(listOf("empty.preferences_pb"), result.getValue("entries").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
    }

    @Test
    fun `readFile returns text as text`() {
        val result = ReadFileCommand(client).run(file("notes.txt"))

        assertEquals("utf-8", result.getValue("encoding").jsonPrimitive.content)
        assertEquals("hello", result.getValue("content").jsonPrimitive.content)
    }

    @Test
    fun `readFile returns binary content as Base64`() {
        val result = ReadFileCommand(client).run(file("app.db"))

        assertEquals("base64", result.getValue("encoding").jsonPrimitive.content)
        assertEquals(binary.toList(), Base64.decode(result.getValue("content").jsonPrimitive.content).toList())
    }

    @Test
    fun `readFile decodes a preferences DataStore file it read whole`() {
        val result = ReadFileCommand(client).run(file("datastore/empty.preferences_pb"))

        assertEquals(0, result.getValue("preferences").jsonArray.size)
    }

    @Test
    fun `readFile refuses to read a root`() {
        assertFailsWith<JetWhaleMcpArgumentException> { ReadFileCommand(client).run(file("")) }
    }

    @Test
    fun `readFile passes the page the caller asked for`() {
        ReadFileCommand(client).run(
            buildJsonObject {
                put("root", "Files")
                put("path", "notes.txt")
                put("offset", 2)
                put("maxBytes", 2)
            },
        )

        assertEquals(Triple(location("Files", "notes.txt"), 2L, 2), client.fileReads.single())
    }

    @Test
    fun `removeKeyValue removes the key from the store`() {
        RemoveKeyValueCommand(client).run(
            buildJsonObject {
                put("store", "settings")
                put("key", "onboarded")
            },
        )

        val result = ReadKeyValueStoreCommand(client).run(buildJsonObject { put("store", "settings") })
        assertEquals(0, result.getValue("entries").jsonArray.size)
    }

    @Test
    fun `listLocations names the roots and stores the other tools take`() {
        val result = ListStorageLocationsCommand(client).run()

        assertEquals("Files", result.getValue("fileRoots").jsonArray.single().jsonObject.getValue("name").jsonPrimitive.content)
        assertFalse(result.getValue("keyValueStores").jsonArray.isEmpty())
    }

    @Test
    fun `measureDirectory adds up everything below the directory`() {
        val result = MeasureDirectoryCommand(client).run(buildJsonObject { put("root", "Files") })

        assertEquals(10, result.getValue("totalSizeBytes").jsonPrimitive.content.toLong())
        assertEquals(1, result.getValue("directoryCount").jsonPrimitive.content.toInt())
    }

    @Test
    fun `hashFile returns the SHA-256 of the whole file`() {
        val result = HashFileCommand(client).run(file("notes.txt"))

        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", result.getValue("sha256").jsonPrimitive.content)
    }

    @Test
    fun `hashFile reports a file it cannot read`() {
        val result = HashFileCommand(client).run(file("missing.txt"))

        assertEquals(false, "sha256" in result)
        assertEquals(true, "error" in result)
    }

    @Test
    fun `writeFile writes text as UTF-8`() {
        WriteFileCommand(client).run(
            buildJsonObject {
                put("root", "Files")
                put("path", "seed.json")
                put("content", "{\"id\": 1}")
            },
        )

        assertEquals("{\"id\": 1}", runBlocking { client.readWholeFileBytes(location("Files", "seed.json")) }.decodeToString())
    }

    @Test
    fun `writeFile decodes Base64 content`() {
        WriteFileCommand(client).run(
            buildJsonObject {
                put("root", "Files")
                put("path", "app.db")
                put("content", Base64.encode(binary))
                put("encoding", "base64")
            },
        )

        assertEquals(binary.toList(), runBlocking { client.readWholeFileBytes(location("Files", "app.db")) }.toList())
    }

    @Test
    fun `writeFile refuses an encoding it does not know`() {
        assertFailsWith<JetWhaleMcpArgumentException> {
            WriteFileCommand(client).run(
                buildJsonObject {
                    put("root", "Files")
                    put("path", "seed.json")
                    put("content", "x")
                    put("encoding", "latin-1")
                },
            )
        }
    }

    @Test
    fun `a file or store command marks the entry or store it names, and listLocations both lists`() {
        val notesFileEntry = StorageUiTarget.FileEntry(location("Files", "notes.txt"))
        val settingsStore = StorageUiTarget.KeyValueStore("settings")
        val writeNotesArguments = buildJsonObject {
            put("root", "Files")
            put("path", "notes.txt")
            put("content", "x")
        }
        val removeOnboardedArguments = buildJsonObject {
            put("store", "settings")
            put("key", "onboarded")
        }

        assertEquals(listOf<Any>(StorageUiTarget.FileTree, StorageUiTarget.StoreList), ListStorageLocationsCommand(client).markedTargets(buildJsonObject { }))
        assertEquals(listOf<Any>(StorageUiTarget.FileEntry(location("Files", "datastore"))), ListDirectoryCommand(client).markedTargets(file("datastore")))
        assertEquals(listOf<Any>(notesFileEntry), ReadFileCommand(client).markedTargets(file("notes.txt")))
        assertEquals(listOf<Any>(notesFileEntry), HashFileCommand(client).markedTargets(file("notes.txt")))
        assertEquals(listOf<Any>(StorageUiTarget.FileEntry(location("Files", "datastore"))), MeasureDirectoryCommand(client).markedTargets(file("datastore")))
        assertEquals(listOf<Any>(notesFileEntry), DeleteFileEntryCommand(client).markedTargets(file("notes.txt")))
        assertEquals(listOf<Any>(notesFileEntry), WriteFileCommand(client).markedTargets(writeNotesArguments))
        assertEquals(listOf<Any>(settingsStore), ReadKeyValueStoreCommand(client).markedTargets(buildJsonObject { put("store", "settings") }))
        assertEquals(listOf<Any>(settingsStore), RemoveKeyValueCommand(client).markedTargets(removeOnboardedArguments))
    }

    private fun file(path: String): JsonObject = buildJsonObject {
        put("root", "Files")
        put("path", path)
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
private fun JetWhaleMcpCommand.run(arguments: JsonObject = buildJsonObject { }): JsonObject = runBlocking {
    Json.parseToJsonElement(execute(JetWhaleMcpArguments(arguments))).jsonObject
}

/** The UI targets the command marks while it runs. */
@OptIn(ExperimentalJetWhaleApi::class, InternalJetWhaleHostApi::class)
private fun JetWhaleMcpCommand.markedTargets(arguments: JsonObject): List<Any> {
    val marked = mutableListOf<Any>()
    val reporter = object : AiOperatedUiTargetsReporter() {
        override fun reportOperationStarted(targets: Set<Any>) {
            marked.addAll(targets)
        }

        override fun reportOperationEnded(targets: Set<Any>) = Unit
    }
    runBlocking(reporter) { execute(JetWhaleMcpArguments(arguments)) }
    return marked
}
