package dev.carplaysender.protocol.crypto

import org.bouncycastle.crypto.agreement.srp.SRP6StandardGroups
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SRP-6a client as used by HAP Pair-Setup: RFC 5054 3072-bit group, SHA-512, user "Pair-Setup".
 * Single use: call [proof] once, then [verifyServer].
 */
internal class SrpClient(private val password: String, random: SecureRandom = SecureRandom()) {
    private val a = BigInteger(256, random)
    /** Client public key A, padded to the group size. */
    val publicKey: ByteArray = pad(G.modPow(a, N))

    /** Shared session key K, available after [proof]. */
    lateinit var sessionKey: ByteArray
        private set
    private lateinit var clientProof: ByteArray

    fun proof(salt: ByteArray, serverPublicKey: ByteArray): ByteArray {
        val b = BigInteger(1, serverPublicKey)
        require(serverPublicKey.size <= GROUP_BYTES && b.mod(N).signum() != 0) { "Invalid SRP server public key" }
        val bPadded = pad(b)
        val u = BigInteger(1, sha512(publicKey, bPadded))
        require(u.signum() != 0) { "Invalid SRP scrambling parameter" }
        val x = BigInteger(1, sha512(salt, sha512("$USER:$password".toByteArray())))
        val k = BigInteger(1, sha512(unsigned(N), pad(G)))
        val secret = (b - k * G.modPow(x, N)).mod(N).modPow(a + u * x, N)
        sessionKey = sha512(unsigned(secret))

        val hashN = sha512(unsigned(N))
        val hashG = sha512(unsigned(G))
        val groupHash = ByteArray(hashN.size) { (hashN[it].toInt() xor hashG[it].toInt()).toByte() }
        clientProof = sha512(groupHash, sha512(USER.toByteArray()), salt, publicKey, bPadded, sessionKey)
        return clientProof
    }

    fun verifyServer(serverProof: ByteArray): Boolean =
        MessageDigest.isEqual(sha512(publicKey, clientProof, sessionKey), serverProof)

    internal companion object {
        const val USER = "Pair-Setup"
        const val GROUP_BYTES = 384
        val N: BigInteger = SRP6StandardGroups.rfc5054_3072.n
        val G: BigInteger = SRP6StandardGroups.rfc5054_3072.g

        fun unsigned(value: BigInteger): ByteArray {
            val bytes = value.toByteArray()
            return if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
        }

        fun pad(value: BigInteger): ByteArray = unsigned(value).let { ByteArray(GROUP_BYTES - it.size) + it }

        fun sha512(vararg parts: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-512").run { parts.forEach(::update); digest() }
    }
}
