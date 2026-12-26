package nu.fourz.plinket

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8

internal fun String.digest() = encodeUtf8().sha256().hex()

@Serializable
internal class Login(val address: String, val user: String, val password: String) {
    val key get() = (address + "\n" + user).digest()
}

internal class Account(context: Context) {
    private val file = ProtectedFile(File(context.noBackupFilesDir, "account"), "PlinketAccount")
    fun save(login: Login) = file.save(Json.encodeToString(login))
    fun read(): Login? = file.read()?.let { Json.decodeFromString<Login>(it) }
    fun clear() = file.clear()
}

internal class ProtectedFile(path: File, private val alias: String) {
    private val session = AtomicFile(path)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    fun save(value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        session.writeBytes(cipher.iv + cipher.doFinal(value.toByteArray()))
    }

    fun read(): String? {
        if (!session.baseFile.exists()) return null
        val bytes = session.readFully()
        if (bytes.size < 28) throw IOException("Incomplete login")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        return String(cipher.doFinal(bytes, 12, bytes.size - 12))
    }

    fun clear() = session.delete()
}

private fun AtomicFile.writeBytes(bytes: ByteArray) {
    val stream = startWrite()
    try {
        stream.write(bytes)
        finishWrite(stream)
    } catch (error: IOException) {
        failWrite(stream)
        throw error
    }
}

internal inline fun <reified T> File.readData(): T? {
    if (!exists()) return null
    return try { Json.decodeFromString<T>(String(AtomicFile(this).readFully())) }
    catch (_: SerializationException) { null }
}

internal inline fun <reified T> File.saveData(value: T) = writeJson(Json.encodeToString(value))
internal fun File.writeJson(json: String) = AtomicFile(this).writeBytes(json.toByteArray())
