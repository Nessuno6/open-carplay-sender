package dev.carplaysender.protocol

import dev.carplaysender.protocol.crypto.CryptoPrimitives
import dev.carplaysender.protocol.crypto.HapEncryptedStream
import dev.carplaysender.protocol.crypto.PairVerifySession
import dev.carplaysender.protocol.crypto.Tlv8
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CryptoAndTlv8Test {

    @Test
    fun `TLV8 fragments and reassembles payloads larger than 255 bytes`() {
        val bigPayload = ByteArray(600) { (it and 0xFF).toByte() }
        val encoded = Tlv8.encode(listOf(Tlv8.TAG_STATE to byteArrayOf(1), Tlv8.TAG_CERTIFICATE to bigPayload))
        val decoded = Tlv8.decode(encoded)

        assertArrayEquals(byteArrayOf(1), decoded[Tlv8.TAG_STATE])
        assertArrayEquals(bigPayload, decoded[Tlv8.TAG_CERTIFICATE])
    }

    @Test
    fun `full HAP Pair-Verify M1-M4 handshake and encrypted RTSP block exchange`() {
        val clientId = "android-carplay-sender"
        val clientEd = CryptoPrimitives.generateEd25519KeyPair()
        val accId = "mock-headunit".toByteArray()
        val accEd = CryptoPrimitives.generateEd25519KeyPair()
        val accEph = CryptoPrimitives.generateX25519KeyPair()

        val session = PairVerifySession(
            clientId = clientId,
            clientEd25519 = clientEd,
            verifyAccessorySignature = true,
            knownAccessoryEd25519Pub = accEd.publicKey
        )

        // M1: Sender -> Head Unit
        val m1 = Tlv8.decode(session.buildM1())
        val clientEphPub = m1[Tlv8.TAG_PUBLIC_KEY]!!

        // Mock Head Unit builds M2
        val shared = CryptoPrimitives.x25519SharedSecret(accEph.privateKey, clientEphPub)
        val pvKey = CryptoPrimitives.hkdfSha512(
            shared,
            "Pair-Verify-Encrypt-Salt".toByteArray(),
            "Pair-Verify-Encrypt-Info".toByteArray(),
            32
        )
        val accSig = CryptoPrimitives.ed25519Sign(accEd.privateKey, accEph.publicKey + accId + clientEphPub)
        val m2Sub = Tlv8.encode(listOf(Tlv8.TAG_IDENTIFIER to accId, Tlv8.TAG_SIGNATURE to accSig))
        val m2Enc = CryptoPrimitives.chacha20Poly1305Encrypt(pvKey, CryptoPrimitives.hapLabelNonce("PV-Msg02"), m2Sub)
        val m2 = Tlv8.encode(
            listOf(
                Tlv8.TAG_STATE to byteArrayOf(0x02),
                Tlv8.TAG_PUBLIC_KEY to accEph.publicKey,
                Tlv8.TAG_ENCRYPTED_DATA to m2Enc
            )
        )

        // M2 -> M3 on Sender
        val m3Bytes = session.processM2AndBuildM3(m2)
        val m3 = Tlv8.decode(m3Bytes)
        val m3Sub = Tlv8.decode(
            CryptoPrimitives.chacha20Poly1305Decrypt(pvKey, CryptoPrimitives.hapLabelNonce("PV-Msg03"), m3[Tlv8.TAG_ENCRYPTED_DATA]!!)
        )
        assertEquals(clientId, String(m3Sub[Tlv8.TAG_IDENTIFIER]!!))

        // M4 -> Session Keys
        val m4 = Tlv8.encode(listOf(Tlv8.TAG_STATE to byteArrayOf(0x04)))
        val keys = session.finishM4(m4)

        // Verify bidirectional HAP encrypted RTSP stream framing
        val senderStream = HapEncryptedStream(keys.controllerToAccessoryKey, keys.accessoryToControllerKey)
        val receiverStream = HapEncryptedStream(keys.accessoryToControllerKey, keys.controllerToAccessoryKey)

        val msg = "GET /info RTSP/1.0\r\nCSeq: 1\r\n\r\n".toByteArray()
        val wire = senderStream.encryptBlock(msg)
        assertArrayEquals(msg, receiverStream.decryptBlock(wire))
    }

    @Test
    fun `AES-128-CTR stream round-trip for legacy MFi-SAP video frames`() {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (16 - it).toByte() }
        val plaintext = "CarPlay H.264 NALU payload".toByteArray()

        val enc = CryptoPrimitives.Aes128CtrStream(key, iv).process(plaintext)
        val dec = CryptoPrimitives.Aes128CtrStream(key, iv).process(enc)
        assertArrayEquals(plaintext, dec)
    }
}
