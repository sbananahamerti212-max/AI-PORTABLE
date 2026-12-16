package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.data.remotestorage.RemoteArchiveAccess
import eu.kanade.tachiyomi.data.remotestorage.RemoteArchiveSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import tachiyomi.core.common.util.system.ImageUtil
import java.io.IOException
import java.io.InputStream
import java.nio.channels.SeekableByteChannel

/** Loads pages from a remote CBZ without copying the archive to local storage. */
internal class RemoteArchivePageLoader(
    private val archiveAccess: RemoteArchiveAccess,
    private val canonicalChapterUrl: String,
) : PageLoader() {

    constructor(source: RemoteArchiveSource, canonicalChapterUrl: String) :
        this(source.archiveAccess, canonicalChapterUrl)

    private var channel: SeekableByteChannel? = null
    private var zipFile: ZipFile? = null

    override var isLocal: Boolean = false

    override suspend fun getPages(): List<ReaderPage> {
        check(!isRecycled) { "Remote chapter loader has already been recycled" }
        check(zipFile == null) { "Remote chapter pages have already been loaded" }

        val openedChannel = try {
            archiveAccess.openSeekableChannel(canonicalChapterUrl)
        } catch (e: Exception) {
            throw IOException("Could not open remote chapter archive for reading: ${e.safeMessage()}", e)
        }
        channel = openedChannel

        try {
            val openedZip = ZipFile.builder()
                .setSeekableByteChannel(openedChannel)
                .get()
            zipFile = openedZip

            return openedZip.entries.asSequence()
                .filter { entry ->
                    !entry.isDirectory && ImageUtil.isImage(entry.name) { openedZip.getInputStream(entry) }
                }
                .sortedWith { first, second -> first.name.compareToCaseInsensitiveNaturalOrder(second.name) }
                .mapIndexed { index, entry ->
                    ReaderPage(index).apply {
                        stream = { openEntryStream(openedZip, entry) }
                        status = Page.State.Ready
                    }
                }
                .toList()
        } catch (e: Exception) {
            closeResources()
            throw IOException("Could not read remote chapter archive (CBZ): ${e.safeMessage()}", e)
        }
    }

    override suspend fun loadPage(page: ReaderPage) {
        check(!isRecycled) { "Remote chapter loader has already been recycled" }
    }

    override fun recycle() {
        super.recycle()
        closeResources()
    }

    private fun openEntryStream(zip: ZipFile, entry: ZipArchiveEntry): InputStream {
        check(!isRecycled) { "Remote chapter loader has already been recycled" }
        return try {
            zip.getInputStream(entry)
        } catch (e: Exception) {
            throw IOException("Could not read image '${entry.name}' from remote chapter archive", e)
        }
    }

    private fun closeResources() {
        val currentZip = zipFile
        zipFile = null
        try {
            currentZip?.close()
        } catch (_: Exception) {
            // Closing the channel below still gives the remote provider a chance to release resources.
        }

        val currentChannel = channel
        channel = null
        try {
            currentChannel?.close()
        } catch (_: Exception) {
            // The loader is being recycled; there is no useful recovery action here.
        }
    }

    private fun Throwable.safeMessage(): String {
        val message = message?.takeIf(String::isNotBlank) ?: javaClass.simpleName
        return FTP_CREDENTIAL_URL_PATTERN.replace(message) { "ftp://<credentials>@" }
    }

    private companion object {
        val FTP_CREDENTIAL_URL_PATTERN = Regex("(?i)ftp://[^/@\\s]*@")
    }
}
