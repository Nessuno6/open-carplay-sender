package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.bplist.BplistDecoder
import dev.carplaysender.protocol.bplist.BplistEncoder
import dev.carplaysender.protocol.bplist.PlistValue
import dev.carplaysender.protocol.bplist.PlistValue.PArray
import dev.carplaysender.protocol.bplist.PlistValue.PData
import dev.carplaysender.protocol.bplist.PlistValue.PDict
import dev.carplaysender.protocol.bplist.PlistValue.PInt
import dev.carplaysender.protocol.bplist.PlistValue.PString
import dev.carplaysender.protocol.crypto.CryptoPrimitives
import dev.carplaysender.protocol.crypto.HapEncryptedStream
import dev.carplaysender.protocol.crypto.KeyPairBytes
import dev.carplaysender.protocol.crypto.SrpClient
import dev.carplaysender.protocol.crypto.Tlv8
import dev.carplaysender.protocol.iap2.Iap2Constants
import dev.carplaysender.protocol.iap2.Iap2ControlMessage
import dev.carplaysender.protocol.iap2.Iap2LinkPacket
import dev.carplaysender.protocol.iap2.Iap2Param
import dev.carplaysender.protocol.rtsp.CarPlayVideoHeader
import dev.carplaysender.protocol.rtsp.RtspParser
import dev.carplaysender.protocol.rtsp.RtspRequest
import java.io.DataInputStream
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** A head unit on loopback: real sockets, real SRP, real encryption, scripted input. */
class MockReceiver(private val setupCode: String = "3939") : AutoCloseable {
    var identity: KeyPairBytes = CryptoPrimitives.generateEd25519KeyPair()
    val controllers = ConcurrentHashMap<String, ByteArray>()
    val requests = LinkedBlockingQueue<String>()
    /** (opcode, plaintext body, header) of everything received on the screen stream. */
    val video = LinkedBlockingQueue<Triple<Int, ByteArray, CarPlayVideoHeader>>()
    /** (streamType, decrypted RTP packet) of everything received on UDP audio streams. */
    val audio = LinkedBlockingQueue<Pair<Long, OpenedAudioPacket>>()
    /** Commands sent by the phone via POST /command on the control channel. */
    val commands = LinkedBlockingQueue<PDict>()
    /** Stream types torn down via per-stream TEARDOWN. */
    val tornDownStreams = LinkedBlockingQueue<Long>()
    val timingReplies = LinkedBlockingQueue<ByteArray>()
    val acks = LinkedBlockingQueue<String>()
    /** Bodies of the phone's answers to commands. */
    val answers = LinkedBlockingQueue<ByteArray>()
    @Volatile var failure: Throwable? = null
    /** Optional microphone payloads sent back as soon as a mic-enabled type-100 stream is set up. */
    var micPayloads: List<ByteArray> = emptyList()
    /** Sends the microphone to where the sound comes from, and not to the named port. */
    @Volatile var micToSoundSource: Boolean = false
    /** When true, accepts RTSP SETUP type=130 (iAP2 over Wi-Fi) and runs a full encrypted iAP2 handshake. */
    @Volatile var acceptIap2Tunnel: Boolean = false
    /** When true, runs an iAP2 handshake over legacy RTSP iAPSendMessage commands (BMW/Mini EntryEVO). */
    @Volatile var acceptIap2OverCommand: Boolean = false
    /** Answers 400 to speech while music is open, and the other way round, as a Mini does. */
    @Volatile var oneMainStream: Boolean = false
    private val openMainStreams = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    val setups = LinkedBlockingQueue<PDict>()

    /** An older receiver signs speech with the whole packet header, in both directions. */
    @Volatile var sourceVersion: String = "950.7.1"
    @Volatile var signsWholeHeader: Boolean = false
    /** What /info says about it; null leaves it out. */
    @Volatile var nightMode: Boolean? = null
    /** Describes itself as the adapter that needs the video to stop while it shows its own screen. */
    @Volatile var ottocast: Boolean = false
    @Volatile var oemIcon: ByteArray? = null
    /** When true, omits displays/hid/audio from unauthenticated GET /info (matches BMW/Mini EntryEVO). */
    @Volatile var omitDisplaysBeforeAuth: Boolean = false
    /** When true, only returns displays when GET /info includes a qualifier plist requesting "displays". */
    @Volatile var requireQualifierForDisplays: Boolean = false
    /** When true, never lists displays. */
    @Volatile var neverListDisplays: Boolean = false
    /** When non-null, rejects /pair-setup and /pair-verify with 403 unless X-Apple-HKP matches. */
    @Volatile var requiredHkp: String? = null
    /** When true, answers 200 to GET /info but says nothing, as a `_carplay-ctrl._tcp` service does. */
    @Volatile var emptyInfo: Boolean = false
    /** When true, answers 455 to GET /info until the connection is encrypted. */
    @Volatile var refuseInfoBeforeAuth: Boolean = false
    /** When true, answers 455 to GET /info until the session SETUP, even on an encrypted connection. */
    @Volatile var refuseInfoBeforeSetup: Boolean = false
    /** When true, answers 455 to pairing as well. */
    @Volatile var refusePairing: Boolean = false
    /** When true, accepts the session SETUP and then hangs up, as a Mini without a Bluetooth link does. */
    @Volatile var hangUpAfterSetup: Boolean = false
    val iap2TunnelAuthenticated = LinkedBlockingQueue<Boolean>()
    val iap2CommandAuthenticated = LinkedBlockingQueue<Boolean>()
    /** Answers to the subscription to song information, over the command channel. */
    val songUpdates = LinkedBlockingQueue<Iap2ControlMessage>()
    private val iap2CommandReplies = LinkedBlockingQueue<ByteArray>()

    private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    private val closeables = LinkedBlockingQueue<AutoCloseable>().apply { add(server) }

    @Volatile private var eventSocket: Socket? = null
    private lateinit var eventCipher: HapEncryptedStream
    private lateinit var shared: ByteArray

    init {
        background { while (true) server.accept().let { s -> closeables.add(s); background { control(s) } } }
    }

    fun awaitEventChannel() { while (eventSocket == null) Thread.sleep(5) }

    fun sendCommand(command: PDict) {
        val body = BplistEncoder.encode(command)
        val head = "POST /command RTSP/1.0\r\nContent-Type: application/x-apple-binary-plist\r\nContent-Length: ${body.size}\r\nCSeq: 1\r\n\r\n"
        eventSocket!!.getOutputStream().write(eventCipher.encrypt(head.toByteArray() + body))
    }

    fun endSession(reset: Boolean = false) {
        awaitEventChannel()
        eventSocket!!.run {
            if (reset) setSoLinger(true, 0)
            close()
        }
    }

    override fun close() = closeables.forEach { runCatching { it.close() } }

    private fun background(block: () -> Unit) {
        thread(isDaemon = true) {
            try { block() } catch (e: java.io.IOException) { /* closed */ } catch (e: Throwable) { failure = e }
        }
    }

    private fun control(socket: Socket) {
        var cipher: HapEncryptedStream? = null
        val pairing = Pairing()
        var plain = ByteArray(0)
        var sessionSetUp = false
        val buffer = ByteArray(8192)
        while (true) {
            val n = socket.getInputStream().read(buffer)
            if (n < 0) return
            plain += cipher?.feed(buffer.copyOf(n)) ?: buffer.copyOf(n)
            while (true) {
                val (request, used) = RtspParser.parseRequest(plain) ?: break
                plain = plain.copyOfRange(used, plain.size)
                val path = "/" + request.uri.substringAfter("://").substringAfter('/')
                requests.add("${request.method} ${if (request.method in setOf("GET", "POST")) path else ""}".trim() + if (cipher == null) " (clear)" else "")
                val hkpRequired = requiredHkp
                val actualHkp = request.headers.entries.firstOrNull { it.key.equals("X-Apple-HKP", ignoreCase = true) }?.value
                if (hkpRequired != null && (path == "/pair-setup" || path == "/pair-verify") && actualHkp != hkpRequired) {
                    val forbidden = "RTSP/1.0 403 Forbidden\r\nCSeq: ${request.cSeq}\r\nContent-Length: 0\r\n\r\n".toByteArray()
                    socket.getOutputStream().write(cipher?.encrypt(forbidden) ?: forbidden)
                    continue
                }
                if (cipher == null && (path == "/info" && refuseInfoBeforeAuth || path.startsWith("/pair-") && refusePairing) ||
                    path == "/info" && refuseInfoBeforeSetup && !sessionSetUp
                ) {
                    val refused = "RTSP/1.0 455 Method Not Valid In This State\r\nCSeq: ${request.cSeq}\r\nContent-Length: 0\r\n\r\n".toByteArray()
                    socket.getOutputStream().write(cipher?.encrypt(refused) ?: refused)
                    continue
                }
                if (request.method == "SETUP") sessionSetUp = true
                if (request.method == "SETUP" && refuses(request)) {
                    val refused = "RTSP/1.0 400 Bad Request\r\nCSeq: ${request.cSeq}\r\nContent-Length: 0\r\n\r\n".toByteArray()
                    socket.getOutputStream().write(cipher?.encrypt(refused) ?: refused)
                    continue
                }
                val body = when {
                    path == "/info" && emptyInfo -> ByteArray(0)
                    path == "/info" -> {
                        val reqDict = if (request.body.isNotEmpty()) BplistDecoder.decode(request.body) as? PDict else null
                        val qualified = reqDict?.array("qualifier").orEmpty().filterIsInstance<PString>().map { it.value }.toSet()
                        BplistEncoder.encode(info(authenticated = cipher != null, requestedQualifier = qualified))
                    }
                    path == "/pair-setup" -> pairing.setup(Tlv8.decode(request.body))
                    path == "/pair-verify" -> pairing.verify(Tlv8.decode(request.body))
                    path == "/command" -> {
                        val cmd = BplistDecoder.decode(request.body) as? PDict
                        if (cmd != null) {
                            commands.add(cmd)
                            if (cmd.string("type") == "iAPSendMessage") {
                                val data = cmd.dict("params")?.data("data") ?: cmd.data("data")
                                if (data != null && data.isNotEmpty()) iap2CommandReplies.add(data)
                            }
                        }
                        ByteArray(0)
                    }
                    request.method == "SETUP" -> BplistEncoder.encode(setup(socket, request))
                    request.method == "TEARDOWN" -> {
                        if (request.body.isNotEmpty()) {
                            val dict = BplistDecoder.decode(request.body) as? PDict
                            dict?.array("streams").orEmpty().filterIsInstance<PDict>()
                                .mapNotNull { it.int("type") }
                                .onEach(openMainStreams::remove)
                                .forEach(tornDownStreams::add)
                        }
                        ByteArray(0)
                    }
                    else -> ByteArray(0)
                }
                val head = "RTSP/1.0 200 OK\r\nCSeq: ${request.cSeq}\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray()
                socket.getOutputStream().write(cipher?.encrypt(head + body) ?: (head + body))
                if (hangUpAfterSetup && request.method == "SETUP") return socket.close()
                if (cipher == null) pairing.verifiedSecret?.let {
                    shared = it
                    cipher = HapEncryptedStream(hkdf(it, "Control-Salt", "Control-Read-Encryption-Key"), hkdf(it, "Control-Salt", "Control-Write-Encryption-Key"))
                }
            }
        }
    }

    private fun info(authenticated: Boolean, requestedQualifier: Set<String> = emptySet()): PDict {
        val base = linkedMapOf<String, PlistValue>(
            "name" to PString("Mock HU"),
            "deviceID" to PString("AA:BB:CC:00:11:22"),
            "sourceVersion" to PString(sourceVersion)
        )
        val allowDisplays = !neverListDisplays && (authenticated || !omitDisplaysBeforeAuth) &&
            (!requireQualifierForDisplays || "displays" in requestedQualifier)
        if (allowDisplays) {
            base["displays"] = PArray(listOf(PDict(mapOf(
                "type" to PInt(110), "uuid" to PString("main"), "widthPixels" to PInt(1280), "heightPixels" to PInt(720),
                "widthPhysical" to PInt(200), "heightPhysical" to PInt(110), "maxFPS" to PInt(30)
            ))))
            base["hidDevices"] = PArray(listOf(
                PDict(mapOf("uuid" to PString("2A"), "name" to PString("Knob"), "hidDescriptor" to PData(
                    byteArrayOf(0x05, 0x01, 0x09, 0x38, 0x15, 0x81.toByte(), 0x25, 0x7F, 0x75, 8, 0x95.toByte(), 1, 0x81.toByte(), 6)))),
                PDict(mapOf("uuid" to PString("2b"), "name" to PString("Broken"), "hidDescriptor" to PData(byteArrayOf(0x26))))
            ))
            base["audioFormats"] = PArray(listOf(
                PDict(mapOf("type" to PInt(100), "audioType" to PString("speechRecognition"), "audioOutputFormats" to PInt(0x70004154), "audioInputFormats" to PInt(0x70004154))),
                PDict(mapOf("type" to PInt(100), "audioType" to PString("telephony"), "audioOutputFormats" to PInt(0x70004154), "audioInputFormats" to PInt(0x70004154))),
                PDict(mapOf("type" to PInt(101), "audioType" to PString("default"), "audioOutputFormats" to PInt(0x7000C3FC))),
                PDict(mapOf("type" to PInt(102), "audioType" to PString("media"), "audioOutputFormats" to PInt(0x800000)))
            ))
        }
        if (ottocast) { base["manufacturer"] = PString("Samuncle"); base["model"] = PString("Angle") }
        nightMode?.let { base["nightMode"] = PlistValue.PBool(it) }
        oemIcon?.let { base["oemIcon"] = PlistValue.PData(it); base["oemIconLabel"] = PString("MINI") }
        return PDict(base)
    }

    private fun refuses(request: RtspRequest): Boolean {
        val stream = (BplistDecoder.decode(request.body) as PDict).array("streams")?.single() as PDict? ?: return false
        setups.add(stream)
        val type = stream.int("type")
        if (!oneMainStream || type != 100L && type != 102L) return false
        return openMainStreams.isNotEmpty() || !openMainStreams.add(type)
    }

    private fun setup(socket: Socket, request: RtspRequest): PDict {
        val body = BplistDecoder.decode(request.body) as PDict
        val stream = body.array("streams")?.single() as PDict?
        if (stream == null) {
            val timingPort = body.int("timingPort")!!.toInt()
            background { timing(socket.inetAddress, timingPort) }
            val events = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).also(closeables::add)
            eventSocket = null // that of an earlier connection; awaitEventChannel waits for the new one
            background { event(events.accept()) }
            return PDict(mapOf("eventPort" to PInt(events.localPort.toLong()), "timingPort" to PInt(1)))
        }
        val type = stream.int("type") ?: 110L
        val connectionId = stream.int("streamConnectionID")!!
        val outKey = hkdf(shared, "DataStream-Salt${java.lang.Long.toUnsignedString(connectionId)}", "DataStream-Output-Encryption-Key")
        if (type == 110L) {
            val data = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).also(closeables::add)
            background { screen(data.accept(), outKey) }
            return PDict(mapOf("streams" to PArray(listOf(PDict(mapOf("type" to PInt(110), "dataPort" to PInt(data.localPort.toLong())))))))
        }
        if (type == 130L) {
            if (!acceptIap2Tunnel) return PDict(mapOf("streams" to PArray(emptyList())))
            val inKey = hkdf(shared, "DataStream-Salt${java.lang.Long.toUnsignedString(connectionId)}", "DataStream-Input-Encryption-Key")
            val data = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).also(closeables::add)
            background { iap2Tunnel(data.accept(), writeKey = inKey, readKey = outKey) }
            return PDict(mapOf("streams" to PArray(listOf(PDict(mapOf("type" to PInt(130), "dataPort" to PInt(data.localPort.toLong())))))))
        }
        val udp = DatagramSocket(0, InetAddress.getLoopbackAddress()).also(closeables::add)
        val ctrl = DatagramSocket(0, InetAddress.getLoopbackAddress()).also(closeables::add)
        val answerMic = { port: Int ->
            val inKey = hkdf(shared, "DataStream-Salt${java.lang.Long.toUnsignedString(connectionId)}", "DataStream-Input-Encryption-Key")
            sendMic(socket.inetAddress, port, inKey, micPayloads)
        }
        background { audioDownlink(type, udp, outKey, answerMic.takeIf { type == 100L && micToSoundSource }) }
        val micPort = stream.int("dataPort")?.toInt()
        if (!micToSoundSource && type == 100L && micPort != null && micPort in 1..65535 && micPayloads.isNotEmpty()) {
            val inKey = hkdf(shared, "DataStream-Salt${java.lang.Long.toUnsignedString(connectionId)}", "DataStream-Input-Encryption-Key")
            val payloads = micPayloads
            background { sendMic(socket.inetAddress, micPort, inKey, payloads) }
        }
        return PDict(
            mapOf(
                "streams" to PArray(
                    listOf(
                        PDict(
                            mapOf(
                                "type" to PInt(type),
                                "dataPort" to PInt(udp.localPort.toLong()),
                                "controlPort" to PInt(ctrl.localPort.toLong()),
                                "streamConnectionID" to PInt(connectionId)
                            )
                        )
                    )
                )
            )
        )
    }

    private fun audioDownlink(type: Long, socket: DatagramSocket, key: ByteArray, answer: ((Int) -> Unit)?) {
        val buf = ByteArray(AudioPacketCodec.MAX_DATAGRAM_BYTES)
        while (true) {
            val packet = DatagramPacket(buf, buf.size)
            socket.receive(packet)
            val opened = if (signsWholeHeader && type != 102L) openSignedByHeader(key, buf.copyOf(packet.length)) else AudioPacketCodec.open(key, buf, packet.length)
            if (opened == null) unreadable.incrementAndGet() else audio.add(type to opened)
            answer?.invoke(packet.port)
        }
    }

    /** Speech that the car could not read, and so did not play. */
    val unreadable = java.util.concurrent.atomic.AtomicInteger()

    private fun openSignedByHeader(key: ByteArray, packet: ByteArray): OpenedAudioPacket? {
        val header = AudioPacketCodec.readHeader(packet)!!
        val counterAt = packet.size - AudioPacketCodec.COUNTER_BYTES
        val nonce = ByteArray(4) + packet.copyOfRange(counterAt, packet.size)
        return runCatching {
            header.opened(CryptoPrimitives.chacha20Poly1305Decrypt(key, nonce, packet.copyOfRange(header.end, counterAt), packet.copyOf(header.end)))
        }.getOrNull()
    }

    private fun sendMic(host: InetAddress, port: Int, key: ByteArray, payloads: List<ByteArray>) {
        // Send from an ephemeral socket (not the receiver's dataPort), matching real head units.
        DatagramSocket().use { ephemeral ->
            payloads.forEachIndexed { index, payload ->
                val wire = AudioPacketCodec.seal(key, 100, index, index * 960, 0, index.toLong(), payload, signWholeHeader = signsWholeHeader)
                ephemeral.send(DatagramPacket(wire, wire.size, host, port))
            }
        }
    }

    private fun event(socket: Socket) {
        closeables.add(socket)
        eventCipher = HapEncryptedStream(hkdf(shared, "Events-Salt", "Events-Write-Encryption-Key"), hkdf(shared, "Events-Salt", "Events-Read-Encryption-Key"))
        eventSocket = socket
        if (acceptIap2OverCommand) {
            background { iap2OverCommand() }
        }
        var plain = ByteArray(0)
        val buffer = ByteArray(4096)
        while (true) {
            val n = socket.getInputStream().read(buffer)
            if (n < 0) return
            plain += eventCipher.feed(buffer.copyOf(n)).also { if (it.isNotEmpty()) acks.add(it.decodeToString()) }
            while (true) {
                val (response, used) = RtspParser.parseResponse(plain) ?: break
                plain = plain.copyOfRange(used, plain.size)
                answers.add(response.body)
            }
        }
    }

    private fun iap2OverCommand() {
        var plain = ByteArray(0)
        fun readAtLeast(n: Int): ByteArray {
            while (plain.size < n) {
                plain += iap2CommandReplies.take()
            }
            val out = plain.copyOf(n)
            plain = plain.copyOfRange(n, plain.size)
            return out
        }
        fun sendBytes(bytes: ByteArray) {
            sendCommand(
                PDict(
                    mapOf(
                        "type" to PString("iAPSendMessage"),
                        "params" to PDict(mapOf("data" to PData(bytes)))
                    )
                )
            )
        }
        fun readPacket(): Iap2LinkPacket {
            val head = readAtLeast(9)
            val len = ((head[2].toInt() and 0xFF) shl 8) or (head[3].toInt() and 0xFF)
            return Iap2LinkPacket.decode(head + readAtLeast(len - 9))
        }

        var seq = 42
        var peerSeq = 0
        var csmBuf = ByteArray(0)
        fun sendMsg(id: Int, vararg params: Iap2Param) {
            seq = (seq + 1) and 0xFF
            val payload = Iap2ControlMessage(id, params.toList()).encode()
            sendBytes(Iap2LinkPacket(Iap2Constants.CTRL_ACK, seq, peerSeq, 10, payload).encode())
        }
        fun expectMsg(id: Int): Iap2ControlMessage {
            while (true) {
                if (csmBuf.size >= 6) {
                    val len = ((csmBuf[2].toInt() and 0xFF) shl 8) or (csmBuf[3].toInt() and 0xFF)
                    if (csmBuf.size >= len) {
                        val msg = Iap2ControlMessage.decode(csmBuf.copyOf(len))
                        csmBuf = csmBuf.copyOfRange(len, csmBuf.size)
                        if (msg.messageId == id) return msg
                        continue
                    }
                }
                val pkt = readPacket()
                if (pkt.payload.isEmpty()) continue
                peerSeq = pkt.seqNum
                csmBuf += pkt.payload
                sendBytes(Iap2LinkPacket(Iap2Constants.CTRL_ACK, seq, peerSeq, 0).encode())
            }
        }

        sendBytes(Iap2Constants.DETECT_SEQUENCE)
        check(readAtLeast(6).contentEquals(Iap2Constants.DETECT_SEQUENCE))
        val syn = Iap2LinkPacket.buildSyn(seq, maxOutstanding = 4, maxPacketSize = 2048, controlSessionId = 10)
        sendBytes(syn.encode())
        val synAck = readPacket()
        check(synAck.isSyn && synAck.isAck && synAck.ackNum == seq)
        peerSeq = synAck.seqNum
        sendBytes(Iap2LinkPacket(Iap2Constants.CTRL_ACK, seq, peerSeq, 0).encode())

        expectMsg(Iap2Constants.MSG_START_IDENTIFICATION)
        sendMsg(Iap2Constants.MSG_IDENTIFICATION_INFO, Iap2Param(0, "Mock EntryEVO".toByteArray() + 0))
        expectMsg(Iap2Constants.MSG_IDENTIFICATION_ACCEPTED)
        expectMsg(Iap2Constants.MSG_REQUEST_AUTH_CERT)
        sendMsg(Iap2Constants.MSG_AUTH_CERT, Iap2Param(0, ByteArray(128) { 1 }))
        expectMsg(Iap2Constants.MSG_REQUEST_AUTH_CHALLENGE)
        sendMsg(Iap2Constants.MSG_AUTH_RESPONSE, Iap2Param(0, ByteArray(64)))
        expectMsg(Iap2Constants.MSG_AUTH_SUCCEEDED)
        iap2CommandAuthenticated.add(true)

        fun wanted(vararg ids: Int) = Iap2ControlMessage.encodeParams(ids.map { Iap2Param(it, ByteArray(0)) })
        sendMsg(Iap2Constants.MSG_START_NOW_PLAYING, Iap2Param(0, wanted(1, 4, 12)), Iap2Param(1, wanted(0, 1, 7)))
        while (true) songUpdates.add(expectMsg(Iap2Constants.MSG_NOW_PLAYING_UPDATE))
    }

    private fun screen(socket: Socket, key: ByteArray) {
        closeables.add(socket)
        val input = DataInputStream(socket.getInputStream())
        var counter = 0L
        while (true) {
            val raw = ByteArray(128).also(input::readFully)
            val header = CarPlayVideoHeader.decode(raw)
            val body = ByteArray(header.payloadSize).also(input::readFully)
            val plain = if (header.opcode == 0) {
                CryptoPrimitives.chacha20Poly1305Decrypt(key, CryptoPrimitives.hapCounterNonce(counter++), body, raw)
            } else body
            video.add(Triple(header.opcode, plain, header))
        }
    }

    private fun iap2Tunnel(socket: Socket, writeKey: ByteArray, readKey: ByteArray) = socket.use { s ->
        val cipher = HapEncryptedStream(writeKey = writeKey, readKey = readKey)
        val rawIn = s.getInputStream()
        val rawOut = s.getOutputStream()
        var plain = ByteArray(0)
        val buf = ByteArray(4096)

        fun readAtLeast(n: Int): ByteArray {
            while (plain.size < n) {
                val r = rawIn.read(buf)
                if (r < 0) throw java.io.IOException("EOF")
                plain += cipher.feed(buf.copyOf(r))
            }
            val out = plain.copyOf(n)
            plain = plain.copyOfRange(n, plain.size)
            return out
        }

        fun sendEncrypted(bytes: ByteArray) {
            rawOut.write(cipher.encrypt(bytes))
            rawOut.flush()
        }

        fun readPacket(): Iap2LinkPacket {
            val head = readAtLeast(9)
            val len = ((head[2].toInt() and 0xFF) shl 8) or (head[3].toInt() and 0xFF)
            return Iap2LinkPacket.decode(head + readAtLeast(len - 9))
        }

        var seq = 42
        var peerSeq = 0
        var csmBuf = ByteArray(0)
        fun sendMsg(id: Int, vararg params: Iap2Param) {
            seq = (seq + 1) and 0xFF
            val payload = Iap2ControlMessage(id, params.toList()).encode()
            sendEncrypted(Iap2LinkPacket(Iap2Constants.CTRL_ACK, seq, peerSeq, 10, payload).encode())
        }
        fun expectMsg(id: Int): Iap2ControlMessage {
            while (true) {
                if (csmBuf.size >= 6) {
                    val len = ((csmBuf[2].toInt() and 0xFF) shl 8) or (csmBuf[3].toInt() and 0xFF)
                    if (csmBuf.size >= len) {
                        val msg = Iap2ControlMessage.decode(csmBuf.copyOf(len))
                        csmBuf = csmBuf.copyOfRange(len, csmBuf.size)
                        if (msg.messageId == id) return msg
                        continue
                    }
                }
                val pkt = readPacket()
                if (pkt.payload.isEmpty()) continue
                peerSeq = pkt.seqNum
                csmBuf += pkt.payload
                sendEncrypted(Iap2LinkPacket(Iap2Constants.CTRL_ACK, seq, peerSeq, 0).encode())
            }
        }

        sendEncrypted(Iap2Constants.DETECT_SEQUENCE)
        check(readAtLeast(6).contentEquals(Iap2Constants.DETECT_SEQUENCE))
        val syn = Iap2LinkPacket.buildSyn(seq, maxOutstanding = 4, maxPacketSize = 2048, controlSessionId = 10)
        sendEncrypted(syn.encode())
        val synAck = readPacket()
        check(synAck.isSyn && synAck.isAck && synAck.ackNum == seq)
        peerSeq = synAck.seqNum
        sendEncrypted(Iap2LinkPacket(Iap2Constants.CTRL_ACK, seq, peerSeq, 0).encode())

        expectMsg(Iap2Constants.MSG_START_IDENTIFICATION)
        sendMsg(Iap2Constants.MSG_IDENTIFICATION_INFO, Iap2Param(0, "Mock BMW".toByteArray() + 0))
        expectMsg(Iap2Constants.MSG_IDENTIFICATION_ACCEPTED)
        expectMsg(Iap2Constants.MSG_REQUEST_AUTH_CERT)
        sendMsg(Iap2Constants.MSG_AUTH_CERT, Iap2Param(0, ByteArray(128) { 1 }))
        expectMsg(Iap2Constants.MSG_REQUEST_AUTH_CHALLENGE)
        sendMsg(Iap2Constants.MSG_AUTH_RESPONSE, Iap2Param(0, ByteArray(64)))
        expectMsg(Iap2Constants.MSG_AUTH_SUCCEEDED)
        iap2TunnelAuthenticated.add(true)
        // Keep the tunnel open until the session closes it.
        while (rawIn.read(buf) >= 0) Unit
    }

    private fun timing(host: InetAddress, port: Int) = DatagramSocket().use { udp ->
        val request = ByteBuffer.allocate(32).put(0x80.toByte()).put(210.toByte()).putShort(7).putLong(24, 0x1122334455667788).array()
        udp.send(DatagramPacket(request, 32, host, port))
        val reply = DatagramPacket(ByteArray(64), 64)
        udp.soTimeout = 3000
        udp.receive(reply)
        timingReplies.add(reply.data.copyOf(reply.length))
    }

    /** The accessory's half of HAP pairing. */
    private inner class Pairing {
        var verifiedSecret: ByteArray? = null
        private val b = BigInteger(256, SecureRandom())
        private val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        private val v = SrpClient.G.modPow(BigInteger(1, SrpClient.sha512(salt, SrpClient.sha512("Pair-Setup:$setupCode".toByteArray()))), SrpClient.N)
        private val k = BigInteger(1, SrpClient.sha512(SrpClient.unsigned(SrpClient.N), SrpClient.pad(SrpClient.G)))
        private val pubB = SrpClient.pad((k * v + SrpClient.G.modPow(b, SrpClient.N)).mod(SrpClient.N))
        private var srpKey = ByteArray(0)
        private val ephemeral = CryptoPrimitives.generateX25519KeyPair()
        private var peerEphemeral = ByteArray(0)
        private var secret = ByteArray(0)
        private val id = "mock-accessory".toByteArray()

        private fun error(state: Int) = Tlv8.encode(listOf(6 to byteArrayOf(state.toByte()), 7 to byteArrayOf(2)))

        fun setup(t: Map<Int, ByteArray>): ByteArray = when (t[6]!![0].toInt()) {
            1 -> Tlv8.encode(listOf(6 to byteArrayOf(2), 3 to pubB, 2 to salt))
            3 -> {
                val a = t[3]!!
                val u = BigInteger(1, SrpClient.sha512(a, pubB))
                val s = (BigInteger(1, a) * v.modPow(u, SrpClient.N)).modPow(b, SrpClient.N)
                srpKey = SrpClient.sha512(SrpClient.unsigned(s))
                val hn = SrpClient.sha512(SrpClient.unsigned(SrpClient.N)); val hg = SrpClient.sha512(byteArrayOf(5))
                val expected = SrpClient.sha512(ByteArray(64) { (hn[it].toInt() xor hg[it].toInt()).toByte() },
                    SrpClient.sha512("Pair-Setup".toByteArray()), salt, a, pubB, srpKey)
                if (!expected.contentEquals(t[4])) error(4)
                else Tlv8.encode(listOf(6 to byteArrayOf(4), 4 to SrpClient.sha512(a, expected, srpKey)))
            }
            else -> {
                val key = hkdf(srpKey, "Pair-Setup-Encrypt-Salt", "Pair-Setup-Encrypt-Info")
                val sub = Tlv8.decode(CryptoPrimitives.chacha20Poly1305Decrypt(key, CryptoPrimitives.hapLabelNonce("PS-Msg05"), t[5]!!))
                val signKey = hkdf(srpKey, "Pair-Setup-Controller-Sign-Salt", "Pair-Setup-Controller-Sign-Info")
                check(CryptoPrimitives.ed25519Verify(sub[3]!!, signKey + sub[1]!! + sub[3]!!, sub[10]!!))
                controllers[sub[1]!!.decodeToString()] = sub[3]!!
                val mine = hkdf(srpKey, "Pair-Setup-Accessory-Sign-Salt", "Pair-Setup-Accessory-Sign-Info")
                val signature = CryptoPrimitives.ed25519Sign(identity.privateKey, mine + id + identity.publicKey)
                val out = Tlv8.encode(listOf(1 to id, 3 to identity.publicKey, 10 to signature))
                Tlv8.encode(listOf(6 to byteArrayOf(6), 5 to CryptoPrimitives.chacha20Poly1305Encrypt(key, CryptoPrimitives.hapLabelNonce("PS-Msg06"), out)))
            }
        }

        fun verify(t: Map<Int, ByteArray>): ByteArray {
            fun key() = hkdf(secret, "Pair-Verify-Encrypt-Salt", "Pair-Verify-Encrypt-Info")
            if (t[6]!![0].toInt() == 1) {
                peerEphemeral = t[3]!!
                secret = CryptoPrimitives.x25519SharedSecret(ephemeral.privateKey, peerEphemeral)
                val signature = CryptoPrimitives.ed25519Sign(identity.privateKey, ephemeral.publicKey + id + peerEphemeral)
                val sealed = CryptoPrimitives.chacha20Poly1305Encrypt(key(), CryptoPrimitives.hapLabelNonce("PV-Msg02"), Tlv8.encode(listOf(1 to id, 10 to signature)))
                return Tlv8.encode(listOf(6 to byteArrayOf(2), 3 to ephemeral.publicKey, 5 to sealed))
            }
            val sub = Tlv8.decode(CryptoPrimitives.chacha20Poly1305Decrypt(key(), CryptoPrimitives.hapLabelNonce("PV-Msg03"), t[5]!!))
            val controller = controllers[sub[1]!!.decodeToString()] ?: return error(4)
            check(CryptoPrimitives.ed25519Verify(controller, peerEphemeral + sub[1]!! + ephemeral.publicKey, sub[10]!!))
            verifiedSecret = secret
            return Tlv8.encode(listOf(6 to byteArrayOf(4)))
        }
    }

    private fun hkdf(secret: ByteArray, salt: String, info: String) =
        CryptoPrimitives.hkdfSha512(secret, salt.toByteArray(), info.toByteArray(), 32)
}
