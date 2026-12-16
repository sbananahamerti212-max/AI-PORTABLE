package eu.kanade.tachiyomi.data.remotesmb

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.util.Base64
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SmbCredentials(val username: String?, val password: String?) {
    override fun toString(): String = "SmbCredentials(username=${username != null}, password=${password != null})"
}

@Inject
@SingleIn(AppScope::class)
class SmbCredentialStore(context: Context) {
    private val file = File(context.noBackupFilesDir, "smb_credentials.bin")

    @Synchronized
    fun save(url: SmbUrl) {
        if (url.username == null && url.password == null) return
        val values = readAll().toMutableMap()
        values[root(url)] = SmbCredentials(url.username, url.password)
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
    fun credentialsFor(url: SmbUrl): SmbCredentials? {
        val requestedPath = url.path.trimEnd('/').ifEmpty { "/" }
        val authority = "${url.host.lowercase()}:${url.port}|${url.share.lowercase()}|"
        return readAll().entries
            .filter { (key, _) ->
                if (!key.startsWith(authority)) return@filter false
                val savedPath = key.substring(authority.length)
                requestedPath.equals(savedPath, ignoreCase = true) ||
                    requestedPath.startsWith(savedPath.trimEnd('/') + "/", ignoreCase = true)
            }
            .maxByOrNull { it.key.length }
            ?.value
    }

    private fun root(url: SmbUrl): String =
        "${url.host.lowercase()}:${url.port}|${url.share.lowercase()}|${url.path.trimEnd('/').ifEmpty { "/" }}"

    private fun readAll(): Map<String, SmbCredentials> {
        if (!file.isFile) return emptyMap()
        return try {
            val bytes = file.readBytes()
            require(bytes.size > IV_LENGTH)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(TAG_BITS, bytes.copyOfRange(0, IV_LENGTH)),
            )
            cipher.doFinal(bytes.copyOfRange(IV_LENGTH, bytes.size)).toString(Charsets.UTF_8)
                .lineSequence()
                .filter(String::isNotBlank)
                .associate { line ->
                    val fields = line.split('\t').map { Base64.decode(it, Base64.NO_WRAP).toString(Charsets.UTF_8) }
                    require(fields.size == 3)
                    fields[0] to SmbCredentials(fields[1].ifEmpty { null }, fields[2].ifEmpty { null })
                }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val KEY_ALIAS = "mihon.smb.credentials"
        const val IV_LENGTH = 12
        const val TAG_BITS = 128
    }
}
