package dev.carplaysender.protocol

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import dev.carplaysender.protocol.iap2.TrackInfo
import dev.carplaysender.protocol.iap2.Iap2Bootstrap
import dev.carplaysender.protocol.iap2.Iap2Constants
import dev.carplaysender.protocol.iap2.Iap2ControlMessage
import dev.carplaysender.protocol.iap2.Iap2LinkPacket
import dev.carplaysender.protocol.iap2.Iap2Param
import dev.carplaysender.protocol.net.BlockingStreamTransport
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.DataInputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class Iap2BootstrapTest {

    /** The head unit's end of the link, written against the wire format rather than our link class. */
    private class Accessory(socket: Socket) {
        private val input = DataInputStream(socket.getInputStream())
        private val output = socket.getOutputStream()
        private var seq = 99
        private var peerSeq = 0
        private var pending = ByteArray(0)
        val seen = mutableListOf<Int>()

        fun open(window: Int, maxPacket: Int) {
            output.write(Iap2Constants.DETECT_SEQUENCE)
            input.readFully(ByteArray(6))
            val syn = Iap2LinkPacket.buildSyn(seq, maxOutstanding = window, maxPacketSize = maxPacket, controlSessionId = 10)
            output.write(syn.encode())
            val answer = read()
            check(answer.isSyn && answer.isAck && answer.ackNum == seq) { "bad SYN-ACK $answer" }
            peerSeq = answer.seqNum
            output.write(Iap2LinkPacket(Iap2Constants.CTRL_ACK, seq, peerSeq, 0).encode())
        }

        fun sendRawSynAndCheckSynAck(syn: Iap2LinkPacket) {
            output.write(syn.encode())
            while (true) {
                val answer = read()
                if (answer.isSyn && answer.isAck) {
                    check(answer.payload.isNotEmpty()) { "expected SYN+ACK with payload, got $answer" }
                    peerSeq = answer.seqNum
                    return
                }
                if (answer.payload.isNotEmpty()) {
                    peerSeq = answer.seqNum
                    pending += answer.payload
                }
            }
        }

        private fun read(): Iap2LinkPacket {
            val head = ByteArray(9).also(input::readFully)
            val length = ((head[2].toInt() and 0xFF) shl 8) or (head[3].toInt() and 0xFF)
            return Iap2LinkPacket.decode(head + ByteArray(length - 9).also(input::readFully))
        }

        fun send(id: Int, vararg params: Iap2Param, chunk: Int = 1000) {
            for (part in Iap2ControlMessage(id, params.toList()).encode().toList().chunked(chunk)) {
                seq = (seq + 1) and 0xFF
                output.write(Iap2LinkPacket(Iap2Constants.CTRL_ACK, seq, peerSeq, 10, part.toByteArray()).encode())
            }
        }

        fun expect(id: Int): Iap2ControlMessage {
            while (true) {
                if (pending.size >= 6) {
                    val length = ((pending[2].toInt() and 0xFF) shl 8) or (pending[3].toInt() and 0xFF)
                    if (pending.size >= length) {
                        val message = Iap2ControlMessage.decode(pending.copyOf(length))
                        pending = pending.copyOfRange(length, pending.size)
                        seen += message.messageId
                        if (message.messageId == id) return message
                        continue
                    }
                }
                val packet = read()
                if (packet.payload.isEmpty()) continue
                check(packet.seqNum == ((peerSeq + 1) and 0xFF)) { "gap: ${packet.seqNum} after $peerSeq" }
                peerSeq = packet.seqNum
                check(packet.sessionId == 10)
                pending += packet.payload
                output.write(Iap2LinkPacket(Iap2Constants.CTRL_ACK, seq, peerSeq, 0).encode())
            }
        }
    }

    private fun text(id: Int, value: String) = Iap2Param(id, value.toByteArray() + 0)

    private fun <T> withAccessory(
        script: Accessory.() -> Unit,
        create: (BlockingStreamTransport) -> Iap2Bootstrap = { Iap2Bootstrap(it) { } },
        block: suspend (Iap2Bootstrap) -> T
    ): T =
        ServerSocket(0).use { server ->
            var failure: Throwable? = null
            val accessory = thread(isDaemon = true) {
                try { server.accept().use { Accessory(it).script() } } catch (e: Throwable) { failure = e }
            }
            val socket = Socket("127.0.0.1", server.localPort)
            try {
                runBlocking { block(create(BlockingStreamTransport(socket))) }
            } finally {
                accessory.join(3000)
                socket.close()
                failure?.let { throw AssertionError("accessory script failed", it) }
            }
        }

    private fun Accessory.identifyAndAuthenticate(certificateChunk: Int = 1000) {
        expect(0x1D00)
        send(0x1D01, text(0, "Mock car"))
        expect(0x1D02)
        expect(0xAA00)
        send(0xAA01, Iap2Param(0, ByteArray(900) { 1 }), chunk = certificateChunk)
        assertEquals(32, expect(0xAA02).param(0)!!.data.size)
        send(0xAA03, Iap2Param(0, ByteArray(64)))
        expect(0xAA05)
        send(0x5000) // a subscription this sender does not serve
    }

    @Test
    fun `bootstrap yields the head unit's Wi-Fi and AirPlay endpoint`() {
        val endpoint = withAccessory({
            open(window = 5, maxPacket = 2048)
            identifyAndAuthenticate(certificateChunk = 100) // certificate split over ten packets
            expect(0x5702)
            send(0x5703, text(1, "CAR"), text(2, "secret123"), Iap2Param(3, byteArrayOf(2)), Iap2Param(4, byteArrayOf(36)))
            assertEquals(1, expect(0x4300).param(1)!!.asGroup().single().asUnsigned())
            val wireless = Iap2ControlMessage.encodeParams(listOf(text(0, "CAR"), text(1, "secret123"),
                Iap2Param(2, byteArrayOf(36)), text(3, "192.168.49.1"), text(3, "fe80::1"), Iap2Param(4, byteArrayOf(2))))
            send(0x4301, Iap2Param(1, wireless), Iap2Param(2, byteArrayOf(0, 0, 0x1B, 0x59)), text(4, "0f".repeat(32)), text(5, "1.0"))
            assertTrue(0x4E0D in seen)
        }) { it.negotiate() }

        assertEquals("Mock car", endpoint.accessoryName)
        assertEquals("CAR" to "secret123", endpoint.wifi.ssid to endpoint.wifi.passphrase)
        assertEquals(36, endpoint.wifi.channel)
        assertEquals(listOf("192.168.49.1", "fe80::1"), endpoint.hosts)
        assertEquals(7001, endpoint.port)
        assertEquals(List(32) { 15.toByte() }, endpoint.publicKey!!.toList())
    }

    @Test
    fun `a car that subscribes early gets the song over Bluetooth, even with a window of one`() {
        val song = TrackInfo("Title", "Artist", "", 1_000, playing = false, positionMs = 0, measuredAtNanos = 0, speed = 0f, appName = "")
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        ServerSocket(0).use { server ->
            val accessory = thread(isDaemon = true) {
                server.accept().use { socket ->
                    Accessory(socket).apply {
                        open(window = 1, maxPacket = 24) // every update takes several packets
                        identifyAndAuthenticate()
                        val wanted = Iap2ControlMessage.encodeParams(listOf(Iap2Param(1, ByteArray(0)), Iap2Param(12, ByteArray(0))))
                        send(0x5000, Iap2Param(0, wanted))
                        expect(0x5702)
                        send(0x5703, text(1, "CAR"), text(2, "secret123"))
                        repeat(2) { got += expect(0x5001).param(0)!!.asGroup().joinToString { it.asUtf8String() } }
                    }
                }
            }
            val playing = MutableStateFlow<TrackInfo?>(song)
            Socket("127.0.0.1", server.localPort).use { socket ->
                runBlocking {
                    val bootstrap = Iap2Bootstrap(BlockingStreamTransport(socket), "uuid", playing) { }
                    bootstrap.negotiateWifi()
                    val link = launch(Dispatchers.Default) { runCatching { bootstrap.keepAlive() } }
                    assertEquals("Title, Artist", withContext(Dispatchers.IO) { got.poll(5, java.util.concurrent.TimeUnit.SECONDS) })
                    playing.value = song.copy(title = "Another")
                    assertEquals("Another, Artist", withContext(Dispatchers.IO) { got.poll(5, java.util.concurrent.TimeUnit.SECONDS) })
                    withContext(Dispatchers.IO) { accessory.join(3_000); socket.close() }
                    link.cancel()
                }
            }
        }
    }

    @Test
    fun `small packets and a window of one still work`() {
        val endpoint = withAccessory({
            open(window = 1, maxPacket = 24)
            identifyAndAuthenticate()
            expect(0x5702)
            send(0x5703, text(1, "CAR"), text(2, "secret123"))
            expect(0x4300)
            send(0x4301, Iap2Param(2, byteArrayOf(0, 0, 0x1B, 0x58)))
        }) { it.negotiate() }
        assertEquals("CAR", endpoint.wifi.ssid)
        assertEquals(7000, endpoint.port)
    }

    @Test
    fun `NBT Evo bootstrap succeeds without 0x4301`() {
        ServerSocket(0).use { server ->
            var failure: Throwable? = null
            val accessory = thread(isDaemon = true) {
                try {
                    server.accept().use { sock ->
                        Accessory(sock).apply {
                            open(window = 5, maxPacket = 2048)
                            identifyAndAuthenticate()
                            expect(0x5702)
                            send(0x5703, text(1, "MINI-CARPLAY"), text(2, "mini-pass"), Iap2Param(4, byteArrayOf(36)))
                            expect(0x4300)
                            Thread.sleep(300)
                        }
                    }
                } catch (e: Throwable) { failure = e }
            }
            val socket = Socket("127.0.0.1", server.localPort)
            try {
                val endpoint = runBlocking {
                    Iap2Bootstrap(BlockingStreamTransport(socket), startSessionTimeoutMs = 100L) { }.negotiate()
                }
                assertEquals("Mock car", endpoint.accessoryName)
                assertEquals("MINI-CARPLAY", endpoint.wifi.ssid)
                assertEquals("mini-pass", endpoint.wifi.passphrase)
                assertEquals(36, endpoint.wifi.channel)
                assertEquals(emptyList<String>(), endpoint.hosts)
                assertEquals(7000, endpoint.port)
            } finally {
                accessory.join(3000)
                socket.close()
                failure?.let { throw AssertionError("accessory script failed", it) }
            }
        }
    }

    @Test
    fun `EntryNav2 repeated SYN after handshake receives SYN+ACK with payload`() {
        val endpoint = withAccessory({
            open(window = 5, maxPacket = 2048)
            // Re-send SYN after handshake, as EntryNav2 head units do.
            val syn = Iap2LinkPacket.buildSyn(99, maxOutstanding = 5, maxPacketSize = 2048, controlSessionId = 10)
            sendRawSynAndCheckSynAck(syn)
            identifyAndAuthenticate()
            expect(0x5702)
            send(0x5703, text(1, "ENTRYNAV"), text(2, "pass1234"))
            expect(0x4300)
            send(0x4301, Iap2Param(2, byteArrayOf(0, 0, 0x1B, 0x58)))
        }) { it.negotiate() }
        assertEquals("ENTRYNAV", endpoint.wifi.ssid)
    }

    @Test
    fun `negotiateWifi keeps link open and receives late 0x4301 via keepAlive`() {
        ServerSocket(0).use { server ->
            var failure: Throwable? = null
            val accessory = thread(isDaemon = true) {
                try {
                    server.accept().use { sock ->
                        Accessory(sock).apply {
                            open(window = 5, maxPacket = 2048)
                            identifyAndAuthenticate()
                            expect(0x5702)
                            send(0x5703, text(1, "MINI03304 CarPlay"), text(2, "mini-pass"), Iap2Param(4, byteArrayOf(36)))
                            expect(0x4300)
                            // Simulate a head unit that sends 0x4301 after the phone begins Wi-Fi join.
                            Thread.sleep(250)
                            val wireless = Iap2ControlMessage.encodeParams(listOf(text(3, "172.16.222.49")))
                            send(0x4301, Iap2Param(1, wireless), Iap2Param(2, byteArrayOf(0, 0, 0x13, 0x88.toByte())))
                            Thread.sleep(200)
                        }
                    }
                } catch (e: Throwable) { failure = e }
            }
            val socket = Socket("127.0.0.1", server.localPort)
            try {
                runBlocking {
                    val bootstrap = Iap2Bootstrap(BlockingStreamTransport(socket)) { }
                    val initial = bootstrap.negotiateWifi()
                    assertEquals("MINI03304 CarPlay", initial.wifi.ssid)
                    val keepAlive = launch { runCatching { bootstrap.keepAlive() } }
                    val startInfo = withTimeout(2_000) { bootstrap.startSession.filterNotNull().first() }
                    assertEquals(listOf("172.16.222.49"), startInfo.hosts)
                    assertEquals(5000, startInfo.port)
                    keepAlive.cancel()
                }
            } finally {
                accessory.join(3000)
                socket.close()
                failure?.let { throw AssertionError("accessory script failed", it) }
            }
        }
    }

    @Test
    fun `MINI NBT Evo rxFromDev receives 0x4E0C and 0x4E0D without undeclared 0x4300`() {
        val rxFromDev = byteArrayOf(
            0x4E, 0x0D, 0x57, 0x02, 0xEA.toByte(), 0x00, 0xEA.toByte(), 0x01, 0x4E, 0x0C
        )
        val sentByAcc = byteArrayOf(0x57, 0x03)
        var capturedUuid = ""
        var saw4300 = false
        withAccessory({
            open(window = 5, maxPacket = 2048)
            expect(0x1D00)
            send(0x1D01, text(0, "MINI03304"), Iap2Param(6, sentByAcc), Iap2Param(7, rxFromDev))
            expect(0x1D02)
            expect(0xAA00)
            send(0xAA01, Iap2Param(0, ByteArray(900) { 1 }))
            expect(0xAA02)
            send(0xAA03, Iap2Param(0, ByteArray(64)))
            expect(0xAA05)
            val uuidMsg = expect(0x4E0C)
            capturedUuid = uuidMsg.param(0)!!.asUtf8String()
            expect(0x5702)
            expect(0x4E0D)
            send(0x5703, text(1, "MINI03304 CarPlay"), text(2, "secret32"), Iap2Param(3, byteArrayOf(2)), Iap2Param(4, byteArrayOf(11)))
            Thread.sleep(150)
            saw4300 = 0x4300 in seen
        }) { it.negotiateWifi() }
        assertTrue(capturedUuid.isNotBlank())
        assertTrue(!saw4300)
    }

    private fun Accessory.identifyAs(name: String, sends: List<Int>, accepts: List<Int>) {
        fun ids(list: List<Int>) = list.flatMap { listOf((it shr 8).toByte(), it.toByte()) }.toByteArray()
        expect(0x1D00)
        send(0x1D01, text(0, name), Iap2Param(6, ids(sends)), Iap2Param(7, ids(accepts)))
        expect(0x1D02)
        expect(0xAA00)
        send(0xAA01, Iap2Param(0, ByteArray(900) { 1 }))
        expect(0xAA02)
        send(0xAA03, Iap2Param(0, ByteArray(64)))
        expect(0xAA05)
    }

    @Test
    fun `a car that ignores 0x5702, such as an XPeng G6, may give its Wi-Fi in 0x4301`() {
        var deviceName = ""
        val (initial, start) = withAccessory({
            open(window = 3, maxPacket = 1532)
            identifyAs(
                "XPeng",
                sends = listOf(0xAA06, 0x4154, 0x4156, 0x415B, 0x415C, 0x4301),
                accepts = listOf(0x4E09, 0x4300, 0x4E0C, 0x4E0B, 0x4155)
            )
            expect(0x4E0C)
            deviceName = expect(0x4E09).param(0)!!.asUtf8String()
            assertEquals(1, expect(0x4300).param(1)!!.asGroup().single().asUnsigned())
            val wireless = Iap2ControlMessage.encodeParams(
                listOf(text(0, "XPENG"), text(1, "secret123"), Iap2Param(2, byteArrayOf(36)), text(3, "192.168.5.1"))
            )
            send(0x4301, Iap2Param(1, wireless), Iap2Param(2, byteArrayOf(0, 0, 0x1B, 0x58)))
        }, { Iap2Bootstrap(it, deviceName = "My phone") { } }) { it.negotiateWifi() to it.startSession.value }

        assertEquals("My phone", deviceName)
        assertEquals("XPENG" to "secret123", initial.wifi.ssid to initial.wifi.passphrase)
        assertEquals(36, initial.wifi.channel)
        assertEquals(listOf("192.168.5.1"), start!!.hosts)
    }

    @Test
    fun `a car that answers 0x5702 without listing it, such as a BYD Sealion 7, is asked too`() {
        var availability = 0
        val wifi = withAccessory({
            open(window = 5, maxPacket = 2048)
            identifyAs("BYD", sends = listOf(0xAA06, 0x4301), accepts = listOf(0x4300, 0x4E09, 0x4E0A, 0x4E0B, 0x4E0C))
            expect(0x5702)
            expect(0x4300)
            Thread.sleep(250) // longer than the repeat below, which is not for a car that does not list 0x5702
            send(0x5703, text(1, "BYD"), text(2, "secret123secret"), Iap2Param(3, byteArrayOf(2)), Iap2Param(4, byteArrayOf(40)))
            Thread.sleep(200)
            availability = seen.count { it == 0x4300 }
        }, { Iap2Bootstrap(it, wifiRequestRepeatMs = 100L) { } }) { it.negotiateWifi().wifi }
        assertEquals("BYD" to "secret123secret", wifi.ssid to wifi.passphrase)
        assertEquals(40, wifi.channel)
        assertEquals(1, availability)
    }

    @Test
    fun `a 0x4301 without Wi-Fi details does not end the wait for them`() {
        val (wifi, start) = withAccessory({
            open(window = 5, maxPacket = 2048)
            identifyAs("Car", sends = listOf(0xAA06, 0x4301), accepts = listOf(0x4300))
            expect(0x4300)
            send(0x4301, Iap2Param(2, byteArrayOf(0, 0, 0x1B, 0x59)))
            send(0x5703, text(1, "CAR"), text(2, "secret123"))
            Thread.sleep(200)
        }) { it.negotiateWifi().wifi to it.startSession.value }
        assertEquals("CAR", wifi.ssid)
        assertEquals(7001, start!!.port)
    }

    @Test
    fun `the Wi-Fi details are asked for again if the car ignored the first request`() {
        val wifi = withAccessory({
            open(window = 3, maxPacket = 5000)
            identifyAs(
                "Nissan",
                sends = listOf(0xAA01, 0xAA03, 0xAA06, 0x5703),
                accepts = listOf(0xAA00, 0xAA02, 0xAA04, 0xAA05, 0x4E09, 0x4E0D, 0x4E0E, 0x5702)
            )
            expect(0x5702)
            expect(0x4E0D)
            assertEquals("02:00:00:AA:BB:CC", expect(0x4E0E).param(0)!!.asUtf8String())
            expect(0x5702)
            send(0x5703, text(1, "NISSAN"), text(2, "secret123"))
            Thread.sleep(200)
        }, { Iap2Bootstrap(it, wifiRequestRepeatMs = 100L, bluetoothAddress = { "02:00:00:AA:BB:CC" }) { } }) { it.negotiateWifi().wifi }
        assertEquals("NISSAN", wifi.ssid)
    }

    @Test
    fun `losing the link during the bootstrap is reported`() {
        withAccessory({ open(window = 5, maxPacket = 2048); expect(0x1D00) }) { bootstrap ->
            assertThrows<IOException> { runBlocking { bootstrap.negotiate() } }
        }
    }
}
