package eu.kanade.tachiyomi.data.remotesmb

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.hierynomus.smbj.share.Share
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.remotestorage.RemoteArchiveAccess
import eu.kanade.tachiyomi.data.remotestorage.RemoteStorageEntry
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.TimeUnit

@Inject
@SingleIn(AppScope::class)
class SmbRemoteAccess(
    private val credentialStore: SmbCredentialStore,
) : RemoteArchiveAccess {
    override fun listDirectory(folderUrl: String): List<RemoteStorageEntry> {
        val url = SmbUrlParser.parse(folderUrl)
        val resources = connect(url)
        try {
            val path = sharePath(url.path)
            return resources.share.list(path).asSequence()
                .filter { it.fileName != "." && it.fileName != ".." }
                .map { info ->
                    val isDirectory = info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
                    RemoteStorageEntry(
                        name = info.fileName,
                        url = url.childUrl(info.fileName),
                        size = if (isDirectory) 0L else info.endOfFile,
                        modifiedMillis = info.lastWriteTime
                            ?.takeIf { it.windowsTimeStamp != 0L }
                            ?.toEpochMillis(),
                        isDirectory = isDirectory,
                    )
                }
                .toList()
        } finally {
            resources.close()
        }
    }

    override fun openSeekableChannel(fileUrl: String): SeekableByteChannel {
        val url = SmbUrlParser.parse(fileUrl)
        val resources = connect(url)
        var file: File? = null
        try {
            val openedFile = resources.share.openFile(
                sharePath(url.path),
                setOf(AccessMask.GENERIC_READ),
                setOf(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                setOf(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE, SMB2ShareAccess.FILE_SHARE_DELETE),
                SMB2CreateDisposition.FILE_OPEN,
                setOf(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE),
            )
            file = openedFile
            val size = openedFile.length
            return SmbSeekableChannel(openedFile, size, resources)
        } catch (error: Exception) {
            closeQuietly(file)
            resources.close()
            throw error
        }
    }

    override fun readSmallFile(fileUrl: String, maximumBytes: Long): ByteArray {
        require(maximumBytes >= 0) { "maximumBytes cannot be negative" }
        openSeekableChannel(fileUrl).use { channel ->
            val size = channel.size()
            if (size > maximumBytes) throw IOException("SMB file exceeds the requested size limit")
            if (size > Int.MAX_VALUE) throw IOException("SMB file is too large to read into memory")
            val bytes = ByteArray(size.toInt())
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) <= 0) throw IOException("SMB file ended before its reported size")
            }
            return bytes
        }
    }

    private fun connect(url: SmbUrl): SmbResources {
        val client = SMBClient(
            SmbConfig.builder()
                .withDialects(
                    SMB2Dialect.SMB_2_0_2,
                    SMB2Dialect.SMB_2_1,
                    SMB2Dialect.SMB_3_0,
                    SMB2Dialect.SMB_3_0_2,
                    SMB2Dialect.SMB_3_1_1,
                )
                .withSoTimeout(15, TimeUnit.SECONDS)
                .withTimeout(15, TimeUnit.SECONDS)
                .build(),
        )
        var connection: Connection? = null
        var session: Session? = null
        var share: Share? = null
        try {
            val connected = client.connect(url.host, url.port)
            connection = connected
            val authenticated = connected.authenticate(authenticationFor(url))
            session = authenticated
            val connectedShare = authenticated.connectShare(url.share)
            share = connectedShare
            if (connectedShare !is DiskShare) throw IOException("SMB share is not a disk share")
            return SmbResources(client, connected, authenticated, connectedShare)
        } catch (error: Exception) {
            closeQuietly(share)
            closeQuietly(session)
            closeQuietly(connection)
            client.close()
            throw error
        }
    }

    private fun authenticationFor(url: SmbUrl): AuthenticationContext {
        val credentials = if (url.username != null || url.password != null) {
            SmbCredentials(url.username, url.password)
        } else {
            credentialStore.credentialsFor(url)
        } ?: return AuthenticationContext.anonymous()
        val suppliedUser = credentials.username ?: return AuthenticationContext.anonymous()
        val domain = suppliedUser.substringBeforeLast('\\', "")
        val username = suppliedUser.substringAfterLast('\\')
        return AuthenticationContext(username, credentials.password?.toCharArray() ?: charArrayOf(), domain)
    }

    private fun sharePath(path: String): String = path.trim('/').replace('/', '\\')

    private fun closeQuietly(closeable: AutoCloseable?) {
        try {
            closeable?.close()
        } catch (_: Exception) {
        }
    }

    private class SmbResources(
        private val client: SMBClient,
        private val connection: Connection,
        private val session: Session,
        val share: DiskShare,
    ) : AutoCloseable {
        override fun close() {
            var failure: Exception? = null
            listOf<AutoCloseable>(share, session, connection, client).forEach { resource ->
                try {
                    resource.close()
                } catch (error: Exception) {
                    if (failure == null) failure = error else failure?.addSuppressed(error)
                }
            }
            failure?.let { throw it }
        }
    }

    private class SmbSeekableChannel(
        private val file: File,
        private val length: Long,
        private val resources: SmbResources,
    ) : SeekableByteChannel {
        private var offset = 0L
        private var open = true

        override fun read(dst: ByteBuffer): Int {
            checkOpen()
            if (!dst.hasRemaining()) return 0
            if (offset >= length) return -1
            val available = minOf(dst.remaining().toLong(), length - offset).toInt()
            val limited = dst.slice()
            limited.limit(available)
            val count = file.read(limited, offset).toInt()
            if (count < 0) return -1
            if (count > 0) {
                limited.position(count)
                dst.position(dst.position() + count)
                offset += count
            }
            return count
        }

        override fun position(): Long {
            checkOpen()
            return offset
        }

        override fun position(newPosition: Long): SeekableByteChannel {
            checkOpen()
            require(newPosition >= 0) { "Position cannot be negative" }
            offset = newPosition
            return this
        }

        override fun size(): Long {
            checkOpen()
            return length
        }

        override fun isOpen(): Boolean = open

        override fun close() {
            if (!open) return
            open = false
            var failure: Exception? = null
            try {
                file.close()
            } catch (error: Exception) {
                failure = error
            }
            try {
                resources.close()
            } catch (error: Exception) {
                if (failure == null) failure = error else failure?.addSuppressed(error)
            }
            failure?.let { throw it }
        }

        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException("Read only")

        override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException("Read only")

        private fun checkOpen() {
            if (!open) throw ClosedChannelException()
        }
    }
}
