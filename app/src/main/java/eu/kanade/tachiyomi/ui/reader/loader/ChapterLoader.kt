package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import eu.kanade.domain.chapter.model.toSChapter
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.custom.DownloadDestinationResolver
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.remoteftp.FtpDownloadDestination
import eu.kanade.tachiyomi.data.remoteftp.FtpRemoteAccess
import eu.kanade.tachiyomi.data.remotestorage.RemoteArchiveSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import mihon.data.cache.ChapterCache
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format
import java.io.File

/**
 * Loader used to retrieve the [PageLoader] for a given chapter.
 */
class ChapterLoader(
    private val context: Context,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val ftpDownloadDestination: FtpDownloadDestination,
    private val ftpRemoteAccess: FtpRemoteAccess,
    private val chapterCache: ChapterCache,
    private val appScope: CoroutineScope,
    private val canLoadAhead: () -> Boolean,
    private val isBeingRead: (ReaderChapter) -> Boolean,
    private val manga: Manga,
    private val source: Source,
) {

    /**
     * Assigns the chapter's page loader and loads the its pages. Returns immediately if the chapter
     * is already loaded.
     */
    suspend fun loadChapter(chapter: ReaderChapter) {
        if (chapterIsReady(chapter)) {
            return
        }

        chapter.state = ReaderChapter.State.Loading
        withContext(Dispatchers.IO) {
            logcat { "Loading pages for ${chapter.chapter.name}" }
            try {
                val loader = getPageLoader(chapter)
                chapter.pageLoader = loader

                // If the chapter is partially read, set the starting page to the last the user read
                // otherwise use the requested page. Before getPages, which starts loading from it.
                if (!chapter.chapter.read) {
                    chapter.requestedPage = chapter.chapter.lastPageRead
                }

                val pages = loader.getPages()
                    .onEach { it.chapter = chapter }

                if (pages.isEmpty()) {
                    throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                }

                chapter.state = ReaderChapter.State.Loaded(pages)
            } catch (e: Throwable) {
                chapter.state = ReaderChapter.State.Error(e)
                throw e
            }
        }
    }

    /**
     * Checks [chapter] to be loaded based on present pages and loader in addition to state.
     */
    private fun chapterIsReady(chapter: ReaderChapter): Boolean {
        return chapter.state is ReaderChapter.State.Loaded && chapter.pageLoader != null
    }

    /**
     * Returns the page loader to use for this [chapter].
     */
    private suspend fun getPageLoader(chapter: ReaderChapter): PageLoader {
        val dbChapter = chapter.chapter
        if (source is LocalSource && File(dbChapter.url).isAbsolute) {
            return source.getFormat(dbChapter.toSChapter()).toPageLoader()
        }

        val isDownloaded = downloadManager.isChapterDownloadedOnDisk(
            dbChapter.name,
            dbChapter.scanlator,
            dbChapter.url,
            manga.title,
            source,
        )
        // Chapter downloaded to a per-manga override/global local folder.
        val localDownloadFile = if (!isDownloaded && source is HttpSource) {
            DownloadDestinationResolver.markedLocalChapterFile(dbChapter.memo)
                ?.takeIf { it.exists() }
        } else {
            null
        }
        val ftpDownloadUrl = if (!isDownloaded && localDownloadFile == null && source is HttpSource) {
            ftpDownloadDestination.markedChapterUrl(dbChapter.memo)
        } else {
            null
        }
        val isFtpDownloadAvailable = if (ftpDownloadUrl == null) {
            false
        } else {
            try {
                (ftpDownloadDestination.remoteChapterSize(ftpDownloadUrl) ?: 0L) > 0L
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        return when {
            isDownloaded -> DownloadPageLoader(
                context,
                chapter,
                manga,
                source,
                downloadManager,
                downloadProvider,
            )
            localDownloadFile != null && localDownloadFile.isDirectory ->
                DirectoryPageLoader(checkNotNull(UniFile.fromFile(localDownloadFile)))
            localDownloadFile != null ->
                ArchivePageLoader(checkNotNull(UniFile.fromFile(localDownloadFile)).archiveReader(context))
            isFtpDownloadAvailable -> RemoteArchivePageLoader(ftpRemoteAccess, checkNotNull(ftpDownloadUrl))
            source is LocalSource -> source.getFormat(chapter.chapter.toSChapter()).let { format ->
                format.toPageLoader()
            }
            source is HttpSource -> HttpPageLoader(chapter, source, chapterCache, appScope, canLoadAhead) {
                isBeingRead(chapter)
            }
            source is RemoteArchiveSource -> RemoteArchivePageLoader(source, dbChapter.url)
            source is StubSource -> error(context.stringResource(MR.strings.source_not_installed, source.toString()))
            else -> error(context.stringResource(MR.strings.loader_not_implemented_error))
        }
    }

    private fun Format.toPageLoader(): PageLoader = when (this) {
        is Format.Directory -> DirectoryPageLoader(file)
        is Format.Archive -> ArchivePageLoader(file.archiveReader(context))
        is Format.Epub -> EpubPageLoader(file.epubReader(context))
    }
}
