package com.tw.downloader.data.nas

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The cipher chooses a fresh IV. Endpoint and account binding prevents swapping two saved credentials. */
internal class NasCipher(private val key: () -> SecretKey = ::deviceKey) {
    fun encrypt(connection: NasConnection): String = encryptSecret(connection.secretBinding(), connection.password)

    fun encryptSecret(binding: String, secret: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(binding.encodeToByteArray())
        check(cipher.iv.size == 12)
        val bytes = secret.encodeToByteArray()
        return try {
            Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(bytes))
        } finally {
            bytes.fill(0)
        }
    }

    fun decrypt(connection: NasConnection, encoded: String): String = decryptSecret(connection.secretBinding(), encoded)

    fun decryptSecret(binding: String, encoded: String): String {
        val bytes = Base64.getDecoder().decode(encoded)
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(binding.encodeToByteArray())
        val clear = cipher.doFinal(bytes, 12, bytes.size - 12)
        return try { clear.decodeToString() } finally { clear.fill(0) }
    }
}

private const val ALIAS = "tw.nas.credentials.v1"

@Synchronized
private fun deviceKey(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
    }.generateKey()
}
