package dev.carplaysender.protocol.hid

/**
 * Parses USB HID Report Descriptors (from CarPlay /info) and decodes raw HID input reports
 * into normalized touch, rotary knob, D-pad, and steering-wheel button events.
 * Properly sign-extends signed bitfields (e.g., rotary encoders and signed hat switches).
 *
 * Descriptors come from the head unit and are untrusted: malformed or oversized ones are
 * rejected with IllegalArgumentException.
 */
object HidReportParser {
    // USB HID Usage Pages
    const val PAGE_GENERIC_DESKTOP = 0x01
    const val PAGE_BUTTON = 0x09
    const val PAGE_TELEPHONY = 0x0B
    const val PAGE_CONSUMER = 0x0C
    const val PAGE_DIGITIZER = 0x0D

    // Generic Desktop usages
    const val USAGE_X = 0x30
    const val USAGE_Y = 0x31
    const val USAGE_WHEEL = 0x38
    const val USAGE_HAT_SWITCH = 0x39

    // Digitizer usages. CarPlay receivers commonly use Touch + Transducer Index per finger;
    // Windows-style descriptors use Tip Switch + Contact Identifier.
    const val USAGE_TOUCH = 0x33
    const val USAGE_TRANSDUCER_INDEX = 0x38
    const val USAGE_TIP_SWITCH = 0x42
    const val USAGE_CONTACT_ID = 0x51

    // Button usages
    const val USAGE_BUTTON_1 = 0x01

    // Telephony usages
    const val USAGE_HOOK_SWITCH = 0x20
    const val USAGE_DROP = 0x26

    // Consumer usages
    const val USAGE_MENU_PICK = 0x41
    const val USAGE_PLAY = 0xB0
    const val USAGE_PAUSE = 0xB1
    const val USAGE_PLAY_PAUSE = 0xCD
    const val USAGE_SCAN_NEXT = 0xB5
    const val USAGE_SCAN_PREV = 0xB6
    const val USAGE_AC_HOME = 0x223
    const val USAGE_AC_BACK = 0x224
    const val USAGE_VOICE_COMMAND = 0xCF

    private const val MAX_REPORT_SIZE_BITS = 256
    private const val MAX_REPORT_COUNT = 12_288
    /** Across the whole descriptor, so many small items cannot each expand a large range. */
    private const val MAX_USAGES = 65_536
    private const val MAX_FIELDS = 4_096
    private const val MAX_REPORT_BITS = 16_384 * 8
    private const val MAX_PUSH_DEPTH = 16
    private const val COLLECTION_LOGICAL = 0x02

    /** Global item state, saved and restored as a whole by Push/Pop. */
    private data class Globals(
        val usagePage: Int = 0,
        val logicalMin: Int = 0,
        val logicalMaxSigned: Int = 0,
        val logicalMaxUnsigned: Int = 0,
        val reportSize: Int = 0,
        val reportCount: Int = 0,
        val reportId: Int = 0
    ) {
        /** Logical Maximum is signed only when Logical Minimum is negative. */
        val logicalMax: Int get() = if (logicalMin < 0) logicalMaxSigned else logicalMaxUnsigned
    }

    /** A usage as declared; an extended (4-byte) one carries its own page and is never re-paged. */
    private data class LocalUsage(val usage: HidUsage, val extended: Boolean)

    fun parseDescriptor(descriptor: ByteArray): HidParsedDescriptor {
        var globals = Globals()
        val globalStack = ArrayList<Globals>()
        var hasReportIds = false

        val localUsages = ArrayList<LocalUsage>()
        var usageMin: LocalUsage? = null
        var declaredUsages = 0

        /** Ids of the open collections' innermost logical collection. */
        val collectionStack = ArrayList<Int>()
        var nextCollection = 0

        val bitOffsetsByReport = mutableMapOf<Int, Int>()
        val fields = mutableListOf<HidField>()

        var pos = 0
        while (pos < descriptor.size) {
            val prefix = descriptor[pos].toInt() and 0xFF
            pos++
            if (prefix == 0xFE) {
                // Long item: skip bDataSize, bLongItemTag and the data
                require(pos + 2 <= descriptor.size) { "Truncated HID long item" }
                val len = descriptor[pos].toInt() and 0xFF
                pos += 2 + len
                require(pos <= descriptor.size) { "Truncated HID long item" }
                continue
            }
            val sizeCode = prefix and 0x03
            val dataSize = if (sizeCode == 3) 4 else sizeCode
            val type = (prefix ushr 2) and 0x03 // 0=Main, 1=Global, 2=Local
            val tag = (prefix ushr 4) and 0x0F

            require(pos + dataSize <= descriptor.size) { "Truncated HID item at $pos" }
            val unsignedVal = readLeUnsigned(descriptor, pos, dataSize)
            val signedVal = readLeSigned(descriptor, pos, dataSize)
            pos += dataSize

            fun localUsage() = if (dataSize == 4) {
                LocalUsage(HidUsage(unsignedVal ushr 16, unsignedVal and 0xFFFF), extended = true)
            } else {
                LocalUsage(HidUsage(globals.usagePage, unsignedVal), extended = false)
            }

            when (type) {
                1 -> when (tag) { // Global
                    0x0 -> globals = globals.copy(usagePage = unsignedVal)
                    0x1 -> globals = globals.copy(logicalMin = signedVal)
                    0x2 -> globals = globals.copy(logicalMaxSigned = signedVal, logicalMaxUnsigned = unsignedVal)
                    0x7 -> {
                        require(unsignedVal in 0..MAX_REPORT_SIZE_BITS) { "HID report size out of range" }
                        globals = globals.copy(reportSize = unsignedVal)
                    }
                    0x8 -> {
                        globals = globals.copy(reportId = unsignedVal)
                        hasReportIds = true
                    }
                    0x9 -> {
                        require(unsignedVal in 0..MAX_REPORT_COUNT) { "HID report count out of range" }
                        globals = globals.copy(reportCount = unsignedVal)
                    }
                    0xA -> {
                        require(globalStack.size < MAX_PUSH_DEPTH) { "HID Push nested too deeply" }
                        globalStack.add(globals)
                    }
                    0xB -> {
                        require(globalStack.isNotEmpty()) { "HID Pop without Push" }
                        globals = globalStack.removeAt(globalStack.lastIndex)
                    }
                }
                2 -> when (tag) { // Local
                    0x0 -> {
                        require(++declaredUsages <= MAX_USAGES) { "Too many HID usages" }
                        localUsages.add(localUsage())
                    }
                    0x1 -> usageMin = localUsage()
                    0x2 -> usageMin?.let { min ->
                        val last = unsignedVal and 0xFFFF
                        val count = last - min.usage.id + 1
                        require(count in 1..MAX_USAGES - declaredUsages) { "Invalid HID usage range" }
                        declaredUsages += count
                        for (id in min.usage.id..last) localUsages.add(min.copy(usage = min.usage.copy(id = id)))
                        usageMin = null
                    }
                }
                0 -> { // Main
                    when (tag) {
                        0x8 -> { // Input item
                            val start = bitOffsetsByReport.getOrDefault(globals.reportId, 0)
                            val end = start.toLong() + globals.reportSize.toLong() * globals.reportCount
                            require(end <= MAX_REPORT_BITS) { "HID report too long" }
                            bitOffsetsByReport[globals.reportId] = end.toInt()

                            val isConstant = (unsignedVal and 0x01) != 0
                            // Fields wider than 32 bits are vendor blobs: skip their bits, decode nothing
                            if (!isConstant && globals.reportSize in 1..32) {
                                val isArray = (unsignedVal and 0x02) == 0
                                val usages = resolveUsagePages(localUsages, globals.usagePage)
                                require(fields.size + globals.reportCount <= MAX_FIELDS) { "Too many HID fields" }
                                for (i in 0 until globals.reportCount) {
                                    // Surplus fields repeat the last usage (HID 1.11 §6.2.2.8)
                                    val usage = if (isArray) null else usages.getOrNull(i.coerceAtMost(usages.lastIndex))
                                    fields.add(
                                        HidField(
                                            reportId = globals.reportId,
                                            bitOffset = start + i * globals.reportSize,
                                            bitSize = globals.reportSize,
                                            usagePage = usage?.page ?: globals.usagePage,
                                            usage = usage?.id ?: 0,
                                            logicalMin = globals.logicalMin,
                                            logicalMax = globals.logicalMax,
                                            isRelative = (unsignedVal and 0x04) != 0,
                                            collection = collectionStack.lastOrNull() ?: -1,
                                            arrayUsages = if (isArray) usages else null
                                        )
                                    )
                                }
                            }
                        }
                        0xA -> collectionStack.add(
                            if (unsignedVal == COLLECTION_LOGICAL) nextCollection++ else collectionStack.lastOrNull() ?: -1
                        )
                        0xC -> if (collectionStack.isNotEmpty()) collectionStack.removeAt(collectionStack.lastIndex)
                    }
                    // Every Main item clears Local state per USB HID 1.11 §6.2.2.8
                    localUsages.clear()
                    usageMin = null
                }
            }
        }
        return HidParsedDescriptor(hasReportIds, fields)
    }

    /**
     * Usages normally keep the page that was current when they were declared. If a Usage Page item
     * follows the last usage, it applies to the trailing usages instead (same rule as Linux).
     */
    private fun resolveUsagePages(usages: List<LocalUsage>, currentPage: Int): List<HidUsage> {
        val resolved = usages.mapTo(ArrayList(usages.size)) { it.usage }
        for (i in usages.indices.reversed()) {
            if (usages[i].extended) continue
            if (resolved[i].page == currentPage) break
            resolved[i] = resolved[i].copy(page = currentPage)
        }
        return resolved
    }

    /** Values collected for one finger while walking a report. */
    private class FingerBuilder {
        var tip: Boolean? = null
        var touch: Boolean? = null
        var contactId: Int? = null
        var transducerIndex: Int? = null
        var x: Float? = null
        var y: Float? = null

        fun build(ordinal: Int): HidInputEvent.TouchPoint? {
            val down = tip ?: touch ?: return null
            return HidInputEvent.TouchPoint(contactId ?: transducerIndex ?: ordinal, down, x ?: return null, y ?: return null)
        }
    }

    fun decodeReport(descriptor: HidParsedDescriptor, report: ByteArray): List<HidInputEvent> {
        if (report.isEmpty()) return emptyList()
        val reportId = if (descriptor.hasReportIds) report[0].toInt() and 0xFF else 0
        val dataOffsetBytes = if (descriptor.hasReportIds) 1 else 0
        val fields = descriptor.fieldsForReport(reportId)
        if (fields.isEmpty()) return emptyList()

        val events = mutableListOf<HidInputEvent>()

        val isTouchReport = fields.any {
            it.usagePage == PAGE_DIGITIZER && (it.usage == USAGE_TIP_SWITCH || it.usage == USAGE_TOUCH)
        }
        val fingers = mutableListOf<FingerBuilder>()
        val openFingers = HashMap<Int, FingerBuilder>()

        /** Finger the field belongs to; a repeated usage in the same collection starts a new one. */
        fun fingerFor(field: HidField, alreadySet: (FingerBuilder) -> Boolean): FingerBuilder {
            val open = openFingers[field.collection]
            if (open != null && !alreadySet(open)) return open
            return FingerBuilder().also {
                fingers.add(it)
                openFingers[field.collection] = it
            }
        }

        var nudgeX: Int? = null
        var nudgeY: Int? = null

        var index = 0
        while (index < fields.size) {
            val field = fields[index]
            val arrayUsages = field.arrayUsages
            if (arrayUsages != null) {
                // All slots of one Input item share the list instance and are decoded together
                val selected = HashSet<HidUsage>()
                while (index < fields.size && fields[index].arrayUsages === arrayUsages) {
                    val slot = fields[index++]
                    val raw = readField(report, dataOffsetBytes, slot)
                    if (raw in slot.logicalMin..slot.logicalMax) {
                        arrayUsages.getOrNull(raw - slot.logicalMin)?.let(selected::add)
                    }
                }
                arrayUsages.filter { buttonFor(it.page, it.id) != null }
                    .groupBy { buttonFor(it.page, it.id)!! }
                    .forEach { (button, usages) ->
                        events.add(HidInputEvent.Button(button, usages.any { it in selected }))
                    }
                continue
            }
            index++

            val raw = readField(report, dataOffsetBytes, field)
            when (field.usagePage) {
                PAGE_DIGITIZER -> when (field.usage) {
                    USAGE_CONTACT_ID -> fingerFor(field) { it.contactId != null }.contactId = raw
                    USAGE_TRANSDUCER_INDEX -> fingerFor(field) { it.transducerIndex != null }.transducerIndex = raw
                    USAGE_TIP_SWITCH -> fingerFor(field) { it.tip != null }.tip = raw != 0
                    USAGE_TOUCH -> fingerFor(field) { it.touch != null }.touch = raw != 0
                }
                PAGE_GENERIC_DESKTOP -> when (field.usage) {
                    USAGE_X -> if (isTouchReport) {
                        fingerFor(field) { it.x != null }.x = normalize(raw, field.logicalMin, field.logicalMax)
                    } else if (field.isSigned) {
                        nudgeX = raw
                    }
                    USAGE_Y -> if (isTouchReport) {
                        fingerFor(field) { it.y != null }.y = normalize(raw, field.logicalMin, field.logicalMax)
                    } else if (field.isSigned) {
                        nudgeY = raw
                    }
                    USAGE_WHEEL -> if (raw != 0) events.add(HidInputEvent.RotaryKnob(raw))
                    USAGE_HAT_SWITCH -> events.add(decodeHatSwitch(raw, field.logicalMin, field.logicalMax))
                }
                else -> buttonFor(field.usagePage, field.usage)?.let {
                    events.add(HidInputEvent.Button(it, raw != 0))
                }
            }
        }

        if (nudgeX != null || nudgeY != null) {
            // Signed X/Y without a contact is the knob's four-way nudge; (0, 0) is its release
            val x = nudgeX ?: 0
            val y = nudgeY ?: 0
            events.add(HidInputEvent.Dpad(up = y < 0, down = y > 0, left = x < 0, right = x > 0))
        }

        val touchPoints = fingers.mapIndexedNotNull { ordinal, finger -> finger.build(ordinal) }
        if (touchPoints.isNotEmpty()) {
            events.add(0, HidInputEvent.MultiTouch(touchPoints))
        }
        return events
    }

    private fun buttonFor(page: Int, usage: Int): CarButton? = when (page) {
        PAGE_BUTTON -> if (usage == USAGE_BUTTON_1) CarButton.SELECT else null
        PAGE_TELEPHONY -> when (usage) {
            USAGE_HOOK_SWITCH -> CarButton.PHONE_CALL
            USAGE_DROP -> CarButton.PHONE_DROP
            else -> null
        }
        PAGE_CONSUMER -> when (usage) {
            USAGE_MENU_PICK -> CarButton.SELECT
            USAGE_AC_BACK -> CarButton.BACK
            USAGE_AC_HOME -> CarButton.HOME
            USAGE_PLAY -> CarButton.PLAY
            USAGE_PAUSE -> CarButton.PAUSE
            USAGE_PLAY_PAUSE -> CarButton.PLAY_PAUSE
            USAGE_SCAN_NEXT -> CarButton.NEXT_TRACK
            USAGE_SCAN_PREV -> CarButton.PREV_TRACK
            USAGE_VOICE_COMMAND -> CarButton.VOICE_ASSISTANT
            else -> null
        }
        else -> null
    }

    /** Scales 4- and 8-position hats onto eight directions; out-of-range values mean released. */
    private fun decodeHatSwitch(raw: Int, logicalMin: Int, logicalMax: Int): HidInputEvent.Dpad {
        val direction = if (raw in logicalMin..logicalMax && logicalMax > logicalMin) {
            ((raw.toLong() - logicalMin) * 8 / (logicalMax.toLong() - logicalMin + 1)).toInt()
        } else {
            -1
        }
        return HidInputEvent.Dpad(
            up = direction == 7 || direction == 0 || direction == 1,
            down = direction in 3..5,
            left = direction in 5..7,
            right = direction in 1..3
        )
    }

    private fun normalize(value: Int, min: Int, max: Int): Float {
        if (max <= min) return 0f
        return ((value.toDouble() - min) / (max.toDouble() - min)).toFloat().coerceIn(0f, 1f)
    }

    private fun readField(report: ByteArray, baseByteOffset: Int, field: HidField): Int =
        readBits(report, baseByteOffset, field.bitOffset, field.bitSize, field.isSigned)

    internal fun readBits(
        data: ByteArray,
        baseByteOffset: Int,
        bitOffset: Int,
        bitSize: Int,
        signed: Boolean
    ): Int {
        if (bitSize <= 0) return 0
        var value = 0
        for (i in 0 until bitSize) {
            val totalBit = bitOffset + i
            val byteIdx = baseByteOffset + (totalBit ushr 3)
            val bitIdx = totalBit and 7
            if (byteIdx < data.size) {
                val bit = (data[byteIdx].toInt() ushr bitIdx) and 1
                value = value or (bit shl i)
            }
        }
        if (signed && bitSize < 32) {
            val signBit = 1 shl (bitSize - 1)
            if ((value and signBit) != 0) {
                value = value or ((-1) shl bitSize)
            }
        }
        return value
    }

    private fun readLeUnsigned(data: ByteArray, offset: Int, size: Int): Int {
        var r = 0
        for (i in 0 until size) {
            r = r or ((data[offset + i].toInt() and 0xFF) shl (8 * i))
        }
        return r
    }

    private fun readLeSigned(data: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        val u = readLeUnsigned(data, offset, size)
        return when (size) {
            1 -> u.toByte().toInt()
            2 -> u.toShort().toInt()
            else -> u
        }
    }
}
