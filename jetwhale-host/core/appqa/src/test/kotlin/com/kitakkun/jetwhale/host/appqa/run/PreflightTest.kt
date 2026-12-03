package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.record.PreflightCheckRecord
import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.ProjectVocabulary
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioReader
import com.kitakkun.jetwhale.host.appqa.target.CollectedEvidence
import com.kitakkun.jetwhale.host.appqa.target.NodeActionRequest
import com.kitakkun.jetwhale.host.appqa.target.NodeTreeCapture
import com.kitakkun.jetwhale.host.appqa.target.RequestLog
import com.kitakkun.jetwhale.host.appqa.target.RequestMark
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.TargetNode
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PreflightTest {
    private val config = assertNotNull(AppQaConfigReader().read(null).value)
    private val runDirectory: Path = Files.createTempDirectory("preflight-test")

    @Test
    fun `a plugin missing on one actor blocks only the items that use that actor`() = runTest {
        val loaded = twoActorScenario()
        val preflight = preflightWith(binder = { bindings -> bound(bindings.keys) }, offeredOnlyIn = setOf("session-alice"))

        val result = preflight.runChecks(listOf(loaded), declaredCapabilities = emptySet())

        val blockedItemIds = loaded.scenario.items.filter { item -> result.blockers.any { it.blocks("chat", item) } }.map(ScenarioItem::id)
        assertEquals(listOf("bob-reads"), blockedItemIds)
        assertEquals(listOf("plugin:com.kitakkun.jetwhale.semantics@bob"), result.records.filterNot(PreflightCheckRecord::passed).map(PreflightCheckRecord::name))
    }

    @Test
    fun `ambiguous actors block only that scenario's items`() = runTest {
        val loaded = twoActorScenario()
        val preflight = preflightWith(binder = { ActorBindingResult.Ambiguous("two sessions match alice") }, offeredOnlyIn = emptySet())

        val result = preflight.runChecks(listOf(loaded), declaredCapabilities = emptySet())

        assertEquals(listOf("actors:chat"), result.records.filterNot(PreflightCheckRecord::passed).map(PreflightCheckRecord::name))
        assertEquals(false, result.blockers.any { it.blocks("another-scenario", loaded.scenario.items.first()) })
    }

    @Test
    fun `an actor's environment is described once preflight has turned on the plugins it needs`() = runTest {
        val fixes = PluginEnablingPreflightFixes()
        val target = DeviceDescribedWhileMirrorOnTarget(fixes)
        val loaded = deviceScenario()
        val preflight = preflightWith(binder = { bindings -> boundWithDevice(bindings.keys.single(), target) }, fixes = fixes)

        val result = preflight.runChecks(listOf(loaded), declaredCapabilities = emptySet())

        assertEquals(JsonPrimitive(DEVICE_SERIAL), result.actorEnvironments["phone"]?.get("device"))
    }

    @Test
    fun `a device Mirror does not list blocks the items that tap it, and only those`() = runTest {
        val fixes = PluginEnablingPreflightFixes()
        val loaded = deviceScenario()
        val preflight = preflightWith(binder = { bindings -> boundWithDevice(bindings.keys.single(), UnlistedDeviceTarget()) }, fixes = fixes)

        val result = preflight.runChecks(listOf(loaded), declaredCapabilities = emptySet())

        assertEquals(listOf("device:$DEVICE_SERIAL@phone"), result.records.filterNot(PreflightCheckRecord::passed).map(PreflightCheckRecord::name))
        val blockedItemIds = loaded.scenario.items.filter { item -> result.blockers.any { it.blocks("tap", item) } }.map(ScenarioItem::id)
        assertEquals(listOf("tap-reaches-the-app"), blockedItemIds)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `an actor no session matches is waited for only within preflight's budget, and the adb reverse added for it is removed after`() = runTest {
        val budgetConfig = assertNotNull(AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "preflight": {"timeoutMillis": 2000}}""")).value)
        val fixes = AdbReverseRecordingPreflightFixes(installedAndroidPackages = emptySet())
        val preflight = preflightWith(binder = { bindings -> unbound(bindings.keys) }, fixes = fixes, config = budgetConfig, commandsAllowed = true)
        val startedAt = testScheduler.currentTime

        val result = preflight.runChecks(listOf(deviceScenario()), declaredCapabilities = emptySet())
        val waitedMillis = testScheduler.currentTime - startedAt
        val undone = preflight.undoFixes()

        assertTrue(waitedMillis in 1_000..3_000, "waited $waitedMillis ms")
        assertEquals("no actor bound; no session for phone (their items are skipped)", result.records.single { it.name == "actors:tap" }.detail)
        assertEquals(listOf(AdbReverse(DEVICE_SERIAL, AGENT_PORT)), fixes.removedReverses)
        assertEquals(listOf("adb reverse tcp:$AGENT_PORT on $DEVICE_SERIAL, added by preflight: removed"), undone)
    }

    @Test
    fun `a scenario whose turn comes after preflight's budget is spent tries no fix`() = runBlocking {
        val budgetConfig = assertNotNull(AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "preflight": {"timeoutMillis": 1000}}""")).value)
        val fixes = AdbReverseRecordingPreflightFixes(installedAndroidPackages = emptySet())
        val preflight = preflightWith(binder = { bindings -> unbound(bindings.keys) }, fixes = fixes, config = budgetConfig, commandsAllowed = true)
        val firstScenario = deviceScenario()
        val secondScenario = LoadedScenario(firstScenario.scenario.copy(id = "tap-again"), runDirectory.resolve("tap-again.json"), sha256 = "", itemSha256 = emptyMap(), itemJson = firstScenario.itemJson)

        val result = preflight.runChecks(listOf(firstScenario, secondScenario), declaredCapabilities = emptySet())

        assertEquals("nothing, as preflight's 1 s were spent before this scenario's turn", result.records.single { it.name == "actors:tap-again" }.fixAttempted)
        assertEquals(listOf(DEVICE_SERIAL), fixes.addedDeviceSerials)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `an actor whose only fix is an adb reverse waits a short while for its app, not preflight's whole budget`() = runTest {
        val fixes = AdbReverseRecordingPreflightFixes(installedAndroidPackages = setOf(ANDROID_PACKAGE))
        val preflight = preflightWith(binder = { bindings -> unbound(bindings.keys) }, fixes = fixes, config = MINUTE_PREFLIGHT_BUDGET_CONFIG, commandsAllowed = true)
        val startedAt = testScheduler.currentTime

        val result = preflight.runChecks(listOf(deviceScenario(androidPackage = ANDROID_PACKAGE)), declaredCapabilities = emptySet())
        val waitedMillis = testScheduler.currentTime - startedAt

        assertTrue(waitedMillis in 5_000..15_000, "waited $waitedMillis ms")
        assertEquals(listOf(DEVICE_SERIAL), fixes.addedDeviceSerials)
        assertContains(assertNotNull(result.records.single { it.name == "actors:tap" }.fixAttempted), "adb reverse tcp:$AGENT_PORT on $DEVICE_SERIAL")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `an actor without a launch whose device lacks its app is given up at once, with no adb reverse`() = runTest {
        val fixes = AdbReverseRecordingPreflightFixes(installedAndroidPackages = emptySet())
        val preflight = preflightWith(binder = { bindings -> unbound(bindings.keys) }, fixes = fixes, config = MINUTE_PREFLIGHT_BUDGET_CONFIG, commandsAllowed = true)
        val startedAt = testScheduler.currentTime

        val result = preflight.runChecks(listOf(deviceScenario(androidPackage = ANDROID_PACKAGE)), declaredCapabilities = emptySet())

        assertEquals(0L, testScheduler.currentTime - startedAt)
        assertEquals(emptyList(), fixes.addedDeviceSerials)
        assertEquals("phone: nothing, as $DEVICE_SERIAL does not have $ANDROID_PACKAGE installed", result.records.single { it.name == "actors:tap" }.fixAttempted)
    }

    @Test
    fun `an actor's launch runs once per run, and only for an actor an item that can run uses`() = runTest {
        val launcher = RecordingActorLauncher(actorsWithLaunch = setOf("app", "tv", "radio"), launchSucceeds = false)
        val preflight = preflightWith(binder = { bindings -> unbound(bindings.keys) }, fixes = AdbReverseRecordingPreflightFixes(installedAndroidPackages = emptySet()), config = MINUTE_PREFLIGHT_BUDGET_CONFIG, commandsAllowed = true, launcher = launcher)
        val livingRoom = livingRoomScenario(id = "living-room")
        val livingRoomAgain = livingRoomScenario(id = "living-room-again")

        preflight.runChecks(listOf(livingRoom, livingRoomAgain), declaredCapabilities = emptySet())

        assertEquals(listOf("app"), launcher.launchedActors)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `an actor's app that preflight launched is waited for until it offers a plugin already on in the host`() = runTest {
        val launcher = RecordingActorLauncher(actorsWithLaunch = setOf("app"), launchSucceeds = true)
        val fixes = ToolsOfferedLaterPreflightFixes(areToolsOffered = { testScheduler.currentTime >= 3_000 })
        val preflight = preflightWith(
            binder = { bindings -> if (launcher.launchedActors.isEmpty()) unbound(bindings.keys) else bound(bindings.keys) },
            fixes = fixes,
            config = MINUTE_PREFLIGHT_BUDGET_CONFIG,
            commandsAllowed = true,
            launcher = launcher,
        )

        val result = preflight.runChecks(listOf(appActorScenario()), declaredCapabilities = emptySet())

        assertEquals(true, result.records.single { it.name == "plugin:com.kitakkun.jetwhale.semantics@app" }.passed)
    }

    @Test
    fun `a background setup command that preflight runs again gets its references filled in`() = runBlocking<Unit> {
        val setupConfig = assertNotNull(
            AppQaConfigReader().read(
                Json.parseToJsonElement(
                    """
                    {"formatVersion": 1, "ops": {"ping": {"command": ["true"]}}, "preflight": {"ops": [{"op": "ping"}]},
                     "setup": [{"command": ["sh", "-c", "printf '%s' \"${'$'}1\" > setup-argument.txt; echo ready; sleep 30", "sh", "${'$'}{env.SETUP_TOKEN}"], "background": true, "readyLine": "ready"}]}
                    """.trimIndent(),
                ),
            ).value,
        )
        val preflight = preflightWith(binder = { bindings -> bound(bindings.keys) }, fixes = FakePreflightFixes(emptySet()), config = setupConfig, commandsAllowed = true, launcher = RecordingActorLauncher(actorsWithLaunch = emptySet(), launchSucceeds = true), environmentVariables = mapOf("SETUP_TOKEN" to "token-123"))

        try {
            preflight.runChecks(listOf(appActorScenario()), declaredCapabilities = emptySet())

            assertEquals("token-123", Files.readString(runDirectory.resolve("setup-argument.txt")))
        } finally {
            preflight.undoFixes()
        }
    }

    @Test
    fun `a plugin that only a given state's recipe uses is turned on too`() = runTest {
        val stateConfig = assertNotNull(
            AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "states": {"home": {"recipe": [{"steps": [{"do": {"node": {"testTag": "home"}, "action": "Click"}}]}]}}}""")).value,
        )
        val fixes = PluginEnablingPreflightFixes()
        val preflight = preflightWith(binder = { bindings -> bound(bindings.keys) }, fixes = fixes, config = stateConfig, commandsAllowed = false)

        preflight.runChecks(listOf(scenarioReachingHomeState()), declaredCapabilities = emptySet())

        assertEquals(setOf("com.kitakkun.jetwhale.semantics"), fixes.enabledPluginIds)
    }

    private fun preflightWith(binder: ActorBinder, offeredOnlyIn: Set<String>): Preflight = preflightWith(binder, FakePreflightFixes(offeredOnlyIn), config, commandsAllowed = false)

    private fun preflightWith(binder: ActorBinder, fixes: PreflightFixes): Preflight = preflightWith(binder, fixes, config, commandsAllowed = false)

    private fun preflightWith(binder: ActorBinder, fixes: PreflightFixes, config: AppQaConfig, commandsAllowed: Boolean): Preflight = preflightWith(binder, fixes, config, commandsAllowed, RecordingActorLauncher(actorsWithLaunch = emptySet(), launchSucceeds = true))

    private fun preflightWith(binder: ActorBinder, fixes: PreflightFixes, config: AppQaConfig, commandsAllowed: Boolean, launcher: ActorLauncher): Preflight = preflightWith(binder, fixes, config, commandsAllowed, launcher, environmentVariables = emptyMap())

    private fun preflightWith(binder: ActorBinder, fixes: PreflightFixes, config: AppQaConfig, commandsAllowed: Boolean, launcher: ActorLauncher, environmentVariables: Map<String, String>): Preflight {
        val resolver = TemplateResolver(environmentVariables = environmentVariables, accounts = emptyMap())
        val services = ExternalServices(runDirectory.toFile())
        return Preflight(
            config = config,
            configText = "",
            binder = binder,
            operationRunner = OperationRunner(
                ops = emptyMap(),
                services = services,
                resolver = resolver,
                masker = EvidenceMasker(config.masking, resolver::resolvedSecrets),
                guard = EnvironmentGuard(allowedHosts = null, enabled = true),
                commandsAllowed = false,
                defaultTimeoutMillis = 1_000,
            ),
            fixes = fixes,
            actorLauncher = launcher,
            services = services,
            resolver = resolver,
            masker = EvidenceMasker(config.masking, resolver::resolvedSecrets),
            commandsAllowed = commandsAllowed,
            runDirectory = runDirectory,
            runId = "run-1",
        )
    }

    private fun bound(actors: Set<String>) = ActorBindingResult.Bound(
        actors = BoundActors(
            targets = actors.associateWith { NothingTarget },
            sessionIds = actors.associateWith { "session-$it" },
            bindings = actors.associateWith { ActorBinding(appName = null, sessionName = it, deviceName = null, deviceId = null, deviceSerial = null, androidPackage = null, requires = emptyList()) },
            unboundActors = emptySet(),
            capabilities = emptyMap(),
        ),
    )

    private fun unbound(actors: Set<String>) = ActorBindingResult.Bound(
        actors = BoundActors(
            targets = emptyMap(),
            sessionIds = emptyMap(),
            bindings = actors.associateWith { ActorBinding(appName = null, sessionName = it, deviceName = null, deviceId = null, deviceSerial = DEVICE_SERIAL, androidPackage = null, requires = emptyList()) },
            unboundActors = actors,
            capabilities = emptyMap(),
        ),
    )

    private fun boundWithDevice(actor: String, target: ScenarioTarget) = ActorBindingResult.Bound(
        actors = BoundActors(
            targets = mapOf(actor to target),
            sessionIds = mapOf(actor to "session-$actor"),
            bindings = mapOf(actor to ActorBinding(appName = null, sessionName = actor, deviceName = null, deviceId = null, deviceSerial = DEVICE_SERIAL, androidPackage = null, requires = emptyList())),
            unboundActors = emptySet(),
            capabilities = emptyMap(),
        ),
    )

    private fun deviceScenario(): LoadedScenario = deviceScenario(androidPackage = null)

    private fun deviceScenario(androidPackage: String?): LoadedScenario {
        val androidPackageField = androidPackage?.let { ", \"androidPackage\": \"$it\"" }.orEmpty()
        val document = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "id": "tap", "title": "Tap", "actors": {"phone": {"sessionName": "phone", "deviceSerial": "$DEVICE_SERIAL"$androidPackageField}},
             "items": [
               {"id": "tap-reaches-the-app", "title": "t", "intent": "i", "source": [{"pr": "x"}],
                "steps": [{"do": {"tap": {"x": 10, "y": 10}}, "expect": [{"node": {"testTag": "tapped"}}]}]},
               {"id": "label-shows", "title": "t", "intent": "i", "source": [{"pr": "x"}],
                "steps": [{"expect": [{"node": {"testTag": "label"}}]}]}
             ]}
            """.trimIndent(),
        )
        val reading = ScenarioReader(ProjectVocabulary(states = emptyMap(), ops = emptyMap(), accounts = emptyMap(), nodeActions = ScenarioReader.APP_NODE_ACTIONS)).read(document)
        val scenario = assertNotNull(reading.value, reading.errors.toString())
        val itemJson = ((document as JsonObject)["items"] as JsonArray).associateBy { ((it as JsonObject)["id"] as JsonPrimitive).content }
        return LoadedScenario(scenario, runDirectory.resolve("tap.json"), sha256 = "", itemSha256 = emptyMap(), itemJson = itemJson)
    }

    /**
     * Three actors, each with an item: `app`'s can run, `tv`'s declares a skip, and `radio`'s needs
     * NFC, which nothing declares.
     */
    private fun livingRoomScenario(id: String): LoadedScenario {
        val document = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "id": "$id", "title": "Living room", "actors": {"app": {"sessionName": "app"}, "tv": {"sessionName": "tv"}, "radio": {"sessionName": "radio"}},
             "items": [
               {"id": "$id-app-shows-home", "title": "t", "intent": "i", "source": [{"pr": "x"}], "steps": [{"on": "app", "expect": [{"on": "app", "node": {"testTag": "home"}}]}]},
               {"id": "$id-tv-shows-home", "title": "t", "intent": "i", "source": [{"pr": "x"}], "skip": {"reason": "devices-unavailable", "needs": "a TV"},
                "steps": [{"on": "tv", "expect": [{"on": "tv", "node": {"testTag": "home"}}]}]},
               {"id": "$id-radio-reads-a-tag", "title": "t", "intent": "i", "source": [{"pr": "x"}], "requires": ["hardware:nfc"],
                "steps": [{"on": "radio", "expect": [{"on": "radio", "node": {"testTag": "tag"}}]}]}
             ]}
            """.trimIndent(),
        )
        val reading = ScenarioReader(ProjectVocabulary(states = emptyMap(), ops = emptyMap(), accounts = emptyMap(), nodeActions = ScenarioReader.APP_NODE_ACTIONS)).read(document)
        return LoadedScenario(assertNotNull(reading.value, reading.errors.toString()), runDirectory.resolve("$id.json"), sha256 = "", itemSha256 = emptyMap(), itemJson = emptyMap())
    }

    /** One actor, `app`, and one item that checks a node on its screen. */
    private fun appActorScenario(): LoadedScenario {
        val document = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "id": "home", "title": "Home", "actors": {"app": {"sessionName": "app"}},
             "items": [{"id": "home-shows", "title": "t", "intent": "i", "source": [{"pr": "x"}], "steps": [{"expect": [{"node": {"testTag": "home"}}]}]}]}
            """.trimIndent(),
        )
        val reading = ScenarioReader(ProjectVocabulary(states = emptyMap(), ops = emptyMap(), accounts = emptyMap(), nodeActions = ScenarioReader.APP_NODE_ACTIONS)).read(document)
        return LoadedScenario(assertNotNull(reading.value, reading.errors.toString()), runDirectory.resolve("home.json"), sha256 = "", itemSha256 = emptyMap(), itemJson = emptyMap())
    }

    /** One item that reaches the state "home" and then checks only a tool's output. */
    private fun scenarioReachingHomeState(): LoadedScenario {
        val document = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "id": "home", "title": "Home",
             "items": [{"id": "count-is-one", "title": "t", "intent": "i", "source": [{"pr": "x"}], "given": ["home"],
                        "steps": [{"expect": [{"tool": "com.example.app.count", "path": "/count", "equals": 1}]}]}]}
            """.trimIndent(),
        )
        val reading = ScenarioReader(ProjectVocabulary(states = mapOf("home" to emptySet()), ops = emptyMap(), accounts = emptyMap(), nodeActions = ScenarioReader.APP_NODE_ACTIONS)).read(document)
        return LoadedScenario(assertNotNull(reading.value, reading.errors.toString()), runDirectory.resolve("home.json"), sha256 = "", itemSha256 = emptyMap(), itemJson = emptyMap())
    }

    private fun twoActorScenario(): LoadedScenario {
        val document = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "id": "chat", "title": "Chat", "actors": {"alice": {"sessionName": "alice"}, "bob": {"sessionName": "bob"}},
             "items": [
               {"id": "alice-sends", "title": "t", "intent": "i", "source": [{"pr": "x"}],
                "steps": [{"on": "alice", "do": {"node": {"testTag": "send"}, "action": "Click"}, "expect": [{"on": "alice", "node": {"testTag": "sent"}}]}]},
               {"id": "bob-reads", "title": "t", "intent": "i", "source": [{"pr": "x"}],
                "steps": [{"on": "bob", "expect": [{"on": "bob", "node": {"testTag": "message"}}]}]}
             ]}
            """.trimIndent(),
        )
        val scenario = assertNotNull(ScenarioReader(ProjectVocabulary(states = emptyMap(), ops = emptyMap(), accounts = emptyMap(), nodeActions = ScenarioReader.APP_NODE_ACTIONS)).read(document).value)
        val itemJson = ((document as JsonObject)["items"] as JsonArray).associateBy { ((it as JsonObject)["id"] as JsonPrimitive).content }
        return LoadedScenario(scenario, runDirectory.resolve("chat.json"), sha256 = "", itemSha256 = emptyMap(), itemJson = itemJson)
    }

    private class FakePreflightFixes(private val sessionIdsOfferingTools: Set<String>) : PreflightFixes {
        override fun isToolOffered(sessionId: String, tool: String): Boolean = sessionId in sessionIdsOfferingTools

        override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String? = null

        override suspend fun enablePluginForRun(pluginId: String, sessionId: String, probeTool: String, runId: String): String? = null

        override suspend fun addActiveRun(runId: String) = Unit

        override suspend fun restorePlugins(runId: String): List<String> = emptyList()

        override suspend fun addAdbReverse(deviceSerial: String, services: ExternalServices): AdbReverse? = null

        override suspend fun removeAdbReverse(reverse: AdbReverse, services: ExternalServices): Boolean = false

        override suspend fun isAndroidPackageInstalled(deviceSerial: String, androidPackage: String, services: ExternalServices): Boolean? = null
    }

    /** Plugins already on in the host, whose tools a session offers once [areToolsOffered] says so. */
    private class ToolsOfferedLaterPreflightFixes(private val areToolsOffered: () -> Boolean) : PreflightFixes {
        override fun isToolOffered(sessionId: String, tool: String): Boolean = areToolsOffered()

        override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String? = null

        override suspend fun enablePluginForRun(pluginId: String, sessionId: String, probeTool: String, runId: String): String? = null

        override suspend fun addActiveRun(runId: String) = Unit

        override suspend fun restorePlugins(runId: String): List<String> = emptyList()

        override suspend fun addAdbReverse(deviceSerial: String, services: ExternalServices): AdbReverse? = null

        override suspend fun removeAdbReverse(reverse: AdbReverse, services: ExternalServices): Boolean = false

        override suspend fun isAndroidPackageInstalled(deviceSerial: String, androidPackage: String, services: ExternalServices): Boolean? = null
    }

    /** Offers a plugin's tools only once a run has turned the plugin on. */
    private class PluginEnablingPreflightFixes : PreflightFixes {
        val enabledPluginIds = mutableSetOf<String>()

        override fun isToolOffered(sessionId: String, tool: String): Boolean = enabledPluginIds.any { tool.startsWith("$it.") }

        override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String? = null

        override suspend fun enablePluginForRun(pluginId: String, sessionId: String, probeTool: String, runId: String): String {
            enabledPluginIds += pluginId
            return "enabled $pluginId"
        }

        override suspend fun addActiveRun(runId: String) = Unit

        override suspend fun restorePlugins(runId: String): List<String> = emptyList()

        override suspend fun addAdbReverse(deviceSerial: String, services: ExternalServices): AdbReverse? = null

        override suspend fun removeAdbReverse(reverse: AdbReverse, services: ExternalServices): Boolean = false

        override suspend fun isAndroidPackageInstalled(deviceSerial: String, androidPackage: String, services: ExternalServices): Boolean? = null
    }

    /**
     * Adds an `adb reverse` for every device it is asked to, and records which devices it added one
     * for and which ones it removed. Every device has [installedAndroidPackages] installed.
     */
    private class AdbReverseRecordingPreflightFixes(private val installedAndroidPackages: Set<String>) : PreflightFixes {
        val addedDeviceSerials = mutableListOf<String>()
        val removedReverses = mutableListOf<AdbReverse>()

        override fun isToolOffered(sessionId: String, tool: String): Boolean = true

        override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String? = null

        override suspend fun enablePluginForRun(pluginId: String, sessionId: String, probeTool: String, runId: String): String? = null

        override suspend fun addActiveRun(runId: String) = Unit

        override suspend fun restorePlugins(runId: String): List<String> = emptyList()

        override suspend fun addAdbReverse(deviceSerial: String, services: ExternalServices): AdbReverse {
            addedDeviceSerials += deviceSerial
            return AdbReverse(deviceSerial, AGENT_PORT)
        }

        override suspend fun removeAdbReverse(reverse: AdbReverse, services: ExternalServices): Boolean = removedReverses.add(reverse)

        override suspend fun isAndroidPackageInstalled(deviceSerial: String, androidPackage: String, services: ExternalServices): Boolean = androidPackage in installedAndroidPackages
    }

    /** Describes its device only while Mirror is on, as Mirror's device list answers only then. */
    private class DeviceDescribedWhileMirrorOnTarget(private val fixes: PluginEnablingPreflightFixes) : FakeScenarioTarget() {
        override suspend fun describeEnvironment(): JsonObject = JsonObject(
            if ("com.kitakkun.jetwhale.mirror" in fixes.enabledPluginIds) mapOf("device" to JsonPrimitive(DEVICE_SERIAL)) else emptyMap(),
        )
    }

    /** A device that Mirror answers for but does not list. */
    private class UnlistedDeviceTarget : FakeScenarioTarget() {
        override suspend fun isDeviceListed(): Boolean = false
    }

    private object NothingTarget : ScenarioTarget {
        override suspend fun capabilities(): Set<String> = emptySet()
        override suspend fun isSessionConnected(): Boolean = true
        override suspend fun isDeviceListed(): Boolean? = null
        override suspend fun describeEnvironment(): JsonObject = JsonObject(emptyMap())
        override suspend fun captureNodeTree(): NodeTreeCapture = NodeTreeCapture.Unavailable("none")
        override suspend fun performNodeAction(node: TargetNode, action: NodeActionRequest): TargetResult = TargetResult.Refused("none")
        override suspend fun tap(x: Int, y: Int): TargetResult = TargetResult.Refused("none")
        override suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int?): TargetResult = TargetResult.Refused("none")
        override suspend fun typeText(text: String): TargetResult = TargetResult.Refused("none")
        override suspend fun pressButton(button: String): TargetResult = TargetResult.Refused("none")
        override suspend fun callTool(tool: String, arguments: JsonObject): TargetResult = TargetResult.Refused("none")
        override suspend fun markRequests(): RequestMark = RequestMark(afterId = null, sinceEpochMillis = 0)
        override suspend fun requestsSince(mark: RequestMark): RequestLog = RequestLog.Unavailable("none")
        override suspend fun startVideo(): TargetResult = TargetResult.Refused("none")
        override suspend fun stopVideo(destination: Path): Path? = null
        override suspend fun collectEvidence(fromEpochMillis: Long, toEpochMillis: Long, outputDirectory: Path): List<CollectedEvidence> = emptyList()
        override suspend fun restoreHostState(): List<String> = emptyList()
    }
}

private const val DEVICE_SERIAL = "emulator-5554"
private const val ANDROID_PACKAGE = "com.example.app"
private const val AGENT_PORT = 5080
private val MINUTE_PREFLIGHT_BUDGET_CONFIG = assertNotNull(AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "preflight": {"timeoutMillis": 60000}}""")).value)
