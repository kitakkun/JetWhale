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
 * screen stream shows; the direction the head faces; and passthrough. Coordinates are in that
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

    /**
     * Held while a head turn or a recenter is sent, so that one is sent at a time and a recenter goes
     * after the turns asked for before it; the turns asked for meanwhile wait in [pendingHeadTurns].
     */
    private val headTurnLock = Mutex()

    private val pendingHeadTurns = PendingHeadTurns()

    /** Points at ([x], [y]), pinches and lets go, as a click on the emulator's own window does. */
    suspend fun tap(x: Int, y: Int) = handGestureLock.withLock { sendHandEvents(xrHandDragEvents(fromX = x, fromY = y, toX = x, toY = y, durationMillis = TAP_PINCH_MILLIS)) }

    /** Pinches at the start, moves the pinch to the end over [durationMillis], and lets go there. */
    suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int) = handGestureLock.withLock { sendHandEvents(xrHandDragEvents(fromX = fromX, fromY = fromY, toX = toX, toY = toY, durationMillis = durationMillis)) }

    /**
     * Turns the head from where it faces now: [upRadians] up and [leftRadians] to the left. While one
     * turn is being sent, the turns asked for meanwhile are added up and sent as one after it, so a
     * fast drag never queues calls the emulator is slow to answer. Returns once the call that carries
     * this turn is answered, and fails as that call fails, whichever caller sent it; a turn is
     * relative, so a refused one is not sent again. A caller whose turn another caller sent does not
     * send the turns asked for after it: their own callers do. A turn cancelled before it is sent is
     * never sent.
     */
    suspend fun turnHead(upRadians: Float, leftRadians: Float) {
        val turn = PendingHeadTurn(upRadians = upRadians, leftRadians = leftRadians)
        pendingHeadTurns.add(turn)
        try {
            headTurnLock.withLock {
                if (!turn.sendOutcome.isCompleted) sendHeadTurns(pendingHeadTurns.takeAll())
            }
        } finally {
            pendingHeadTurns.remove(turn)
        }
        turn.sendOutcome.await()
    }

    /** Puts the head back where it started, facing forward, after the turns asked for before it are sent. */
    suspend fun recenterHead() = headTurnLock.withLock { sendInputEvents(listOf(TimedInputEvent(afterMillis = 0, message = encodeXrRecenter()))) }

    suspend fun readXrOptions(): XrOptions = parseXrOptions(callGrpcMethod("getXrOptions", grpcMessage(ByteArray(0)).toRequestBody(GRPC_MEDIA_TYPE)))

    suspend fun writeXrOptions(options: XrOptions) {
        callGrpcMethod("setXrOptions", grpcMessage(encodeXrOptions(options)).toRequestBody(GRPC_MEDIA_TYPE))
    }

    /** The framebuffer, whole, as a PNG; the emulator encodes it in a fraction of the time `screencap` takes. */
    suspend fun captureScreenshotPng(): ByteArray = parseImageBytes(callGrpcMethod("getScreenshot", grpcMessage(encodePngImageFormat()).toRequestBody(GRPC_MEDIA_TYPE)))

    /**
     * Sends [turns] added up as one turn and completes each with how that call went. When the caller
     * sending them is cancelled, the turns fail instead: their own callers were not cancelled.
     */
    private suspend fun sendHeadTurns(turns: List<PendingHeadTurn>) {
        val upRadians = turns.map(PendingHeadTurn::upRadians).sum()
        val leftRadians = turns.map(PendingHeadTurn::leftRadians).sum()
        try {
            if (upRadians != 0f || leftRadians != 0f) {
                sendInputEvents(listOf(TimedInputEvent(afterMillis = 0, message = encodeXrHeadRotation(upRadians = upRadians, leftRadians = leftRadians))))
            }
        } catch (e: CancellationException) {
            val cancelledSendFailure = deviceControlError("the head turn sent with this one was cancelled, so the head may or may not have turned")
            turns.forEach { it.sendOutcome.completeExceptionally(cancelledSendFailure) }
            throw e
        } catch (e: Exception) {
            turns.forEach { it.sendOutcome.completeExceptionally(e) }
            return
        }
        turns.forEach { it.sendOutcome.complete(Unit) }
    }

    private suspend fun sendHandEvents(events: List<XrHandEvent>) = sendInputEvents(events.map { TimedInputEvent(it.afterMillis, encodeXrHandEvent(it.x, it.y, it.pinching)) })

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

/** The head turns asked for and not sent yet; turns are each relative to the one before, so they add up. */
private class PendingHeadTurns {
    private val turns = mutableListOf<PendingHeadTurn>()

    @Synchronized
    fun add(turn: PendingHeadTurn) {
        turns += turn
    }

    /** Takes [turn] back if it is still pending. */
    @Synchronized
    fun remove(turn: PendingHeadTurn) {
        turns.remove(turn)
    }

    /** Every pending turn; none of them is pending afterwards. */
    @Synchronized
    fun takeAll(): List<PendingHeadTurn> = turns.toList().also { turns.clear() }
}

/** A head turn one caller asked for; [sendOutcome] completes once the call that carries it is answered. */
private class PendingHeadTurn(val upRadians: Float, val leftRadians: Float) {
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
