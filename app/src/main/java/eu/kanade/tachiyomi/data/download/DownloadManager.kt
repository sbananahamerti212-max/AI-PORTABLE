package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.custom.DownloadDestinationResolver
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.remoteftp.FtpDownloadDestination
import eu.kanade.tachiyomi.data.remoteftp.FtpRemoteAccess
import eu.kanade.tachiyomi.data.remoteftp.FtpUrlParser
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import java.io.File

/**
 * This class is used to manage chapter downloads in the application. It must be instantiated once
 * and retrieved through dependency injection. You can use this class to queue new chapters or query
 * downloaded chapters.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadManager(
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val getCategories: GetCategories,
    private val getManga: GetManga,
    private val getChapter: GetChapter,
    private val sourceManager: SourceManager,
    private val downloadPreferences: DownloadPreferences,
    private val downloader: Downloader,
    private val pendingDeleter: DownloadPendingDeleter,
    private val ftpDownloadDestination: FtpDownloadDestination,
    private val ftpRemoteAccess: FtpRemoteAccess,
    private val chapterRepository: ChapterRepository,
    private val destinationResolver: DownloadDestinationResolver,
) {

    val queueState
        get() = downloader.queueState

    val isDownloaderRunning
        get() = DownloadWorker.isRunningFlow(context)

    /**
     * The emergency "permitir exclusão" toggle. Every deletion or rename of
     * user files in this class is fail-closed behind it: off (the default)
     * means no chapter, folder or index on disk is ever deleted or moved,
     * local or FTP, however the request was triggered (library, reader
     * auto-delete, migration, notification). See [FileDeletionGuard].
     */
    private fun deletionAllowed(): Boolean =
        FileDeletionGuard.isDeletionAllowed(downloadPreferences.allowFileDeletion)

    private fun logDeletionRefused(action: String) {
        logcat(LogPriority.WARN) {
            "Refusing to $action: file deletion is disabled (permitir exclusão is off)"
        }
    }

    /**
     * Starts the download worker, which runs the downloader.
     */
    fun startDownloads() {
        if (downloader.isRunning) return

        DownloadWorker.start(context)
    }

    /**
     * Tells the downloader to pause downloads.
     */
    suspend fun pauseDownloads() {
        downloader.pause()
    }

    /**
     * Empties the download queue.
     */
    suspend fun clearQueue() {
        downloader.clearQueue()
        downloader.stop()
    }

    /**
     * Returns the download from queue if the chapter is queued for download
     * else it will return null which means that the chapter is not queued for download
     *
     * @param chapterId the chapter to check.
     */
    fun getQueuedDownloadOrNull(chapterId: Long): Download? {
        return queueState.value.find { it.chapter.id == chapterId }
    }

    /**
     * Returns the queued downloads by chapter id, for looking up many chapters at once.
     */
    fun getQueuedDownloadsByChapterId(): Map<Long, Download> {
        return queueState.value.associateBy { it.chapter.id }
    }

    suspend fun startDownloadNow(chapterId: Long) {
        // If not in queue try to start a new download
        val toAdd = getQueuedDownloadOrNull(chapterId) ?: downloadFromChapterId(chapterId) ?: return
        downloader.updateQueue { queue ->
            val (existing, others) = queue.partition { it.chapter.id == chapterId }
            listOf(existing.firstOrNull() ?: toAdd) + others
        }
        startDownloads()
    }

    private suspend fun downloadFromChapterId(chapterId: Long): Download? {
        val chapter = getChapter.await(chapterId) ?: return null
        val manga = getManga.await(chapter.mangaId) ?: return null
        val source = sourceManager.get(manga.source) as? HttpSource ?: return null

        return Download(source, manga, chapter)
    }

    /**
     * Reorders the download queue.
     *
     * @param downloads the queue in its new order. Downloads that left the queue since are dropped, and ones
     * that joined it are kept at the end.
     */
    suspend fun reorderQueue(downloads: List<Download>) {
        downloader.updateQueue { queue ->
            val queueById = queue.associateBy { it.chapter.id }
            val orderedIds = downloads.mapTo(HashSet()) { it.chapter.id }
            downloads.mapNotNull { queueById[it.chapter.id] } + queue.filter { it.chapter.id !in orderedIds }
        }
    }

    /**
     * Tells the downloader to enqueue the given list of chapters.
     *
     * @param manga the manga of the chapters.
     * @param chapters the list of chapters to enqueue.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     */
    suspend fun downloadChapters(manga: Manga, chapters: List<Chapter>, autoStart: Boolean = true) {
        if (downloader.queueChapters(manga, chapters, autoStart)) {
            startDownloads()
        }
    }

    /**
     * Tells the downloader to enqueue the given list of downloads at the start of the queue.
     *
     * @param downloads the list of downloads to enqueue.
     */
    suspend fun addDownloadsToStartOfQueue(downloads: List<Download>) {
        if (downloads.isEmpty()) return
        downloader.updateQueue { queue ->
            val chapterIds = downloads.mapTo(HashSet()) { it.chapter.id }
            downloads + queue.filter { it.chapter.id !in chapterIds }
        }
        startDownloads()
    }

    /**
     * Returns the page images of a downloaded chapter, in reading order.
     *
     * @param source the source of the chapter.
     * @param manga the manga of the chapter.
     * @param chapter the downloaded chapter.
     */
    suspend fun getPageFiles(source: Source, manga: Manga, chapter: Chapter): List<UniFile> {
        val chapterDir = provider.findChapterDir(chapter.name, chapter.scanlator, chapter.url, manga.title, source)
        val files = withContext(Dispatchers.IO) {
            chapterDir?.listFiles().orEmpty()
                .filter { it.isFile && ImageUtil.isImage(it.name) { it.openInputStream() } }
        }

        if (files.isEmpty()) {
            throw Exception(context.stringResource(MR.strings.page_list_empty_error))
        }

        return files.sortedBy { it.name }
    }

    /**
     * Returns the ids of the downloaded chapters among the given chapters of the manga.
     *
     * @param chapters the chapters to query, all of [manga].
     * @param manga the manga of the chapters.
     */
    fun getDownloadedChapterIds(chapters: List<Chapter>, manga: Manga): Set<Long> {
        return cache.getDownloadedChapterIds(chapters, manga.title, manga.source)
    }

    /**
     * Returns true if the chapter is downloaded.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param sourceId the id of the source of the chapter.
     */
    fun isChapterDownloaded(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        sourceId: Long,
    ): Boolean {
        return cache.isChapterDownloaded(chapterName, chapterScanlator, chapterUrl, mangaTitle, sourceId)
    }

    /**
     * Returns true if the chapter is present on disk, bypassing the directory cache.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the chapter.
     */
    suspend fun isChapterDownloadedOnDisk(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        source: Source,
    ): Boolean {
        return provider.findChapterDir(chapterName, chapterScanlator, chapterUrl, mangaTitle, source) != null
    }

    /**
     * Returns the amount of downloaded chapters.
     */
    fun getDownloadCount(): Int {
        return cache.getTotalDownloadCount()
    }

    /**
     * Returns the amount of downloaded chapters for a manga.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCount(manga: Manga): Int {
        return cache.getDownloadCount(manga)
    }

    /**
     * Returns the amount of downloaded chapters for each of the given manga, keyed by manga id.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCounts(manga: List<Manga>): Map<Long, Int> {
        return cache.getDownloadCounts(manga)
    }

    suspend fun cancelQueuedDownloads(downloads: List<Download>) {
        downloader.dequeue(downloads.map { it.chapter })
    }

    /**
     * Deletes the directories of a list of downloaded chapters.
     *
     * Chapters downloaded to the FTP destination have their remote file deleted first; a chapter
     * whose remote deletion fails keeps its marker, cache entry and local files so the deletion
     * can be retried, while the other chapters are still deleted.
     *
     * No-op while the "permitir exclusão" toggle is off.
     *
     * @param chapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     * @param source the source of the chapters.
     */
    suspend fun deleteChapters(chapters: List<Chapter>, manga: Manga, source: Source) {
        if (!deletionAllowed()) {
            logDeletionRefused("delete chapters of manga ${manga.id}")
            return
        }
        withContext(Dispatchers.IO) {
            val filteredChapters = getChaptersToDelete(chapters, manga)
            if (filteredChapters.isEmpty()) {
                return@withContext
            }

            downloader.dequeue(filteredChapters)

            // FTP copies go first: only chapters without one, or whose remote deletion
            // succeeded, may be deleted locally and leave the cache.
            val deletableChapters = deleteRemoteChapters(filteredChapters)
            if (deletableChapters.isEmpty()) {
                return@withContext
            }

            val (mangaDir, chapterDirs) = provider.findChapterDirs(deletableChapters, manga, source)
            val refusedDirNames = mutableSetOf<String>()
            chapterDirs.forEach { chapterDir ->
                if (isSafeChapterUniFile(chapterDir, mangaDir)) {
                    chapterDir.delete()
                } else {
                    // Fail closed: a folder that does not provably hold one chapter
                    // (e.g. a manga folder inside a collection) is never deleted.
                    chapterDir.name?.let(refusedDirNames::add)
                    logcat(LogPriority.ERROR) {
                        "Refusing to delete chapter folder ${chapterDir.displayablePath} " +
                            "of manga ${manga.id}: not a verified chapter folder"
                    }
                }
            }
            val refusedMarkedIds = deleteMarkedLocalChapters(deletableChapters, manga, source)
            val refusedIds = refusedMarkedIds + deletableChapters.filter { chapter ->
                provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                    .any { it in refusedDirNames }
            }.map { it.id }
            val deletedChapters = deletableChapters.filterNot { it.id in refusedIds }
            provider.deleteFtpStagingChapters(manga.id, source, deletedChapters)
            provider.deleteLocalStagingChapters(manga.id, source, deletedChapters)
            cache.removeChapters(deletedChapters, manga)

            // Delete manga directory if empty. Chapters outside this request keep their FTP
            // copies, so this cleanup must not delete anything remote.
            if (mangaDir?.listFiles()?.isEmpty() == true) {
                deleteManga(manga, source, removeQueued = false, deleteRemote = false)
            }
        }
    }

    /**
     * Deletes the directory of a downloaded manga.
     *
     * @param manga the manga to delete.
     * @param source the source of the manga.
     * @param removeQueued whether to also remove queued downloads.
     * @param deleteRemote whether this is an explicit deletion of the manga's
     * complete path (library removal / delete downloads): the resolved local
     * manga folder is deleted recursively and every file below the resolved
     * FTP manga folder is deleted, cover/metadata included, after the
     * fail-closed checks in [FileDeletionGuard.isSafeCompleteMangaDirectory]
     * and [deleteCompleteFtpMangaPath]. Callers that only drop the local
     * downloads must pass false; then only the verified default downloads
     * folder goes and remote/override copies survive. If a marked FTP
     * deletion fails, the local directory, markers and cache entries are
     * kept so the deletion can be retried.
     *
     * No-op while the "permitir exclusão" toggle is off.
     */
    suspend fun deleteManga(
        manga: Manga,
        source: Source,
        removeQueued: Boolean = true,
        deleteRemote: Boolean = true,
    ) {
        if (!deletionAllowed()) {
            logDeletionRefused("delete downloads of manga ${manga.id}")
            return
        }
        withContext(Dispatchers.IO) {
            if (removeQueued) {
                downloader.removeFromQueue(manga)
            }

            val chapters = try {
                chapterRepository.getChapterByMangaId(manga.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Without the chapter markers the FTP state is unknown; deleting local files
                // or cache entries first could orphan remote copies, so keep everything.
                logcat(LogPriority.ERROR, e) {
                    "Failed to load chapters of manga ${manga.id} before deleting its downloads"
                }
                return@withContext
            }
            val markedChapters = chapters.filter { ftpDownloadDestination.markedChapterUrl(it.memo) != null }

            // The recursive folder delete below is fail-closed: only the verified
            // default manga folder may go, never a folder that is (or contains)
            // the global path, the per-manga override or the downloads base.
            val mangaDir = provider.findMangaDir(manga.title, source)
            val localDirs = localDownloadDirs(manga, source, mangaDir)
            val mangaDirDeletable = mangaDir == null ||
                isSafeMangaUniFile(mangaDir, manga, source, localDirs.protectedRoots)
            if (!mangaDirDeletable) {
                logcat(LogPriority.ERROR) {
                    "Refusing to delete download folder ${mangaDir?.displayablePath} " +
                        "of manga ${manga.id}: not a verified manga folder"
                }
            }

            val destination = try {
                destinationResolver.resolve(manga, source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) {
                    "Failed to resolve download folder of manga ${manga.id} before deleting"
                }
                null
            }

            // Complete FTP path first: every file below the resolved manga
            // folder. The marked-chapter pass below then only clears markers
            // (an absent remote file counts as deleted). A refused or failed
            // complete pass falls back to deleting just the marked chapters.
            if (deleteRemote && destination is DownloadDestinationResolver.Destination.Ftp) {
                if (!deleteCompleteFtpMangaPath(destination.mangaDirectoryUrl, manga)) {
                    logcat(LogPriority.WARN) {
                        "Complete FTP path of manga ${manga.id} was not deleted; " +
                            "falling back to its marked chapters only"
                    }
                }
            }

            if (deleteRemote && markedChapters.isNotEmpty()) {
                val deletedRemote = deleteRemoteChapters(markedChapters)
                val failedCount = markedChapters.size - deletedRemote.size
                if (failedCount > 0) {
                    // Keep the local directory, markers and cache entries of the chapters
                    // whose FTP copy could not be deleted; only the deleted ones leave the
                    // cache and lose their staging files.
                    if (deletedRemote.isNotEmpty()) {
                        provider.deleteFtpStagingChapters(manga.id, source, deletedRemote)
                        provider.deleteLocalStagingChapters(manga.id, source, deletedRemote)
                        cache.removeChapters(deletedRemote, manga)
                    }
                    logcat(LogPriority.ERROR) {
                        "Keeping downloads of manga ${manga.id}: " +
                            "$failedCount FTP chapter(s) could not be deleted"
                    }
                    return@withContext
                }
            }

            if (mangaDirDeletable) {
                mangaDir?.delete()
            }
            if (deleteRemote) {
                // Explicit deletion removes the manga's complete local path
                // (override/global folder, cover/metadata included) when it
                // provably is one manga folder; otherwise only the marked
                // chapter files go. The marked pass also clears the markers
                // of files the complete pass already removed.
                if (destination is DownloadDestinationResolver.Destination.Local) {
                    deleteCompleteLocalMangaPath(destination.mangaDirectory, manga, localDirs)
                }
                deleteMarkedLocalChapters(chapters, manga, source)
                provider.deleteFtpStagingManga(manga.id, source)
                provider.deleteLocalStagingManga(manga.id, source)
            }
            cache.removeManga(manga)
            if (!deleteRemote) {
                // The remote copies survive, so restore the remote cache index that
                // removeManga just cleared. FTP staging is kept as well: it belongs to
                // chapters that were not deleted.
                markedChapters.forEach { cache.addRemoteChapter(manga, it) }
            }

            // Delete source directory if empty
            val sourceDir = provider.findSourceDir(source)
            if (sourceDir != null &&
                sourceDir.name == provider.getSourceDirName(source) &&
                sourceDir.listFiles()?.isEmpty() == true &&
                DownloadDeleteGuard.isSafeEmptyDirTarget(sourceDir.filePath, localDirs.configuredRoots)
            ) {
                sourceDir.delete()
                // removeSource also clears the remote index of every manga of the source,
                // which may still have FTP-only downloads, so only use it when FTP downloads
                // are not in play.
                if (!ftpDownloadDestination.isConfigured && markedChapters.isEmpty()) {
                    cache.removeSource(source)
                }
            }
        }
    }

    /**
     * Deletes [mangaDirectory] recursively as the manga's complete local
     * path, only when [FileDeletionGuard.isSafeCompleteMangaDirectory]
     * proves it is one manga folder and not the global path, a collection
     * or an ancestor of either. The override/resolved folder itself is the
     * intended target, so it is not a protected root here; the global path
     * and the default source/downloads folders are.
     */
    private fun deleteCompleteLocalMangaPath(
        mangaDirectory: File,
        manga: Manga,
        localDirs: LocalDownloadDirs,
    ) {
        if (!mangaDirectory.exists()) return
        val protectedRoots = mutableListOf<File>()
        destinationResolver.globalPath
            .takeIf { it.isNotBlank() && !it.startsWith("ftp://", ignoreCase = true) }
            ?.let { protectedRoots += File(it) }
        localDirs.chapterParents.forEach { parent ->
            parent.parentFile?.let { sourceDir ->
                // The resolved folder's parent is only protected when it is
                // the default source folder, which localDownloadDirs already
                // proved; a global/override parent may be a collection the
                // manga folder legitimately sits in, and deleting the manga
                // folder itself cannot touch it.
                if (sourceDir in localDirs.protectedRoots && sourceDir != mangaDirectory) {
                    protectedRoots += sourceDir
                }
            }
        }
        if (!FileDeletionGuard.isSafeCompleteMangaDirectory(mangaDirectory, protectedRoots)) {
            logcat(LogPriority.ERROR) {
                "Refusing to delete complete local path ${mangaDirectory.absolutePath} " +
                    "of manga ${manga.id}: not a verified single manga folder"
            }
            return
        }
        if (!mangaDirectory.deleteRecursively()) {
            logcat(LogPriority.ERROR) {
                "Failed to fully delete local path ${mangaDirectory.absolutePath} of manga ${manga.id}"
            }
        }
    }

    /**
     * Deletes every file below the manga's resolved FTP folder (its complete
     * path, cover/metadata included) and returns true only when all of them
     * are gone. The whole tree is listed and validated before anything is
     * deleted: the folder must not be the server root, the global path or an
     * ancestor of it, and no direct subfolder may look like a manga folder
     * (a collection mispointed as one manga). Empty directories remain:
     * there is no FTP RMD in the writer yet, so removing them is a pending
     * follow-up in the remoteftp module.
     */
    private suspend fun deleteCompleteFtpMangaPath(mangaDirectoryUrl: String, manga: Manga): Boolean {
        val targetPath = try {
            FtpUrlParser.parse(mangaDirectoryUrl).path
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Refusing to delete unparseable FTP path of manga ${manga.id}" }
            return false
        }
        if (targetPath.isBlank() || targetPath == "/") {
            logcat(LogPriority.ERROR) { "Refusing to delete FTP root as manga ${manga.id} path" }
            return false
        }
        val globalPath = destinationResolver.globalPath
            .takeIf { it.startsWith("ftp://", ignoreCase = true) }
            ?.let { runCatching { FtpUrlParser.parse(it).path }.getOrNull() }
        if (globalPath != null &&
            (targetPath == globalPath || globalPath.startsWith("$targetPath/"))
        ) {
            logcat(LogPriority.ERROR) {
                "Refusing to delete FTP path of manga ${manga.id}: it is or contains the global path"
            }
            return false
        }

        val filesToDelete = mutableListOf<String>()
        try {
            // Breadth-first listing, validated as a whole before any DELE.
            val pending = ArrayDeque<Pair<String, Int>>()
            pending.add(mangaDirectoryUrl to 0)
            var entryCount = 0
            while (pending.isNotEmpty()) {
                val (directoryUrl, depth) = pending.removeFirst()
                val entries = ftpRemoteAccess.listDirectory(directoryUrl)
                entryCount += entries.size
                if (entryCount > MAX_COMPLETE_FTP_ENTRIES) {
                    logcat(LogPriority.ERROR) {
                        "Refusing to delete FTP path of manga ${manga.id}: too many entries"
                    }
                    return false
                }
                if (depth == 1 &&
                    FileDeletionGuard.looksLikeMangaEntries(entries.map { it.name to it.isDirectory })
                ) {
                    // A direct subfolder holding chapters/metadata of its own
                    // means the resolved folder is a collection, not a manga.
                    logcat(LogPriority.ERROR) {
                        "Refusing to delete FTP path of manga ${manga.id}: it looks like a collection"
                    }
                    return false
                }
                entries.forEach { entry ->
                    if (entry.isDirectory) {
                        if (depth >= MAX_COMPLETE_FTP_DEPTH) {
                            logcat(LogPriority.ERROR) {
                                "Refusing to delete FTP path of manga ${manga.id}: nested too deep"
                            }
                            return false
                        }
                        pending.add(entry.url to depth + 1)
                    } else {
                        filesToDelete += entry.url
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) {
                "Failed to list FTP path of manga ${manga.id} before deleting; nothing was deleted"
            }
            return false
        }

        var failures = 0
        filesToDelete.forEach { fileUrl ->
            try {
                ftpDownloadDestination.deleteRemoteChapter(fileUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                logcat(LogPriority.ERROR, e) {
                    "Failed to delete a file of the FTP path of manga ${manga.id}"
                }
            }
        }
        return failures == 0
    }

    /**
     * Deletes the local file of each chapter downloaded to a per-manga
     * override/global folder, clearing its marker afterwards. Chapters without
     * a local marker are ignored.
     *
     * Fail-closed: a marker is only trusted when its canonical target is a
     * direct child of the manga's resolved/default folder, is never the
     * global path, the override or an ancestor of either, and provably holds
     * one chapter (a CBZ file, or a flat folder of page images). Anything
     * else — e.g. a manga folder inside a collection that an override pointed
     * at — is left untouched, marker included, and only logged. Returns the
     * ids of the chapters whose deletion was refused or failed.
     */
    internal suspend fun deleteMarkedLocalChapters(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
    ): Set<Long> {
        if (!deletionAllowed()) {
            logDeletionRefused("delete local downloads of manga ${manga.id}")
            return chapters.map { it.id }.toSet()
        }
        val markedChapters = chapters.mapNotNull { chapter ->
            DownloadDestinationResolver.markedLocalChapterFile(chapter.memo)
                ?.let { chapter to it }
        }
        if (markedChapters.isEmpty()) return emptySet()

        val defaultMangaDir = provider.findMangaDir(manga.title, source)
        val localDirs = localDownloadDirs(manga, source, defaultMangaDir)
        val refusedIds = mutableSetOf<Long>()
        markedChapters.forEach { (chapter, file) ->
            try {
                if (file.exists() &&
                    !DownloadDeleteGuard.isSafeChapterTarget(
                        target = file,
                        mangaDirs = localDirs.chapterParents,
                        protectedRoots = localDirs.protectedRoots,
                    )
                ) {
                    refusedIds += chapter.id
                    logcat(LogPriority.ERROR) {
                        "Refusing to delete local download of chapter ${chapter.id} " +
                            "at ${file.absolutePath}: not a verified chapter file " +
                            "of manga ${manga.id}; keeping marker"
                    }
                    return@forEach
                }
                // An absent file needs no deletion; clearing the marker is enough.
                if (file.isDirectory) file.deleteRecursively() else file.delete()
                chapterRepository.update(
                    ChapterUpdate(chapter.id) {
                        memo = DownloadDestinationResolver.memoWithoutLocalChapterFile(chapter.memo)
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refusedIds += chapter.id
                logcat(LogPriority.ERROR, e) {
                    "Failed to delete local download of chapter ${chapter.id}; keeping marker"
                }
            }
        }
        return refusedIds
    }

    private class LocalDownloadDirs(
        /** Folders a chapter file may be a direct child of. */
        val chapterParents: List<File>,
        /** Configured roots plus the default source/downloads folders. */
        val protectedRoots: List<File>,
        /** Override, global path and resolved manga folder, when local. */
        val configuredRoots: List<File>,
    )

    private fun localDownloadDirs(
        manga: Manga,
        source: Source,
        defaultMangaDir: UniFile?,
    ): LocalDownloadDirs {
        val resolvedLocalDir = try {
            (destinationResolver.resolve(manga, source)
                as? DownloadDestinationResolver.Destination.Local)?.mangaDirectory
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // An unresolvable destination proves nothing; only the default
            // folder stays deletable and override/global files are kept.
            logcat(LogPriority.ERROR, e) {
                "Failed to resolve download folder of manga ${manga.id} before deleting"
            }
            null
        }
        val defaultMangaDirFile = defaultMangaDir?.filePath?.let(::File)

        val configuredRoots = mutableListOf<File>()
        destinationResolver.overrideValue(manga)
            ?.takeUnless { it.startsWith("ftp://", ignoreCase = true) }
            ?.let { configuredRoots += File(it) }
        destinationResolver.globalPath
            .takeIf { it.isNotBlank() && !it.startsWith("ftp://", ignoreCase = true) }
            ?.let { configuredRoots += File(it) }
        resolvedLocalDir?.let { configuredRoots += it }

        val protectedRoots = configuredRoots.toMutableList()
        defaultMangaDirFile?.parentFile?.let { sourceDir ->
            protectedRoots += sourceDir
            sourceDir.parentFile?.let { protectedRoots += it }
        }

        return LocalDownloadDirs(
            chapterParents = listOfNotNull(resolvedLocalDir, defaultMangaDirFile),
            protectedRoots = protectedRoots,
            configuredRoots = configuredRoots,
        )
    }

    /**
     * True only when [chapterDir] provably holds one chapter of the manga
     * whose default folder is [mangaDir]: a direct child of it with a valid
     * name, holding a CBZ or a flat folder of page images.
     */
    private fun isSafeChapterUniFile(chapterDir: UniFile, mangaDir: UniFile?): Boolean {
        if (mangaDir == null || chapterDir.uri == mangaDir.uri) return false
        if (!DownloadDeleteGuard.isValidEntryName(chapterDir.name)) return false

        val chapterPath = chapterDir.filePath
        val mangaPath = mangaDir.filePath
        if (chapterPath != null && mangaPath != null) {
            val mangaDirFile = File(mangaPath)
            return DownloadDeleteGuard.isSafeChapterTarget(
                target = File(chapterPath),
                mangaDirs = listOf(mangaDirFile),
                protectedRoots = listOf(mangaDirFile),
            )
        }

        // Storage access framework folders have no canonical path; the
        // provider found this entry as a direct child by a valid chapter
        // name, so only its content still has to prove it is one chapter.
        return when {
            chapterDir.isDirectory -> {
                val children = chapterDir.listFiles() ?: return false
                val entries = children.mapNotNull { child ->
                    child.name?.let { it to child.isDirectory }
                }
                entries.size == children.size &&
                    DownloadDeleteGuard.looksLikeChapterEntries(entries, requirePages = false)
            }
            chapterDir.isFile -> chapterDir.name?.endsWith(".cbz", ignoreCase = true) == true
            else -> false
        }
    }

    /**
     * True only when [mangaDir] is the manga's verified default folder:
     * expected name below the expected source folder, and never equal to or
     * an ancestor of a protected root.
     */
    private fun isSafeMangaUniFile(
        mangaDir: UniFile,
        manga: Manga,
        source: Source,
        protectedRoots: List<File>,
    ): Boolean {
        if (!DownloadDeleteGuard.isValidEntryName(mangaDir.name)) return false
        if (mangaDir.name != provider.getMangaDirName(manga.title)) return false

        val mangaPath = mangaDir.filePath ?: return true
        val canonical = DownloadDeleteGuard.canonicalOrNull(File(mangaPath)) ?: return false
        if (canonical.parentFile?.name != provider.getSourceDirName(source)) return false
        return !DownloadDeleteGuard.isEqualOrAncestorOfAny(canonical, protectedRoots)
    }

    /**
     * Deletes the FTP copy of each chapter that has one, clearing its marker only after the
     * remote file is gone.
     *
     * Each chapter is re-fetched by id first, as callers such as the pending deleter pass
     * chapters without a memo. Returns the chapters that may be deleted locally: those without
     * a remote copy plus those whose remote copy was deleted. A chapter whose remote deletion
     * or marker update fails is left out, keeping its marker, cache entry and local files so
     * the deletion can be retried; an already absent remote file counts as deleted.
     */
    private suspend fun deleteRemoteChapters(chapters: List<Chapter>): List<Chapter> {
        if (!deletionAllowed()) {
            // Returning nothing also blocks the local deletion of these
            // chapters in the callers, keeping markers and files together.
            logDeletionRefused("delete FTP downloads")
            return emptyList()
        }
        val deletableChapters = mutableListOf<Chapter>()
        for (chapter in chapters) {
            val current = try {
                chapterRepository.getChapterById(chapter.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) {
                    "Failed to load chapter ${chapter.id} before deleting its download"
                }
                continue
            }
            if (current == null) {
                // The chapter row (and its marker) is already gone; only local files remain.
                deletableChapters += chapter
                continue
            }

            val markedUrl = ftpDownloadDestination.markedChapterUrl(current.memo)
            if (markedUrl == null) {
                deletableChapters += current
                continue
            }

            try {
                ftpDownloadDestination.deleteRemoteChapter(markedUrl)
                chapterRepository.update(
                    ChapterUpdate(current.id) {
                        memo = ftpDownloadDestination.memoWithoutRemoteChapterUrl(current.memo)
                    },
                )
                deletableChapters += current
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) {
                    "Failed to delete FTP download of chapter ${current.id}; keeping it"
                }
            }
        }
        return deletableChapters
    }

    /**
     * Adds a list of chapters to be deleted later.
     *
     * @param chapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     */
    suspend fun enqueueChaptersToDelete(chapters: List<Chapter>, manga: Manga) {
        if (!deletionAllowed()) {
            // Never queue an automatic deletion for later: enabling the
            // toggle afterwards must not retroactively delete anything.
            logDeletionRefused("queue chapters of manga ${manga.id} for deletion")
            return
        }
        pendingDeleter.addChapters(getChaptersToDelete(chapters, manga), manga)
    }

    /**
     * Triggers the execution of the deletion of pending chapters.
     */
    suspend fun deletePendingChapters() {
        if (!deletionAllowed()) {
            // Discard the pending list without deleting: it must not fire
            // later if the toggle is enabled again.
            pendingDeleter.getPendingChapters()
            logDeletionRefused("delete pending chapters")
            return
        }
        val pendingChapters = pendingDeleter.getPendingChapters()
        for ((manga, chapters) in pendingChapters) {
            val source = sourceManager.get(manga.source) ?: continue
            deleteChapters(chapters, manga, source)
        }
    }

    /**
     * Renames source download folder
     *
     * @param oldSource the old source.
     * @param newSource the new source.
     */
    suspend fun renameSource(oldSource: Source, newSource: Source) = withContext(Dispatchers.IO) {
        if (!deletionAllowed()) {
            logDeletionRefused("rename a source download folder")
            return@withContext
        }
        val oldFolder = provider.findSourceDir(oldSource) ?: return@withContext
        val newName = provider.getSourceDirName(newSource)

        if (oldFolder.name == newName) return@withContext

        val capitalizationChanged = oldFolder.name.equals(newName, ignoreCase = true)
        if (capitalizationChanged) {
            val tempName = newName + Downloader.TMP_DIR_SUFFIX
            if (!oldFolder.renameTo(tempName)) {
                logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
                return@withContext
            }
        }

        if (!oldFolder.renameTo(newName)) {
            logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
        }
    }

    /**
     * Renames manga download folder
     *
     * @param manga the manga
     * @param newTitle the new manga title.
     */
    suspend fun renameManga(manga: Manga, newTitle: String) = withContext(Dispatchers.IO) {
        if (!deletionAllowed()) {
            logDeletionRefused("rename the download folder of manga ${manga.id}")
            return@withContext
        }
        val source = sourceManager.getOrStub(manga.source)
        val oldFolder = provider.findMangaDir(manga.title, source) ?: return@withContext
        val newName = provider.getMangaDirName(newTitle)

        if (oldFolder.name == newName) return@withContext

        // just to be safe, don't allow downloads for this manga while renaming it
        downloader.removeFromQueue(manga)

        val capitalizationChanged = oldFolder.name.equals(newName, ignoreCase = true)
        if (capitalizationChanged) {
            val tempName = newName + Downloader.TMP_DIR_SUFFIX
            if (!oldFolder.renameTo(tempName)) {
                logcat(LogPriority.ERROR) { "Failed to rename manga download folder: ${oldFolder.name}" }
                return@withContext
            }
        }

        if (oldFolder.renameTo(newName)) {
            cache.renameManga(manga, oldFolder, newTitle)
        } else {
            logcat(LogPriority.ERROR) { "Failed to rename manga download folder: ${oldFolder.name}" }
        }
    }

    /**
     * Renames an already downloaded chapter
     *
     * @param source the source of the manga.
     * @param manga the manga of the chapter.
     * @param oldChapter the existing chapter with the old name.
     * @param newChapter the target chapter with the new name.
     */
    suspend fun renameChapter(source: Source, manga: Manga, oldChapter: Chapter, newChapter: Chapter) =
        withContext(Dispatchers.IO) {
            if (!deletionAllowed()) {
                logDeletionRefused("rename a downloaded chapter of manga ${manga.id}")
                return@withContext
            }
            val oldNames = provider.getValidChapterDirNames(oldChapter.name, oldChapter.scanlator, oldChapter.url)
            val mangaDir = provider.getMangaDir(manga.title, source).getOrElse { e ->
                logcat(LogPriority.ERROR, e) {
                    "Manga download folder doesn't exist. Skipping renaming after source sync"
                }
                return@withContext
            }

            // Assume there's only 1 version of the chapter name formats present
            val oldDownload = oldNames.asSequence()
                .mapNotNull { mangaDir.findFile(it) }
                .firstOrNull() ?: return@withContext

            var newName = provider.getChapterDirName(newChapter.name, newChapter.scanlator, newChapter.url)
            if (oldDownload.isFile && oldDownload.extension == "cbz") {
                newName += ".cbz"
            }

            if (oldDownload.name == newName) return@withContext

            if (oldDownload.renameTo(newName)) {
                cache.removeChapter(oldChapter, manga)
                cache.addChapter(newName, mangaDir, manga)
            } else {
                logcat(LogPriority.ERROR) { "Could not rename downloaded chapter: ${oldNames.joinToString()}" }
            }
        }

    private suspend fun getChaptersToDelete(chapters: List<Chapter>, manga: Manga): List<Chapter> {
        // Retrieve the categories that are set to exclude from being deleted on read
        val categoriesToExclude = downloadPreferences.removeExcludeCategories.get().map(String::toLong)

        val categoriesForManga = getCategories.await(manga.id)
            .map { it.id }
            .ifEmpty { listOf(0) }
        val filteredCategoryManga = if (categoriesForManga.intersect(categoriesToExclude).isNotEmpty()) {
            chapters.filterNot { it.read }
        } else {
            chapters
        }

        return if (!downloadPreferences.removeBookmarkedChapters.get()) {
            filteredCategoryManga.filterNot { it.bookmark }
        } else {
            filteredCategoryManga
        }
    }

    fun statusFlow(): Flow<Download> = queueState
        .flatMapLatest { downloads ->
            downloads
                .map { download ->
                    download.statusFlow.drop(1).map { download }
                }
                .merge()
        }
        .onStart {
            emitAll(
                queueState.value.filter { download -> download.status == Download.State.DOWNLOADING }.asFlow(),
            )
        }

    fun progressFlow(): Flow<Download> = queueState
        .flatMapLatest { downloads ->
            downloads
                .map { download ->
                    download.progressFlow.drop(1).map { download }
                }
                .merge()
        }
        .onStart {
            emitAll(
                queueState.value.filter { download -> download.status == Download.State.DOWNLOADING }
                    .asFlow(),
            )
        }
}

private const val MAX_COMPLETE_FTP_ENTRIES = 10_000
private const val MAX_COMPLETE_FTP_DEPTH = 4

/**
 * Fail-closed checks that must pass before a chapter/manga folder is deleted
 * recursively. A folder only counts as one chapter when it is a flat folder
 * of page images: any subfolder, CBZ file, `cover`/`capa` image or
 * `sinopse.txt`/`others.txt` inside means it is a manga or collection
 * folder, which must never be mounted or deleted as a chapter.
 */
internal object DownloadDeleteGuard {

    private val PAGE_IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "avif", "heif", "heic", "jxl", "jp2", "jpx", "bmp",
    )

    fun isValidEntryName(name: String?): Boolean =
        !name.isNullOrBlank() &&
            name != "." &&
            name != ".." &&
            '/' !in name &&
            '\\' !in name &&
            '\u0000' !in name

    fun isPageImageName(name: String?): Boolean {
        if (name == null || '.' !in name) return false
        return name.substringAfterLast('.').lowercase() in PAGE_IMAGE_EXTENSIONS
    }

    fun isMangaMetadataName(name: String?): Boolean {
        if (name == null) return false
        if (name.equals("sinopse.txt", ignoreCase = true) ||
            name.equals("others.txt", ignoreCase = true)
        ) {
            return true
        }
        val baseName = name.substringBeforeLast('.')
        return isPageImageName(name) &&
            (baseName.equals("cover", ignoreCase = true) ||
                baseName.equals("capa", ignoreCase = true))
    }

    /**
     * Whether [entries] (name to isDirectory) look like the content of one
     * chapter folder. With [requirePages] false an empty folder also passes,
     * as deleting it cannot destroy anything.
     */
    fun looksLikeChapterEntries(
        entries: List<Pair<String, Boolean>>,
        requirePages: Boolean,
    ): Boolean {
        if (entries.any { (_, isDirectory) -> isDirectory }) return false
        if (entries.any { (name, _) -> isMangaMetadataName(name) }) return false
        if (entries.any { (name, _) -> name.endsWith(".cbz", ignoreCase = true) }) return false
        if (entries.any { (name, _) -> isPageImageName(name) }) return true
        return !requirePages && entries.isEmpty()
    }

    fun looksLikeChapterDirectory(directory: File, requirePages: Boolean): Boolean {
        val children = directory.listFiles() ?: return false
        return looksLikeChapterEntries(
            entries = children.map { it.name to it.isDirectory },
            requirePages = requirePages,
        )
    }

    fun canonicalOrNull(file: File): File? = try {
        file.canonicalFile
    } catch (_: Exception) {
        null
    }

    /** True when [target] equals, or is an ancestor of, any of [roots]. */
    fun isEqualOrAncestorOfAny(target: File, roots: Collection<File>): Boolean {
        val canonicalTarget = canonicalOrNull(target) ?: return true
        return roots.mapNotNull(::canonicalOrNull).any { root ->
            root == canonicalTarget ||
                root.path.startsWith(canonicalTarget.path + File.separator)
        }
    }

    /**
     * True only when [target] may be deleted as one chapter: canonical
     * direct child of one of [mangaDirs], valid name, never equal to or an
     * ancestor of a protected root, and provably one chapter (CBZ file or
     * flat page folder). An absent target is not deletable here; callers
     * handle it without deleting anything.
     */
    fun isSafeChapterTarget(
        target: File,
        mangaDirs: Collection<File>,
        protectedRoots: Collection<File>,
    ): Boolean {
        if (!isValidEntryName(target.name)) return false
        val canonicalTarget = canonicalOrNull(target) ?: return false
        if (!isValidEntryName(canonicalTarget.name)) return false

        val parent = canonicalTarget.parentFile ?: return false
        val canonicalMangaDirs = mangaDirs.mapNotNull(::canonicalOrNull)
        if (parent !in canonicalMangaDirs) return false
        if (isEqualOrAncestorOfAny(canonicalTarget, protectedRoots)) return false

        return when {
            canonicalTarget.isDirectory ->
                looksLikeChapterDirectory(canonicalTarget, requirePages = false)
            canonicalTarget.isFile ->
                canonicalTarget.name.endsWith(".cbz", ignoreCase = true)
            else -> false
        }
    }

    /**
     * True when an already-verified-empty folder at [path] may be deleted:
     * never when it is, or contains, a configured root. A null path (storage
     * access framework) cannot be compared and relies on the caller's name
     * and emptiness checks.
     */
    fun isSafeEmptyDirTarget(path: String?, configuredRoots: Collection<File>): Boolean {
        if (path == null) return true
        val canonical = canonicalOrNull(File(path)) ?: return false
        if (!isValidEntryName(canonical.name)) return false
        return !isEqualOrAncestorOfAny(canonical, configuredRoots)
    }
}
