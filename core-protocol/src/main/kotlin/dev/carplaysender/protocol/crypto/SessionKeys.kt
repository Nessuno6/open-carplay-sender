package dev.carplaysender.protocol.crypto

/** Keys derived from the Pair-Verify shared secret for everything besides the control channel. */
object SessionKeys {
    /** Event channel as seen from this side: the head unit writes with "Write" and reads with "Read". */
    fun eventStream(sharedSecret: ByteArray): HapEncryptedStream = HapEncryptedStream(
        writeKey = derive(sharedSecret, "Events-Salt", "Events-Read-Encryption-Key"),
        readKey = derive(sharedSecret, "Events-Salt", "Events-Write-Encryption-Key")
    )

    /** Key for media this side sends on the stream set up with [streamConnectionId]. */
    fun mediaOutput(sharedSecret: ByteArray, streamConnectionId: Long): ByteArray = derive(
        sharedSecret,
        "DataStream-Salt" + java.lang.Long.toUnsignedString(streamConnectionId),
        "DataStream-Output-Encryption-Key"
    )

    /** Key for microphone audio the head unit sends on the stream set up with [streamConnectionId]. */
    fun mediaInput(sharedSecret: ByteArray, streamConnectionId: Long): ByteArray = derive(
        sharedSecret,
        "DataStream-Salt" + java.lang.Long.toUnsignedString(streamConnectionId),
        "DataStream-Input-Encryption-Key"
    )

    private fun derive(secret: ByteArray, salt: String, info: String) =
        CryptoPrimitives.hkdfSha512(secret, salt.toByteArray(), info.toByteArray(), 32)
}
