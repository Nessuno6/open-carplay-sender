package dev.carplaysender.protocol.session

import kotlinx.coroutines.flow.MutableStateFlow
import dev.carplaysender.protocol.iap2.TrackInfo
import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.api.DatagramTransport
import dev.carplaysender.protocol.api.DisplayConfig
import dev.carplaysender.protocol.api.NetworkBinder
import dev.carplaysender.protocol.api.SessionStage
import dev.carplaysender.protocol.api.WifiCredentials
import dev.carplaysender.protocol.bplist.BplistDecoder
import dev.carplaysender.protocol.bplist.PlistValue
import dev.carplaysender.protocol.crypto.AccessoryIdentity
import dev.carplaysender.protocol.crypto.ControllerIdentity
import dev.carplaysender.protocol.crypto.CryptoPrimitives
import dev.carplaysender.protocol.hid.HidInputEvent
import dev.carplaysender.protocol.net.BlockingStreamTransport
import dev.carplaysender.protocol.net.UdpTransport
import dev.carplaysender.protocol.rtsp.CarPlayVideoHeader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.fail
import java.net.DatagramSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class CarPlaySessionTest {
    private val receiver = MockReceiver()
    private val identity = ControllerIdentity("test-phone", CryptoPrimitives.generateEd25519KeyPair())
    private val store = object : PairingStore {
        val saved = HashMap<String, AccessoryIdentity>()
        override fun find(deviceId: String) = saved[deviceId]
        override fun save(deviceId: String, accessory: AccessoryIdentity) { saved[deviceId] = accessory }
    }
    private val loopback = object : NetworkBinder {
        override suspend fun connectToCarAp(credentials: WifiCredentials) = Unit
        override suspend fun openTcp(host: String, port: Int): ByteStreamTransport =
            withContext(Dispatchers.IO) { BlockingStreamTransport(Socket(host, port)) }
        override suspend fun openUdp(bindPort: Int): DatagramTransport = UdpTransport(DatagramSocket(bindPort))
        override suspend fun release() = Unit
    }
    private val stages = LinkedBlockingQueue<SessionStage>()

    private inner class Delegate : SessionDelegate {
        val ready = CompletableDeferred<Pair<DisplayConfig, VideoStream>>()
        val controlReady = CompletableDeferred<Pair<ReceiverInfo, SessionControl>>()
        val hid = LinkedBlockingQueue<HidInputEvent>()
        val keyFrames = LinkedBlockingQueue<Unit>()
        val night = LinkedBlockingQueue<Boolean>()
        val siri = LinkedBlockingQueue<Int>()
        val modeChanges = LinkedBlockingQueue<ModeChangeRequest>()
        val uiRequests = LinkedBlockingQueue<String>()
        override suspend fun onVideoReady(display: DisplayConfig, video: VideoStream) { ready.complete(display to video) }
        override suspend fun onSessionReady(info: ReceiverInfo, control: SessionControl) { controlReady.complete(info to control) }
        override fun onHidEvent(event: HidInputEvent) { hid.add(event) }
        override fun onKeyFrameRequested() { keyFrames.add(Unit) }
        override fun onNightMode(night: Boolean) { this.night.add(night) }
        override fun onSiriRequest(action: Int) { siri.add(action) }
        var modes: Modes? = null
        override fun onChangeModes(request: ModeChangeRequest): Modes? { modeChanges.add(request); return modes }
        override fun onRequestUi(url: String) { uiRequests.add(url) }
    }

    private fun session(delegate: Delegate) = CarPlaySession(
        loopback, identity, store, SenderDescription("Test phone", "02:00:00:00:00:01", "17"), delegate, { }, song, stages::add
    )
    private val song = MutableStateFlow<TrackInfo?>(null)

    private fun <T : Any> LinkedBlockingQueue<T>.next(): T = poll(5, TimeUnit.SECONDS) ?: fail("timed out")

    @AfterEach
    fun tearDown() {
        receiver.close()
        assertNull(receiver.failure, "mock receiver failed: ${receiver.failure}")
    }

    private fun startCode(vararg nal: Int) = byteArrayOf(0, 0, 0, 1) + ByteArray(nal.size) { nal[it].toByte() }

    @Test
    fun `first connection pairs, encrypts, streams video and delivers input`() = runBlocking {
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (display, video) = withTimeout(10_000) { delegate.ready.await() }
        assertEquals(1280 to 720, display.widthPixels to display.heightPixels)
        assertEquals(30, display.maxFps)

        video.submitConfig(byteArrayOf(0x67, 0x42, 0, 0x1E), byteArrayOf(0x68, 0x11))
        video.submitFrame(startCode(0x65, 1, 2, 3), true)
        video.submitFrame(startCode(0x41, 4), false)
        val config = receiver.video.next()
        assertEquals(CarPlayVideoHeader.OPCODE_CODEC_DATA, config.first)
        assertEquals(1, config.second[0].toInt())
        val key = receiver.video.next()
        assertArrayEquals(byteArrayOf(0, 0, 0, 4, 0x65, 1, 2, 3), key.second)
        val delta = receiver.video.next()
        assertArrayEquals(byteArrayOf(0, 0, 0, 2, 0x41, 4), delta.second)
        assertTrue(java.lang.Long.compareUnsigned(delta.third.timestamp, key.third.timestamp) >= 0)

        receiver.sendCommand(PlistValue.PDict(mapOf("type" to PlistValue.PString("hidSendReport"),
            "uuid" to PlistValue.PString("2a"), "hidReport" to PlistValue.PData(byteArrayOf(-2)))))
        assertEquals(HidInputEvent.RotaryKnob(-2), delegate.hid.next())
        assertTrue(receiver.acks.next().startsWith("RTSP/1.0 200 OK\r\nCSeq: 1\r\n"))
        receiver.sendCommand(PlistValue.PDict(mapOf("type" to PlistValue.PString("forceKeyFrame"))))
        delegate.keyFrames.next()
        receiver.sendCommand(PlistValue.PDict(mapOf("type" to PlistValue.PString("setNightMode"),
            "params" to PlistValue.PDict(mapOf("nightMode" to PlistValue.PBool(true))))))
        assertEquals(true, delegate.night.next())

        val reply = ByteBuffer.wrap(receiver.timingReplies.next())
        assertEquals(211, reply.get(1).toInt() and 0xFF)
        assertEquals(0x1122334455667788, reply.getLong(8))
        assertEquals(System.currentTimeMillis() / 1000.0 + 2_208_988_800L, (reply.getLong(24) ushr 32).toDouble(), 5.0)

        receiver.endSession()
        withTimeout(5_000) { running.await() }

        val log = receiver.requests.toList()
        assertEquals(listOf("GET /info (clear)", "POST /pair-setup (clear)", "POST /pair-setup (clear)", "POST /pair-setup (clear)",
            "POST /pair-verify (clear)", "POST /pair-verify (clear)", "GET /info", "SETUP", "RECORD", "SETUP"), log.take(10))
        assertEquals("TEARDOWN", log.last())
        assertTrue(stages.any { it is SessionStage.Streaming })
    }

    private fun connectOnce() = runBlocking {
        val delegate = Delegate()
        val job = launch(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        withTimeout(10_000) { delegate.ready.await() }
        withTimeout(5_000) { job.cancelAndJoin() }
        receiver.requests.toList().also { receiver.requests.clear() }
    }

    @Test
    fun `later connections skip pair-setup and recover when the head unit forgot the phone`() {
        assertTrue(connectOnce().any { "/pair-setup" in it })
        assertTrue(connectOnce().none { "/pair-setup" in it })
        receiver.controllers.clear()
        assertEquals(3, connectOnce().count { "/pair-setup" in it })
    }

    @Test
    fun `a head unit with a different identity is refused, not silently re-paired`() {
        connectOnce()
        receiver.identity = CryptoPrimitives.generateEd25519KeyPair()
        assertThrows<ReceiverIdentityChangedException> { connectOnce() }
        receiver.controllers.clear()
        assertThrows<ReceiverIdentityChangedException> { connectOnce() }
    }

    @Test
    fun `a wrong setup code fails without storing a pairing`() {
        MockReceiver(setupCode = "0000").use { other ->
            assertThrows<IllegalArgumentException> {
                runBlocking { session(Delegate()).run("127.0.0.1", other.port) }
            }
        }
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun `a stalled network drops frames until the next keyframe`() = runBlocking {
        val written = LinkedBlockingQueue<Int>()
        val gate = CompletableDeferred<Unit>()
        val stalled = object : ByteStreamTransport {
            override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int = awaitCancellation()
            override suspend fun write(data: ByteArray, offset: Int, length: Int) { gate.await(); written.add(length) }
            override suspend fun flush() = Unit
            override fun close() = Unit
        }
        var keyFrameRequests = 0
        val video = VideoStream(stalled, ByteArray(32), MediaClock()) { keyFrameRequests++ }
        val job = launch(Dispatchers.Default) { video.run() }
        repeat(20) { video.submitFrame(startCode(0x41, it), false) }
        assertEquals(1, keyFrameRequests)
        gate.complete(Unit)
        repeat(6) { written.next() }
        Thread.sleep(50)
        val before = video.sentFrames
        video.submitFrame(startCode(0x41, 1), false) // still undecodable
        video.submitFrame(startCode(0x65, 1), true)
        withTimeout(5_000) { while (video.sentFrames != before + 1) kotlinx.coroutines.delay(5) }
        assertEquals(21, video.sentFrames + video.droppedFrames - 1)
        job.cancelAndJoin()
    }

    @Test
    fun `a head unit that stops answering is a failure, not a cancellation`() {
        val silent = object : ByteStreamTransport {
            override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int = awaitCancellation()
            override suspend fun write(data: ByteArray, offset: Int, length: Int) = Unit
            override suspend fun flush() = Unit
            override fun close() = Unit
        }
        assertThrows<java.io.IOException> {
            runBlocking { RtspClient(silent, "car:7000", { }, timeoutMs = 50).request("GET", "/info") }
        }
    }

    @Test
    fun `a key vouched for over Bluetooth is enforced and may replace an old record`() {
        fun connect(expected: ByteArray) = runBlocking {
            val delegate = Delegate()
            val job = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port, expected) }
            withTimeout(10_000) { kotlinx.coroutines.selects.select { delegate.ready.onAwait { }; job.onAwait { } } }
            job.cancelAndJoin()
        }
        assertThrows<ReceiverIdentityChangedException> { connect(ByteArray(32) { 9 }) }
        assertTrue(store.saved.isEmpty())
        connect(receiver.identity.publicKey)
        receiver.identity = CryptoPrimitives.generateEd25519KeyPair()
        connect(receiver.identity.publicKey)
        assertArrayEquals(receiver.identity.publicKey, store.saved.values.single().ed25519PublicKey)
    }

    @Test
    fun `a head unit that resets its connections ends the session normally`() = runBlocking {
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        withTimeout(10_000) { delegate.ready.await() }
        receiver.endSession(reset = true)
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `a new codec configuration replaces a full queue and asks for a keyframe`() = runBlocking {
        val opcodes = LinkedBlockingQueue<Int>()
        val gate = CompletableDeferred<Unit>()
        val stalled = object : ByteStreamTransport {
            override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int = awaitCancellation()
            override suspend fun write(data: ByteArray, offset: Int, length: Int) { gate.await(); opcodes.add(data[4].toInt()) }
            override suspend fun flush() = Unit
            override fun close() = Unit
        }
        var requests = 0
        val video = VideoStream(stalled, ByteArray(32), MediaClock()) { requests++ }
        repeat(6) { video.submitFrame(startCode(0x65, it), true) }
        video.submitConfig(byteArrayOf(0x67, 0x42, 0, 0x1E), byteArrayOf(0x68, 0x11))
        assertEquals(1 to 6L, requests to video.droppedFrames)
        video.submitFrame(startCode(0x41, 1), false)
        video.submitFrame(startCode(0x65, 1), true)
        val job = launch(Dispatchers.Default) { video.run() }
        gate.complete(Unit)
        assertEquals(listOf(1, 0), listOf(opcodes.next(), opcodes.next()))
        job.cancelAndJoin()
    }

    @Test
    fun `audio streams encrypt downlink, decrypt car microphone and exchange control commands`() = runBlocking {
        val micFrame = byteArrayOf(0x71, 0x72, 0x73, 0x74, 0x75)
        receiver.micPayloads = listOf(micFrame)
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (info, control) = withTimeout(10_000) { delegate.controlReady.await() }

        val mediaChoice = info.selectMediaStream()!!
        val media = control.openAudioStream(
            AudioStreamRequest(mediaChoice.type, mediaChoice.audioType, mediaChoice.format, audioLatencyMs = 1000)
        )!!
        media.downlink.submitFrame(byteArrayOf(0x21, 0x00, 0x49, 0x90.toByte()))
        media.downlink.submitFrame(byteArrayOf(0x21, 0x00, 0x49, 0x91.toByte()))
        val firstMedia = receiver.audio.next()
        val secondMedia = receiver.audio.next()
        assertEquals(CarPlayAudio.STREAM_MEDIA, firstMedia.first)
        assertEquals(0, firstMedia.second.timestamp)
        assertEquals(1024, secondMedia.second.timestamp)
        assertArrayEquals(byteArrayOf(0x21, 0x00, 0x49, 0x90.toByte()), firstMedia.second.payload)

        val micReceived = LinkedBlockingQueue<OpenedAudioPacket>()
        val voiceChoice = info.selectVoiceStream(CarPlayAudio.TYPE_SPEECH)!!
        val voice = control.openAudioStream(
            AudioStreamRequest(voiceChoice.type, voiceChoice.audioType, voiceChoice.format, audioLatencyMs = 80, wantMicrophone = true),
            onMicFrame = micReceived::add
        )!!
        voice.downlink.submitFrame(byteArrayOf(0xF8.toByte(), 0xFF.toByte(), 0xFE.toByte(), 0x01))
        val voiceDown = receiver.audio.next()
        assertEquals(CarPlayAudio.STREAM_MAIN, voiceDown.first)
        assertArrayEquals(micFrame, micReceived.next().payload)

        // CarPlaySession claims screen ownership via an initial modesChanged before onSessionReady.
        assertEquals("modesChanged", receiver.commands.next().string("type"))

        control.sendModesChanged(audioEntity = CarPlayAudio.ENTITY_CONTROLLER, audioPermanentEntity = CarPlayAudio.ENTITY_CONTROLLER, speechMode = CarPlayAudio.SPEECH_RECOGNIZING)
        control.duckAudio(200, -12.0)
        control.unduckAudio(200)
        assertEquals("modesChanged", receiver.commands.next().string("type"))
        assertEquals("duckAudio", receiver.commands.next().string("type"))
        assertEquals("unduckAudio", receiver.commands.next().string("type"))

        receiver.sendCommand(PlistValue.PDict(mapOf(
            "type" to PlistValue.PString("requestSiri"),
            "params" to PlistValue.PDict(mapOf("siriAction" to PlistValue.PInt(2)))
        )))
        assertEquals(CarPlayAudio.SIRI_BUTTON_DOWN, delegate.siri.next())

        receiver.sendCommand(PlistValue.PDict(mapOf(
            "type" to PlistValue.PString("changeModes"),
            "params" to PlistValue.PDict(mapOf(
                "resources" to PlistValue.PArray(listOf(PlistValue.PDict(mapOf(
                    "resourceID" to PlistValue.PInt(2),
                    "transferType" to PlistValue.PInt(1),
                    "transferPriority" to PlistValue.PInt(500)
                ))))
            ))
        )))
        val change = delegate.modeChanges.next()
        assertEquals(2 to 1, change.resources.single().resourceId to change.resources.single().transferType)

        receiver.sendCommand(PlistValue.PDict(mapOf(
            "type" to PlistValue.PString("requestUI"),
            "params" to PlistValue.PDict(mapOf("url" to PlistValue.PString("maps:")))
        )))
        assertEquals("maps:", delegate.uiRequests.next())

        control.closeAudioStream(voice)
        control.closeAudioStream(media)
        assertEquals(CarPlayAudio.STREAM_MAIN, receiver.tornDownStreams.next())
        assertEquals(CarPlayAudio.STREAM_MEDIA, receiver.tornDownStreams.next())

        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    private fun speechIn(car: MockReceiver.() -> Unit, check: suspend (SessionControl, LinkedBlockingQueue<OpenedAudioPacket>) -> Unit) = runBlocking {
        receiver.car()
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (_, control) = withTimeout(10_000) { delegate.controlReady.await() }
        check(control, LinkedBlockingQueue())
        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    private fun older(version: String) = ReceiverInfo.speaksWithMusic(version)

    private val prompt = AudioStreamRequest(CarPlayAudio.STREAM_ALT, CarPlayAudio.TYPE_DEFAULT, AudioFormatSpec.OPUS_48K_MONO, 120)
    private val music = AudioStreamRequest(CarPlayAudio.STREAM_MEDIA, CarPlayAudio.TYPE_MEDIA, AudioFormatSpec.AAC_LC_48K_STEREO, 250)

    @Test
    fun `only an older car gets speech with the music`() {
        for ((version, older) in listOf("280.33.8" to true, "450.14.1" to true, "950.7.1" to false, "odd" to false)) {
            assertEquals(older, older(version), version)
        }
    }

    @Test
    fun `an older car can read prompts as well as music`() = speechIn({ sourceVersion = "280.33.8"; signsWholeHeader = true }) { control, _ ->
        control.openAudioStream(prompt)!!.downlink.submitFrame(byteArrayOf(9, 8, 7, 6))
        assertArrayEquals(byteArrayOf(9, 8, 7, 6), receiver.audio.next().second.payload)
        control.openAudioStream(music)!!.downlink.submitFrame(byteArrayOf(1, 2, 3, 4))
        assertEquals(CarPlayAudio.STREAM_MEDIA, receiver.audio.next().first)
        assertEquals(0, receiver.unreadable.get())
    }

    @Test
    fun `the microphone shows how an unknown car wants its speech signed`() =
        speechIn({ sourceVersion = "999.1"; signsWholeHeader = true; micPayloads = listOf(byteArrayOf(0x68, 1, 2, 3)) }) { control, heard ->
            val request = AudioStreamRequest(CarPlayAudio.STREAM_MAIN, CarPlayAudio.TYPE_SPEECH, AudioFormatSpec.OPUS_24K_MONO, 240, wantMicrophone = true)
            val stream = control.openAudioStream(request, heard::add)!!
            heard.next()
            stream.downlink.submitFrame(byteArrayOf(5, 5, 5, 5))
            assertArrayEquals(byteArrayOf(5, 5, 5, 5), receiver.audio.next().second.payload)
        }

    @Test
    fun `iAP2 over Wi-Fi tunnel authenticates over encrypted stream type 130`() = runBlocking {
        receiver.acceptIap2Tunnel = true
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        withTimeout(10_000) { delegate.controlReady.await() }

        assertEquals(true, receiver.iap2TunnelAuthenticated.next())

        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `pairs and streams when unauthenticated GET info omits displays`() = runBlocking {
        receiver.omitDisplaysBeforeAuth = true
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (display, _) = withTimeout(10_000) { delegate.ready.await() }
        assertEquals(1280 to 720, display.widthPixels to display.heightPixels)

        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `a head unit that answers 455 to info before pairing is paired with first, and known the next time`() = runBlocking {
        receiver.refuseInfoBeforeAuth = true
        suspend fun connect(): List<String> {
            receiver.requests.clear()
            val delegate = Delegate()
            val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port, knownAs = "11:22:33:44:55:66") }
            withTimeout(10_000) { delegate.ready.await() }
            receiver.endSession()
            withTimeout(5_000) { running.await() }
            return receiver.requests.toList()
        }
        val first = connect()
        assertEquals("GET /info (clear)", first.first())
        assertEquals(3, first.count { "/pair-setup" in it })
        assertEquals(setOf("11:22:33:44:55:66"), store.saved.keys)
        assertTrue(connect().none { "/pair-setup" in it })
    }

    @Test
    fun `a service that answers info with nothing is not taken for the car`() {
        receiver.emptyInfo = true
        assertThrows<NotAReceiverException> {
            runBlocking { withTimeout(10_000) { session(Delegate()).run("127.0.0.1", receiver.port) } }
        }
        assertTrue(receiver.requests.none { "/pair-" in it })
    }

    @Test
    fun `a head unit that answers 455 to info until SETUP still shows its picture at the right size`() = runBlocking {
        receiver.refuseInfoBeforeSetup = true
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (display, _) = withTimeout(10_000) { delegate.ready.await() }
        assertEquals(1280 to 720, display.widthPixels to display.heightPixels)
        receiver.sendCommand(PlistValue.PDict(mapOf("type" to PlistValue.PString("hidSendReport"),
            "uuid" to PlistValue.PString("2a"), "hidReport" to PlistValue.PData(byteArrayOf(-2)))))
        assertEquals(HidInputEvent.RotaryKnob(-2), delegate.hid.next()) // its input devices are known too

        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `the car's request for the screen is answered with who has it now`() = runBlocking {
        val delegate = Delegate().apply { modes = Modes(audioEntity = 1, audioPermanentEntity = 1, screenEntity = 2, screenPermanentEntity = 2) }
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        withTimeout(10_000) { delegate.ready.await() }
        receiver.sendCommand(PlistValue.PDict(mapOf("type" to PlistValue.PString("changeModes"), "params" to PlistValue.PDict(mapOf(
            "resources" to PlistValue.PArray(listOf(PlistValue.PDict(mapOf("resourceID" to PlistValue.PInt(1), "transferType" to PlistValue.PInt(1)))))
        )))))
        delegate.modeChanges.next()
        val answer = BplistDecoder.decode(receiver.answers.next()) as PlistValue.PDict
        assertEquals(0L, answer.int("status"))
        val screen = answer.dict("params")!!.array("resources")!!.first() as PlistValue.PDict
        assertEquals(listOf(1L, 2L, 2L), listOf("resourceID", "entity", "permanentEntity").map(screen::int))
        // Nobody talks to an assistant, makes a call or navigates. Saying that the car does may make it leave CarPlay.
        fun appStates(modes: PlistValue.PDict) = modes.array("appStates")!!.filterIsInstance<PlistValue.PDict>()
            .associate { it.int("appStateID") to (it.int("entity") to it.int("speechMode")) }
        val quiet = mapOf(1L to (0L to -1L), 2L to (0L to null), 3L to (0L to null))
        assertEquals(quiet, appStates(answer.dict("params")!!))
        fun sentModes() = generateSequence { receiver.commands.next() }.first { it.string("type") == "modesChanged" }.dict("params")!!
        assertEquals(quiet, appStates(sentModes()))
        val (_, control) = withTimeout(10_000) { delegate.controlReady.await() }
        control.sendModesChanged(speechMode = CarPlayAudio.SPEECH_RECOGNIZING, inCall = true)
        assertEquals(mapOf(1L to (1L to 2L), 2L to (1L to null), 3L to (0L to null)), appStates(sentModes()))

        receiver.sendCommand(PlistValue.PDict(mapOf("type" to PlistValue.PString("requestUI"))))
        delegate.uiRequests.next()
        assertEquals(0, receiver.answers.next().size) // everything else gets an empty answer
        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `the picture can start over for a car that shows CarPlay again`() = runBlocking {
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (_, video) = withTimeout(10_000) { delegate.ready.await() }
        video.repeatConfig() // nothing to repeat yet
        video.submitConfig(byteArrayOf(0x67, 0x42, 0, 0x1E), byteArrayOf(0x68, 0x11))
        video.repeatConfig()
        val first = receiver.video.next()
        val second = receiver.video.next()
        assertEquals(CarPlayVideoHeader.OPCODE_CODEC_DATA to CarPlayVideoHeader.OPCODE_CODEC_DATA, first.first to second.first)
        assertArrayEquals(first.second, second.second)
        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `the video stops while the adapter shows its own screen and starts over on a new stream`() = runBlocking {
        receiver.ottocast = true
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (_, video) = withTimeout(10_000) { delegate.ready.await() }
        val (_, control) = withTimeout(10_000) { delegate.controlReady.await() }
        fun nextPicture() = generateSequence { receiver.video.next() }.first { it.first != CarPlayVideoHeader.OPCODE_HEARTBEAT && it.first != CarPlayVideoHeader.OPCODE_HEARTBEAT_WITH_BODY }
        fun nextScreenSetup() = generateSequence { receiver.setups.next() }.first { it.int("type") == 110L }
        val firstId = nextScreenSetup().int("streamConnectionID")
        video.submitConfig(byteArrayOf(0x67, 0x42, 0, 0x1E), byteArrayOf(0x68, 0x11))
        val config = nextPicture()
        video.submitFrame(startCode(0x65, 1), isKeyFrame = true)
        assertEquals(CarPlayVideoHeader.OPCODE_VIDEO_FRAME, nextPicture().first)

        repeat(3) { round ->
            control.setScreenVisible(false)
            assertEquals(110L, receiver.tornDownStreams.next())
            video.submitFrame(startCode(0x65, 2), isKeyFrame = true) // goes nowhere
            delegate.keyFrames.clear()
            control.setScreenVisible(true)
            assertTrue(nextScreenSetup().int("streamConnectionID") != firstId)
            delegate.keyFrames.next()
            val again = nextPicture()
            assertEquals(CarPlayVideoHeader.OPCODE_CODEC_DATA, again.first)
            assertArrayEquals(config.second, again.second)
            video.submitFrame(startCode(0x41, 3), isKeyFrame = false) // useless without a keyframe
            video.submitFrame(startCode(0x65, 10 + round), isKeyFrame = true)
            val frame = nextPicture()
            assertEquals(CarPlayVideoHeader.OPCODE_VIDEO_FRAME, frame.first)
            assertEquals((10 + round).toByte(), frame.second.last()) // the new key works
        }

        // Flickering ends in what was wanted last, and the session survives.
        repeat(20) { control.setScreenVisible(it % 2 == 0) }
        control.setScreenVisible(true)
        delay(300)
        receiver.video.clear()
        video.submitFrame(startCode(0x65, 99), isKeyFrame = true)
        assertEquals(99.toByte(), generateSequence(::nextPicture).first { it.first == CarPlayVideoHeader.OPCODE_VIDEO_FRAME }.second.last())
        assertTrue(running.isActive)
        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `any car gets a new stream when CarPlay should show but does not`() = runBlocking {
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (_, video) = withTimeout(10_000) { delegate.ready.await() }
        val (_, control) = withTimeout(10_000) { delegate.controlReady.await() }
        video.submitConfig(byteArrayOf(0x67, 0x42, 0, 0x1E), byteArrayOf(0x68, 0x11))
        repeat(2) { round ->
            delegate.keyFrames.clear()
            control.renewScreen()
            assertEquals(110L, receiver.tornDownStreams.next())
            delegate.keyFrames.next()
            video.submitFrame(startCode(0x65, 40 + round), isKeyFrame = true)
            val frame = generateSequence { receiver.video.next() }.first { it.first == CarPlayVideoHeader.OPCODE_VIDEO_FRAME }
            assertEquals((40 + round).toByte(), frame.second.last())
        }
        assertTrue(running.isActive)
        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `other cars keep their video while they show their own screen`() = runBlocking {
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        withTimeout(10_000) { delegate.ready.await() }
        val (_, control) = withTimeout(10_000) { delegate.controlReady.await() }
        control.setScreenVisible(false)
        assertNull(receiver.tornDownStreams.poll(500, TimeUnit.MILLISECONDS))
        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `a head unit that answers 455 to everything is reported as not ready`() {
        receiver.refuseInfoBeforeAuth = true
        receiver.refusePairing = true
        assertThrows<ReceiverNotReadyException> {
            runBlocking { withTimeout(10_000) { session(Delegate()).run("127.0.0.1", receiver.port) } }
        }
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun `a head unit that hangs up after SETUP is reported as not ready`() {
        receiver.neverListDisplays = true
        receiver.hangUpAfterSetup = true
        assertThrows<ReceiverNotReadyException> {
            runBlocking { withTimeout(10_000) { session(Delegate()).run("127.0.0.1", receiver.port) } }
        }
    }

    @Test
    fun `falls back from X-Apple-HKP 2 to 3 when head unit returns 403`() = runBlocking {
        receiver.requiredHkp = "3"
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (display, _) = withTimeout(10_000) { delegate.ready.await() }
        assertEquals(1280 to 720, display.widthPixels to display.heightPixels)

        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `queries qualified GET info when bare post-auth GET info omits displays`() = runBlocking {
        receiver.requireQualifierForDisplays = true
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (display, _) = withTimeout(10_000) { delegate.ready.await() }
        assertEquals(1280 to 720, display.widthPixels to display.heightPixels)

        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `a microphone that answers where the sound comes from is heard`() = runBlocking {
        receiver.micToSoundSource = true
        receiver.micPayloads = listOf(byteArrayOf(1, 2, 3, 4))
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (_, control) = withTimeout(10_000) { delegate.controlReady.await() }
        val heard = LinkedBlockingQueue<OpenedAudioPacket>()
        val voice = control.openAudioStream(
            AudioStreamRequest(CarPlayAudio.STREAM_MAIN, CarPlayAudio.TYPE_SPEECH, AudioFormatSpec.OPUS_24K_MONO, 240, wantMicrophone = true), heard::add
        )!!
        voice.downlink.submitFrame(byteArrayOf(9, 9, 9, 9))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), heard.next().payload)
        assertEquals(0L, voice.uplink!!.invalidPackets)
        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `the car is asked for its own screen, and its name and picture are known`() = runBlocking {
        receiver.oemIcon = byteArrayOf(1, 2, 3)
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (info, control) = withTimeout(10_000) { delegate.controlReady.await() }
        assertEquals("MINI", info.carLabel)
        assertArrayEquals(byteArrayOf(1, 2, 3), info.carIcon)
        receiver.commands.clear()
        control.showCarScreen()
        val sent = generateSequence { receiver.commands.next() }.first { it.string("type") == "requestUI" }
        assertEquals(setOf("type"), sent.entries.keys)
        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `a car with one main channel takes speech once the music is closed`() = runBlocking {
        receiver.oneMainStream = true
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (_, control) = withTimeout(10_000) { delegate.controlReady.await() }
        val speech = AudioStreamRequest(CarPlayAudio.STREAM_MAIN, CarPlayAudio.TYPE_SPEECH, AudioFormatSpec.OPUS_48K_MONO, 240, wantMicrophone = true, vocoderRate = 16_000)

        val music = control.openAudioStream(AudioStreamRequest(CarPlayAudio.STREAM_MEDIA, CarPlayAudio.TYPE_MEDIA, AudioFormatSpec.AAC_LC_48K_STEREO, 1000))!!
        val refusal = runCatching { control.openAudioStream(speech) { } }.exceptionOrNull()
        assertEquals(400, (refusal as RtspStatusException).status)

        control.closeAudioStream(music)
        val open = control.openAudioStream(speech) { }
        assertTrue(open != null, "accepted after the music is closed")
        val asked = generateSequence { receiver.setups.next() }.first { it.int("type") == CarPlayAudio.STREAM_MAIN }
        assertEquals(PlistValue.PReal(16_000.0), asked.dict("vocoderInfo")?.get("sampleRate"))

        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `the car's night look is known from its description`() = runBlocking {
        fun night(value: PlistValue?) = ReceiverInfo.nightMode(PlistValue.PDict(if (value == null) emptyMap() else mapOf("nightMode" to value)))
        assertEquals(true, night(PlistValue.PBool(true)))
        assertEquals(false, night(PlistValue.PString("0")))
        assertNull(night(null))

        receiver.nightMode = true
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        withTimeout(10_000) { delegate.controlReady.await() }
        assertEquals(true, delegate.night.next())
        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `iAP2 over RTSP command channel authenticates when stream 130 is absent`() = runBlocking {
        receiver.acceptIap2OverCommand = true
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        withTimeout(10_000) { delegate.controlReady.await() }

        assertEquals(true, receiver.iap2CommandAuthenticated.next())

        // The car subscribes to song information, as a Mini does on this link.
        fun update() = receiver.songUpdates.next().let { m -> m.param(0)?.asGroup().orEmpty() to m.param(1)?.asGroup().orEmpty() }
        val (nothing, stopped) = update()
        assertEquals("", nothing.first { it.id == 1 }.asUtf8String())
        assertEquals(0L, stopped.first { it.id == 0 }.asUnsigned())

        song.value = TrackInfo("Café del Mar", "Energy 52", "Album", 200_000, playing = true, positionMs = 30_000, measuredAtNanos = System.nanoTime(), speed = 1f, appName = "Player")
        val (item, playback) = update()
        assertEquals(listOf(1, 4, 12), item.map { it.id }, "only what the car asked for")
        assertEquals("Café del Mar", item[0].asUtf8String())
        assertEquals(200_000L, item[1].asUnsigned())
        assertEquals("Energy 52", item[2].asUtf8String())
        assertEquals(1L, playback.first { it.id == 0 }.asUnsigned())
        assertEquals("Player", playback.first { it.id == 7 }.asUtf8String())
        // More updates than the link's window, so the acknowledgements have to get through too.
        var last = playback.first { it.id == 1 }.asUnsigned()
        repeat(6) { i ->
            val (again, position) = update()
            assertEquals(emptyList<Any>(), again)
            val now = position.single().asUnsigned()
            assertTrue(now > last, "position $now after $last in update $i")
            last = now
        }
        song.value = song.value!!.copy(title = "Next", playing = false)
        val (next, paused) = generateSequence { update() }.first { it.first.isNotEmpty() }
        assertEquals("Next", next[0].asUtf8String())
        assertEquals(2L, paused.first { it.id == 0 }.asUnsigned())

        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }

    @Test
    fun `video stream sends plaintext opcode 5 and opcode 2 heartbeats without shifting frame nonce`() = runBlocking {
        val delegate = Delegate()
        val running = async(Dispatchers.Default) { session(delegate).run("127.0.0.1", receiver.port) }
        val (_, video) = withTimeout(10_000) { delegate.ready.await() }

        val stats = dev.carplaysender.protocol.bplist.BplistEncoder.encode(
            PlistValue.PDict(mapOf("encoderCurrentFPS" to PlistValue.PReal(30.0)))
        )
        video.submitHeartbeat(stats)
        video.submitHeartbeat(null)
        video.submitFrame(startCode(0x65, 1, 2, 3), true)

        val hb5 = receiver.video.next()
        assertEquals(CarPlayVideoHeader.OPCODE_HEARTBEAT_WITH_BODY, hb5.first)
        assertArrayEquals(stats, hb5.second)
        val hb2 = receiver.video.next()
        assertEquals(CarPlayVideoHeader.OPCODE_HEARTBEAT, hb2.first)
        assertEquals(0, hb2.second.size)
        val frame = receiver.video.next()
        assertEquals(CarPlayVideoHeader.OPCODE_VIDEO_FRAME, frame.first)
        assertArrayEquals(byteArrayOf(0, 0, 0, 4, 0x65, 1, 2, 3), frame.second)
        assertEquals(2L, video.sentHeartbeats)

        receiver.endSession()
        withTimeout(5_000) { running.await() }
    }
}
