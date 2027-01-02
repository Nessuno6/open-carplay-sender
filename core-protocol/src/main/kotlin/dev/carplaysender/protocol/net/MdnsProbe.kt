package dev.carplaysender.protocol.net

import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address

/**
 * Lightweight pure-JVM mDNS / DNS-SD (RFC 6762 / RFC 6763) packet codec for discovering
 * CarPlay (`_airplay._tcp`, `_carplay-ctrl._tcp`) services over a bound CarNetwork socket.
 */
object MdnsProbe {
    const val MDNS_MULTICAST_HOST = "224.0.0.251"
    const val MDNS_PORT = 5353

    const val TYPE_A = 1
    const val TYPE_PTR = 12
    const val TYPE_TXT = 16
    const val TYPE_AAAA = 28
    const val TYPE_SRV = 33
    const val TYPE_ANY = 255

    const val CLASS_IN = 1
    private const val QU_BIT = 0x8000

    val CARPLAY_SERVICE_TYPES = listOf(
        "_airplay._tcp.local",
        "_carplay-ctrl._tcp.local",
        "_services._dns-sd._udp.local"
    )

    data class Question(val name: String, val type: Int)
    data class SrvRecord(val name: String, val target: String, val port: Int)
    data class PtrRecord(val name: String, val target: String)
    data class TxtRecord(val name: String, val attributes: Map<String, String>)
    data class AddressRecord(val name: String, val address: String, val isIpv4: Boolean)

    data class ParsedPacket(
        val isResponse: Boolean,
        val questions: List<Question>,
        val ptrs: List<PtrRecord>,
        val srvs: List<SrvRecord>,
        val txts: List<TxtRecord>,
        val addresses: List<AddressRecord>
    ) {
        fun summarize(): String {
            val parts = mutableListOf<String>()
            if (questions.isNotEmpty()) {
                parts += "Q=" + questions.joinToString(",") { "${it.name}(${typeLabel(it.type)})" }
            }
            if (ptrs.isNotEmpty()) {
                parts += "PTR=" + ptrs.joinToString(",") { "${it.name}->${it.target}" }
            }
            if (srvs.isNotEmpty()) {
                parts += "SRV=" + srvs.joinToString(",") { "${it.name}->${it.target}:${it.port}" }
            }
            if (addresses.isNotEmpty()) {
                parts += "ADDR=" + addresses.joinToString(",") { "${it.name}=${it.address}" }
            }
            if (txts.isNotEmpty()) {
                parts += "TXT=" + txts.joinToString(",") { t ->
                    "${t.name}[${t.attributes.entries.take(4).joinToString(";") { "${it.key}=${it.value}" }}]"
                }
            }
            return (if (isResponse) "R" else "Q") + " " + parts.joinToString(" | ").ifEmpty { "(empty)" }
        }

        private fun typeLabel(t: Int): String = when (t) {
            TYPE_A -> "A"
            TYPE_PTR -> "PTR"
            TYPE_TXT -> "TXT"
            TYPE_AAAA -> "AAAA"
            TYPE_SRV -> "SRV"
            TYPE_ANY -> "ANY"
            else -> t.toString()
        }
    }

    data class ResolvedService(
        val serviceType: String,
        val instanceName: String,
        val host: String,
        val port: Int,
        val txt: Map<String, String>
    ) {
        /**
         * Whether a CarPlay session can be opened here. `_carplay-ctrl._tcp` only takes invitations; some
         * receivers offer it too, and answer `/info` there with nothing.
         */
        val takesSessions: Boolean
            get() = serviceType.lowercase().let { "_airplay._tcp" in it || "_carplay" in it && "_carplay-ctrl" !in it }
    }

    /** Encodes a DNS query containing one PTR question per service type. */
    fun encodePtrQuery(serviceTypes: List<String>, unicastResponse: Boolean = true): ByteArray =
        encodeQuestions(serviceTypes.map { it to TYPE_PTR }, unicastResponse)

    /** Encodes a DNS query asking for SRV and TXT records of a specific service instance. */
    fun encodeInstanceQuery(instanceFqdn: String, unicastResponse: Boolean = true): ByteArray =
        encodeQuestions(listOf(instanceFqdn to TYPE_SRV, instanceFqdn to TYPE_TXT), unicastResponse)

    /** Encodes a DNS query asking for the IPv4 A record of a target host name. */
    fun encodeHostQuery(hostFqdn: String, unicastResponse: Boolean = true): ByteArray =
        encodeQuestions(listOf(hostFqdn to TYPE_A), unicastResponse)

    /**
     * Encodes an RFC 6762 / RFC 6763 mDNS announcement/response advertising a DNS-SD service
     * (used to publish `_carplay-ctrl._tcp.local` so head units like BMW/Mini NBT Evo discover
     * and invite this phone over the car's Wi-Fi).
     */
    fun encodeServiceAnnouncement(
        serviceType: String,
        instanceName: String,
        hostName: String,
        ipv4: ByteArray,
        port: Int,
        txt: Map<String, String>,
        ttlSeconds: Int = 120
    ): ByteArray {
        require(ipv4.size == 4) { "Expected 4-byte IPv4 address" }
        val cleanType = serviceType.trimEnd('.')
        val cleanHost = hostName.trimEnd('.')
        val instanceFqdn = "$instanceName.$cleanType"
        val out = ByteArrayOutputStream()
        // Header: ID=0, Flags=0x8400 (QR=1, AA=1), QD=0, AN=5, NS=0, AR=0
        out.writeShort(0)
        out.writeShort(0x8400)
        out.writeShort(0)
        out.writeShort(5)
        out.writeShort(0)
        out.writeShort(0)

        // 1. Service type enumeration PTR (_services._dns-sd._udp.local -> serviceType)
        val typeBytes = ByteArrayOutputStream().apply { writeDnsName(cleanType) }.toByteArray()
        out.writeRecord("_services._dns-sd._udp.local", TYPE_PTR, CLASS_IN, ttlSeconds, typeBytes)

        // 2. Service PTR (serviceType -> instanceFqdn)
        val instBytes = ByteArrayOutputStream().apply { writeDnsName(instanceFqdn) }.toByteArray()
        out.writeRecord(cleanType, TYPE_PTR, CLASS_IN, ttlSeconds, instBytes)

        // 3. SRV (instanceFqdn -> hostName:port) with cache-flush bit
        val srvData = ByteArrayOutputStream().apply {
            writeShort(0) // priority
            writeShort(0) // weight
            writeShort(port)
            writeDnsName(cleanHost)
        }.toByteArray()
        out.writeRecord(instanceFqdn, TYPE_SRV, CLASS_IN or QU_BIT, ttlSeconds, srvData)

        // 4. TXT (instanceFqdn -> key=value entries) with cache-flush bit
        val txtData = ByteArrayOutputStream().apply {
            if (txt.isEmpty()) {
                write(0)
            } else {
                for ((k, v) in txt) {
                    val entry = if (v.isEmpty()) k else "$k=$v"
                    val bytes = entry.encodeToByteArray()
                    if (bytes.size <= 255) {
                        write(bytes.size)
                        write(bytes)
                    }
                }
            }
        }.toByteArray()
        out.writeRecord(instanceFqdn, TYPE_TXT, CLASS_IN or QU_BIT, ttlSeconds, txtData)

        // 5. A (hostName -> ipv4) with cache-flush bit
        out.writeRecord(cleanHost, TYPE_A, CLASS_IN or QU_BIT, ttlSeconds, ipv4)
        return out.toByteArray()
    }

    private fun encodeQuestions(questions: List<Pair<String, Int>>, unicastResponse: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        // 12-byte DNS header: ID=0, Flags=0 (standard query), QDCOUNT=questions.size, AN/NS/AR=0
        out.writeShort(0)
        out.writeShort(0)
        out.writeShort(questions.size)
        out.writeShort(0)
        out.writeShort(0)
        out.writeShort(0)
        val qClass = CLASS_IN or if (unicastResponse) QU_BIT else 0
        for ((name, qType) in questions) {
            out.writeDnsName(name)
            out.writeShort(qType)
            out.writeShort(qClass)
        }
        return out.toByteArray()
    }

    /** Decodes a DNS/mDNS packet safely, tolerating truncated or unknown resource records. */
    fun decodePacket(data: ByteArray, length: Int = data.size): ParsedPacket {
        val limit = minOf(length, data.size)
        if (limit < 12) return ParsedPacket(false, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

        val flags = readU16(data, 2)
        val isResponse = (flags and 0x8000) != 0
        val qdCount = readU16(data, 4)
        val anCount = readU16(data, 6)
        val nsCount = readU16(data, 8)
        val arCount = readU16(data, 10)

        val questions = mutableListOf<Question>()
        var pos = 12
        repeat(qdCount) {
            val (qName, next) = readDnsName(data, limit, pos)
                ?: return ParsedPacket(isResponse, questions, emptyList(), emptyList(), emptyList(), emptyList())
            if (next + 4 > limit) return ParsedPacket(isResponse, questions, emptyList(), emptyList(), emptyList(), emptyList())
            val qType = readU16(data, next)
            questions += Question(qName, qType)
            pos = next + 4
        }

        val ptrs = mutableListOf<PtrRecord>()
        val srvs = mutableListOf<SrvRecord>()
        val txts = mutableListOf<TxtRecord>()
        val addresses = mutableListOf<AddressRecord>()

        val totalRecords = anCount + nsCount + arCount
        for (i in 0 until totalRecords) {
            if (pos >= limit) break
            val (name, afterName) = readDnsName(data, limit, pos) ?: break
            if (afterName + 10 > limit) break
            val type = readU16(data, afterName)
            val rdLength = readU16(data, afterName + 8)
            val rdataStart = afterName + 10
            val rdataEnd = rdataStart + rdLength
            if (rdataEnd > limit) break

            when (type) {
                TYPE_PTR -> {
                    readDnsName(data, limit, rdataStart)?.first?.let { target ->
                        ptrs += PtrRecord(name, target)
                    }
                }
                TYPE_SRV -> {
                    if (rdLength >= 6) {
                        val port = readU16(data, rdataStart + 4)
                        val target = readDnsName(data, limit, rdataStart + 6)?.first
                        if (target != null && port in 1..65535) {
                            srvs += SrvRecord(name, target, port)
                        }
                    }
                }
                TYPE_TXT -> {
                    txts += TxtRecord(name, parseTxt(data, rdataStart, rdataEnd))
                }
                TYPE_A -> {
                    if (rdLength == 4) {
                        runCatching {
                            Inet4Address.getByAddress(data.copyOfRange(rdataStart, rdataEnd)).hostAddress
                        }.getOrNull()?.let { ip ->
                            addresses += AddressRecord(name, ip, isIpv4 = true)
                        }
                    }
                }
                TYPE_AAAA -> {
                    if (rdLength == 16) {
                        runCatching {
                            Inet6Address.getByAddress(data.copyOfRange(rdataStart, rdataEnd)).hostAddress
                        }.getOrNull()?.let { ip ->
                            addresses += AddressRecord(name, ip, isIpv4 = false)
                        }
                    }
                }
            }
            pos = rdataEnd
        }

        return ParsedPacket(isResponse, questions, ptrs, srvs, txts, addresses)
    }

    /** Accumulates mDNS records across packets and resolves complete services. */
    class Aggregator {
        private val ptrTargets = linkedMapOf<String, MutableSet<String>>() // serviceType -> set of instance FQDNs
        private val srvs = linkedMapOf<String, SrvRecord>() // lowercase instance FQDN -> SRV
        private val txts = linkedMapOf<String, Map<String, String>>() // lowercase instance FQDN -> TXT map
        private val ipv4 = linkedMapOf<String, String>() // lowercase host FQDN -> IPv4
        private val ipv6 = linkedMapOf<String, String>() // lowercase host FQDN -> IPv6

        /** Adds a parsed packet and returns newly discovered instance FQDNs that still need SRV resolution. */
        fun add(packet: ParsedPacket): List<String> {
            val needSrv = mutableListOf<String>()
            for (ptr in packet.ptrs) {
                val key = ptr.name.lowercase()
                ptrTargets.getOrPut(key) { linkedSetOf() }.add(ptr.target)
                if (!key.startsWith("_services._dns-sd._udp") && ptr.target.lowercase() !in srvs) {
                    needSrv += ptr.target
                }
            }
            for (srv in packet.srvs) {
                srvs[srv.name.lowercase()] = srv
            }
            for (txt in packet.txts) {
                txts[txt.name.lowercase()] = txt.attributes
            }
            for (addr in packet.addresses) {
                val key = addr.name.lowercase()
                if (addr.isIpv4) ipv4[key] = addr.address else ipv6.putIfAbsent(key, addr.address)
            }
            return needSrv.filter { it.lowercase() !in srvs }.distinct()
        }

        /** Host names referenced by SRV records that do not yet have an IPv4 address. */
        fun unresolvedHosts(): List<String> =
            srvs.values.map { it.target }.filter { it.lowercase() !in ipv4 }.distinct()

        /** Discovered service types advertised via `_services._dns-sd._udp.local`. */
        fun discoveredServiceTypes(): List<String> =
            ptrTargets["_services._dns-sd._udp.local"].orEmpty().toList()

        /** Returns all resolved services, using [fallbackHost] if an SRV target had no A record. */
        fun resolvedServices(fallbackHost: String? = null): List<ResolvedService> {
            val out = mutableListOf<ResolvedService>()
            val seen = mutableSetOf<String>()
            for ((instanceKey, srv) in srvs) {
                val host = ipv4[srv.target.lowercase()]
                    ?: fallbackHost
                    ?: ipv6[srv.target.lowercase()]
                    ?: continue
                val serviceType = inferServiceType(srv.name)
                val instanceName = inferInstanceName(srv.name, serviceType)
                val dedup = "${serviceType.lowercase()}|$host:${srv.port}"
                if (seen.add(dedup)) {
                    out += ResolvedService(
                        serviceType = serviceType,
                        instanceName = instanceName,
                        host = host,
                        port = srv.port,
                        txt = txts[instanceKey].orEmpty()
                    )
                }
            }
            return out
        }

        private fun inferServiceType(fqdn: String): String {
            for ((type, instances) in ptrTargets) {
                if (type.startsWith("_services._dns-sd")) continue
                if (instances.any { it.equals(fqdn, ignoreCase = true) }) return type
            }
            val labels = fqdn.split('.')
            val idx = labels.indexOfFirst { it.startsWith("_") }
            return if (idx >= 0) labels.drop(idx).joinToString(".") else fqdn
        }

        private fun inferInstanceName(fqdn: String, serviceType: String): String {
            val suffix = ".$serviceType"
            return if (fqdn.endsWith(suffix, ignoreCase = true)) {
                fqdn.dropLast(suffix.length)
            } else {
                fqdn.substringBefore('.')
            }
        }
    }

    private fun parseTxt(data: ByteArray, start: Int, end: Int): Map<String, String> {
        val map = linkedMapOf<String, String>()
        var pos = start
        while (pos < end) {
            val len = data[pos].toInt() and 0xFF
            pos++
            if (len == 0 || pos + len > end) break
            val entry = data.decodeToString(pos, pos + len)
            val eq = entry.indexOf('=')
            if (eq > 0) {
                map[entry.substring(0, eq)] = entry.substring(eq + 1)
            } else if (entry.isNotEmpty()) {
                map[entry] = ""
            }
            pos += len
        }
        return map
    }

    private fun readDnsName(data: ByteArray, limit: Int, startPos: Int): Pair<String, Int>? {
        val labels = mutableListOf<String>()
        var pos = startPos
        var endPos = -1
        var jumps = 0
        while (pos < limit) {
            val len = data[pos].toInt() and 0xFF
            when {
                len == 0 -> {
                    if (endPos < 0) endPos = pos + 1
                    return labels.joinToString(".") to endPos
                }
                (len and 0xC0) == 0xC0 -> {
                    if (pos + 1 >= limit) return null
                    val ptr = ((len and 0x3F) shl 8) or (data[pos + 1].toInt() and 0xFF)
                    if (ptr >= limit || ++jumps > 16) return null
                    if (endPos < 0) endPos = pos + 2
                    pos = ptr
                }
                (len and 0xC0) != 0 -> return null
                else -> {
                    pos++
                    if (pos + len > limit) return null
                    labels += data.decodeToString(pos, pos + len)
                    pos += len
                }
            }
        }
        return null
    }

    private fun readU16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun ByteArrayOutputStream.writeShort(value: Int) {
        write((value ushr 8) and 0xFF)
        write(value and 0xFF)
    }

    private fun ByteArrayOutputStream.writeInt(value: Int) {
        write((value ushr 24) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 8) and 0xFF)
        write(value and 0xFF)
    }

    private fun ByteArrayOutputStream.writeRecord(
        name: String,
        type: Int,
        clazz: Int,
        ttlSeconds: Int,
        rdata: ByteArray
    ) {
        writeDnsName(name)
        writeShort(type)
        writeShort(clazz)
        writeInt(ttlSeconds)
        writeShort(rdata.size)
        write(rdata)
    }

    private fun ByteArrayOutputStream.writeDnsName(name: String) {
        val trimmed = name.trimEnd('.')
        if (trimmed.isNotEmpty()) {
            for (label in trimmed.split('.')) {
                val bytes = label.encodeToByteArray()
                write(bytes.size and 0x3F)
                write(bytes)
            }
        }
        write(0)
    }
}
