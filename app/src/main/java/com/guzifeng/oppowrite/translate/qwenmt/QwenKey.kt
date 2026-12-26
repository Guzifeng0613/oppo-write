package com.guzifeng.oppowrite.translate.qwenmt

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The DashScope credential is separate from legacy API settings and excluded from backups. */
internal object QwenKey {
    private const val ALIAS = "inkindex.qwenmt"
    private const val PROVIDER = "AndroidKeyStore"
    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "qwenmt.key"))
    fun exists(context: Context) = file(context).baseFile.isFile

    private fun store() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    @Synchronized fun save(context: Context, value: String) {
        require(value.isNotBlank())
        val key = store().getKey(ALIAS, null) as? SecretKey ?:
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal(value.trim().toByteArray())
        val target = file(context)
        val output = target.startWrite()
        try {
            output.write(cipher.iv.size)
            output.write(cipher.iv)
            output.write(encrypted)
            target.finishWrite(output)
        } catch (error: Exception) {
            target.failWrite(output)
            throw error
        }
    }

    @Synchronized fun read(context: Context): String {
        if (!exists(context)) throw QwenMtMissingKeyException()
        try {
            val key = store().getKey(ALIAS, null) ?: throw QwenMtMissingKeyException()
            val data = file(context).readFully()
            val offset = data.first().toInt() + 1
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 1, offset - 1))
            return String(cipher.doFinal(data, offset, data.size - offset), Charsets.UTF_8)
        } catch (_: Exception) {
            throw QwenMtMissingKeyException()
        }
    }

    @Synchronized fun clear(context: Context) {
        file(context).delete()
        store().deleteEntry(ALIAS)
    }
}
