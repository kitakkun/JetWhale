package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.system.measureTimeMillis
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidXrControllersTest {
    private val server = MockWebServer().apply {
        protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
        start()
    }

    private val runningDirectory: File = Files.createTempDirectory("avd-running").toFile().apply {
        File(this, "pid_1.ini").writeText("port.serial=5554\ngrpc.port=${server.port}\ngrpc.token=secret\n")
    }

    private val httpClient = OkHttpClient.Builder().protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE)).build()

    private val xrEmulatorClient = XrEmulatorClient(serial = "emulator-5554", grpcEndpoints = EmulatorGrpcEndpoints(listOf(runningDirectory)), httpClient = httpClient)

    private val emulator = AndroidXrEmulatorDeviceController(androidDeviceControllerWithoutAdb(), xrEmulatorClient)

    @AfterTest
    fun cleanUp() {
        server.close()
        runningDirectory.deleteRecursively()
    }

    @Test
    fun `an emulator started again under the same serial is reached at its new port with its new token`() = runBlocking {
        server.enqueue(grpcReply(ByteArray(0)))
        emulator.recenterView()
        MockWebServer().use { restartedServer ->
            restartedServer.protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
            restartedServer.enqueue(grpcReply(ByteArray(0)))
            restartedServer.start()
            File(runningDirectory, "pid_1.ini").writeText("port.serial=5554\ngrpc.port=${restartedServer.port}\ngrpc.token=renewed\n")

            emulator.recenterView()

            assertEquals("Bearer renewed", restartedServer.takeRequest().getHeader("authorization"))
        }
    }

    @Test
    fun `an endpoint that asks for no token is called without one`() = runBlocking {
        File(runningDirectory, "pid_1.ini").writeText("port.serial=5554\ngrpc.port=${server.port}\n")
        server.enqueue(grpcReply(ByteArray(0)))

        emulator.tap(10, 10)

        assertNull(server.takeRequest().getHeader("authorization"))
    }

    @Test
    fun `an endpoint that takes only signed tokens is not called, and the failure says how to start the emulator instead`() {
        File(runningDirectory, "pid_1.ini").writeText("port.serial=5554\ngrpc.port=${server.port}\ngrpc.jwks=/run/avd/jwks\n")

        val failure = assertFailsWith<DeviceControlException> { runBlocking { emulator.tap(10, 10) } }

        assertTrue("-grpc <free port> -grpc-use-token instead" in failure.message.orEmpty(), failure.message)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a tap sent while another is under way waits for it, so the hand makes one gesture at a time`() = runBlocking {
        val secondGestureArrived = CountDownLatch(1)
        val secondGestureArrivedBeforeFirstAnswer = AtomicBoolean()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.sequenceNumber == 0) {
                    secondGestureArrivedBeforeFirstAnswer.set(secondGestureArrived.await(LATER_CALL_WAIT_MILLIS, TimeUnit.MILLISECONDS))
                } else {
                    secondGestureArrived.countDown()
                }
                return grpcReply(ByteArray(0))
            }
        }

        listOf(launch(Dispatchers.IO) { emulator.tap(10, 10) }, launch(Dispatchers.IO) { emulator.tap(20, 20) }).joinAll()

        assertEquals(2, server.requestCount)
        assertFalse(secondGestureArrivedBeforeFirstAnswer.get())
    }

    @Test
    fun `a tap points the hand, pinches and lets go on one input stream, with the token`() = runBlocking {
        server.enqueue(grpcReply(ByteArray(0)))

        emulator.tap(840, 1472)

        val request = server.takeRequest()
        assertEquals("/android.emulation.control.EmulatorController/streamInputEvent", request.path)
        assertEquals("Bearer secret", request.getHeader("authorization"))
        val events = grpcMessagesOf(request)
        val pinchIndex = events.indexOfFirst { it.contentEquals(encodeXrHandEvent(840, 1472, pinching = true)) }
        assertTrue(pinchIndex > 0)
        assertTrue(events.take(pinchIndex).all { it.contentEquals(encodeXrHandEvent(840, 1472, pinching = false)) })
        assertContentEquals(encodeXrHandEvent(840, 1472, pinching = false), events.last())
    }

    @Test
    fun `a long press holds the pinch where it started for its duration, and lets go there`() = runBlocking {
        server.enqueue(grpcReply(ByteArray(0)))

        val pressedMillis = measureTimeMillis { emulator.longPress(840, 1472, durationMillis = 300) }

        val events = grpcMessagesOf(server.takeRequest())
        val pinching = encodeXrHandEvent(840, 1472, pinching = true)
        val lettingGo = encodeXrHandEvent(840, 1472, pinching = false)
        val firstPinchIndex = events.indexOfFirst { it.contentEquals(pinching) }
        assertTrue(events.subList(firstPinchIndex, events.lastIndex).all { it.contentEquals(pinching) })
        assertContentEquals(lettingGo, events.last())
        assertTrue(pressedMillis >= 300, "let go $pressedMillis ms after the first event")
    }

    @Test
    fun `a tap points the hand again in each of six frames before it pinches, so the emulator does not drop the pinch`() = runBlocking {
        val messageFlushNanos = CopyOnWriteArrayList<Long>()
        val flushTimingHttpClient = httpClient.newBuilder()
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().post(FlushTimingRequestBody(checkNotNull(chain.request().body), messageFlushNanos)).build()) }
            .build()
        server.enqueue(grpcReply(ByteArray(0)))

        XrEmulatorClient(serial = "emulator-5554", grpcEndpoints = EmulatorGrpcEndpoints(listOf(runningDirectory)), httpClient = flushTimingHttpClient).tap(840, 1472)

        val pinchIndex = grpcMessagesOf(server.takeRequest()).indexOfFirst { it.contentEquals(encodeXrHandEvent(840, 1472, pinching = true)) }
        assertEquals(6, pinchIndex)
        val firstPointToPinchMillis = TimeUnit.NANOSECONDS.toMillis(messageFlushNanos[pinchIndex] - messageFlushNanos[0])
        assertTrue(firstPointToPinchMillis >= 6 * 16, "pinched $firstPointToPinchMillis ms after pointing")
    }

    @Test
    fun `a swipe points at the start once a frame for six frames, pinches there, moves the pinch to the end in steps and lets go there`() {
        val events = xrHandDragEvents(fromX = 800, fromY = 1600, toX = 800, toY = 1200, durationMillis = 160)

        assertEquals(List(6) { frame -> XrHandEvent(800, 1600, pinching = false, afterMillis = if (frame == 0) 0L else 16L) }, events.take(6))
        assertEquals(XrHandEvent(800, 1600, pinching = true, afterMillis = 16), events[6])
        val moves = events.subList(7, events.lastIndex)
        assertEquals(10, moves.size)
        assertTrue(moves.all { it.pinching && it.x == 800 })
        assertEquals(moves.map(XrHandEvent::y).sortedDescending(), moves.map(XrHandEvent::y))
        assertEquals(160, moves.sumOf(XrHandEvent::afterMillis))
        assertEquals(XrHandEvent(800, 1200, pinching = true, afterMillis = 16), moves.last())
        assertEquals(XrHandEvent(800, 1200, pinching = false, afterMillis = 0), events.last())
    }

    @Test
    fun `a call the emulator refuses fails with its reason`() {
        server.enqueue(MockResponse().setHeader("content-type", "application/grpc").setHeader("grpc-status", "16").setHeader("grpc-message", "missing token"))

        val failure = assertFailsWith<DeviceControlException> { runBlocking { emulator.recenterView() } }

        assertEquals("the XR emulator refused streamInputEvent: missing token", failure.message)
    }

    @Test
    fun `turning passthrough on keeps the environment and dimming the emulator had`() = runBlocking {
        server.enqueue(grpcReply(encodeXrOptions(XrOptions(environment = 1, passthroughCoefficient = 0f, dimmingValue = 0.25f))))
        server.enqueue(grpcReply(ByteArray(0)))

        emulator.setPassthrough(true)

        assertEquals("/android.emulation.control.EmulatorController/getXrOptions", server.takeRequest().path)
        val written = server.takeRequest()
        assertEquals("/android.emulation.control.EmulatorController/setXrOptions", written.path)
        assertEquals(XrOptions(environment = 1, passthroughCoefficient = 1f, dimmingValue = 0.25f), parseXrOptions(grpcMessagesOf(written).single()))
    }

    @Test
    fun `dragging the scene right across half the screen turns the view left by half the field of view`() = runBlocking {
        server.enqueue(grpcReply(ByteArray(0)))

        emulator.turnViewWithDrag(dragFromInScreenWidths = Offset.Zero, dragToInScreenWidths = Offset(0.5f, 0f))

        val expected = encodeXrHeadRotation(upRadians = 0f, leftRadians = Math.toRadians(40.0).toFloat())
        assertContentEquals(expected, grpcMessagesOf(server.takeRequest()).single())
    }

    @Test
    fun `a drag turns the view as far whatever parts it is reported in, and back to nothing when it returns to its start`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = grpcReply(ByteArray(0))
        }
        val whole = listOf(0f, 0.5f)
        val inParts = listOf(0f, 0.1f, 0.2f, 0.3f, 0.4f, 0.5f)
        val outAndBack = listOf(0f, 0.5f, 0.4f, 0.3f, 0.2f, 0.1f, 0f)

        val turns = listOf(whole, inParts, outAndBack).map { dragXs ->
            dragXs.zipWithNext().forEach { (from, to) -> emulator.turnViewWithDrag(dragFromInScreenWidths = Offset(from, 0f), dragToInScreenWidths = Offset(to, 0f)) }
            List(dragXs.size - 1) { leftRadiansOf(grpcMessagesOf(server.takeRequest()).single()) }.sum()
        }

        assertEquals(turns[0], turns[1], absoluteTolerance = 1e-6f)
        assertEquals(0f, turns[2], absoluteTolerance = 1e-6f)
    }

    @Test
    fun `a call to an emulator that does not answer ends as soon as its caller is cancelled, and lets the next gesture through`() = runBlocking {
        val firstAnswerHoldingDispatcher = FirstAnswerHoldingDispatcher()
        server.dispatcher = firstAnswerHoldingDispatcher
        val callsEnded = CountDownLatch(1)
        httpClient.dispatcher.idleCallback = Runnable(callsEnded::countDown)
        try {
            val unansweredTap = launch(Dispatchers.IO) { emulator.tap(10, 10) }
            assertTrue(firstAnswerHoldingDispatcher.awaitFirstCall())

            withTimeout(CANCELLED_CALL_END_MILLIS) { unansweredTap.cancelAndJoin() }
            assertTrue(callsEnded.await(CANCELLED_CALL_END_MILLIS, TimeUnit.MILLISECONDS))
            withTimeout(CANCELLED_CALL_END_MILLIS) { emulator.tap(20, 20) }
        } finally {
            firstAnswerHoldingDispatcher.releaseFirstAnswer()
        }
    }

    @Test
    fun `turns asked for while one is being sent are added up and sent as one, so the view stops with the drag`() = runBlocking {
        val firstAnswerHoldingDispatcher = FirstAnswerHoldingDispatcher()
        server.dispatcher = firstAnswerHoldingDispatcher
        val firstTurn = launch(Dispatchers.IO) { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
        assertTrue(firstAnswerHoldingDispatcher.awaitFirstCall())
        val waitingTurns = List(WAITING_TURNS) { launch { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) } }
        yield()

        firstAnswerHoldingDispatcher.releaseFirstAnswer()
        (waitingTurns + firstTurn).joinAll()

        val sentLeftRadians = List(server.requestCount) { leftRadiansOf(grpcMessagesOf(server.takeRequest()).single()) }
        assertEquals(2, sentLeftRadians.size)
        assertEquals(0.1f * (WAITING_TURNS + 1), sentLeftRadians.sum(), absoluteTolerance = 1e-6f)
    }

    @Test
    fun `a turn cancelled while it waits for the one being sent is never sent, not even with the next turn`() = runBlocking {
        val firstAnswerHoldingDispatcher = FirstAnswerHoldingDispatcher()
        server.dispatcher = firstAnswerHoldingDispatcher
        val firstTurn = launch(Dispatchers.IO) { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
        assertTrue(firstAnswerHoldingDispatcher.awaitFirstCall())
        val cancelledTurn = launch { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.2f) }
        yield()
        cancelledTurn.cancelAndJoin()
        firstAnswerHoldingDispatcher.releaseFirstAnswer()
        firstTurn.join()

        xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.3f)

        val sentLeftRadians = List(server.requestCount) { leftRadiansOf(grpcMessagesOf(server.takeRequest()).single()) }
        assertEquals(listOf(0.1f, 0.3f), sentLeftRadians)
    }

    @Test
    fun `when the turns added up while one was being sent are refused, every caller who asked for one of them fails with the reason`() = runBlocking {
        val answerHoldingDispatcher = AnswerHoldingDispatcher(answerOf = { callIndex -> if (callIndex == 0) grpcReply(ByteArray(0)) else MockResponse().setHeader("content-type", "application/grpc").setHeader("grpc-status", "14").setHeader("grpc-message", "the scene is not ready") })
        server.dispatcher = answerHoldingDispatcher
        val firstTurn = launch(Dispatchers.IO) { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
        assertTrue(answerHoldingDispatcher.awaitCall(callIndex = 0))
        val addedUpTurns = List(WAITING_TURNS) { async { runCatching { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) } } }
        yield()

        answerHoldingDispatcher.releaseAllAnswers()
        val failures = withTimeout(TURN_RETURN_MILLIS) {
            firstTurn.join()
            addedUpTurns.awaitAll()
        }.map { it.exceptionOrNull() }

        assertEquals(2, server.requestCount)
        assertTrue(failures.all { it is DeviceControlException }, "$failures")
        assertEquals(List(WAITING_TURNS) { "the XR emulator refused streamInputEvent: the scene is not ready" }, failures.map { it?.message })
    }

    @Test
    fun `when the turns added up while one was being sent are answered, every caller who asked for one of them returns`() = runBlocking {
        val answerHoldingDispatcher = AnswerHoldingDispatcher(answerOf = { grpcReply(ByteArray(0)) })
        server.dispatcher = answerHoldingDispatcher
        val firstTurn = launch(Dispatchers.IO) { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
        assertTrue(answerHoldingDispatcher.awaitCall(callIndex = 0))
        val addedUpTurns = List(WAITING_TURNS) { async { runCatching { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) } } }
        yield()

        answerHoldingDispatcher.releaseAllAnswers()
        val failures = withTimeout(TURN_RETURN_MILLIS) {
            firstTurn.join()
            addedUpTurns.awaitAll()
        }.map { it.exceptionOrNull() }

        assertEquals(2, server.requestCount)
        assertEquals(List(WAITING_TURNS) { null }, failures)
    }

    @Test
    fun `when the caller sending the turns added up is cancelled, the others who asked for one of them fail instead of ending cancelled`() = runBlocking {
        val answerHoldingDispatcher = AnswerHoldingDispatcher(answerOf = { grpcReply(ByteArray(0)) })
        server.dispatcher = answerHoldingDispatcher
        try {
            val firstTurn = launch(Dispatchers.IO) { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
            assertTrue(answerHoldingDispatcher.awaitCall(callIndex = 0))
            val sendingTurn = launch { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
            val addedUpTurns = List(WAITING_TURNS) { async { runCatching { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) } } }
            yield()
            answerHoldingDispatcher.releaseAnswer(callIndex = 0)
            withTimeout(TURN_RETURN_MILLIS) { firstTurn.join() }
            assertTrue(answerHoldingDispatcher.awaitCall(callIndex = 1))

            sendingTurn.cancelAndJoin()
            val failures = withTimeout(TURN_RETURN_MILLIS) { addedUpTurns.awaitAll() }.map { it.exceptionOrNull() }

            assertEquals(2, server.requestCount)
            assertTrue(failures.all { it is DeviceControlException }, "$failures")
        } finally {
            answerHoldingDispatcher.releaseAllAnswers()
        }
    }

    @Test
    fun `a caller whose turn another caller sent returns once that call is answered, without sending the turns asked for after it`() = runBlocking {
        val answerHoldingDispatcher = AnswerHoldingDispatcher(answerOf = { grpcReply(ByteArray(0)) })
        server.dispatcher = answerHoldingDispatcher
        try {
            launch(Dispatchers.IO) { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
            assertTrue(answerHoldingDispatcher.awaitCall(callIndex = 0))
            launch { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
            val addedUpTurn = launch { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
            yield()
            answerHoldingDispatcher.releaseAnswer(callIndex = 0)
            assertTrue(answerHoldingDispatcher.awaitCall(callIndex = 1))
            launch { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
            yield()

            answerHoldingDispatcher.releaseAnswer(callIndex = 1)

            withTimeout(TURN_RETURN_MILLIS) { addedUpTurn.join() }
        } finally {
            answerHoldingDispatcher.releaseAllAnswers()
        }
    }

    @Test
    fun `a recenter asked for while a turn is being sent goes after it and after the turns waiting for it`() = runBlocking {
        val firstAnswerHoldingDispatcher = FirstAnswerHoldingDispatcher()
        server.dispatcher = firstAnswerHoldingDispatcher
        val firstTurn = launch(Dispatchers.IO) { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
        assertTrue(firstAnswerHoldingDispatcher.awaitFirstCall())
        val waitingTurn = launch { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.2f) }
        yield()
        val recenter = launch(Dispatchers.IO) { xrEmulatorClient.recenterHead() }

        assertFalse(firstAnswerHoldingDispatcher.awaitLaterCall(LATER_CALL_WAIT_MILLIS))
        firstAnswerHoldingDispatcher.releaseFirstAnswer()
        listOf(firstTurn, waitingTurn, recenter).joinAll()

        val sentMessages = List(server.requestCount) { grpcMessagesOf(server.takeRequest()).single() }
        assertEquals(listOf(false, false, true), sentMessages.map { it.contentEquals(encodeXrRecenter()) })
    }

    @Test
    fun `a move asked for while a turn is being sent goes after it and after the turns waiting for it, so it goes the way the view faces then`() = runBlocking {
        val firstAnswerHoldingDispatcher = FirstAnswerHoldingDispatcher()
        server.dispatcher = firstAnswerHoldingDispatcher
        val firstTurn = launch(Dispatchers.IO) { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.1f) }
        assertTrue(firstAnswerHoldingDispatcher.awaitFirstCall())
        val waitingTurn = launch { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.2f) }
        yield()
        val move = launch(Dispatchers.IO) { emulator.moveView(rightMeters = 0.25, upMeters = 0.5, forwardMeters = 1.5) }

        assertFalse(firstAnswerHoldingDispatcher.awaitLaterCall(LATER_CALL_WAIT_MILLIS))
        firstAnswerHoldingDispatcher.releaseFirstAnswer()
        listOf(firstTurn, waitingTurn, move).joinAll()

        val expectedMove = encodeXrHeadMovement(rightMeters = 0.25f, upMeters = 0.5f, backMeters = -1.5f)
        val sentMessages = List(server.requestCount) { grpcMessagesOf(server.takeRequest()).single() }
        assertEquals(listOf(false, false, true), sentMessages.map { it.contentEquals(expectedMove) })
    }

    @Test
    fun `moves asked for while one is being sent are added up and sent as one, so the view stops with the wheel`() = runBlocking {
        val firstAnswerHoldingDispatcher = FirstAnswerHoldingDispatcher()
        server.dispatcher = firstAnswerHoldingDispatcher
        val firstMove = launch(Dispatchers.IO) { xrEmulatorClient.moveHead(rightMeters = 0f, upMeters = 0f, backMeters = -0.25f) }
        assertTrue(firstAnswerHoldingDispatcher.awaitFirstCall())
        val waitingMoves = List(4) { launch { xrEmulatorClient.moveHead(rightMeters = 0.5f, upMeters = 0.125f, backMeters = -0.25f) } }
        yield()

        firstAnswerHoldingDispatcher.releaseFirstAnswer()
        (waitingMoves + firstMove).joinAll()

        val sentMessages = List(server.requestCount) { grpcMessagesOf(server.takeRequest()).single() }
        assertEquals(2, sentMessages.size)
        assertContentEquals(encodeXrHeadMovement(rightMeters = 2f, upMeters = 0.5f, backMeters = -1f), sentMessages.last())
    }

    @Test
    fun `turns, moves and recenters that wait for one being sent go in the order they were asked for, and only neighbors of one kind are added up`() = runBlocking {
        val firstAnswerHoldingDispatcher = FirstAnswerHoldingDispatcher()
        server.dispatcher = firstAnswerHoldingDispatcher
        val firstTurn = launch(Dispatchers.IO) { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.5f) }
        assertTrue(firstAnswerHoldingDispatcher.awaitFirstCall())
        val waitingMotions = listOf<suspend () -> Unit>(
            { xrEmulatorClient.moveHead(rightMeters = 0f, upMeters = 0f, backMeters = 1f) },
            xrEmulatorClient::recenterHead,
            { xrEmulatorClient.moveHead(rightMeters = 0f, upMeters = 0f, backMeters = 2f) },
            { xrEmulatorClient.moveHead(rightMeters = 0f, upMeters = 0f, backMeters = 2f) },
            { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.25f) },
            { xrEmulatorClient.moveHead(rightMeters = 0f, upMeters = 0f, backMeters = 8f) },
            xrEmulatorClient::recenterHead,
            { xrEmulatorClient.turnHead(upRadians = 0f, leftRadians = 0.125f) },
        ).map { askForMotion -> launch { askForMotion() } }
        yield()

        firstAnswerHoldingDispatcher.releaseFirstAnswer()
        (waitingMotions + firstTurn).joinAll()

        val expectedMessages = listOf(
            encodeXrHeadRotation(upRadians = 0f, leftRadians = 0.5f),
            encodeXrHeadMovement(rightMeters = 0f, upMeters = 0f, backMeters = 1f),
            encodeXrRecenter(),
            encodeXrHeadMovement(rightMeters = 0f, upMeters = 0f, backMeters = 4f),
            encodeXrHeadRotation(upRadians = 0f, leftRadians = 0.25f),
            encodeXrHeadMovement(rightMeters = 0f, upMeters = 0f, backMeters = 8f),
            encodeXrRecenter(),
            encodeXrHeadRotation(upRadians = 0f, leftRadians = 0.125f),
        )
        val sentMessages = List(server.requestCount) { grpcMessagesOf(server.takeRequest()).single() }
        assertEquals(expectedMessages.map(ByteArray::toList), sentMessages.map(ByteArray::toList))
    }

    @Test
    fun `a drag turns the view by the angle it spans at the middle of the view`() {
        assertEquals(0.0, xrEmulatorDegreesAcross(0f))
        assertTrue(abs(xrEmulatorDegreesAcross(0.5f) - 40.0) < 1e-9)
        assertEquals(-xrEmulatorDegreesAcross(0.1f), xrEmulatorDegreesAcross(-0.1f))
    }

    @Test
    fun `a screenshot is the emulator's framebuffer, in the pixels the hand points at`() = runBlocking {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
        server.enqueue(grpcReply(Buffer().writeByte(0x22).writeByte(png.size).write(png).readByteArray()))

        assertContentEquals(png, emulator.captureScreenshot())
        assertEquals("/android.emulation.control.EmulatorController/getScreenshot", server.takeRequest().path)
    }

    @Test
    fun `an XR emulator offers All apps beside Home, and a view-only XR device takes no input at all, for its reason`() {
        val viewOnlyController = ViewOnlyAndroidXrDeviceController(androidDeviceControllerWithoutAdb(), inputRefusal = "no way in")

        assertTrue(DeviceButton.AllApps in emulator.capabilities.buttons)
        assertNull(emulator.capabilities.inputRefusal)
        assertEquals("no way in", viewOnlyController.capabilities.inputRefusal)
        assertEquals(emptyList(), viewOnlyController.capabilities.buttons)
        listOf<suspend () -> Unit>({ viewOnlyController.tap(1, 1) }, { viewOnlyController.longPress(1, 1, durationMillis = 800) }, { viewOnlyController.swipe(fromX = 1, fromY = 1, toX = 2, toY = 2, durationMillis = 100) }, { viewOnlyController.pressButton(DeviceButton.Back) }, { viewOnlyController.inputText("a") }).forEach { input ->
            assertEquals("no way in", assertFailsWith<DeviceControlException> { runBlocking { input() } }.message)
        }
    }
}

/**
 * Answers every call at once except the first, whose answer it holds back until [releaseFirstAnswer]:
 * the calls made meanwhile either wait for that answer or reach the emulator while it is held.
 */
private class FirstAnswerHoldingDispatcher : Dispatcher() {
    private val firstCallArrived = CountDownLatch(1)
    private val laterCallArrived = CountDownLatch(1)
    private val firstAnswerReleased = CountDownLatch(1)

    override fun dispatch(request: RecordedRequest): MockResponse {
        if (request.sequenceNumber == 0) {
            firstCallArrived.countDown()
            firstAnswerReleased.await(UNANSWERED_CALL_MILLIS, TimeUnit.MILLISECONDS)
        } else {
            laterCallArrived.countDown()
        }
        return grpcReply(ByteArray(0))
    }

    fun awaitFirstCall(): Boolean = firstCallArrived.await(UNANSWERED_CALL_MILLIS, TimeUnit.MILLISECONDS)

    /** Whether a call after the first reaches the emulator within [timeoutMillis]. */
    fun awaitLaterCall(timeoutMillis: Long): Boolean = laterCallArrived.await(timeoutMillis, TimeUnit.MILLISECONDS)

    fun releaseFirstAnswer() = firstAnswerReleased.countDown()
}

/**
 * Holds back the answers to the first [HELD_ANSWERS] calls until each is released, and answers each
 * call with [answerOf] its index, from 0 in the order the calls arrive.
 */
private class AnswerHoldingDispatcher(private val answerOf: (callIndex: Int) -> MockResponse) : Dispatcher() {
    private val callsArrived = List(HELD_ANSWERS) { CountDownLatch(1) }
    private val answersReleased = List(HELD_ANSWERS) { CountDownLatch(1) }

    override fun dispatch(request: RecordedRequest): MockResponse {
        callsArrived.getOrNull(request.sequenceNumber)?.countDown()
        answersReleased.getOrNull(request.sequenceNumber)?.await(UNANSWERED_CALL_MILLIS, TimeUnit.MILLISECONDS)
        return answerOf(request.sequenceNumber)
    }

    suspend fun awaitCall(callIndex: Int): Boolean = runInterruptible(Dispatchers.IO) { callsArrived[callIndex].await(UNANSWERED_CALL_MILLIS, TimeUnit.MILLISECONDS) }

    fun releaseAnswer(callIndex: Int) = answersReleased[callIndex].countDown()

    fun releaseAllAnswers() = answersReleased.forEach(CountDownLatch::countDown)
}

/** [body], noting the time of each flush of it; an input stream flushes once per message. */
private class FlushTimingRequestBody(private val body: RequestBody, private val flushNanos: MutableList<Long>) : RequestBody() {
    override fun contentType(): MediaType? = body.contentType()

    override fun isOneShot(): Boolean = body.isOneShot()

    override fun writeTo(sink: BufferedSink) {
        val flushTimingSink = object : ForwardingSink(sink) {
            override fun flush() {
                flushNanos += System.nanoTime()
                super.flush()
            }
        }.buffer()
        body.writeTo(flushTimingSink)
        flushTimingSink.emit()
    }
}

/** A controller that is never asked to run adb: every adb call would fail on the missing executable. */
private fun androidDeviceControllerWithoutAdb() = AndroidDeviceController(adbPath = "/nonexistent/adb", serial = "emulator-5554", emulatorScreens = null, ffmpegPath = null)

/**
 * The turn left in a head rotation message, about its y axis: the second float, after the message's
 * key and length, and the first float with its key.
 */
private fun leftRadiansOf(message: ByteArray): Float = Buffer().write(message).run {
    skip(2 + 1 + 4 + 1)
    Float.fromBits(readIntLe())
}

/** Longer than OkHttp waits for an answer by default, so only cancelling ends the call sooner. */
private const val UNANSWERED_CALL_MILLIS = 15_000L

private const val CANCELLED_CALL_END_MILLIS = 2_000L

private const val WAITING_TURNS = 5

/** Far longer than a turn takes to return once the call that carries it has ended. */
private const val TURN_RETURN_MILLIS = 2_000L

private const val HELD_ANSWERS = 3

/** Far longer than a call takes to reach the emulator, so that one sent at once would arrive within it. */
private const val LATER_CALL_WAIT_MILLIS = 1_000L
