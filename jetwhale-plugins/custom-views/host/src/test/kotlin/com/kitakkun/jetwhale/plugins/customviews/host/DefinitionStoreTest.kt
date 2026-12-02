package com.kitakkun.jetwhale.plugins.customviews.host

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DefinitionStoreTest {
    private val storage = InMemoryPluginStorage()
    private val store = DefinitionStore(storage, namespace = "com.example.shop", clock = FixedClock(1_000))
    private val appVersion = json("""{"id": "users", "root": {"type": "Divider"}}""")
    private val newerAppVersion = json("""{"id": "users", "title": "Users", "root": {"type": "Divider"}}""")
    private val localCopy = json("""{"id": "users", "root": {"type": "ProgressIndicator"}}""")

    @Test
    fun `a definition the app sends is saved as the app's and follows its later versions`() = runTest {
        store.saveFromApp(DefinitionKind.VIEW, "users", appVersion)
        store.saveFromApp(DefinitionKind.VIEW, "users", newerAppVersion)

        val stored = store.definitions.view("users")
        assertEquals(DefinitionOrigin.FROM_APP, stored?.origin)
        assertEquals(newerAppVersion, stored?.definition)
    }

    @Test
    fun `a local change to the app's definition takes precedence, and a newer app version is only marked`() = runTest {
        store.saveFromApp(DefinitionKind.VIEW, "users", appVersion)
        store.saveLocally(DefinitionKind.VIEW, "users", localCopy, imported = false)
        store.saveFromApp(DefinitionKind.VIEW, "users", newerAppVersion)

        val stored = store.definitions.view("users")
        assertEquals(DefinitionOrigin.CHANGED_HERE, stored?.origin)
        assertEquals(localCopy, stored?.definition)
        assertEquals(true, stored?.appHasNewerVersion)
    }

    @Test
    fun `reverting goes back to the app's latest version`() = runTest {
        store.saveFromApp(DefinitionKind.VIEW, "users", appVersion)
        store.saveLocally(DefinitionKind.VIEW, "users", localCopy, imported = false)
        store.saveFromApp(DefinitionKind.VIEW, "users", newerAppVersion)

        store.revertToAppVersion(DefinitionKind.VIEW, "users")

        val stored = store.definitions.view("users")
        assertEquals(DefinitionOrigin.FROM_APP, stored?.origin)
        assertEquals(newerAppVersion, stored?.definition)
        assertEquals(false, stored?.appHasNewerVersion)
    }

    @Test
    fun `definitions and local values survive a new store over the same storage, and deleting a view removes both`() = runTest {
        store.saveLocally(DefinitionKind.VIEW, "users", localCopy, imported = true)
        store.writeLocalValues("users", StoredLocalValues(view = mapOf("query" to JsonPrimitive("ada")), instances = emptyMap()))

        val reopened = DefinitionStore(storage, namespace = "com.example.shop", clock = FixedClock(2_000)).apply { loadDefinitions() }

        assertEquals(DefinitionOrigin.IMPORTED, reopened.definitions.view("users")?.origin)
        assertEquals(JsonPrimitive("ada"), reopened.readLocalValues("users")?.view?.get("query"))

        reopened.delete(DefinitionKind.VIEW, "users")

        assertNull(reopened.definitions.view("users"))
        assertNull(reopened.readLocalValues("users"))
    }

    @Test
    fun `two stores of one namespace over one storage keep each other's saves`() = runTest {
        val first = DefinitionStore(storage, namespace = "com.example.shop", clock = FixedClock(1_000)).apply { loadDefinitions() }
        val second = DefinitionStore(storage, namespace = "com.example.shop", clock = FixedClock(2_000)).apply { loadDefinitions() }

        first.saveLocally(DefinitionKind.VIEW, "orders", json("""{"id": "orders", "root": {"type": "Divider"}}"""), imported = false)
        second.saveLocally(DefinitionKind.VIEW, "flags", json("""{"id": "flags", "root": {"type": "Divider"}}"""), imported = false)

        val reopened = DefinitionStore(storage, namespace = "com.example.shop", clock = FixedClock(3_000)).apply { loadDefinitions() }
        assertEquals(listOf("orders", "flags"), reopened.definitions.views.map(StoredDefinition::id))
        assertEquals(listOf("orders", "flags"), second.definitions.views.map(StoredDefinition::id))
    }

    @Test
    fun `each namespace keeps its own definitions`() = runTest {
        store.saveLocally(DefinitionKind.VIEW, "users", localCopy, imported = false)

        val otherApp = DefinitionStore(storage, namespace = "com.example.other", clock = FixedClock(0)).apply { loadDefinitions() }

        assertNull(otherApp.definitions.view("users"))
    }
}
