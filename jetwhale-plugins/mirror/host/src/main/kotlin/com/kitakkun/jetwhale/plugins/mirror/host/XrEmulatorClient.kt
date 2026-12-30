package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Clients for the running Android XR emulators' gRPC endpoints; one HTTP/2 client serves them all. */
internal class XrEmulatorClients(private val grpcEndpoints: EmulatorGrpcEndpoints) {
    private val httpClient = OkHttpClient.Builder().protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE)).build()

    /** Why the XR emulator with [serial] takes no input over gRPC as it was started, with how to start it instead, or null when it does. */
    suspend fun inputRefusalOf(serial: String): String? = refusalOfXrInput(withContext(Dispatchers.IO) { grpcEndpoints.findEndpoint(serial) })

    fun clientFor(serial: String): XrEmulatorClient = XrEmulatorClient(serial, grpcEndpoints, httpClient)
}

/**
 * The gRPC endpoint of the Android XR emulator with [serial], which does what adb cannot there: a
 * hand that points and pinches at a pixel of the emulator's framebuffer, which is the picture its
 * screen stream shows; where the head is and faces; and passthrough. Coordinates are in that
 * framebuffer's pixels. Each call looks the endpoint up in [grpcEndpoints] again, since an emulator
 * started again under the same serial listens on another port with another token.
 */
internal class XrEmulatorClient(
    private val serial: String,
    private val grpcEndpoints: EmulatorGrpcEndpoints,
    private val httpClient: OkHttpClient,
) {
    /** Held for a whole tap or swipe: the emulator has one hand, and two gestures sent at once would mix their points and pinches. */
    private val handGestureLock = Mutex()

    private val headMotions = AddedUpMotions { motion -> motion.encode()?.let { sendInputEvent(it) } }

    /** Points at ([x], [y]), pinches and lets go, as a click on the emulator's own window does. */
    suspend fun tap(x: Int, y: Int) = handGestureLock.withLock { sendHandEvents(xrHandDragEvents(fromX = x, fromY = y, toX = x, toY = y, durationMillis = TAP_PINCH_MILLIS)) }

    /** Pinches at the start, moves the pinch to the end over [durationMillis], and lets go there. */
    suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int) = handGestureLock.withLock { sendHandEvents(xrHandDragEvents(fromX = fromX, fromY = fromY, toX = toX, toY = toY, durationMillis = durationMillis)) }

    /** Turns the head from where it faces now, after the moves and recenters asked for before it are sent: [upRadians] up and [leftRadians] to the left. A refused turn is not sent again. */
    suspend fun turnHead(upRadians: Float, leftRadians: Float) = headMotions.send(HeadMotion.Turn(upRadians = upRadians, leftRadians = leftRadians))

    /** Moves the head from where it is now, after the turns and recenters asked for before it are sent. A refused move is not sent again. */
    suspend fun moveHead(rightMeters: Float, upMeters: Float, backMeters: Float) = headMotions.send(HeadMotion.Move(rightMeters = rightMeters, upMeters = upMeters, backMeters = backMeters))

    /** Puts the head back where it started, facing forward, after the turns and moves asked for before it are sent. */
    suspend fun recenterHead() = headMotions.send(HeadMotion.Recenter)

    suspend fun readXrOptions(): XrOptions = parseXrOptions(callGrpcMethod("getXrOptions", grpcMessage(ByteArray(0)).toRequestBody(GRPC_MEDIA_TYPE)))

    suspend fun writeXrOptions(options: XrOptions) {
        callGrpcMethod("setXrOptions", grpcMessage(encodeXrOptions(options)).toRequestBody(GRPC_MEDIA_TYPE))
    }

    /** The framebuffer, whole, as a PNG; the emulator encodes it in a fraction of the time `screencap` takes. */
    suspend fun captureScreenshotPng(): ByteArray = parseImageBytes(callGrpcMethod("getScreenshot", grpcMessage(encodePngImageFormat()).toRequestBody(GRPC_MEDIA_TYPE)))

    private suspend fun sendHandEvents(events: List<XrHandEvent>) = sendInputEvents(events.map { TimedInputEvent(it.afterMillis, encodeXrHandEvent(it.x, it.y, it.pinching)) })

    private suspend fun sendInputEvent(message: ByteArray) = sendInputEvents(listOf(TimedInputEvent(afterMillis = 0, message = message)))

    /**
     * Sends [events] on one `streamInputEvent` call, each once its delay after the one before has
     * passed: the emulator handles each as it arrives, so the pauses reach the device as they are.
     */
    private suspend fun sendInputEvents(events: List<TimedInputEvent>) {
        callGrpcMethod("streamInputEvent", TimedInputEventsBody(events))
    }

    private suspend fun callGrpcMethod(grpcMethod: String, body: RequestBody): ByteArray {
        val endpoint = withContext(Dispatchers.IO) { grpcEndpoints.findEndpoint(serial) }
        refusalOfXrInput(endpoint)?.let { throw deviceControlError(it) }
        val request = grpcEndpoints.buildRequest(checkNotNull(endpoint), grpcMethod, body)
        return suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(GrpcReplyCallback(grpcMethod, grpcEndpoints, continuation))
        }
    }
}

private fun refusalOfXrInput(endpoint: EmulatorGrpcEndpoint?): String? = when {
    endpoint == null -> "Mirror drives an XR emulator through its gRPC endpoint, but this emulator left no discovery file with a gRPC port; start it with $GRPC_EMULATOR_OPTIONS"
    endpoint.takesOnlySignedTokens -> "Mirror drives an XR emulator through its gRPC endpoint, but this emulator was started with -grpc-use-jwt, so its endpoint takes only tokens signed for it; start it with $GRPC_EMULATOR_OPTIONS instead"
    else -> null
}

private const val GRPC_EMULATOR_OPTIONS = "-grpc <free port> -grpc-use-token"

/** A motion of the head, relative to where the motions before it left it. */
private sealed interface HeadMotion {
    /** This motion and [next], asked for right after it, as one motion; null when they have to be sent one after the other. */
    fun addNextOrNull(next: HeadMotion): HeadMotion?

    /** The input event that makes this motion, or null when it moves nothing. */
    fun encode(): ByteArray?

    class Turn(val upRadians: Float, val leftRadians: Float) : HeadMotion {
        override fun addNextOrNull(next: HeadMotion) = (next as? Turn)?.let { Turn(upRadians = upRadians + it.upRadians, leftRadians = leftRadians + it.leftRadians) }

        override fun encode() = if (upRadians != 0f || leftRadians != 0f) encodeXrHeadRotation(upRadians = upRadians, leftRadians = leftRadians) else null
    }

    class Move(val rightMeters: Float, val upMeters: Float, val backMeters: Float) : HeadMotion {
        override fun addNextOrNull(next: HeadMotion) = (next as? Move)?.let { Move(rightMeters = rightMeters + it.rightMeters, upMeters = upMeters + it.upMeters, backMeters = backMeters + it.backMeters) }

        override fun encode() = encodeXrHeadMovement(rightMeters = rightMeters, upMeters = upMeters, backMeters = backMeters)
    }

    data object Recenter : HeadMotion {
        override fun addNextOrNull(next: HeadMotion) = null

        override fun encode() = encodeXrRecenter()
    }
}

/**
 * Sends head motions with [sendMotion], one at a time and in the order they were asked for. The turns,
 * or the moves, that wait next to each other are added up and sent as one, so a fast drag or wheel
 * never queues calls the emulator is slow to answer.
 */
private class AddedUpMotions(private val sendMotion: suspend (HeadMotion) -> Unit) {
    private val sendingLock = Mutex()
    private val pending = mutableListOf<PendingHeadMotion>()

    /**
     * Returns once the call that carries [motion] is answered, and fails as that call fails, whichever
     * caller sent it. A caller sends what waits before its own motion too, and never a motion that has
     * to go after it: that one's own caller does. A motion cancelled before it is sent is never sent.
     */
    suspend fun send(motion: HeadMotion) {
        val pendingMotion = PendingHeadMotion(motion)
        synchronized(pending) { pending += pendingMotion }
        try {
            sendingLock.withLock {
                while (!pendingMotion.sendOutcome.isCompleted) sendAsOne(takeNextMotions())
            }
        } finally {
            synchronized(pending) { pending.remove(pendingMotion) }
        }
        pendingMotion.sendOutcome.await()
    }

    /** Takes the motion that waits first, with those after it that can be added to it. */
    private fun takeNextMotions(): List<PendingHeadMotion> = synchronized(pending) {
        val addedCount = pending.zipWithNext().takeWhile { (earlier, next) -> earlier.motion.addNextOrNull(next.motion) != null }.size
        val nextMotions = pending.subList(0, 1 + addedCount)
        nextMotions.toList().also { nextMotions.clear() }
    }

    /**
     * Sends [motions] added up as one and completes each with how that call went. When the caller
     * sending them is cancelled, the motions fail instead: their own callers were not cancelled.
     */
    private suspend fun sendAsOne(motions: List<PendingHeadMotion>) {
        try {
            sendMotion(motions.map(PendingHeadMotion::motion).reduce { sum, next -> checkNotNull(sum.addNextOrNull(next)) })
        } catch (e: CancellationException) {
            val cancelledSendFailure = deviceControlError("the head motion sent with this one was cancelled, so the view may or may not have moved")
            motions.forEach { it.sendOutcome.completeExceptionally(cancelledSendFailure) }
            throw e
        } catch (e: Exception) {
            motions.forEach { it.sendOutcome.completeExceptionally(e) }
            return
        }
        motions.forEach { it.sendOutcome.complete(Unit) }
    }
}

/** A head motion one caller asked for; [sendOutcome] completes once the call that carries it is answered. */
private class PendingHeadMotion(val motion: HeadMotion) {
    val sendOutcome = CompletableDeferred<Unit>()
}

/**
 * Resumes [continuation] with the message of a unary gRPC reply to [grpcMethod], or with why there is
 * none. The call is enqueued rather than executed because a blocking `execute()` ignores coroutine
 * cancellation, while cancelling an enqueued call ends it at once, through its reply's body too.
 */
private class GrpcReplyCallback(
    private val grpcMethod: String,
    private val grpcEndpoints: EmulatorGrpcEndpoints,
    private val continuation: CancellableContinuation<ByteArray>,
) : Callback {
    override fun onFailure(call: Call, e: IOException) {
        continuation.resumeWithException(deviceControlError("the XR emulator's gRPC endpoint did not answer $grpcMethod: ${e.message}"))
    }

    override fun onResponse(call: Call, response: Response) {
        val message = try {
            response.use(::readReplyMessage)
        } catch (e: IOException) {
            continuation.resumeWithException(deviceControlError("the XR emulator's gRPC endpoint did not answer $grpcMethod: ${e.message}"))
            return
        } catch (e: DeviceControlException) {
            continuation.resumeWithException(e)
            return
        }
        continuation.resume(message)
    }

    private fun readReplyMessage(response: Response): ByteArray {
        val reply = response.body.bytes()
        grpcEndpoints.refusalOfUnaryReply(response)?.let { throw deviceControlError("the XR emulator refused $grpcMethod: $it") }
        return reply.copyOfRange(minOf(GRPC_MESSAGE_PREFIX_BYTES, reply.size), reply.size)
    }
}

/** An `InputEvent` message, to send [afterMillis] after the one before it. */
private class TimedInputEvent(val afterMillis: Long, val message: ByteArray)

/** Writes each event as its time comes; a gesture sent twice would act twice, so it is never retried. */
private class TimedInputEventsBody(private val events: List<TimedInputEvent>) : RequestBody() {
    override fun contentType(): MediaType = GRPC_MEDIA_TYPE

    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        events.forEach { event ->
            if (event.afterMillis > 0) Thread.sleep(event.afterMillis)
            sink.write(grpcMessage(event.message))
            sink.flush()
        }
    }
}

/**
 * The hand events of a pinch at ([fromX], [fromY]) moved to ([toX], [toY]) over [durationMillis]: the
 * hand points at the start once a display frame for [POINT_BEFORE_PINCH_DISPLAY_FRAMES] frames, so
 * the pinch lands on what it points at, then pinches, moves one display frame at a time, and lets go
 * at the end. A tap is a drag that does not move.
 */
@VisibleForTesting
internal fun xrHandDragEvents(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int): List<XrHandEvent> {
    val pointingEvents = List(POINT_BEFORE_PINCH_DISPLAY_FRAMES) { frame -> XrHandEvent(fromX, fromY, pinching = false, afterMillis = if (frame == 0) 0L else DISPLAY_FRAME_MILLIS.toLong()) }
    val steps = maxOf(1, durationMillis / DISPLAY_FRAME_MILLIS)
    val moves = (1..steps).map { step ->
        XrHandEvent(
            x = fromX + (toX - fromX) * step / steps,
            y = fromY + (toY - fromY) * step / steps,
            pinching = true,
            afterMillis = durationMillis.toLong() / steps,
        )
    }
    return pointingEvents +
        XrHandEvent(fromX, fromY, pinching = true, afterMillis = DISPLAY_FRAME_MILLIS.toLong()) +
        moves +
        XrHandEvent(toX, toY, pinching = false, afterMillis = 0)
}

/** One step of the hand: where it points, whether it pinches, and how long after the step before. */
@VisibleForTesting
internal data class XrHandEvent(val x: Int, val y: Int, val pinching: Boolean, val afterMillis: Long)

private const val GRPC_MESSAGE_PREFIX_BYTES = 5

/** How long a tap holds its pinch: long enough for the XR input service to see it, as a click does. */
private const val TAP_PINCH_MILLIS = 60

/**
 * How many display frames the hand points before it pinches, about 100 ms. Measured after a pinch on
 * the sky, a tap on a panel that pointed once was lost about one time in four when it pinched 30 ms
 * later, and still about one in twenty at 100 ms or 250 ms on a busy machine; pointing again every
 * frame for 100 ms lost none of 110.
 */
private const val POINT_BEFORE_PINCH_DISPLAY_FRAMES = 6

private const val DISPLAY_FRAME_MILLIS = 16
