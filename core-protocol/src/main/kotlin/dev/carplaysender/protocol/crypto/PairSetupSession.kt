package dev.carplaysender.protocol.crypto

/** Long-term identity of this sender. */
class ControllerIdentity(val id: String, val ed25519: KeyPairBytes)

/** Long-term identity a head unit revealed during Pair-Setup. */
class AccessoryIdentity(val id: String, val ed25519PublicKey: ByteArray)

/**
 * Client-side HAP Pair-Setup M1 -> M6. CarPlay head units use a fixed setup code, so this
 * exchanges long-term keys but does not by itself prove who the peer is (trust on first use).
 */
class PairSetupSession(private val identity: ControllerIdentity, setupCode: String = CARPLAY_SETUP_CODE) {
    private val srp = SrpClient(setupCode)
    private lateinit var encryptionKey: ByteArray

    fun buildM1(method: Int = 0, flags: ByteArray? = null): ByteArray = Tlv8.encode(
        buildList {
            add(Tlv8.TAG_STATE to byteArrayOf(1))
            add(Tlv8.TAG_METHOD to byteArrayOf(method.toByte()))
            if (flags != null) add(Tlv8.TAG_FLAGS to flags)
        }
    )

    fun processM2AndBuildM3(m2: ByteArray): ByteArray {
        val tlv = decode(m2, expectedState = 2)
        val salt = requireNotNull(tlv[Tlv8.TAG_SALT]) { "Pair-Setup M2 missing salt" }
        val serverKey = requireNotNull(tlv[Tlv8.TAG_PUBLIC_KEY]) { "Pair-Setup M2 missing public key" }
        val proof = srp.proof(salt, serverKey)
        return Tlv8.encode(
            listOf(
                Tlv8.TAG_STATE to byteArrayOf(3),
                Tlv8.TAG_PUBLIC_KEY to srp.publicKey,
                Tlv8.TAG_PROOF to proof
            )
        )
    }

    fun processM4AndBuildM5(m4: ByteArray): ByteArray {
        val proof = requireNotNull(decode(m4, expectedState = 4)[Tlv8.TAG_PROOF]) { "Pair-Setup M4 missing proof" }
        require(srp.verifyServer(proof)) { "Head unit failed the SRP proof" }

        encryptionKey = derive("Pair-Setup-Encrypt")
        val id = identity.id.toByteArray()
        val signed = derive("Pair-Setup-Controller-Sign") + id + identity.ed25519.publicKey
        val sub = Tlv8.encode(
            listOf(
                Tlv8.TAG_IDENTIFIER to id,
                Tlv8.TAG_PUBLIC_KEY to identity.ed25519.publicKey,
                Tlv8.TAG_SIGNATURE to CryptoPrimitives.ed25519Sign(identity.ed25519.privateKey, signed)
            )
        )
        val sealed = CryptoPrimitives.chacha20Poly1305Encrypt(encryptionKey, CryptoPrimitives.hapLabelNonce("PS-Msg05"), sub)
        return Tlv8.encode(listOf(Tlv8.TAG_STATE to byteArrayOf(5), Tlv8.TAG_ENCRYPTED_DATA to sealed))
    }

    fun finishM6(m6: ByteArray): AccessoryIdentity {
        val sealed = requireNotNull(decode(m6, expectedState = 6)[Tlv8.TAG_ENCRYPTED_DATA]) { "Pair-Setup M6 missing data" }
        val sub = Tlv8.decode(
            CryptoPrimitives.chacha20Poly1305Decrypt(encryptionKey, CryptoPrimitives.hapLabelNonce("PS-Msg06"), sealed)
        )
        val id = requireNotNull(sub[Tlv8.TAG_IDENTIFIER]) { "Pair-Setup M6 missing identifier" }
        val key = requireNotNull(sub[Tlv8.TAG_PUBLIC_KEY]) { "Pair-Setup M6 missing public key" }
        val signature = requireNotNull(sub[Tlv8.TAG_SIGNATURE]) { "Pair-Setup M6 missing signature" }
        require(key.size == 32) { "Accessory Ed25519 key must be 32 bytes" }
        require(CryptoPrimitives.ed25519Verify(key, derive("Pair-Setup-Accessory-Sign") + id + key, signature)) {
            "Accessory signature verification failed"
        }
        return AccessoryIdentity(id.decodeToString(), key)
    }

    private fun derive(label: String): ByteArray =
        CryptoPrimitives.hkdfSha512(srp.sessionKey, "$label-Salt".toByteArray(), "$label-Info".toByteArray(), 32)

    private fun decode(bytes: ByteArray, expectedState: Int): Map<Int, ByteArray> {
        val tlv = Tlv8.decode(bytes)
        val error = tlv[Tlv8.TAG_ERROR]
        require(error == null) { "Head unit rejected Pair-Setup before M$expectedState: error ${error?.firstOrNull()}" }
        require(tlv[Tlv8.TAG_STATE]?.contentEquals(byteArrayOf(expectedState.toByte())) == true) {
            "Expected Pair-Setup state M$expectedState"
        }
        return tlv
    }

    companion object {
        const val CARPLAY_SETUP_CODE = "3939"
    }
}
