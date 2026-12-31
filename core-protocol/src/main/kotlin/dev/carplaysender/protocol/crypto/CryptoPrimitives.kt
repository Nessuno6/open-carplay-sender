package dev.carplaysender.protocol.crypto

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.modes.SICBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.math.ec.rfc7748.X25519
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

data class KeyPairBytes(val privateKey: ByteArray, val publicKey: ByteArray) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is KeyPairBytes &&
            privateKey.contentEquals(other.privateKey) &&
            publicKey.contentEquals(other.publicKey))

    override fun hashCode(): Int = 31 * privateKey.contentHashCode() + publicKey.contentHashCode()
}

/**
 * Pure JVM/Android-portable cryptographic primitives backed by BouncyCastle lightweight APIs.
 * Identical behavior across JVM unit tests and Android API 31-36+.
 */
object CryptoPrimitives {
    private val random = SecureRandom()

    fun generateX25519KeyPair(): KeyPairBytes {
        val priv = ByteArray(X25519.SCALAR_SIZE)
        val pub = ByteArray(X25519.POINT_SIZE)
        X25519.generatePrivateKey(random, priv)
        X25519.generatePublicKey(priv, 0, pub, 0)
        return KeyPairBytes(priv, pub)
    }

    fun x25519SharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        require(privateKey.size == X25519.SCALAR_SIZE) { "X25519 private key must be 32 bytes" }
        require(peerPublicKey.size == X25519.POINT_SIZE) { "X25519 public key must be 32 bytes" }
        val shared = ByteArray(X25519.POINT_SIZE)
        val ok = X25519.calculateAgreement(privateKey, 0, peerPublicKey, 0, shared, 0)
        require(ok) { "X25519 agreement rejected low-order peer public key" }
        return shared
    }

    fun generateEd25519KeyPair(): KeyPairBytes {
        val privParams = Ed25519PrivateKeyParameters(random)
        val pubParams = privParams.generatePublicKey()
        return KeyPairBytes(privParams.encoded, pubParams.encoded)
    }

    fun ed25519Sign(privateKey: ByteArray, message: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(privateKey, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun ed25519Verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        val verifier = Ed25519Signer()
        verifier.init(false, Ed25519PublicKeyParameters(publicKey, 0))
        verifier.update(message, 0, message.size)
        return verifier.verifySignature(signature)
    }

    fun hkdfSha512(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA512Digest())
        hkdf.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(length)
        hkdf.generateBytes(out, 0, length)
        return out
    }

    /** Builds a HAP 12-byte nonce: 4 zero bytes + 8-byte label/counter. */
    fun hapLabelNonce(label8Bytes: String): ByteArray {
        val raw = label8Bytes.toByteArray(Charsets.US_ASCII)
        require(raw.size == 8) { "HAP label nonce must be exactly 8 ASCII bytes" }
        return ByteArray(4) + raw
    }

    fun hapCounterNonce(counter: Long): ByteArray {
        val buf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0)
        buf.putLong(counter)
        return buf.array()
    }

    fun chacha20Poly1305Encrypt(
        key32: ByteArray,
        nonce12: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        val cipher = ChaCha20Poly1305()
        cipher.init(true, AEADParameters(KeyParameter(key32), 128, nonce12, aad))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        val len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        cipher.doFinal(out, len)
        return out
    }

    /** Throws IllegalArgumentException if the input is too short or fails authentication. */
    fun chacha20Poly1305Decrypt(
        key32: ByteArray,
        nonce12: ByteArray,
        ciphertextWithTag: ByteArray,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        val cipher = ChaCha20Poly1305()
        cipher.init(false, AEADParameters(KeyParameter(key32), 128, nonce12, aad))
        require(ciphertextWithTag.size >= 16) { "AEAD input shorter than its tag" }
        val out = ByteArray(cipher.getOutputSize(ciphertextWithTag.size))
        try {
            val len = cipher.processBytes(ciphertextWithTag, 0, ciphertextWithTag.size, out, 0)
            cipher.doFinal(out, len)
        } catch (e: InvalidCipherTextException) {
            throw IllegalArgumentException("AEAD authentication failed", e)
        }
        return out
    }

    /** Stateful AES-128-CTR cipher used by legacy MFi-SAP / AirPlay video encryption. */
    class Aes128CtrStream(key16: ByteArray, iv16: ByteArray) {
        private val ctr = SICBlockCipher.newInstance(AESEngine.newInstance()).apply {
            require(key16.size == 16 && iv16.size == 16) { "AES-128-CTR requires 16-byte key and IV" }
            init(true, ParametersWithIV(KeyParameter(key16), iv16))
        }

        fun process(input: ByteArray): ByteArray {
            val out = ByteArray(input.size)
            ctr.processBytes(input, 0, input.size, out, 0)
            return out
        }
    }
}
