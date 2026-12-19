package com.kitakkun.jetwhale.plugins.androiddevice.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleAdb
import com.kitakkun.jetwhale.host.sdk.JetWhaleAdbException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@OptIn(ExperimentalJetWhaleApi::class)
internal class ListDevicesCommand(private val adb: JetWhaleAdb) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.listDevices"
    override val description =
        "Lists the Android devices and emulators adb can see: [{serial, state, model, product, " +
            "transportId, isEmulator}]. Only a device in state \"device\" accepts commands; its " +
            "\"serial\" is what every other tool here takes. Start a QA run with this."

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val recordingAdb = RecordingAdb(adb)
        val result = try {
            recordingAdb.run("devices", "-l", timeout = AdbTimeouts.QUICK)
        } catch (e: JetWhaleAdbException) {
            return adbFailureResult(e, recordingAdb.invocations)
        }
        if (result.exitCode != 0) {
            return JetWhaleMcpResult.error(
                buildJsonObject {
                    put("ok", false)
                    put("error", "`adb devices -l` failed")
                    put("exitCode", result.exitCode)
                    put("output", result.output)
                    put("errorOutput", result.errorOutput)
                    put("adb", recordingAdb.invocations.toJson())
                }.toString(),
            )
        }
        val devices = parseAdbDevices(result.output)
        return JetWhaleMcpResult.json(
            buildJsonObject {
                putJsonArray("devices") {
                    devices.forEach { device ->
                        addJsonObject {
                            put("serial", device.serial)
                            put("state", device.connectionState)
                            put("model", device.model)
                            put("product", device.product)
                            put("transportId", device.transportId)
                            put("isEmulator", device.isEmulator)
                        }
                    }
                }
                put("adb", recordingAdb.invocations.toJson())
            },
        )
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class DeviceInfoCommand(adb: JetWhaleAdb) : AndroidDeviceCommand(adb) {
    override val name = "$TOOL_PREFIX.deviceInfo"
    override val description =
        "Reports what a device is and what its screen is: model, manufacturer, Android release and " +
            "SDK level, screen size in pixels as currently rotated, density, and current rotation " +
            "(0 = the natural orientation, which is portrait on a phone and landscape on most tablets; " +
            "1, 2, 3 = 90°, 180°, 270° from it). The size is what tap/swipe coordinates are validated against."

    override suspend fun executeOnDevice(arguments: JetWhaleMcpArguments, target: DeviceTarget): JetWhaleMcpResult {
        val properties = target.shell("getprop", timeout = AdbTimeouts.QUICK).let { if (it.exitCode == 0) parseGetProps(it.output) else emptyMap() }
        val space = target.readCoordinateSpace()

        return JetWhaleMcpResult.json(
            target.resultJson {
                put("state", target.device.connectionState)
                put("isEmulator", target.device.isEmulator)
                put("model", properties["ro.product.model"])
                put("manufacturer", properties["ro.product.manufacturer"])
                put("androidRelease", properties["ro.build.version.release"])
                put("sdkInt", properties["ro.build.version.sdk"]?.toIntOrNull())
                putJsonObject("screen") {
                    put("width", space.size?.width)
                    put("height", space.size?.height)
                    put("density", space.density)
                }
                put("rotation", space.rotation)
            },
        )
    }
}

/** adb's own `wait-for-device` waits forever, so the tool carries the deadline instead. */
private const val DEFAULT_WAIT_SECONDS = 60

@OptIn(ExperimentalJetWhaleApi::class)
internal class WaitForDeviceCommand(private val adb: JetWhaleAdb) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.waitForDevice"
    override val description =
        "Waits for a device to be connected and finished booting (sys.boot_completed=1), then " +
            "returns its serial. Use it after starting an emulator or rebooting a device, before " +
            "installing or launching anything. Without a serial it waits for any device, and fails " +
            "if more than one is connected once it is done waiting."

    private val serial by stringOrNull(SERIAL_DESCRIPTION)
    private val timeoutSeconds by intOrNull(
        "How long to wait, in seconds. Defaults to $DEFAULT_WAIT_SECONDS, because adb's own wait has no timeout at all and a stuck boot would hang the call forever.",
    )

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val serial = arguments[this.serial]
        val timeoutSeconds = arguments[timeoutSeconds] ?: DEFAULT_WAIT_SECONDS
        if (timeoutSeconds <= 0) throw JetWhaleMcpArgumentException("invalid timeoutSeconds: $timeoutSeconds (expected a positive integer)")
        val startedAt = TimeSource.Monotonic.markNow()

        val recordingAdb = RecordingAdb(adb)
        try {
            val budget = timeoutSeconds.seconds
            val serialArgs = if (serial == null) emptyArray() else arrayOf("-s", serial)
            val waitForDeviceResult = recordingAdb.run(*serialArgs, "wait-for-device", timeout = budget)
            if (waitForDeviceResult.exitCode != 0) {
                return JetWhaleMcpResult.error(
                    buildJsonObject {
                        put("ok", false)
                        put("error", "wait-for-device failed")
                        put("exitCode", waitForDeviceResult.exitCode)
                        put("output", waitForDeviceResult.output)
                        put("errorOutput", waitForDeviceResult.errorOutput)
                        put("adb", recordingAdb.invocations.toJson())
                    }.toString(),
                )
            }

            val device = resolveDevice(recordingAdb, serial)
            while (true) {
                val remaining = budget - startedAt.elapsedNow()
                if (!remaining.isPositive()) {
                    return JetWhaleMcpResult.error(
                        buildJsonObject {
                            put("ok", false)
                            put("error", "the device connected but sys.boot_completed did not become 1 within $timeoutSeconds seconds")
                            put("adb", recordingAdb.invocations.toJson())
                        }.toString(),
                    )
                }
                val bootCompletedResult = recordingAdb.run("-s", device.serial, "shell", "getprop", "sys.boot_completed", timeout = minOf(AdbTimeouts.QUICK, remaining))
                if (bootCompletedResult.exitCode == 0 && bootCompletedResult.output == "1") break
                delay(minOf(BOOT_POLL_INTERVAL, budget - startedAt.elapsedNow()))
            }

            return JetWhaleMcpResult.json(
                buildJsonObject {
                    put("ok", true)
                    put("serial", device.serial)
                    put("waitedMs", startedAt.elapsedNow().inWholeMilliseconds)
                    put("adb", recordingAdb.invocations.toJson())
                },
            )
        } catch (e: JetWhaleAdbException) {
            return adbFailureResult(e, recordingAdb.invocations)
        }
    }

    private companion object {
        val BOOT_POLL_INTERVAL = 1.seconds
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class WakeCommand(adb: JetWhaleAdb) : AndroidDeviceCommand(adb) {
    override val name = "$TOOL_PREFIX.wake"
    override val description =
        "Wakes the screen and dismisses the keyguard, so a screenshot shows the app rather than a " +
            "black screen or the lock screen. Safe to call when the device is already awake."

    override suspend fun executeOnDevice(arguments: JetWhaleMcpArguments, target: DeviceTarget): JetWhaleMcpResult {
        val wakeResult = target.shell("input", "keyevent", "KEYCODE_WAKEUP", timeout = AdbTimeouts.SHELL)
        target.failureResultIfFailed(wakeResult, "KEYCODE_WAKEUP was refused")?.let { return it }
        val dismissKeyguardResult = target.shell("wm", "dismiss-keyguard", timeout = AdbTimeouts.SHELL)
        target.failureResultIfFailed(dismissKeyguardResult, "wm dismiss-keyguard was refused")?.let { return it }
        return target.successResult()
    }
}

/**
 * The rotations `settings put system user_rotation` accepts, plus letting the sensor decide. Each is
 * relative to the display's natural orientation, which is portrait on a phone and landscape on most
 * tablets.
 */
internal enum class DeviceRotation(val userRotation: Int?) {
    ROTATION_0(0),
    ROTATION_90(1),
    ROTATION_180(2),
    ROTATION_270(3),

    /** Hands rotation back to the accelerometer. */
    AUTO(null),
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class SetRotationCommand(adb: JetWhaleAdb) : AndroidDeviceCommand(adb) {
    override val name = "$TOOL_PREFIX.setRotation"
    override val description =
        "Pins the screen to a rotation, or hands it back to the accelerometer with AUTO. Pinning " +
            "keeps a QA run reproducible: an unpinned device rotates under the test and invalidates " +
            "every coordinate taken from an earlier screenshot."

    private val rotation by enum(
        "The rotation to pin the screen to, from the display's natural orientation (portrait on a phone, " +
            "landscape on most tablets; deviceInfo reports the current one), or AUTO to follow the sensor again.",
        DeviceRotation.entries,
    )

    override suspend fun executeOnDevice(arguments: JetWhaleMcpArguments, target: DeviceTarget): JetWhaleMcpResult {
        val rotation = arguments[rotation]
        val accelerometerRotation = if (rotation == DeviceRotation.AUTO) "1" else "0"
        val toggled = target.shell("settings", "put", "system", "accelerometer_rotation", accelerometerRotation, timeout = AdbTimeouts.SHELL)
        target.failureResultIfFailed(toggled, "could not write accelerometer_rotation")?.let { return it }

        rotation.userRotation?.let { userRotation ->
            val applied = target.shell("settings", "put", "system", "user_rotation", userRotation.toString(), timeout = AdbTimeouts.SHELL)
            target.failureResultIfFailed(applied, "could not write user_rotation")?.let { return it }
        }
        return target.successResult {
            put("rotation", rotation.name)
            put("userRotation", rotation.userRotation)
        }
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class SetAnimationsCommand(adb: JetWhaleAdb) : AndroidDeviceCommand(adb) {
    override val name = "$TOOL_PREFIX.setAnimations"
    override val description =
        "Turns the system's window, transition and animator scales on or off. Turning them off makes " +
            "a QA run stable: a screenshot taken mid-transition otherwise catches a half-drawn screen."

    private val enabled by boolean("true restores the scales to 1, false sets all three to 0.")

    override suspend fun executeOnDevice(arguments: JetWhaleMcpArguments, target: DeviceTarget): JetWhaleMcpResult {
        val scale = if (arguments[enabled]) "1" else "0"
        for (setting in ANIMATION_SETTINGS) {
            val result = target.shell("settings", "put", "global", setting, scale, timeout = AdbTimeouts.SHELL)
            target.failureResultIfFailed(result, "could not write $setting")?.let { return it }
        }
        return target.successResult {
            put("scale", scale.toInt())
            put("settings", JsonArray(ANIMATION_SETTINGS.map(::JsonPrimitive)))
        }
    }

    private companion object {
        val ANIMATION_SETTINGS = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
    }
}
