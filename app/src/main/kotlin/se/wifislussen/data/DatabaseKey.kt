package se.wifislussen.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** SQLCipher needs bytes. Only the non-exportable wrapping key lives in Android Keystore. */
internal object DatabaseKey {
    private const val ALIAS = "WiFiSlussen.database.v1"
    private const val STORE = "AndroidKeyStore"
    private const val IV_SIZE = 12

    @Synchronized
    fun load(context: Context): ByteArray {
        val file = AtomicFile(File(context.noBackupFilesDir, "database.key"))
        val keys = KeyStore.getInstance(STORE).apply { load(null) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = keys.getKey(ALIAS, null) as? SecretKey
        if (file.baseFile.exists()) {
            val wrapped = file.readFully()
            require(wrapped.size == IV_SIZE + 32 + 16)
            cipher.init(Cipher.DECRYPT_MODE, checkNotNull(key), GCMParameterSpec(128, wrapped, 0, IV_SIZE))
            return cipher.doFinal(wrapped, IV_SIZE, wrapped.size - IV_SIZE)
        }
        check(!context.getDatabasePath(SlussenDb.FILE).exists())
        val wrappingKey = key ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey)
        check(cipher.iv.size == IV_SIZE)
        val wrapped = cipher.iv + cipher.doFinal(secret)
        val output = file.startWrite()
        try {
            output.write(wrapped)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        return secret
    }
}
