package kr.chatbrief.mobile

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object Vault {
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun secret(name: String, alg: String): SecretKey {
        (store.getKey(name, null) as? SecretKey)?.let {
            return it
        }
        val generator = KeyGenerator.getInstance(alg, "AndroidKeyStore")
        val spec =
            if (alg == "AES") {
                KeyGenParameterSpec.Builder(
                        name,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            } else
                KeyGenParameterSpec.Builder(
                    name,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
                )
        generator.init(spec.build())
        return generator.generateKey()
    }

    private val aes by lazy { secret("chatbrief.capture.aes.v1", "AES") }
    private val hmac by lazy { secret("chatbrief.capture.hmac.v1", "HmacSHA256") }

    fun seal(text: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, aes)
        val encrypted = cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        return cipher.iv + encrypted
    }

    fun open(blob: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, aes, GCMParameterSpec(128, blob, 0, 12))
        return String(cipher.doFinal(blob, 12, blob.size - 12), Charsets.UTF_8)
    }

    fun tag(vararg values: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(hmac) }
        values.forEach { value ->
            val bytes = value.toByteArray(Charsets.UTF_8)
            mac.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
            mac.update(0.toByte())
            mac.update(bytes)
        }
        return Base64.encodeToString(mac.doFinal(), Base64.NO_WRAP or Base64.URL_SAFE)
    }
}
