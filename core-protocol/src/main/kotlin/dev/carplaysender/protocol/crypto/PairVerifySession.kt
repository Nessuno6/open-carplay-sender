package dev.carplaysender.protocol.crypto

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class HapSessionKeys(
    val controllerToAccessoryKey: ByteArray,
    val accessoryToControllerKey: ByteArray,
    val sharedSecret: ByteArray
)

/**
 * Client-side (sender) HAP Pair-Verify M1 -> M4 state machine.
 * Generates an ephemeral X25519 keypair, verifies M2, signs M3 with the sender's persistent
 * Ed25519 identity, and derives symmetric control-channel ChaCha20-Poly1305 keys.
 *
 * The accessory's signature is checked whenever [knownAccessoryEd25519Pub] is supplied. Setting
 * [verifyAccessorySignature] makes that key mandatory, so a missing pairing record cannot silently
 * downgrade to an unauthenticated session.
 */
class PairVerifySession(
    private val clientId: String,
    private val clientEd25519: KeyPairBytes,
    private val verifyAccessorySignature: Boolean = false,
    private val knownAccessoryEd25519Pub: ByteArray? = null
) {
    private val ephemeral: KeyPairBytes = CryptoPrimitives.generateX25519KeyPair()
    /** Set only once M2 has been fully verified. */
    private var sharedSecret: ByteArray? = null

    init {
        require(!verifyAccessorySignature || knownAccessoryEd25519Pub != null) {
            "Accessory verification requested without a known accessory key"
        }
        require(knownAccessoryEd25519Pub == null || knownAccessoryEd25519Pub.size == 32) {
            "Accessory Ed25519 key must be 32 bytes"
        }
    }

    /** Step 1: Build M1 TLV8 payload to POST to /pair-verify. */
    fun buildM1(): ByteArray = Tlv8.encode(
        listOf(
            Tlv8.TAG_STATE to byteArrayOf(0x01),
            Tlv8.TAG_PUBLIC_KEY to ephemeral.publicKey
        )
    )

    /**
     * Step 2: Process head unit's M2 TLV8 response and return M3 TLV8 request.
     * Note: Without a known accessory key (open CarPlay sender mode), we accept
     * MFi/self-signed head-unit identities gracefully while still verifying AEAD integrity.
     */
    fun processM2AndBuildM3(m2Bytes: ByteArray): ByteArray {
        sharedSecret = null
        val tlv = Tlv8.decode(m2Bytes)
        require(tlv[Tlv8.TAG_ERROR] == null) {
            "Head unit returned Pair-Verify error: ${tlv[Tlv8.TAG_ERROR]?.firstOrNull()}"
        }
        require(tlv[Tlv8.TAG_STATE]?.contentEquals(byteArrayOf(0x02)) == true) {
            "Expected Pair-Verify state M2"
        }
        val accPub = requireNotNull(tlv[Tlv8.TAG_PUBLIC_KEY]) { "M2 missing accessory public key" }
        val encData = requireNotNull(tlv[Tlv8.TAG_ENCRYPTED_DATA]) { "M2 missing encrypted data" }

        val secret = CryptoPrimitives.x25519SharedSecret(ephemeral.privateKey, accPub)

        val key = CryptoPrimitives.hkdfSha512(
            ikm = secret,
            salt = "Pair-Verify-Encrypt-Salt".toByteArray(Charsets.US_ASCII),
            info = "Pair-Verify-Encrypt-Info".toByteArray(Charsets.US_ASCII),
            length = 32
        )

        val subTlvBytes = CryptoPrimitives.chacha20Poly1305Decrypt(
            key32 = key,
            nonce12 = CryptoPrimitives.hapLabelNonce("PV-Msg02"),
            ciphertextWithTag = encData
        )
        val subTlv = Tlv8.decode(subTlvBytes)
        val accId = requireNotNull(subTlv[Tlv8.TAG_IDENTIFIER]) { "M2 sub-TLV missing identifier" }
        val accSig = requireNotNull(subTlv[Tlv8.TAG_SIGNATURE]) { "M2 sub-TLV missing signature" }

        if (knownAccessoryEd25519Pub != null) {
            val signedInfo = accPub + accId + ephemeral.publicKey
            require(CryptoPrimitives.ed25519Verify(knownAccessoryEd25519Pub, signedInfo, accSig)) {
                "Accessory Ed25519 signature verification failed"
            }
        }

        val clientIdBytes = clientId.toByteArray(Charsets.UTF_8)
        val clientInfo = ephemeral.publicKey + clientIdBytes + accPub
        val clientSig = CryptoPrimitives.ed25519Sign(clientEd25519.privateKey, clientInfo)

        val m3SubTlv = Tlv8.encode(
            listOf(
                Tlv8.TAG_IDENTIFIER to clientIdBytes,
                Tlv8.TAG_SIGNATURE to clientSig
            )
        )
        val m3Encrypted = CryptoPrimitives.chacha20Poly1305Encrypt(
            key32 = key,
            nonce12 = CryptoPrimitives.hapLabelNonce("PV-Msg03"),
            plaintext = m3SubTlv
        )
        sharedSecret = secret
        return Tlv8.encode(
            listOf(
                Tlv8.TAG_STATE to byteArrayOf(0x03),
                Tlv8.TAG_ENCRYPTED_DATA to m3Encrypted
            )
        )
    }

    /** Step 3: Validate M4 response and derive RTSP control session transport keys. */
    fun finishM4(m4Bytes: ByteArray): HapSessionKeys {
        val tlv = Tlv8.decode(m4Bytes)
        require(tlv[Tlv8.TAG_ERROR] == null) {
            "Head unit rejected M3 with error: ${tlv[Tlv8.TAG_ERROR]?.firstOrNull()}"
        }
        require(tlv[Tlv8.TAG_STATE]?.contentEquals(byteArrayOf(0x04)) == true) {
            "Expected Pair-Verify state M4"
        }
        val secret = requireNotNull(sharedSecret) { "Shared secret not established" }
        val salt = "Control-Salt".toByteArray(Charsets.US_ASCII)
        val c2a = CryptoPrimitives.hkdfSha512(
            secret, salt, "Control-Write-Encryption-Key".toByteArray(Charsets.US_ASCII), 32
        )
        val a2c = CryptoPrimitives.hkdfSha512(
            secret, salt, "Control-Read-Encryption-Key".toByteArray(Charsets.US_ASCII), 32
        )
        return HapSessionKeys(c2a, a2c, secret)
    }
}

/**
 * HAP encrypted RTSP control-channel block framer:
 * [uint16 LE plaintextLen][ciphertext(plaintextLen)][Poly1305 tag(16B)]
 * AAD = the 2-byte little-endian length prefix.
 */
class HapEncryptedStream(private val writeKey: ByteArray, private val readKey: ByteArray) {
    private var writeNonce = 0L
    private var readNonce = 0L

    private var pending = ByteArray(0)

    /** Encrypts a message of any size as consecutive blocks. */
    fun encrypt(plaintext: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(plaintext.size + 18 * (plaintext.size / MAX_BLOCK + 1))
        for (offset in plaintext.indices step MAX_BLOCK) {
            out.write(encryptBlock(plaintext.copyOfRange(offset, minOf(offset + MAX_BLOCK, plaintext.size))))
        }
        return out.toByteArray()
    }

    /** Adds received bytes and returns the plaintext of every block they complete. */
    fun feed(bytes: ByteArray): ByteArray {
        pending += bytes
        val out = java.io.ByteArrayOutputStream()
        var pos = 0
        while (pending.size - pos >= 2) {
            val length = (pending[pos].toInt() and 0xFF) or ((pending[pos + 1].toInt() and 0xFF) shl 8)
            val end = pos + 2 + length + 16
            if (end > pending.size) break
            out.write(decryptBlock(pending.copyOfRange(pos, end)))
            pos = end
        }
        pending = pending.copyOfRange(pos, pending.size)
        return out.toByteArray()
    }

    fun encryptBlock(plaintext: ByteArray): ByteArray {
        require(plaintext.size <= MAX_BLOCK) { "HAP block max size is 1024 bytes" }
        val aad = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(plaintext.size.toShort()).array()
        val ct = CryptoPrimitives.chacha20Poly1305Encrypt(
            key32 = writeKey,
            nonce12 = CryptoPrimitives.hapCounterNonce(writeNonce++),
            plaintext = plaintext,
            aad = aad
        )
        return aad + ct
    }

    fun decryptBlock(frame: ByteArray): ByteArray {
        require(frame.size >= 18) { "HAP encrypted block too short" }
        val aad = frame.copyOfRange(0, 2)
        val expectedLen = ByteBuffer.wrap(aad).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        require(frame.size == 2 + expectedLen + 16) { "HAP block size mismatch" }
        return CryptoPrimitives.chacha20Poly1305Decrypt(
            key32 = readKey,
            nonce12 = CryptoPrimitives.hapCounterNonce(readNonce++),
            ciphertextWithTag = frame.copyOfRange(2, frame.size),
            aad = aad
        )
    }

    private companion object {
        const val MAX_BLOCK = 1024
    }
}
