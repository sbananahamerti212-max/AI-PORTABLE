package eu.kanade.tachiyomi.data.remoteftp

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.util.Base64
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Credentials(val username: String?, val password: String?) {
    override fun toString(): String = "Credentials(username=${username != null}, password=${password != null})"
}

@Inject
@SingleIn(AppScope::class)
class FtpCredentialStore(context: Context) {
    private val file = File(context.noBackupFilesDir, "ftp_credentials.bin")
    private val keyAlias = "mihon.ftp.credentials"

    @Synchronized
    fun save(url: FtpUrl) {
        if (url.username == null && url.password == null) return
        val values = readAll().toMutableMap()
        values[root(url)] = Credentials(url.username, url.password)
        val plain = values.entries.joinToString("\n") { (key, credentials) ->
            listOf(key, credentials.username.orEmpty(), credentials.password.orEmpty())
                .joinToString("\t") { Base64.encodeToString(it.toByteArray(Charsets.UTF_8), Base64.NO_WRAP) }
        }.toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.iv + cipher.doFinal(plain)
        file.parentFile?.mkdirs()
        val temporaryFile = File(file.parentFile, "${file.name}.tmp")
        try {
            temporaryFile.writeBytes(encrypted)
            Os.rename(temporaryFile.absolutePath, file.absolutePath)
        } finally {
            temporaryFile.delete()
        }
    }

    @Synchronized
    fun credentialsFor(url: FtpUrl): Credentials? {
        val path = url.path.trimEnd('/').ifEmpty { "/" }
        return readAll().entries
            .filter { (key, _) -> key.substringBefore('|') == "${url.host.lowercase()}:${url.port}" &&
                (path == key.substringAfter('|') || path.startsWith(key.substringAfter('|').trimEnd('/') + "/")) }
            .maxByOrNull { it.key.length }?.value
    }

    private fun root(url: FtpUrl) = "${url.host.lowercase()}:${url.port}|${url.path.trimEnd('/').ifEmpty { "/" }}"

    private fun readAll(): Map<String, Credentials> {
        if (!file.exists()) return emptyMap()
        return try {
            val bytes = file.readBytes()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8).lineSequence()
                .filter(String::isNotBlank).associate { line ->
                    val fields = line.split('\t').map { Base64.decode(it, Base64.NO_WRAP).toString(Charsets.UTF_8) }
                    fields[0] to Credentials(fields[1].ifEmpty { null }, fields[2].ifEmpty { null })
                }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
}
