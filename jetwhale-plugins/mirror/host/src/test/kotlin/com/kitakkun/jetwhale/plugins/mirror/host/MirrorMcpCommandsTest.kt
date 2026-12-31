package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.AiOperatedUiTargetsReporter
import com.kitakkun.jetwhale.host.sdk.InternalJetWhaleHostApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpContent
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val IPHONE_REFUSAL = "driving an iPhone needs your Apple development team"

@OptIn(ExperimentalJetWhaleApi::class)
class MirrorMcpCommandsTest {
    private val emulator = FakeController(DeviceCapabilities(inputRefusal = null, buttons = listOf(DeviceButton.Home, DeviceButton.Back), recording = true, screenPower = true))
    private val iphone = FakeController(DeviceCapabilities(inputRefusal = IPHONE_REFUSAL, buttons = emptyList(), recording = false, screenPower = false), refusal = IPHONE_REFUSAL)
    private val mirror = FakeMirrorDevices(
        listOf(
            MirrorDevice(DeviceListing(MirrorDeviceId("emulator-5554"), "Pixel 9", DeviceKind.AndroidEmulator, osVersion = null), emulator),
            MirrorDevice(DeviceListing(MirrorDeviceId("00008110"), "iPhone 13", DeviceKind.IosDevice, osVersion = "iOS 26.6.1"), iphone),
        ),
    )

    @Test
    fun `listDevices tells an iPhone that takes no input, and why, from a device that takes input`() {
        val devices = ListDevicesCommand(mirror).structuredAnswer().getValue("devices").jsonArray.map(JsonElement::jsonObject)

        val phone = devices.single { it.getValue("deviceId").jsonPrimitive.content == "00008110" }
        assertEquals("iOS", phone.getValue("platform").jsonPrimitive.content)
        assertFalse(phone.getValue("input").jsonPrimitive.boolean)
        assertEquals(IPHONE_REFUSAL, phone.getValue("inputUnavailableReason").jsonPrimitive.content)
        val android = devices.single { it.getValue("deviceId").jsonPrimitive.content == "emulator-5554" }
        assertTrue(android.getValue("input").jsonPrimitive.boolean)
        assertFalse("inputUnavailableReason" in android)
    }

    @Test
    fun `listDevices reports whether an Android screen is on and says nothing of an iPhone's`() {
        emulator.power = ScreenPower(awake = false, locked = true)

        val devices = ListDevicesCommand(mirror).structuredAnswer().getValue("devices").jsonArray.map(JsonElement::jsonObject)

        val android = devices.single { it.getValue("deviceId").jsonPrimitive.content == "emulator-5554" }
        assertFalse(android.getValue("screenOn").jsonPrimitive.boolean)
        assertTrue(android.getValue("locked").jsonPrimitive.boolean)
        assertFalse("screenOn" in devices.single { it.getValue("deviceId").jsonPrimitive.content == "00008110" })
    }

    @Test
    fun `setScreen turns an Android screen off and answers the state it leaves`() {
        val answer = SetScreenCommand(mirror).structuredAnswer(buildJsonObject { put("on", false) })

        assertEquals(listOf("sleep"), emulator.calls)
        assertFalse(answer.getValue("screenOn").jsonPrimitive.boolean)
    }

    @Test
    fun `setScreen on an iPhone is refused with the reason`() {
        val failure = assertFailsWith<JetWhaleMcpArgumentException> {
            SetScreenCommand(mirror).structuredAnswer(
                buildJsonObject {
                    put("deviceId", "00008110")
                    put("on", true)
                },
            )
        }

        assertEquals(NO_SCREEN_POWER, failure.message)
    }

    @Test
    fun `a tap reaches the selected device when no device is named`() {
        TapCommand(mirror).structuredAnswer(
            buildJsonObject {
                put("x", 10)
                put("y", 20)
            },
        )

        assertEquals(listOf("tap 10,20"), emulator.calls)
    }

    @Test
    fun `a tap on a physical iPhone is refused with the reason and without asking for its screen size`() {
        val failure = assertFailsWith<JetWhaleMcpArgumentException> {
            TapCommand(mirror).structuredAnswer(
                buildJsonObject {
                    put("deviceId", "00008110")
                    put("x", 10)
                    put("y", 20)
                },
            )
        }

        assertEquals(IPHONE_REFUSAL, failure.message)
        assertEquals(0, iphone.screenSizeQueries)
    }

    @Test
    fun `text for an iPhone that takes no input is refused with the reason before it reaches the device`() {
        val failure = assertFailsWith<JetWhaleMcpArgumentException> {
            InputTextCommand(mirror).structuredAnswer(
                buildJsonObject {
                    put("deviceId", "00008110")
                    put("text", "hello")
                },
            )
        }

        assertEquals(IPHONE_REFUSAL, failure.message)
        assertEquals(0, iphone.inputAttempts)
    }

    @Test
    fun `keepRunnerAlive refuses a device no XCTest runner drives, and minutes out of range`() {
        val android = assertFailsWith<JetWhaleMcpArgumentException> {
            KeepRunnerAliveCommand(mirror).structuredAnswer(
                buildJsonObject {
                    put("deviceId", "emulator-5554")
                    put("minutes", 30)
                },
            )
        }
        val tooLong = assertFailsWith<JetWhaleMcpArgumentException> {
            KeepRunnerAliveCommand(mirror).structuredAnswer(
                buildJsonObject {
                    put("deviceId", "emulator-5554")
                    put("minutes", 121)
                },
            )
        }

        assertEquals("Pixel 9 is not driven through an XCTest runner; only iOS simulators and devices are", android.message)
        assertEquals("minutes must be from 0 to 120 (got 121)", tooLong.message)
    }

    @Test
    fun `a tap off the screen never reaches the device`() {
        val refused = listOf(1080 to 600, 540 to 2400).map { (x, y) ->
            runCatching {
                TapCommand(mirror).structuredAnswer(
                    buildJsonObject {
                        put("x", x)
                        put("y", y)
                    },
                )
            }.exceptionOrNull()
        }

        assertTrue(refused.all { it is JetWhaleMcpArgumentException }, refused.toString())
        assertEquals(emptyList(), emulator.calls)
    }

    @Test
    fun `a long press holds for the duration given, or long enough for a context menu when none is`() {
        LongPressCommand(mirror).run(longPress(x = 10, durationMillis = null))
        LongPressCommand(mirror).run(longPress(x = 10, durationMillis = 2_000))

        assertEquals(listOf("long press 10,20 for 800", "long press 10,20 for 2000"), emulator.calls)
    }

    @Test
    fun `a long press off the screen, without a duration or longer than any test needs never reaches the device`() {
        val refused = listOf(
            longPress(x = -1, durationMillis = null),
            longPress(x = 1080, durationMillis = null),
            longPress(x = 10, durationMillis = 0),
            longPress(x = 10, durationMillis = 10_001),
        ).map { arguments -> runCatching { LongPressCommand(mirror).run(arguments) }.exceptionOrNull() }

        assertTrue(refused.all { it is JetWhaleMcpArgumentException }, refused.toString())
        assertEquals(emptyList(), emulator.calls)
    }

    @Test
    fun `a swipe passes both ends and the duration in order`() {
        SwipeCommand(mirror).structuredAnswer(
            buildJsonObject {
                put("fromX", 1)
                put("fromY", 2)
                put("toX", 3)
                put("toY", 4)
                put("durationMillis", 500)
            },
        )

        assertEquals(listOf("swipe 1,2 -> 3,4 in 500"), emulator.calls)
    }

    @Test
    fun `a swipe with a negative point, a bad duration or an end off the screen never reaches the device`() {
        val refused = listOf(
            swipe(fromX = -1, toY = 600, durationMillis = null),
            swipe(fromX = 540, toY = 600, durationMillis = -5),
            swipe(fromX = 540, toY = 600, durationMillis = 60_000),
            swipe(fromX = 1080, toY = 600, durationMillis = null),
            swipe(fromX = 540, toY = 2400, durationMillis = null),
        ).map { arguments -> runCatching { SwipeCommand(mirror).structuredAnswer(arguments) }.exceptionOrNull() }

        assertTrue(refused.all { it is JetWhaleMcpArgumentException }, refused.toString())
        assertEquals(emptyList(), emulator.calls)
    }

    @Test
    fun `a swipe on a physical iPhone is refused without asking for its screen size`() {
        val failure = assertFailsWith<JetWhaleMcpArgumentException> {
            SwipeCommand(mirror).structuredAnswer(
                buildJsonObject {
                    put("deviceId", "00008110")
                    put("fromX", 10)
                    put("fromY", 20)
                    put("toX", 10)
                    put("toY", 200)
                },
            )
        }

        assertEquals(IPHONE_REFUSAL, failure.message)
        assertEquals(0, iphone.screenSizeQueries)
    }

    @Test
    fun `a negative swipe is refused before the device is looked up`() {
        val failure = assertFailsWith<JetWhaleMcpArgumentException> {
            SwipeCommand(mirror).structuredAnswer(
                buildJsonObject {
                    put("deviceId", "nope")
                    put("fromX", -1)
                    put("fromY", 0)
                    put("toX", 0)
                    put("toY", 0)
                },
            )
        }

        assertTrue("negative" in failure.message.orEmpty())
    }

    @Test
    fun `an unknown device is refused with a pointer to listDevices`() {
        val failure = assertFailsWith<JetWhaleMcpArgumentException> {
            PressButtonCommand(mirror).structuredAnswer(
                buildJsonObject {
                    put("deviceId", "nope")
                    put("button", "Home")
                },
            )
        }

        assertTrue("listDevices" in failure.message.orEmpty())
    }

    @Test
    fun `stopping when nothing records is refused`() {
        assertFailsWith<JetWhaleMcpArgumentException> { StopRecordingCommand(mirror).structuredAnswer() }
    }

    @Test
    fun `startRecording with all starts every device at once and reports each device's result`() {
        val results = StartRecordingCommand(mirror).structuredAnswer(buildJsonObject { put("all", true) }).getValue("results").jsonArray.map(JsonElement::jsonObject)

        assertEquals(listOf<List<MirrorDeviceId>?>(null), mirror.recordingRequests)
        assertEquals(listOf("started", "failed"), results.map { it.getValue("status").jsonPrimitive.content })
        assertEquals("cannot record", results[1].getValue("reason").jsonPrimitive.content)
    }

    @Test
    fun `startRecording that starts no device is a failed call that still names each device's reason`() {
        val result = StartRecordingCommand(mirror).answer(buildJsonObject { put("deviceIds", buildJsonArray { add("00008110") }) })

        assertTrue(result.isError)
        assertEquals("Every device failed:\n- 00008110: cannot record", result.text())
    }

    @Test
    fun `startRecording with all while every device records already or none can is a failed call`() {
        mirror.recordAllDeviceIds = emptyList()

        val result = StartRecordingCommand(mirror).answer(buildJsonObject { put("all", true) })

        assertTrue(result.isError)
        assertTrue("no device to start" in result.text(), result.text())
    }

    @Test
    fun `an empty deviceIds is refused before any recording starts or stops`() {
        val emptyDeviceIdsArguments = buildJsonObject { put("deviceIds", buildJsonArray { }) }

        assertFailsWith<JetWhaleMcpArgumentException> { StartRecordingCommand(mirror).answer(emptyDeviceIdsArguments) }
        assertFailsWith<JetWhaleMcpArgumentException> { StopRecordingCommand(mirror).answer(emptyDeviceIdsArguments) }
        assertEquals(emptyList(), mirror.recordingRequests)
    }

    @Test
    fun `stopRecording with all while nothing records is a failed call`() {
        mirror.runningRecordings = emptyList()

        val result = StopRecordingCommand(mirror).answer(buildJsonObject { put("all", true) })

        assertTrue(result.isError)
        assertTrue("no recording to stop" in result.text(), result.text())
    }

    @Test
    fun `captureScreenshot answers with the saved file and adds the PNG only when asked`() {
        val png = File.createTempFile("screenshot", ".png").apply {
            deleteOnExit()
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        }
        mirror.screenshot = recording.copy(file = png, info = recording.info.copy(kind = CaptureKind.Screenshot, durationMillis = null))

        val pathOnlyResult = CaptureScreenshotCommand(mirror).answer(buildJsonObject { })
        val pathAndImageResult = CaptureScreenshotCommand(mirror).answer(buildJsonObject { put("includeImage", true) })

        assertEquals(png.absolutePath, pathOnlyResult.structuredContent?.getValue("path")?.jsonPrimitive?.content)
        assertEquals(emptyList(), pathOnlyResult.content.filterIsInstance<JetWhaleMcpContent.Image>())
        assertEquals(pathOnlyResult.structuredContent, pathAndImageResult.structuredContent)
        val image = pathAndImageResult.content.filterIsInstance<JetWhaleMcpContent.Image>().single()
        assertEquals("image/png", image.mimeType)
        assertEquals(png.readBytes().toList(), image.data.toList())
    }

    @Test
    fun `startRecording with deviceIds starts just those`() {
        StartRecordingCommand(mirror).structuredAnswer(buildJsonObject { put("deviceIds", buildJsonArray { add("emulator-5554") }) })

        assertEquals(listOf<List<MirrorDeviceId>?>(listOf(MirrorDeviceId("emulator-5554"))), mirror.recordingRequests)
    }

    @Test
    fun `startRecording refuses a device together with all`() {
        assertFailsWith<JetWhaleMcpArgumentException> {
            StartRecordingCommand(mirror).structuredAnswer(
                buildJsonObject {
                    put("deviceId", "emulator-5554")
                    put("all", true)
                },
            )
        }
        assertEquals(emptyList(), mirror.recordingRequests)
    }

    @Test
    fun `stopRecording with all reports each saved file`() {
        val result = StopRecordingCommand(mirror).structuredAnswer(buildJsonObject { put("all", true) }).getValue("results").jsonArray.single().jsonObject

        assertEquals("stopped", result.getValue("status").jsonPrimitive.content)
        assertEquals(recording.file.absolutePath, result.getValue("path").jsonPrimitive.content)
    }

    @Test
    fun `listCaptures passes its filters on and reports each capture's file, device and length`() {
        val captures = ListCapturesCommand(mirror).structuredAnswer(
            buildJsonObject {
                put("deviceId", "emulator-5554")
                put("kind", "Recording")
                put("since", 1_789_000_000_000)
            },
        ).getValue("captures").jsonArray.map(JsonElement::jsonObject)

        assertEquals(listOf(CaptureQuery(MirrorDeviceId("emulator-5554"), CaptureKind.Recording, 1_789_000_000_000)), mirror.captureQueries)
        val capture = captures.single()
        assertEquals(File("/captures/Pixel-9-0a1b2c3d/2026-09-25/123005-recording.mp4").absolutePath, capture.getValue("path").jsonPrimitive.content)
        assertEquals("Recording", capture.getValue("kind").jsonPrimitive.content)
        assertEquals(12_400, capture.getValue("durationMillis").jsonPrimitive.long)
    }

    @Test
    fun `turnXrView turns an XR emulator's view by the degrees given, and refuses a turn over the top`() {
        val xrEmulator = FakeXrController()
        val xrMirror = FakeMirrorDevices(listOf(MirrorDevice(DeviceListing(MirrorDeviceId("emulator-5556"), "Android XR", DeviceKind.AndroidXrEmulator, osVersion = null), xrEmulator)))

        TurnXrViewCommand(xrMirror).structuredAnswer(buildJsonObject { put("rightDegrees", -30) })
        val overTheTop = assertFailsWith<JetWhaleMcpArgumentException> { TurnXrViewCommand(xrMirror).structuredAnswer(buildJsonObject { put("upDegrees", 91) }) }

        assertEquals(listOf("turn right -30.0 up 0.0"), xrEmulator.calls)
        assertEquals("upDegrees must be from -90 to 90 (got 91)", overTheTop.message)
    }

    @Test
    fun `moveXrView moves an XR emulator's view by the centimeters given, and refuses a move out of the scene`() {
        val xrEmulator = FakeXrController()
        val xrMirror = FakeMirrorDevices(listOf(MirrorDevice(DeviceListing(MirrorDeviceId("emulator-5556"), "Android XR", DeviceKind.AndroidXrEmulator, osVersion = null), xrEmulator)))

        MoveXrViewCommand(xrMirror).run(
            buildJsonObject {
                put("forwardCentimeters", 50)
                put("rightCentimeters", -25)
            },
        )
        val outOfTheScene = assertFailsWith<JetWhaleMcpArgumentException> { MoveXrViewCommand(xrMirror).run(buildJsonObject { put("upCentimeters", 501) }) }

        assertEquals(listOf("move right -0.25 up 0.0 forward 0.5"), xrEmulator.calls)
        assertEquals("upCentimeters must be from -500 to 500 (got 501)", outOfTheScene.message)
    }

    @Test
    fun `the XR view tools refuse a device without an XR view, naming the one that has it`() {
        val refused = listOf(
            TurnXrViewCommand(mirror) to buildJsonObject { put("rightDegrees", 30) },
            MoveXrViewCommand(mirror) to buildJsonObject { put("forwardCentimeters", 50) },
            RecenterXrViewCommand(mirror) to buildJsonObject { },
            SetXrPassthroughCommand(mirror) to buildJsonObject { put("on", true) },
        ).map { (command, arguments) -> assertFailsWith<JetWhaleMcpArgumentException> { command.structuredAnswer(arguments) }.message }

        assertTrue(refused.all { it == "Pixel 9 has no XR view to move; only an Android XR emulator that takes input has one, and $TOOL_PREFIX.listDevices says why a device takes none" }, refused.toString())
        assertEquals(emptyList(), emulator.calls)
    }

    @Test
    fun `setXrPassthrough answers the passthrough it leaves, and listDevices reports it for an XR emulator only`() {
        val xrEmulator = FakeXrController()
        val xrMirror = FakeMirrorDevices(
            listOf(
                MirrorDevice(DeviceListing(MirrorDeviceId("emulator-5556"), "Android XR", DeviceKind.AndroidXrEmulator, osVersion = null), xrEmulator),
                MirrorDevice(DeviceListing(MirrorDeviceId("emulator-5554"), "Pixel 9", DeviceKind.AndroidEmulator, osVersion = null), emulator),
            ),
        )

        val answer = SetXrPassthroughCommand(xrMirror).structuredAnswer(buildJsonObject { put("on", true) })
        val devices = ListDevicesCommand(xrMirror).structuredAnswer().getValue("devices").jsonArray.map(JsonElement::jsonObject)

        assertTrue(answer.getValue("passthrough").jsonPrimitive.boolean)
        assertTrue(devices.single { it.getValue("deviceId").jsonPrimitive.content == "emulator-5556" }.getValue("passthrough").jsonPrimitive.boolean)
        assertEquals("XR emulator", devices.single { it.getValue("deviceId").jsonPrimitive.content == "emulator-5556" }.getValue("kind").jsonPrimitive.content)
        assertFalse("passthrough" in devices.single { it.getValue("deviceId").jsonPrimitive.content == "emulator-5554" })
    }

    @Test
    fun `listCaptures without filters asks for every device's captures`() {
        ListCapturesCommand(mirror).structuredAnswer()

        assertEquals(listOf(CaptureQuery(deviceId = null, kind = null, sinceEpochMillis = null)), mirror.captureQueries)
    }

    @Test
    fun `pressButton marks only the button it presses`() {
        val marked = PressButtonCommand(mirror).markedTargets(buildJsonObject { put("button", "home") })

        assertEquals(listOf<Any>(MirrorUiTarget.HardwareButton(DeviceButton.Home)), marked)
    }

    @Test
    fun `a tap, a long press and a swipe mark the live view`() {
        val tapMarked = TapCommand(mirror).markedTargets(
            buildJsonObject {
                put("x", 10)
                put("y", 20)
            },
        )
        val swipeMarked = SwipeCommand(mirror).markedTargets(swipe(fromX = 540, toY = 600, durationMillis = null))
        val longPressMarked = LongPressCommand(mirror).markedTargets(longPress(x = 10, durationMillis = null))

        assertEquals(listOf<Any>(MirrorUiTarget.LiveView), tapMarked)
        assertEquals(listOf<Any>(MirrorUiTarget.LiveView), longPressMarked)
        assertEquals(listOf<Any>(MirrorUiTarget.LiveView), swipeMarked)
    }

    @Test
    fun `every other command marks the control a user would use for the same thing, and keepRunnerAlive marks none`() {
        assertEquals(listOf<Any>(MirrorUiTarget.DevicePicker), ListDevicesCommand(mirror).markedTargets(buildJsonObject { }))
        assertEquals(listOf<Any>(MirrorUiTarget.ScreenPowerButton), SetScreenCommand(mirror).markedTargets(buildJsonObject { put("on", false) }))
        assertEquals(listOf<Any>(MirrorUiTarget.TextInput), InputTextCommand(mirror).markedTargets(buildJsonObject { put("text", "milk") }))
        assertEquals(listOf<Any>(MirrorUiTarget.ScreenshotButton), CaptureScreenshotCommand(mirror).markedTargets(buildJsonObject { }))
        assertEquals(listOf<Any>(MirrorUiTarget.RecordingButton), StartRecordingCommand(mirror).markedTargets(buildJsonObject { }))
        assertEquals(listOf<Any>(MirrorUiTarget.RecordingButton), StopRecordingCommand(mirror).markedTargets(buildJsonObject { put("all", true) }))
        assertEquals(listOf<Any>(MirrorUiTarget.CaptureList), ListCapturesCommand(mirror).markedTargets(buildJsonObject { }))
        assertEquals(listOf<Any>(MirrorUiTarget.XrLookAroundButton), TurnXrViewCommand(mirror).markedTargets(buildJsonObject { put("rightDegrees", 30) }))
        assertEquals(listOf<Any>(MirrorUiTarget.XrLookAroundButton), MoveXrViewCommand(mirror).markedTargets(buildJsonObject { put("forwardCentimeters", 50) }))
        assertEquals(listOf<Any>(MirrorUiTarget.XrRecenterButton), RecenterXrViewCommand(mirror).markedTargets(buildJsonObject { }))
        assertEquals(listOf<Any>(MirrorUiTarget.XrPassthroughButton), SetXrPassthroughCommand(mirror).markedTargets(buildJsonObject { put("on", true) }))
        assertEquals(emptyList(), KeepRunnerAliveCommand(mirror).markedTargets(buildJsonObject { put("minutes", 10) }))
    }
}

private fun longPress(x: Int, durationMillis: Int?) = buildJsonObject {
    put("x", x)
    put("y", 20)
    durationMillis?.let { put("durationMillis", it) }
}

private fun swipe(fromX: Int, toY: Int, durationMillis: Int?) = buildJsonObject {
    put("fromX", fromX)
    put("fromY", 1800)
    put("toX", 540)
    put("toY", toY)
    durationMillis?.let { put("durationMillis", it) }
}

@OptIn(ExperimentalJetWhaleApi::class)
private fun JetWhaleMcpCommand.answer(arguments: JsonObject): JetWhaleMcpResult = runBlocking { run(JetWhaleMcpArguments(arguments)) }

@OptIn(ExperimentalJetWhaleApi::class)
private fun JetWhaleMcpCommand.structuredAnswer(arguments: JsonObject = buildJsonObject { }): JsonObject = checkNotNull(answer(arguments).structuredContent)

@OptIn(ExperimentalJetWhaleApi::class)
private fun JetWhaleMcpResult.text(): String = (content.single() as JetWhaleMcpContent.Text).text

/** The targets the command marks while it runs, whether the device carries it out or refuses it. */
@OptIn(ExperimentalJetWhaleApi::class, InternalJetWhaleHostApi::class)
private fun JetWhaleMcpCommand.markedTargets(arguments: JsonObject): List<Any> {
    val marked = mutableListOf<Any>()
    val reporter = object : AiOperatedUiTargetsReporter() {
        override fun reportOperationStarted(targets: Set<Any>) {
            marked.addAll(targets)
        }

        override fun reportOperationEnded(targets: Set<Any>) = Unit
    }
    runBlocking(reporter) {
        try {
            execute(JetWhaleMcpArguments(arguments))
        } catch (_: JetWhaleMcpArgumentException) {
        }
    }
    return marked
}

private class FakeMirrorDevices(private val devices: List<MirrorDevice>) : MirrorDevices {
    override val selectedId: MirrorDeviceId = devices.first().id

    override suspend fun refresh(): List<MirrorDevice> = devices

    override fun resolve(deviceId: MirrorDeviceId?): MirrorDevice = devices.firstOrNull { it.id == (deviceId ?: selectedId) }
        ?: throw deviceControlError("no device has the id '$deviceId'; call $TOOL_PREFIX.listDevices")

    val captureQueries = mutableListOf<CaptureQuery>()

    var screenshot: Capture? = null

    override suspend fun saveScreenshot(device: MirrorDevice): Capture = screenshot ?: throw deviceControlError("no screenshot is set up for this test")

    override suspend fun startRecording(device: MirrorDevice) = Unit

    val recordingRequests = mutableListOf<List<MirrorDeviceId>?>()

    var recordAllDeviceIds: List<MirrorDeviceId> = devices.map(MirrorDevice::id)

    override suspend fun startRecordings(deviceIds: List<MirrorDeviceId>?): List<RecordingResult> {
        recordingRequests += deviceIds
        return (deviceIds ?: recordAllDeviceIds).map { id ->
            if (id == devices.first().id) RecordingResult.Started(deviceId = id, deviceName = "Pixel 9") else RecordingResult.Failed(deviceId = id, deviceName = id.value, reason = "cannot record")
        }
    }

    override suspend fun stopRecording(deviceId: MirrorDeviceId?): Capture = throw deviceControlError("no recording is running")

    var runningRecordings: List<Capture> = listOf(recording)

    override suspend fun stopRecordings(deviceIds: List<MirrorDeviceId>?): List<RecordingResult> = runningRecordings.map(RecordingResult::Saved)

    override fun listCaptures(deviceId: MirrorDeviceId?, kind: CaptureKind?, sinceEpochMillis: Long?): List<Capture> {
        captureQueries += CaptureQuery(deviceId, kind, sinceEpochMillis)
        return listOf(recording)
    }
}

private data class CaptureQuery(val deviceId: MirrorDeviceId?, val kind: CaptureKind?, val sinceEpochMillis: Long?)

private val recording = Capture(
    file = File("/captures/Pixel-9-0a1b2c3d/2026-09-25/123005-recording.mp4"),
    info = CaptureInfo(
        deviceId = MirrorDeviceId("emulator-5554"),
        deviceName = "Pixel 9",
        platform = "Android",
        deviceKind = "Emulator",
        osVersion = null,
        kind = CaptureKind.Recording,
        widthPx = 1080,
        heightPx = 2400,
        capturedAtEpochMillis = 1_790_000_000_000,
        durationMillis = 12_400,
    ),
)

private class FakeController(
    override val capabilities: DeviceCapabilities,
    private val refusal: String? = null,
) : DeviceController {
    val calls = mutableListOf<String>()

    override suspend fun captureScreenshot(): ByteArray = ByteArray(0)

    var screenSizeQueries = 0

    override suspend fun screenSize(): IntSize {
        screenSizeQueries++
        return IntSize(1080, 2400)
    }

    override suspend fun tap(x: Int, y: Int) = record("tap $x,$y")

    override suspend fun longPress(x: Int, y: Int, durationMillis: Int) = record("long press $x,$y for $durationMillis")

    override suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int) = record("swipe $fromX,$fromY -> $toX,$toY in $durationMillis")

    override suspend fun pressButton(button: DeviceButton) = record("press $button")

    override suspend fun inputText(text: String) = record("type $text")

    var power = ScreenPower(awake = true, locked = false)

    override suspend fun screenPower(): ScreenPower {
        if (!capabilities.screenPower) throw deviceControlError(NO_SCREEN_POWER)
        return power
    }

    override suspend fun wake() {
        if (!capabilities.screenPower) throw deviceControlError(NO_SCREEN_POWER)
        record("wake")
        power = ScreenPower(awake = true, locked = false)
    }

    override suspend fun sleep() {
        if (!capabilities.screenPower) throw deviceControlError(NO_SCREEN_POWER)
        record("sleep")
        power = ScreenPower(awake = false, locked = true)
    }

    override suspend fun startRecording(outputFile: File): DeviceRecording = throw deviceControlError("not recording in tests")

    override suspend fun openVideoStream(wanted: IntSize?): VideoStream = throw deviceControlError("no stream in tests")

    /** Every input that reached the controller, refused or not. */
    var inputAttempts = 0

    private fun record(call: String) {
        inputAttempts++
        refusal?.let { throw deviceControlError(it) }
        calls += call
    }
}

private class FakeXrController :
    DeviceController by FakeController(DeviceCapabilities(inputRefusal = null, buttons = listOf(DeviceButton.Home, DeviceButton.AllApps), recording = true, screenPower = true)),
    XrViewController {
    val calls = mutableListOf<String>()

    private var passthrough = false

    override suspend fun turnView(rightDegrees: Double, upDegrees: Double) {
        calls += "turn right $rightDegrees up $upDegrees"
    }

    override suspend fun turnViewWithDrag(dragFromInScreenWidths: Offset, dragToInScreenWidths: Offset) {
        calls += "drag $dragFromInScreenWidths -> $dragToInScreenWidths"
    }

    override suspend fun moveView(rightMeters: Double, upMeters: Double, forwardMeters: Double) {
        calls += "move right $rightMeters up $upMeters forward $forwardMeters"
    }

    override suspend fun recenterView() {
        calls += "recenter"
    }

    override suspend fun isPassthroughOn(): Boolean = passthrough

    override suspend fun setPassthrough(on: Boolean) {
        passthrough = on
    }
}
