package dev.carplaysender.app

/**
 * Removes personal data from a log before it leaves the phone. Every distinct value gets a numbered
 * placeholder (`<MAC-1>`, `<NAME-2>`), so one device can still be followed through the log.
 *
 * Kept on purpose, because they are needed for debugging and identify nobody: local IPv4 addresses,
 * ports, model names, protocol versions and standard Bluetooth service UUIDs.
 */
object LogRedactor {
    /**
     * @param knownNames names to remove wherever they appear, such as paired devices
     * @param keep values never treated as a name, such as the phone's model
     */
    fun redact(text: String, knownNames: Collection<String> = emptyList(), keep: Collection<String> = emptyList()): String {
        val names = Placeholders("NAME")
        val macs = Placeholders("MAC")
        val ids = Placeholders("ID")
        val ipv6 = Placeholders("IPV6")
        val keys = Placeholders("KEY")

        val kept = (keep + GENERIC_NAMES).mapTo(HashSet()) { it.lowercase() }
        val found = (knownNames + namesIn(text))
            .map { it.trim() }
            .filter { it.length >= 2 && it.lowercase() !in kept && !it.startsWith("_") && !MAC.matches(it) && !IPV4.matches(it) }
            .distinct()
            .sortedByDescending { it.length } // the longest first, so that a name inside another one cannot split it

        var out = text
        if (found.isNotEmpty()) {
            val anyName = Regex(found.joinToString("|", prefix = "(?<![\\p{L}\\p{N}])(?:", postfix = ")(?![\\p{L}\\p{N}])") { Regex.escape(it) })
            out = anyName.replace(out) { names[it.value] }
        }
        return out.lineSequence().joinToString("\n") { line ->
            var s = MAC.replace(line) { macs[it.value.uppercase().replace('-', ':')] }
            s = RAOP_MAC.replace(s) { macs[it.value.uppercase().chunked(2).joinToString(":")] }
            // Service UUIDs name a Bluetooth profile, not a device, and are the point of this line.
            if ("Head unit services:" !in s) {
                s = UUID.replace(s) { if (STANDARD_UUID.containsMatchIn(it.value)) it.value else ids[it.value.lowercase()] }
            }
            s = ID_FIELD.replace(s) { it.groupValues[1] + ids[it.groupValues[2].lowercase()] }
            s = LONG_HEX.replace(s) { keys[it.value.lowercase()] }
            s = IPV6.replace(s) { if (isIpv6(it.value)) ipv6[it.value.lowercase()] else it.value }
            s = EMAIL.replace(s, "<EMAIL>")
            // Addresses an app or the car was asked to open may hold a phone number or a destination.
            s = REQUEST_UI_URL.replace(s) { it.groupValues[1] + "<removed>" }
            s = OPENED_URI.replace(s) { it.groupValues[1] + "<removed>" }
            URL_QUERY.replace(s) { it.groupValues[1] + "?<removed>" }
        }
    }

    private fun namesIn(text: String): Set<String> = buildSet {
        for (line in text.lineSequence()) {
            for (pattern in NAME_IN_LINE) pattern.findAll(line).forEach { add(it.groupValues[1]) }
            MDNS_INSTANCE.findAll(line).forEach {
                add(it.groupValues[1])
                add(it.groupValues[1].substringAfter('@')) // RAOP instances are "<mac>@<name>"
            }
            LOCAL_HOST.findAll(line).map { it.groupValues[1] }.filter { "._" !in it }.forEach { add(it) }
        }
    }

    private fun isIpv6(value: String): Boolean =
        ("::" in value || value.count { it == ':' } == 7) &&
            value.any { it.isLetterOrDigit() } && value != "::1" && !value.startsWith("::ffff:", ignoreCase = true)

    private class Placeholders(private val kind: String) {
        private val seen = HashMap<String, String>()
        operator fun get(value: String): String = seen.getOrPut(value) { "<$kind-${seen.size + 1}>" }
    }

    /** Names that say nothing about the owner; replacing them would only make the log harder to read. */
    private val GENERIC_NAMES = setOf(
        "CarPlay", "CarPlay accessory", "CarPlay receiver", "CarPlaySender", "carplay-sender",
        "AirPlay", "iPhone", "iPad", "BMW", "MINI", "localhost"
    )

    /** The places where the app logs a network, car or device name. Keep in step with the log calls. */
    private val NAME_IN_LINE = listOf(
        Regex("""ssid='(.+?)' ch="""),
        Regex("""Wi-Fi '(.+?)' on port"""),
        Regex("""\bJoined (.+?) \(local """),
        Regex("""will ask to join (.+?)(?= \(hidden probe\)|$)"""),
        Regex("""\bIdentified (.+?) \[sentByAcc"""),
        Regex("""\bAuthenticated (.+)$"""),
        Regex("""\bINFO info (.+?) \([^()]*, AirPlay """),
        Regex("""\b(?:connection|connection on .+?) from (.+)$"""),
        Regex("""'(.+?)' -> """),
        Regex("""\bNSD (?:found|registered) \S+ '(.+?)'(?= on port|$)"""),
        Regex("""\bAdvertising \S+ '(.+?)' on """),
        Regex("""\bname='(.+?)'(?= \w+=|$)""")
    )

    /** `<instance>._airplay._tcp` in an mDNS summary, whose items are joined by a comma without a space. */
    private val MDNS_INSTANCE = Regex("""((?:[^,=>|\[\];]|, )+?)\._[A-Za-z0-9-]+\._(?:tcp|udp)""")
    private val LOCAL_HOST = Regex("""([^\s,=>|\[\]()'";]+)\.local\b""")

    private val MAC = Regex("""(?<![0-9A-Fa-f:-])(?:[0-9A-Fa-f]{2}[-:]){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:-])""")
    private val RAOP_MAC = Regex("""(?<![0-9A-Za-z])[0-9A-Fa-f]{12}(?=@)""")
    private val UUID = Regex("""(?<![0-9A-Za-z])[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}(?![0-9A-Za-z])""")
    private val STANDARD_UUID = Regex("""(?i)-0000-1000-8000-00805f9b34fb$|-deca-fade-deca-""")
    private val ID_FIELD = Regex("""(?i)(\b(?:serialNumber|deviceID|accessoryID|pi|psi|gid|hkid)='?)([^\s'<;,\]]+)""")
    private val LONG_HEX = Regex("""(?<![0-9A-Za-z])[0-9A-Fa-f]{32,}(?![0-9A-Za-z])""")
    private val IPV4 = Regex("""\d{1,3}(?:\.\d{1,3}){3}""")
    private val IPV6 = Regex("""(?<![\w:.])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?:%\w+)?(?![\w:])""")
    private val EMAIL = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")
    private val REQUEST_UI_URL = Regex("""(\brequestUI [A-Za-z][\w+.-]*:).+$""")
    private val OPENED_URI = Regex("""(?i)(\bdat=[a-z][\w+.-]*:|\b(?:google\.navigation|geo|waze|tel|sms|smsto|mailto|sip):)[^\s}]+""")
    private val URL_QUERY = Regex("""(?i)(\bhttps?://[^\s?]+)\?[^\s}]+""")
}
