package com.rus9n.sratim.core.pairing

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

object QrPairingCrypto {
    private const val RSA_KEY_BITS = 2048
    private const val CIPHER_TRANSFORMATION = "RSA/ECB/PKCS1Padding"
    private const val MAX_CHUNK_BYTES = 190
    private const val MAX_CHUNKS = 64
    private const val MAX_DECRYPTED_BYTES = 16_384

    private val secureRandom = SecureRandom()

    class SessionKeyMaterial(
        val keyPair: KeyPair,
        val modulusHex: String,
        val exponentHex: String,
        val publicKeyBase64: String
    )

    fun generateSessionToken(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        val sb = StringBuilder(32)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append( Character.forDigit(v ushr 4, 16) )
            sb.append( Character.forDigit(v and 0x0F, 16) )
        }
        return sb.toString()
    }

    fun tokensMatch(expected: String, actual: String?): Boolean {
        if (actual == null || expected.isEmpty() || expected.length != actual.length) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8)
        )
    }

    fun generateSessionKeyMaterial(): SessionKeyMaterial {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(RSAKeyGenParameterSpec(RSA_KEY_BITS, RSAKeyGenParameterSpec.F4), secureRandom)
        val keyPair = generator.generateKeyPair()
        val rsaPub = keyPair.public as RSAPublicKey
        val modulusHex = rsaPub.modulus.toString(16).let {
            if (it.length % 2 == 0) it else "0$it"
        }
        val exponentHex = rsaPub.publicExponent.toString(16)
        val publicKeyBase64 = Base64.encodeToString(rsaPub.encoded, Base64.NO_WRAP)
        return SessionKeyMaterial(
            keyPair = keyPair,
            modulusHex = modulusHex,
            exponentHex = exponentHex,
            publicKeyBase64 = publicKeyBase64
        )
    }

    fun encryptPayload(plaintextJson: String, publicKeyBase64: String): List<String> {
        val keyBytes = Base64.decode(publicKeyBase64, Base64.DEFAULT)
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
        val utf8 = plaintextJson.toByteArray(Charsets.UTF_8)
        require(utf8.isNotEmpty()) { "Payload cannot be empty" }

        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        val chunks = ArrayList<String>((utf8.size + MAX_CHUNK_BYTES - 1) / MAX_CHUNK_BYTES)
        var offset = 0
        while (offset < utf8.size) {
            val end = (offset + MAX_CHUNK_BYTES).coerceAtMost(utf8.size)
            cipher.init(Cipher.ENCRYPT_MODE, publicKey, secureRandom)
            val encryptedBlock = cipher.doFinal(utf8, offset, end - offset)
            chunks.add(Base64.encodeToString(encryptedBlock, Base64.NO_WRAP))
            offset = end
        }
        return chunks
    }

    fun decryptPayload(encryptedChunks: List<String>, privateKey: PrivateKey): String {
        require(encryptedChunks.isNotEmpty()) { "Missing encrypted payload" }
        require(encryptedChunks.size <= MAX_CHUNKS) { "Encrypted payload too large" }

        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        val out = ByteArrayOutputStream(encryptedChunks.size * MAX_CHUNK_BYTES)
        for (b64 in encryptedChunks) {
            val block = Base64.decode(b64, Base64.DEFAULT)
            cipher.init(Cipher.DECRYPT_MODE, privateKey)
            val decrypted = cipher.doFinal(block)
            if (out.size() + decrypted.size > MAX_DECRYPTED_BYTES) {
                throw IllegalArgumentException("Decrypted payload exceeds limit")
            }
            out.write(decrypted)
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }
}
