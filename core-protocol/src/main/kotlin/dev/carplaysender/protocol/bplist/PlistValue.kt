package dev.carplaysender.protocol.bplist

sealed interface PlistValue {
    data object PNull : PlistValue
    data class PBool(val value: Boolean) : PlistValue
    data class PInt(val value: Long) : PlistValue
    data class PReal(val value: Double) : PlistValue
    /** Seconds since Apple Cocoa epoch (2001-01-01T00:00:00Z). */
    data class PDate(val appleEpochSeconds: Double) : PlistValue
    data class PData(val bytes: ByteArray) : PlistValue {
        override fun equals(other: Any?): Boolean =
            this === other || (other is PData && bytes.contentEquals(other.bytes))
        override fun hashCode(): Int = bytes.contentHashCode()
    }
    data class PString(val value: String) : PlistValue
    data class PUid(val value: Long) : PlistValue
    data class PArray(val items: List<PlistValue>) : PlistValue
    data class PDict(val entries: Map<String, PlistValue>) : PlistValue {
        operator fun get(key: String): PlistValue? = entries[key]
        fun string(key: String): String? = (entries[key] as? PString)?.value
        fun int(key: String): Long? = (entries[key] as? PInt)?.value
        fun bool(key: String): Boolean? = (entries[key] as? PBool)?.value
        fun data(key: String): ByteArray? = (entries[key] as? PData)?.bytes
        fun array(key: String): List<PlistValue>? = (entries[key] as? PArray)?.items
        fun dict(key: String): PDict? = entries[key] as? PDict
    }
}
