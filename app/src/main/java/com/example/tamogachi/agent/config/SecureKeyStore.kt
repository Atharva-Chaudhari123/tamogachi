package com.example.tamogachi.agent.config

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.tamogachi.agent.safety.ApprovalPinMatcher
import com.example.tamogachi.agent.util.PetLogger
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and persists the user's LLM API key and Approval PIN using Android's hardware-backed
 * [KeyStore] (`AndroidKeyStore` AES-256-GCM) without needing deprecated third-party
 * `security-crypto` wrappers.
 */
class SecureKeyStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hasApiKey(): Boolean = !loadApiKey().isNullOrBlank()

    fun saveApiKey(rawKey: String) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            clearApiKey()
            return
        }
        saveEncrypted(KEY_IV, KEY_CIPHERTEXT, trimmed)
    }

    fun loadApiKey(): String? = loadEncrypted(KEY_IV, KEY_CIPHERTEXT, "API key")

    fun clearApiKey() {
        prefs.edit().remove(KEY_IV).remove(KEY_CIPHERTEXT).apply()
    }

    fun hasApprovalPin(): Boolean = !loadApprovalPin().isNullOrBlank()

    fun saveApprovalPin(rawPin: String) {
        val normalized = ApprovalPinMatcher.normalizePin(rawPin)
        if (normalized.isEmpty()) {
            clearApprovalPin()
            return
        }
        saveEncrypted(PIN_IV, PIN_CIPHERTEXT, normalized)
    }

    fun verifyApprovalPin(candidatePin: String): Boolean {
        val stored = loadApprovalPin() ?: return false
        return ApprovalPinMatcher.matches(stored, candidatePin)
    }

    fun clearApprovalPin() {
        prefs.edit().remove(PIN_IV).remove(PIN_CIPHERTEXT).apply()
    }

    private fun loadApprovalPin(): String? = loadEncrypted(PIN_IV, PIN_CIPHERTEXT, "Approval PIN")

    private fun saveEncrypted(ivKey: String, cipherKey: String, plainText: String) {
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))

        prefs.edit()
            .putString(ivKey, Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString(cipherKey, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .apply()
    }

    private fun loadEncrypted(ivKey: String, cipherKey: String, label: String): String? {
        val ivBase64 = prefs.getString(ivKey, null) ?: return null
        val cipherBase64 = prefs.getString(cipherKey, null) ?: return null

        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val secretKey = keyStore.getKey(KEY_ALIAS, null) as? SecretKey ?: return null
            val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
            val ciphertext = Base64.decode(cipherBase64, Base64.NO_WRAP)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (e: Exception) {
            PetLogger.w("Could not decrypt stored $label; clearing stale entry.", e)
            prefs.edit().remove(ivKey).remove(cipherKey).apply()
            null
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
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

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "pet_agent_llm_api_key_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        const val PREFS_NAME = "pet_agent_secure_prefs"
        const val KEY_IV = "api_key_iv"
        const val KEY_CIPHERTEXT = "api_key_cipher"
        const val PIN_IV = "approval_pin_iv"
        const val PIN_CIPHERTEXT = "approval_pin_cipher"
    }
}
