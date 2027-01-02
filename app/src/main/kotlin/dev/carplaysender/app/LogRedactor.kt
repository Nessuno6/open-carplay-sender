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
        val vins = Placeholders("VIN")
        val apps = Placeholders("APP")

        val kept = (keep + GENERIC_NAMES).mapTo(HashSet()) { it.lowercase() }
        val found = (knownNames + namesIn(text))
            .map { it.trim() }
            .filter { it.length >= 2 && it.lowercase() !in kept && !it.startsWith("_") && !MAC.matches(it) && !IPV4.matches(it) }
            .distinct()
            .sortedByDescending { it.length } // the longest first, so that a name inside another one cannot split it

        var out = text
        if (found.isNotEmpty()) {
            val anyName = Regex(found.joinToString("|", prefix = "(?<![\\p{L}\\p{N}])(?:", postfix = ")(?![\\p{L}\\p{N}])") { Regex.escape(it) })
            out = out.lineSequence().joinToString("\n") { line ->
                // A device may well be called "BT", but the app's own label at the start says nothing about it.
                val label = LABEL.find(line)?.value.orEmpty()
                label + anyName.replace(line.substring(label.length)) { names[it.value] }
            }
        }
        return out.lineSequence().joinToString("\n") { line ->
            // Before anything else, so that no placeholder is spent on it.
            val known = OTHER_TXT.replace(OTHER_SERVICE.replace(line, "$1[<removed>]"), "$1 [<removed>]")
            var s = MAC.replace(known) { macs[it.value.uppercase().replace('-', ':')] }
            s = RAOP_MAC.replace(s) { macs[it.value.uppercase().chunked(2).joinToString(":")] }
            // Service UUIDs name a Bluetooth profile, not a device, and are the point of this line.
            if ("Head unit services:" !in s) {
                s = UUID.replace(s) { if (STANDARD_UUID.containsMatchIn(it.value)) it.value else ids[it.value.lowercase()] }
            }
            s = ID_FIELD.replace(s) { it.groupValues[1] + ids[it.groupValues[2].lowercase()] }
            s = LONG_HEX.replace(s) { keys[it.value.lowercase()] }
            s = IPV6.replace(s) {
                // The colon after an address, as in "from <address>: ...", is not part of it.
                val address = if (it.value.endsWith(":") && !it.value.endsWith("::")) it.value.dropLast(1) else it.value
                if (isIpv6(address)) ipv6[address.lowercase()] + it.value.drop(address.length) else it.value
            }
            s = VIN.replace(s) { vins[it.value.uppercase()] }
            s = EMAIL.replace(s, "<EMAIL>")
            s = APP.replace(s) { if (isKeptApp(it.value)) it.value else apps[it.value] }
            s = APP_WINDOW.replace(s, "$1")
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

    private fun isKeptApp(name: String) =
        name.endsWith(".local") || KEPT_APPS.any { name == it || name.startsWith("$it.") }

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
        "AirPlay", "iPhone", "iPad", "Android", "BMW", "MINI", "localhost"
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
        Regex("""\bname='(.+?)'(?= \w+=|$)"""),
        // The music player, which says what someone listens with.
        Regex("""\bMUSIC info (.+?) (?:plays|is paused) \(""")
    )

    /** `<instance>._airplay._tcp` in an mDNS summary, whose items are joined by a comma without a space. */
    private val MDNS_INSTANCE = Regex("""((?:[^,=>|\[\];]|, )+?)\._[A-Za-z0-9-]+\._(?:tcp|udp)""")
    private val LOCAL_HOST = Regex("""([^\s,=>|\[\]()'";]+)\.local\b""")

    /**
     * What devices nearby say about themselves in mDNS, such as a phone's name and serial number. Only the
     * services of the car matter here. First in a packet's summary, then in the line for a single service.
     */
    private const val NOT_THE_CAR = """(?!_(?:airplay|carplay|carplay-ctrl|raop)\._)_[A-Za-z0-9-]+\._(?:tcp|udp)"""
    private val OTHER_SERVICE = Regex("""(\.$NOT_THE_CAR\.local)\[[^\]]*\]""")
    private val OTHER_TXT = Regex("""(: $NOT_THE_CAR\S* '.*?' -> \S+) \[[^\]]*\]""")

    /** An app's package name: which apps someone uses in the car is nobody's business. At least three parts, or two with a usual start. */
    private val APP = Regex("""(?<![\w.@-])(?:(?:com|org|net|io|me|app|tv|[a-z]{2})\.[a-zA-Z]\w*|[a-z][a-z0-9_]*(?:\.[a-zA-Z]\w*){2})(?:\.[a-zA-Z]\w*)*(?![\w@])""")
    /** A window of an app, as in `<app>/.Window`. Its own name may tell the app too. */
    private val APP_WINDOW = Regex("""(<APP-\d+>)/(?:<APP-\d+>|\.?[\w.$]+)""")

    /** Code, Android itself and the assistants, which problem reports are about and which say nothing about the owner. */
    private val KEPT_APPS = listOf(
        "dev.carplaysender", "android", "androidx", "com.android", "java", "javax", "kotlin", "kotlinx", "libcore", "dalvik", "sun",
        "org.bouncycastle", "dev.chrisbanes", "rikka", "moe.shizuku", "com.apple", "com.google.android.gms",
        "com.google.android.googlequicksearchbox", "com.google.android.apps.bard", "com.samsung.android.bixby"
    )

    /** Time, layer and direction, as [DiagnosticLogStore] writes them. */
    private val LABEL = Regex("""^\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} [A-Z0-9-]+ (?:info|sent|received) """)
    private val MAC = Regex("""(?<![0-9A-Fa-f:-])(?:[0-9A-Fa-f]{2}[-:]){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:-])""")
    private val RAOP_MAC = Regex("""(?<![0-9A-Za-z])[0-9A-Fa-f]{12}(?=@)""")
    private val UUID = Regex("""(?<![0-9A-Za-z])[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}(?![0-9A-Za-z])""")
    private val STANDARD_UUID = Regex("""(?i)-0000-1000-8000-00805f9b34fb$|-deca-fade-deca-""")
    private val ID_FIELD = Regex("""(?i)(\b(?:serialNumber|serial|AirPlay-Receiver-Device-ID|deviceID|accessoryID|vin|pi|psi|gid|hkid)='?)([^\s'<;,\]]+)""")
    private val LONG_HEX = Regex("""(?<![0-9A-Za-z])[0-9A-Fa-f]{32,}(?![0-9A-Za-z])""")
    private val IPV4 = Regex("""\d{1,3}(?:\.\d{1,3}){3}""")
    private val IPV6 = Regex("""(?<![\w:.])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?:%\w+)?(?![\w]|:\S)""")
    /**
     * A car's chassis number: 17 characters without I, O or Q, the last four digits. Ordinary long numbers and
     * words are left alone. Idea from djulemidas' fork, https://github.com/djulemidas/open-carplay-sender (MIT).
     */
    private val VIN = Regex("""(?i)(?<![0-9A-Z])(?=[0-9]{0,12}[A-Z])(?=[A-Z]{0,12}[0-9])[A-HJ-NPR-Z0-9]{13}[0-9]{4}(?![0-9A-Z])""")
    private val EMAIL = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")
    private val REQUEST_UI_URL = Regex("""(\brequestUI [A-Za-z][\w+.-]*:).+$""")
    private val OPENED_URI = Regex("""(?i)(\bdat=[a-z][\w+.-]*:|\b(?:google\.navigation|geo|waze|tel|sms|smsto|mailto|sip):)[^\s}]+""")
    private val URL_QUERY = Regex("""(?i)(\bhttps?://[^\s?]+)\?[^\s}]+""")
}
