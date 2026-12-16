package eu.kanade.tachiyomi.data.remotestorage

import java.nio.channels.SeekableByteChannel

data class RemoteStorageEntry(
    val name: String,
    val url: String,
    val size: Long,
    val modifiedMillis: Long?,
    val isDirectory: Boolean,
)

interface RemoteArchiveAccess {
    fun listDirectory(folderUrl: String): List<RemoteStorageEntry>

    fun openSeekableChannel(fileUrl: String): SeekableByteChannel

    fun readSmallFile(fileUrl: String, maximumBytes: Long): ByteArray
}
