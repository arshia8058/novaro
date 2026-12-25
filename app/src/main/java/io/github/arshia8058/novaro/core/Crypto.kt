package io.github.arshia8058.novaro.core

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Session cryptography for Novaro.
 *
 * - Ephemeral ECDH on secp256r1 (supported by Android since API 26 and by the JVM).
 * - HKDF-SHA256 (RFC 5869) derives the AES-256 session key.
 * - The pairing code (from QR or typed manually) authenticates the handshake
 *   with HMAC-SHA256 over both ephemeral public keys, which blocks a
 *   man-in-the-middle who does not know the code.
 * - Data frames use AES-256-GCM with counter nonces, unique per direction.
 *
 * Nothing here depends on Android APIs, so the whole core is JVM-testable.
 */
object Crypto {
    private val random = SecureRandom()

    fun generateKeyPair(): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), random)
        return generator.generateKeyPair()
    }

    fun decodePublicKey(encoded: ByteArray): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))

    fun sharedSecret(own: KeyPair, peerPublic: PublicKey): ByteArray {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(own.private)
        agreement.doPhase(peerPublic, true)
        return agreement.generateSecret()
    }

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }

    /** Normalizes a pairing code so "ab12-cd34", "AB12 CD34" and "ab12cd34" match. */
    fun normalizeCode(code: String): String =
        code.uppercase().filter { it.isLetterOrDigit() }

    private fun pairingKey(code: String): ByteArray =
        MessageDigest.getInstance("SHA-256")
            .digest("novaro-pairing-v1:".toByteArray(Charsets.UTF_8) +
                normalizeCode(code).toByteArray(Charsets.UTF_8))

    fun handshakeMac(code: String, role: String, serverPublic: ByteArray, clientPublic: ByteArray, salt: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(pairingKey(code), "HmacSHA256"))
        mac.update(role.toByteArray(Charsets.UTF_8))
        mac.update(serverPublic)
        mac.update(clientPublic)
        mac.update(salt)
        return mac.doFinal()
    }

    fun macEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    /** HKDF-SHA256 extract+expand. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        val infoBytes = info.toByteArray(Charsets.UTF_8)
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(previous)
            mac.update(infoBytes)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            val take = minOf(previous.size, length - offset)
            System.arraycopy(previous, 0, out, offset, take)
            offset += take
            counter++
        }
        return out
    }

    fun sessionKey(sharedSecret: ByteArray, salt: ByteArray): ByteArray =
        hkdf(sharedSecret, salt, "novaro-session-v1", 32)
}

/**
 * AES-256-GCM frame cipher. Nonce = 1 direction byte + 3 zero bytes + 8-byte
 * big-endian counter, so client->server and server->client never reuse a
 * (key, nonce) pair and frames cannot be replayed or reordered undetected.
 */
class FrameCipher(sessionKey: ByteArray, private val sendDirection: Int) {
    private val key = SecretKeySpec(sessionKey, "AES")
    private var sendCounter = 0L
    private var receiveCounter = 0L

    private fun nonce(direction: Int, counter: Long): ByteArray {
        val nonce = ByteArray(12)
        nonce[0] = direction.toByte()
        for (i in 0 until 8) {
            nonce[4 + i] = (counter ushr (56 - 8 * i)).toByte()
        }
        return nonce
    }

    @Synchronized
    fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(sendDirection, sendCounter)))
        sendCounter++
        return cipher.doFinal(plaintext)
    }

    @Synchronized
    fun decrypt(ciphertext: ByteArray): ByteArray {
        val receiveDirection = if (sendDirection == 0) 1 else 0
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(receiveDirection, receiveCounter)))
        val plain = cipher.doFinal(ciphertext)
        receiveCounter++
        return plain
    }
}
