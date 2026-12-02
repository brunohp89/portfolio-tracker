package io.github.brunohp89.portfolio.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM keys in the Android Keystore. The key material never leaves the secure hardware.
 *
 * - [Key.FULL] protects the device token that opens every route: each use needs a fingerprint
 *   (or the phone PIN), and enrolling a new fingerprint destroys it, so whoever adds their finger
 *   to the phone cannot read the token.
 * - [Key.BACKGROUND] protects the read-only "notify" token and the local caches: usable without
 *   the user, because the periodic check runs while the app is closed.
 */
object Vault {
    enum class Key(val alias: String, val userAuth: Boolean) {
        FULL("portfolio.full", true),
        BACKGROUND("portfolio.background", false),
    }

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private val keyStore: KeyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun secretKey(key: Key): SecretKey {
        (keyStore.getKey(key.alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(key.alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .apply {
                if (key.userAuth) {
                    setUserAuthenticationRequired(true)
                    // 0 s: every operation needs its own authentication (bound to the CryptoObject).
                    setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                    setInvalidatedByBiometricEnrollment(true)
                }
            }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    /** Cipher ready to encrypt; for [Key.FULL] it must go through a BiometricPrompt before use. */
    fun encryptCipher(key: Key): Cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, secretKey(key)) }

    /** Cipher ready to decrypt [sealed]; for [Key.FULL] it must go through a BiometricPrompt before use. */
    fun decryptCipher(key: Key, sealed: String): Cipher {
        val iv = Base64.decode(sealed.substringBefore(':'), Base64.NO_WRAP)
        return Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, secretKey(key), GCMParameterSpec(TAG_BITS, iv)) }
    }

    /** "iv:ciphertext", both Base64. */
    fun seal(cipher: Cipher, plain: ByteArray): String =
        Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(plain), Base64.NO_WRAP)

    fun open(cipher: Cipher, sealed: String): ByteArray = cipher.doFinal(Base64.decode(sealed.substringAfter(':'), Base64.NO_WRAP))

    /** Convenience for [Key.BACKGROUND], which needs no user. */
    fun sealBackground(plain: ByteArray): String = seal(encryptCipher(Key.BACKGROUND), plain)

    fun openBackground(sealed: String): ByteArray = open(decryptCipher(Key.BACKGROUND, sealed), sealed)

    fun deleteAll() {
        for (k in Key.entries) runCatching { keyStore.deleteEntry(k.alias) }
    }
}
