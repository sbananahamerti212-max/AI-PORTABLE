package eu.kanade.tachiyomi.data.remoteftp

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** Writes files to FTP without placing credentials in URLs, preferences, or log messages. */
@Inject
@SingleIn(AppScope::class)
class FtpRemoteWriter(
    private val credentialStore: FtpCredentialStore,
) {
    /**
     * Uploads to a sibling temporary name and renames it into place only after STOR succeeds.
     * On overwrite, the previous file is kept as a temporary backup until the new file is in place.
     */
    suspend fun uploadFile(targetFtpUrl: String, input: InputStream, overwrite: Boolean = false): String =
        withContext(Dispatchers.IO) {
            input.use { uploadInput ->
                val target = FtpUrlParser.parse(targetFtpUrl)
                val finalPath = target.path
                require(finalPath != "/" && finalPath.substringAfterLast('/').isNotEmpty()) {
                    "FTP target must identify a file"
                }
                val parentPath = finalPath.substringBeforeLast('/').ifEmpty { "/" }
                val temporaryPath = "$finalPath.mihon-${UUID.randomUUID()}.upload"
                val backupPath = "$finalPath.mihon-${UUID.randomUUID()}.backup"
                val context = currentCoroutineContext()
                val client = connect(target)
                var temporaryMayExist = false
                var movedExisting = false
                try {
                    ensureDirectory(client, parentPath)
                    val existing = fileExists(client, finalPath)
                    if (existing && !overwrite) throw IOException("FTP destination already exists")

                    val cancellableInput = object : FilterInputStream(uploadInput) {
                        override fun read(): Int {
                            context.ensureActive()
                            return super.read()
                        }

                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                            context.ensureActive()
                            return super.read(buffer, offset, length)
                        }
                    }
                    context.ensureActive()
                    temporaryMayExist = true
                    if (!client.storeFile(temporaryPath, cancellableInput)) {
                        throw ftpFailure("FTP upload failed", client)
                    }
                    context.ensureActive()

                    if (existing) {
                        if (!client.rename(finalPath, backupPath)) {
                            throw ftpFailure("Could not preserve the existing FTP file", client)
                        }
                        movedExisting = true
                    }
                    if (!client.rename(temporaryPath, finalPath)) {
                        throw ftpFailure("Could not finalize the FTP upload", client)
                    }
                    temporaryMayExist = false
                    if (movedExisting) {
                        client.deleteFile(backupPath)
                        movedExisting = false
                    }
                    target.canonicalUrl()
                } catch (error: Throwable) {
                    withContext(NonCancellable) {
                        runCatching {
                            if (temporaryMayExist) client.deleteFile(temporaryPath)
                            if (movedExisting) {
                                if (fileExists(client, finalPath)) client.deleteFile(finalPath)
                                client.rename(backupPath, finalPath)
                            }
                        }
                    }
                    throw error
                } finally {
                    disconnect(client)
                }
            }
        }

    /** Creates a directory and any missing parents. Existing directories are left untouched. */
    suspend fun ensureDirectory(directoryFtpUrl: String) = withContext(Dispatchers.IO) {
        val directory = FtpUrlParser.parse(directoryFtpUrl)
        val client = connect(directory)
        try {
            ensureDirectory(client, directory.path)
        } finally {
            disconnect(client)
        }
    }

    /** Returns the remote file size, or null only when the server reports that it is absent. */
    suspend fun fileSize(fileFtpUrl: String): Long? = withContext(Dispatchers.IO) {
        val file = FtpUrlParser.parse(fileFtpUrl)
        val client = connect(file)
        try {
            val reply = client.sendCommand("SIZE", file.path)
            when {
                FTPReply.isPositiveCompletion(reply) -> client.replyString.substringAfter(' ').trim().toLongOrNull()
                    ?: throw IOException("Invalid FTP SIZE response")
                reply == 550 -> null
                else -> throw ftpFailure("FTP server could not check the destination file", client)
            }
        } finally {
            disconnect(client)
        }
    }

    /** Deletes a remote file. An already absent file is treated as success. */
    suspend fun deleteFile(fileFtpUrl: String) = withContext(Dispatchers.IO) {
        val file = FtpUrlParser.parse(fileFtpUrl)
        require(file.path != "/" && file.path.substringAfterLast('/').isNotEmpty()) {
            "FTP target must identify a file"
        }
        val client = connect(file)
        try {
            if (!fileExists(client, file.path)) return@withContext
            if (!client.deleteFile(file.path) && client.replyCode != 550) {
                throw ftpFailure("Could not delete the FTP file", client)
            }
        } finally {
            disconnect(client)
        }
    }

    private fun connect(url: FtpUrl): FTPClient {
        val client = FTPClient()
        try {
            client.controlEncoding = "UTF-8"
            client.setConnectTimeout(TIMEOUT_MILLIS)
            client.setDefaultTimeout(TIMEOUT_MILLIS)
            client.setDataTimeout(TIMEOUT_MILLIS)
            client.connect(url.host, url.port)
            client.soTimeout = TIMEOUT_MILLIS
            if (!FTPReply.isPositiveCompletion(client.replyCode)) throw IOException("FTP connection rejected")

            val supplied = if (url.username != null || url.password != null) {
                Credentials(url.username, url.password)
            } else {
                credentialStore.credentialsFor(url)
            }
            if (!client.login(supplied?.username ?: "anonymous", supplied?.password ?: "")) {
                throw IOException("FTP login failed")
            }
            client.enterLocalPassiveMode()
            if (!client.setFileType(FTP.BINARY_FILE_TYPE)) throw IOException("FTP server rejected binary mode")
            return client
        } catch (error: Throwable) {
            disconnect(client)
            throw error
        }
    }

    private fun ensureDirectory(client: FTPClient, path: String) {
        val originalDirectory = client.printWorkingDirectory()
        var currentPath = ""
        for (segment in path.split('/').filter(String::isNotEmpty)) {
            currentPath += "/$segment"
            if (client.changeWorkingDirectory(currentPath)) continue

            val created = client.makeDirectory(currentPath)
            if (!created && !client.changeWorkingDirectory(currentPath)) {
                throw ftpFailure("Could not create FTP download directory", client)
            }
        }
        if (!originalDirectory.isNullOrEmpty()) client.changeWorkingDirectory(originalDirectory)
    }

    private fun fileExists(client: FTPClient, path: String): Boolean {
        val reply = client.sendCommand("SIZE", path)
        return when {
            FTPReply.isPositiveCompletion(reply) -> true
            reply == 550 -> false
            else -> throw ftpFailure("FTP server could not check the destination file", client)
        }
    }

    private fun ftpFailure(message: String, client: FTPClient) = IOException(
        "$message (${client.replyCode})",
    )

    private fun disconnect(client: FTPClient) {
        try {
            if (client.isConnected) client.disconnect()
        } catch (_: IOException) {
            // The original transfer result is more useful than a disconnect failure.
        }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 15_000
    }
}
