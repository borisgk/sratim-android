package com.rus9n.sratim.core.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and decrypts persisted server configuration JSON using an Android Keystore
 * AES-256-GCM symmetric key (`sratim_config_v1`).
 *
 * Legacy plaintext JSON values (not prefixed with [PREFIX]) are read transparently so
 * existing installs migrate seamlessly to encrypted storage on their first write/load.
 */
object SecureConfigCipher {
    private const val TAG = "SecureConfigCipher"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "sratim_config_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val GCM_IV_BYTES = 12
    private const val PREFIX = "enc:v1:"

    private val keyLock = Any()

    fun isEncrypted(storedValue: String): Boolean = storedValue.startsWith(PREFIX)

    fun encrypt(plaintext: String): String {
        return try {
            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))

            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.w(TAG, "Keystore encryption failed; storing plaintext fallback", e)
            plaintext
        }
    }

    /**
     * Decrypts [storedValue] if prefixed with [PREFIX], or returns [storedValue] unchanged
     * if it is a legacy plaintext JSON string. Returns `null` if an encrypted payload cannot
     * be decrypted (e.g., corrupted data or invalidated Keystore entry).
     */
    fun decryptOrPlaintext(storedValue: String): String? {
        if (!storedValue.startsWith(PREFIX)) {
            return storedValue
        }
        return try {
            val payload = storedValue.removePrefix(PREFIX)
            val combined = Base64.decode(payload, Base64.DEFAULT)
            if (combined.size <= GCM_IV_BYTES) {
                Log.w(TAG, "Encrypted config payload is truncated")
                return null
            }

            val secretKey = getExistingSecretKey() ?: run {
                Log.w(TAG, "Keystore key missing for encrypted config")
                return null
            }

            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, combined, 0, GCM_IV_BYTES)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)
            val plaintextBytes = cipher.doFinal(combined, GCM_IV_BYTES, combined.size - GCM_IV_BYTES)
            String(plaintextBytes, Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decrypt stored config", e)
            null
        }
    }

    private fun getExistingSecretKey(): SecretKey? {
        synchronized(keyLock) {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        synchronized(keyLock) {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGenerator.init(spec)
            return keyGenerator.generateKey()
        }
    }
}
