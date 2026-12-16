package eu.kanade.tachiyomi.data.remotestorage

import eu.kanade.tachiyomi.source.Source
import java.nio.channels.SeekableByteChannel

interface RemoteArchiveSource : Source {
    val archiveAccess: RemoteArchiveAccess

    fun openArchiveChannel(canonicalChapterUrl: String): SeekableByteChannel
}
