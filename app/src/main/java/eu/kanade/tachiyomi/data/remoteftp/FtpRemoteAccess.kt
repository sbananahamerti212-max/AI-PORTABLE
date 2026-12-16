package eu.kanade.tachiyomi.data.remoteftp

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.remotestorage.RemoteArchiveAccess
import eu.kanade.tachiyomi.data.remotestorage.RemoteStorageEntry
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Semaphore

internal fun ftpCacheNamespace(
    canonicalUrl: String,
    size: Long,
    modifiedAt: String?,
    username: String?,
    password: String?,
): String {
    val version = modifiedAt ?: UUID.randomUUID().toString()
    val value = listOf(canonicalUrl, size.toString(), version, username.orEmpty(), password.orEmpty())
        .joinToString("\u0000")
    return MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

internal fun ftpAbortCompleted(abortReplyCode: Int, completionReplyCode: Int? = null): Boolean =
    when {
        FTPReply.isPositiveCompletion(abortReplyCode) -> true
        abortReplyCode == 426 -> completionReplyCode?.let { FTPReply.isPositiveCompletion(it) } == true
        else -> false
    }

@Inject
@SingleIn(AppScope::class)
class FtpRemoteAccess(context: Context, private val credentialStore: FtpCredentialStore) : RemoteArchiveAccess {
    private val cacheDir = File(context.noBackupFilesDir, "ftp_blocks").apply { mkdirs() }
    private val gate = Semaphore(3, true)
    private val blockSize = 256 * 1024
    private val maxCacheBytes = 64L * 1024 * 1024
    private val maxSmallFileBytes = 64L * 1024 * 1024
    private val timeoutMillis = 15_000

    override fun listDirectory(folderUrl: String): List<RemoteStorageEntry> {
        val parsed = FtpUrlParser.parse(folderUrl)
        val (client, path) = connect(parsed)
        try {
            val files = client.listFiles(path)
            if (!FTPReply.isPositiveCompletion(client.replyCode)) throw IOException("FTP listing failed: ${client.replyString.trim()}")
            return files.asSequence().filterNot { it.name == "." || it.name == ".." }.map { file ->
                RemoteStorageEntry(
                    name = file.name,
                    url = parsed.childUrl(file.name),
                    size = file.size,
                    modifiedMillis = file.timestamp?.timeInMillis,
                    isDirectory = file.isDirectory,
                )
            }.toList()
        } finally { disconnect(client) }
    }

    override fun openSeekableChannel(fileUrl: String): SeekableByteChannel = RemoteChannel(FtpUrlParser.parse(fileUrl))

    override fun readSmallFile(fileUrl: String, maximumBytes: Long): ByteArray {
        require(maximumBytes in 0..maxSmallFileBytes) { "Maximum file size is out of range" }
        val parsed = FtpUrlParser.parse(fileUrl)
        val (client, path) = connect(parsed)
        try {
            val sizeReply = client.sendCommand("SIZE", path)
            if (!FTPReply.isPositiveCompletion(sizeReply)) throw IOException("FTP server does not support SIZE")
            val size = client.replyString.substringAfter(' ').trim().toLongOrNull()
                ?: throw IOException("Invalid FTP SIZE response")
            if (size > maximumBytes) throw IOException("Remote file exceeds the configured size limit")

            val output = LimitedByteArrayOutputStream(size.toInt(), maximumBytes)
            if (!client.retrieveFile(path, output)) {
                throw IOException("FTP file read failed: ${client.replyString.trim()}")
            }
            val bytes = output.toByteArray()
            if (bytes.size.toLong() > maximumBytes) throw IOException("Remote file exceeds the configured size limit")
            return bytes
        } finally {
            disconnect(client)
        }
    }

    private fun connect(url: FtpUrl): Pair<FTPClient, String> {
        val client = FTPClient()
        try {
            client.controlEncoding = "UTF-8"
            client.setConnectTimeout(timeoutMillis)
            client.setDefaultTimeout(timeoutMillis)
            client.setDataTimeout(timeoutMillis)
            client.connect(url.host, url.port)
            client.soTimeout = timeoutMillis
            if (!FTPReply.isPositiveCompletion(client.replyCode)) throw IOException("FTP connection rejected")
            val credentials = if (url.username != null || url.password != null) Credentials(url.username, url.password)
                else credentialStore.credentialsFor(url)
            if (!client.login(credentials?.username ?: "anonymous", credentials?.password ?: "")) throw IOException("FTP login failed")
            client.enterLocalPassiveMode()
            if (!client.setFileType(FTP.BINARY_FILE_TYPE)) throw IOException("FTP server rejected binary mode")
            return client to encodePath(url.path)
        } catch (error: Exception) {
            disconnect(client)
            throw error
        }
    }

    private fun encodePath(path: String) = path

    private fun disconnect(client: FTPClient) {
        try { if (client.isConnected) client.disconnect() } catch (_: IOException) { }
    }

    private inner class RemoteChannel(private val url: FtpUrl) : SeekableByteChannel {
        private val version = remoteVersion()
        private val size = version.size
        private val credentials = if (url.username != null || url.password != null) {
            Credentials(url.username, url.password)
        } else {
            credentialStore.credentialsFor(url)
        }
        private val cacheNamespace = ftpCacheNamespace(
            canonicalUrl = url.canonicalUrl(),
            size = version.size,
            modifiedAt = version.modifiedAt,
            username = credentials?.username,
            password = credentials?.password,
        )
        private var offset = 0L
        private var open = true

        private fun remoteVersion(): RemoteFileVersion {
            val (client, path) = connect(url)
            try {
                val reply = client.sendCommand("SIZE", path)
                if (!FTPReply.isPositiveCompletion(reply)) throw IOException("FTP server does not support SIZE")
                val size = client.replyString.substringAfter(' ').trim().toLongOrNull()
                    ?: throw IOException("Invalid FTP SIZE response")
                val modifiedReply = client.sendCommand("MDTM", path)
                val modifiedAt = client.replyString.substringAfter(' ').trim()
                    .takeIf { FTPReply.isPositiveCompletion(modifiedReply) && it.isNotEmpty() }
                return RemoteFileVersion(size, modifiedAt)
            } finally { disconnect(client) }
        }

        override fun read(dst: ByteBuffer): Int {
            checkOpen()
            if (!dst.hasRemaining()) return 0
            if (offset >= size) return -1
            var total = 0
            while (dst.hasRemaining() && offset < size) {
                val blockNumber = offset / blockSize
                val blockOffset = (offset % blockSize).toInt()
                val data = readBlock(blockNumber)
                val count = minOf(dst.remaining().toLong(), (data.size - blockOffset).toLong(), size - offset).toInt()
                if (count <= 0) throw IOException("FTP range returned a short block")
                dst.put(data, blockOffset, count)
                offset += count
                total += count
            }
            return total
        }

        private fun readBlock(index: Long): ByteArray {
            val start = index * blockSize
            val requested = minOf(blockSize.toLong(), size - start).toInt()
            val cacheFile = File(cacheDir, "$cacheNamespace-$index")
            synchronized(cacheDir) {
                if (cacheFile.isFile && cacheFile.length() == requested.toLong()) {
                    cacheFile.setLastModified(System.currentTimeMillis())
                    return cacheFile.readBytes()
                }
                cacheFile.delete()
            }
            gate.acquire()
            try {
                val (client, path) = connect(url)
                val bytes = try {
                    client.restartOffset = start
                    val stream = client.retrieveFileStream(path) ?: throw IOException(
                        "FTP server rejected REST/RETR range (${client.replyCode}): ${client.replyString.trim()}",
                    )
                    val buffer = ByteArray(requested)
                    var read = 0
                    while (read < requested) {
                        val n = stream.read(buffer, read, requested - read)
                        if (n < 0) break
                        read += n
                    }
                    stream.close()
                    if (read != requested) throw IOException("FTP server returned an incomplete range")
                    if (start + requested < size) {
                        abortTransfer(client)
                    } else if (!client.completePendingCommand()) {
                        throw IOException("FTP range transfer did not complete")
                    }
                    buffer
                } finally { disconnect(client) }
                synchronized(cacheDir) {
                    cacheFile.writeBytes(bytes)
                    trimCache(cacheFile)
                    if (cacheDir.listFiles().orEmpty().sumOf(File::length) > maxCacheBytes) cacheFile.delete()
                }
                return bytes
            } finally { gate.release() }
        }

        private fun abortTransfer(client: FTPClient) {
            client.abort()
            val abortReplyCode = client.replyCode
            val completionReplyCode = if (abortReplyCode == 426) client.getReply() else null
            if (!ftpAbortCompleted(abortReplyCode, completionReplyCode)) {
                throw IOException("FTP ABOR failed: ${client.replyString.trim()}")
            }
        }

        private fun trimCache(keep: File) {
            val files = cacheDir.listFiles().orEmpty().sortedBy(File::lastModified)
            var total = files.sumOf(File::length)
            for (file in files) if (total > maxCacheBytes) {
                val length = file.length()
                if (file != keep && file.delete()) total -= length
            }
        }

        override fun position(): Long { checkOpen(); return offset }
        override fun position(newPosition: Long): SeekableByteChannel { checkOpen(); require(newPosition >= 0); offset = newPosition; return this }
        override fun size(): Long { checkOpen(); return size }
        override fun isOpen() = open
        override fun close() { open = false }
        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException("Read only")
        override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException("Read only")
        private fun checkOpen() { if (!open) throw java.nio.channels.ClosedChannelException() }
    }

    private data class RemoteFileVersion(val size: Long, val modifiedAt: String?)

    private class LimitedByteArrayOutputStream(initialSize: Int, private val maximumBytes: Long) :
        ByteArrayOutputStream(initialSize) {
        override fun write(value: Int) {
            requireWithinLimit(1)
            super.write(value)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            requireWithinLimit(length)
            super.write(buffer, offset, length)
        }

        private fun requireWithinLimit(additionalBytes: Int) {
            if (count.toLong() + additionalBytes > maximumBytes) {
                throw IOException("Remote file exceeds the configured size limit")
            }
        }
    }
}
