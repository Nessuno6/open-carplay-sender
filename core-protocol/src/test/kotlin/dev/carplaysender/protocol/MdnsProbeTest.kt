package dev.carplaysender.protocol

import dev.carplaysender.protocol.net.MdnsProbe
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream

class MdnsProbeTest {

    @Test
    fun `only AirPlay services take sessions, not the one for invitations`() {
        fun service(type: String) = MdnsProbe.ResolvedService(type, "Car", "192.168.1.101", 7000, emptyMap())
        assertTrue(service("_airplay._tcp.local").takesSessions)
        assertTrue(service("_airplay._tcp.").takesSessions)
        assertFalse(service("_carplay-ctrl._tcp.local").takesSessions)
        assertFalse(service("_adb._tcp.local").takesSessions)
    }

    @Test
    fun `encodePtrQuery builds valid DNS-SD query with QU bit`() {
        val packet = MdnsProbe.encodePtrQuery(listOf("_airplay._tcp.local", "_carplay-ctrl._tcp.local"), unicastResponse = true)
        assertTrue(packet.size > 12)
        // QDCOUNT = 2
        assertEquals(0, packet[4].toInt())
        assertEquals(2, packet[5].toInt())
        // Ends with QTYPE=PTR(12), QCLASS=0x8001 (IN + QU)
        assertEquals(0x00, packet[packet.size - 4].toInt() and 0xFF)
        assertEquals(0x0C, packet[packet.size - 3].toInt() and 0xFF)
        assertEquals(0x80, packet[packet.size - 2].toInt() and 0xFF)
        assertEquals(0x01, packet[packet.size - 1].toInt() and 0xFF)
    }

    @Test
    fun `decodes compressed PTR SRV TXT and A records from head unit response`() {
        val response = buildMdnsResponse(
            serviceType = "_airplay._tcp.local",
            instanceLabel = "MINI03304",
            hostName = "MINI03304.local",
            port = 49152,
            ipv4 = byteArrayOf(172.toByte(), 16, 222.toByte(), 49),
            txtEntries = listOf("deviceid=AA:BB:CC:DD:EE:FF", "features=0x5A7FFFF7", "srcvers=366.0")
        )

        val parsed = MdnsProbe.decodePacket(response)
        assertTrue(parsed.isResponse)
        assertEquals(1, parsed.ptrs.size)
        assertEquals(1, parsed.srvs.size)
        assertEquals(1, parsed.txts.size)
        assertEquals(1, parsed.addresses.size)

        val agg = MdnsProbe.Aggregator()
        agg.add(parsed)
        val services = agg.resolvedServices()
        assertEquals(1, services.size)
        val svc = services.single()
        assertEquals("_airplay._tcp.local", svc.serviceType)
        assertEquals("MINI03304", svc.instanceName)
        assertEquals("172.16.222.49", svc.host)
        assertEquals(49152, svc.port)
        assertEquals("366.0", svc.txt["srcvers"])
        assertEquals("AA:BB:CC:DD:EE:FF", svc.txt["deviceid"])
    }

    @Test
    fun `aggregates PTR in first packet and SRV plus A in follow-up packet`() {
        val ptrOnly = buildPtrOnlyResponse("_carplay-ctrl._tcp.local", "MINI03304._carplay-ctrl._tcp.local")
        val agg = MdnsProbe.Aggregator()
        val needed = agg.add(MdnsProbe.decodePacket(ptrOnly))
        assertEquals(listOf("MINI03304._carplay-ctrl._tcp.local"), needed)
        assertTrue(agg.resolvedServices().isEmpty())

        val srvAndA = buildSrvAndAResponse(
            instanceFqdn = "MINI03304._carplay-ctrl._tcp.local",
            hostName = "mini.local",
            port = 5000,
            ipv4 = byteArrayOf(172.toByte(), 16, 222.toByte(), 49)
        )
        agg.add(MdnsProbe.decodePacket(srvAndA))
        val services = agg.resolvedServices()
        assertEquals(1, services.size)
        assertEquals("_carplay-ctrl._tcp.local", services[0].serviceType)
        assertEquals("172.16.222.49", services[0].host)
        assertEquals(5000, services[0].port)
    }

    @Test
    fun `encodeServiceAnnouncement round-trips through decodePacket and Aggregator`() {
        val pkt = MdnsProbe.encodeServiceAnnouncement(
            serviceType = "_carplay-ctrl._tcp.local",
            instanceName = "GalaxyS25",
            hostName = "carplay-sender.local",
            ipv4 = byteArrayOf(172.toByte(), 16, 222.toByte(), 50),
            port = 49200,
            txt = mapOf("id" to "AA:BB:CC:DD:EE:FF", "srcvers" to "366.0", "flags" to "0x4")
        )
        val parsed = MdnsProbe.decodePacket(pkt)
        assertTrue(parsed.isResponse)
        assertEquals(2, parsed.ptrs.size)
        assertEquals(1, parsed.srvs.size)
        assertEquals(1, parsed.txts.size)
        assertEquals(1, parsed.addresses.size)

        val agg = MdnsProbe.Aggregator()
        agg.add(parsed)
        val svc = agg.resolvedServices().single()
        assertEquals("_carplay-ctrl._tcp.local", svc.serviceType)
        assertEquals("GalaxyS25", svc.instanceName)
        assertEquals("172.16.222.50", svc.host)
        assertEquals(49200, svc.port)
        assertEquals("AA:BB:CC:DD:EE:FF", svc.txt["id"])
        assertEquals("366.0", svc.txt["srcvers"])
        assertEquals("0x4", svc.txt["flags"])
    }

    @Test
    fun `truncated or corrupted packets are safely ignored`() {
        val empty = MdnsProbe.decodePacket(ByteArray(4))
        assertTrue(empty.ptrs.isEmpty() && empty.srvs.isEmpty())

        // Compression pointer loop pointing to itself at offset 12
        val loop = byteArrayOf(
            0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 0,
            0xC0.toByte(), 0x0C
        )
        val parsed = MdnsProbe.decodePacket(loop)
        assertTrue(parsed.srvs.isEmpty())
    }

    private fun buildMdnsResponse(
        serviceType: String,
        instanceLabel: String,
        hostName: String,
        port: Int,
        ipv4: ByteArray,
        txtEntries: List<String>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // Header: ID=0, Flags=0x8400 (response+AA), QD=0, AN=1, NS=0, AR=3
        out.writeShort(0); out.writeShort(0x8400); out.writeShort(0)
        out.writeShort(1); out.writeShort(0); out.writeShort(3)

        val serviceTypeOffset = out.size() // offset 12
        out.writeName(serviceType)
        out.writeShort(MdnsProbe.TYPE_PTR); out.writeShort(1); out.writeInt(120)
        val ptrRdata = ByteArrayOutputStream().apply {
            writeLabel(instanceLabel)
            writePointer(serviceTypeOffset)
        }.toByteArray()
        out.writeShort(ptrRdata.size)
        val instanceOffset = out.size()
        out.write(ptrRdata)

        // SRV record referencing compressed instance name
        out.writePointer(instanceOffset)
        out.writeShort(MdnsProbe.TYPE_SRV); out.writeShort(0x8001); out.writeInt(120)
        val srvRdata = ByteArrayOutputStream().apply {
            writeShort(0); writeShort(0); writeShort(port)
            writeName(hostName)
        }.toByteArray()
        out.writeShort(srvRdata.size)
        val hostOffset = out.size() + 6
        out.write(srvRdata)

        // TXT record
        out.writePointer(instanceOffset)
        out.writeShort(MdnsProbe.TYPE_TXT); out.writeShort(0x8001); out.writeInt(120)
        val txtRdata = ByteArrayOutputStream().apply {
            for (e in txtEntries) writeLabel(e)
        }.toByteArray()
        out.writeShort(txtRdata.size)
        out.write(txtRdata)

        // A record referencing compressed host name
        out.writePointer(hostOffset)
        out.writeShort(MdnsProbe.TYPE_A); out.writeShort(0x8001); out.writeInt(120)
        out.writeShort(4)
        out.write(ipv4)
        return out.toByteArray()
    }

    private fun buildPtrOnlyResponse(serviceType: String, instanceFqdn: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.writeShort(0); out.writeShort(0x8400); out.writeShort(0)
        out.writeShort(1); out.writeShort(0); out.writeShort(0)
        out.writeName(serviceType)
        out.writeShort(MdnsProbe.TYPE_PTR); out.writeShort(1); out.writeInt(120)
        val target = ByteArrayOutputStream().apply { writeName(instanceFqdn) }.toByteArray()
        out.writeShort(target.size)
        out.write(target)
        return out.toByteArray()
    }

    private fun buildSrvAndAResponse(instanceFqdn: String, hostName: String, port: Int, ipv4: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.writeShort(0); out.writeShort(0x8400); out.writeShort(0)
        out.writeShort(2); out.writeShort(0); out.writeShort(0)
        out.writeName(instanceFqdn)
        out.writeShort(MdnsProbe.TYPE_SRV); out.writeShort(1); out.writeInt(120)
        val srv = ByteArrayOutputStream().apply {
            writeShort(0); writeShort(0); writeShort(port); writeName(hostName)
        }.toByteArray()
        out.writeShort(srv.size)
        out.write(srv)

        out.writeName(hostName)
        out.writeShort(MdnsProbe.TYPE_A); out.writeShort(1); out.writeInt(120)
        out.writeShort(4)
        out.write(ipv4)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeShort(v: Int) {
        write((v ushr 8) and 0xFF); write(v and 0xFF)
    }

    private fun ByteArrayOutputStream.writeInt(v: Int) {
        write((v ushr 24) and 0xFF); write((v ushr 16) and 0xFF)
        write((v ushr 8) and 0xFF); write(v and 0xFF)
    }

    private fun ByteArrayOutputStream.writePointer(offset: Int) {
        write(0xC0 or ((offset ushr 8) and 0x3F)); write(offset and 0xFF)
    }

    private fun ByteArrayOutputStream.writeLabel(text: String) {
        val bytes = text.encodeToByteArray()
        write(bytes.size); write(bytes)
    }

    private fun ByteArrayOutputStream.writeName(name: String) {
        for (label in name.trimEnd('.').split('.')) writeLabel(label)
        write(0)
    }
}
