package com.kitakkun.jetwhale.plugins.mirror.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.milliseconds

internal const val TOOL_PREFIX = "com.kitakkun.jetwhale.mirror"

internal const val DEVICE_ID_DESCRIPTION = "Device id from $TOOL_PREFIX.listDevices. Omit it to use the device selected in the mirror."

/** What the MCP commands can see and do; [DeviceMirror] is the real one. */
internal interface MirrorDevices {
    val selectedId: MirrorDeviceId?

    suspend fun refresh(): List<MirrorDevice>

    /** The device [deviceId] names, or the selected one when it is null. */
    fun resolve(deviceId: MirrorDeviceId?): MirrorDevice

    /** Saves a screenshot of [device] into the captures. */
    suspend fun saveScreenshot(device: MirrorDevice): Capture

    suspend fun startRecording(device: MirrorDevice)

    /**
     * Starts recording each of [deviceIds] at once, or, when it is null, every device that can record
     * and is not recording yet. A device that fails to start leaves the others recording.
     */
    suspend fun startRecordings(deviceIds: List<MirrorDeviceId>?): List<RecordingResult>

    /**
     * Stops [deviceId]'s recording and adds it to the captures. Null stops the one recording running,
     * and is refused while several run.
     */
    suspend fun stopRecording(deviceId: MirrorDeviceId?): Capture

    /** Stops each of [deviceIds]' recordings at once, or every running one when it is null. */
    suspend fun stopRecordings(deviceIds: List<MirrorDeviceId>?): List<RecordingResult>

    fun listCaptures(deviceId: MirrorDeviceId?, kind: CaptureKind?, sinceEpochMillis: Long?): List<Capture>
}

@OptIn(ExperimentalJetWhaleApi::class)
internal fun okResult(): JetWhaleMcpResult = JetWhaleMcpResult.json(buildJsonObject { put("ok", true) })

/** Runs a device operation for a tool, turning a refusal into an answer the caller can act on. */
@OptIn(ExperimentalJetWhaleApi::class)
internal suspend fun <T> deviceOperation(operation: suspend () -> T): T = try {
    operation()
} catch (e: DeviceControlException) {
    throw JetWhaleMcpArgumentException(e.message.orEmpty())
}

/** The device [deviceId] names, or the selected one when it is null, refusing one that takes no input and a point ([x], [y]) that is not on its screen. */
@OptIn(ExperimentalJetWhaleApi::class)
internal suspend fun MirrorDevices.resolveDeviceToPressAt(deviceId: String?, x: Int, y: Int): MirrorDevice {
    if (x < 0 || y < 0) throw JetWhaleMcpArgumentException("coordinates must not be negative (got x=$x, y=$y)")
    val device = deviceOperation { resolve(deviceId?.let(::MirrorDeviceId)) }
    device.controller.capabilities.inputRefusal?.let { throw JetWhaleMcpArgumentException(it) }
    val screen = deviceOperation(device.controller::screenSize)
    if (x >= screen.width || y >= screen.height) throw JetWhaleMcpArgumentException("the point is off the ${screen.width}x${screen.height} screen (got x=$x, y=$y)")
    return device
}

/**
 * How long the XR emulator takes to show its view after a turn or a recenter. The XR view tools wait
 * this long before they answer, so that a screenshot taken next shows the new view, and a turn sent
 * next is not undone by a recenter the emulator has yet to apply.
 */
internal val XR_VIEW_SETTLE_TIME = 250.milliseconds

/** [device]'s XR view, refusing a device without one. */
@OptIn(ExperimentalJetWhaleApi::class)
internal fun requireXrViewController(device: MirrorDevice): XrViewController = device.controller as? XrViewController
    ?: throw JetWhaleMcpArgumentException("${device.name} has no XR view to move; only an Android XR emulator that takes input has one, and $TOOL_PREFIX.listDevices says why a device takes none")
