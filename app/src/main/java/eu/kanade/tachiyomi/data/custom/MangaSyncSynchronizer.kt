package eu.kanade.tachiyomi.data.custom

import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.remoteftp.FtpRemoteAccess
import eu.kanade.tachiyomi.data.remoteftp.FtpRemoteWriter
import eu.kanade.tachiyomi.data.remoteftp.FtpUrlParser
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Keeps `sync.txt` (see [MangaSyncFile]) in the manga folder, next to
 * `cover.jpg`/`sinopse.txt`/`others.txt`, and treats it as the source of
 * truth for the reading history:
 *
 * - Reading (page by page, chapter by chapter) and marking read/unread
 *   rewrite the file right away through [enqueueWrite].
 * - [import] applies the file to the database; it runs when the manga screen
 *   opens, on pull-to-refresh/chapter sync and when the reader opens, so a
 *   hand edit takes effect on update and "continue reading" opens at the
 *   recorded chapter and page.
 * - A deleted file resets every chapter to unread, but only when the file
 *   was seen before in this same destination (memo [SEEN_KEY]) and the
 *   folder itself is still there: an unreachable FTP server or a missing
 *   folder never wipes history. The file is regenerated on the next read or
 *   mark, not by the reset itself.
 * - [enqueueEnsure] runs when a manga enters the library (and when its
 *   destination changes): an existing file is imported, a missing one is
 *   created from the database.
 *
 * The destination mirrors `cover.jpg`: the manga's own folder for local and
 * FTP manga, otherwise the resolved download destination (per-manga override,
 * global library path, legacy FTP URL, or the local downloads directory).
 * Local writes are atomic (temporary file plus rename); FTP writes go
 * through [FtpRemoteWriter], which uploads to a temporary name and renames.
 * Non-library manga are skipped, except local-source manga, whose folder is
 * their own.
 */
@Inject
@SingleIn(AppScope::class)
class MangaSyncSynchronizer(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val sourceManager: SourceManager,
    private val destinationResolver: DownloadDestinationResolver,
    private val downloadProvider: DownloadProvider,
    private val remoteWriter: FtpRemoteWriter,
    private val remoteAccess: FtpRemoteAccess,
    private val localSourceFileSystem: LocalSourceFileSystem,
    private val mangaCategorySynchronizer: MangaCategorySynchronizer,
) {
    private val stateLock = Any()
    private val mangaLocks = mutableMapOf<Long, Mutex>()
    private val pendingWrites = mutableMapOf<Long, Long?>()
    private val activeWorkers = mutableMapOf<Long, Any>()
    private val lastContent = mutableMapOf<Long, String>()
    private val currentCache = mutableMapOf<Long, Pair<String, Int>?>()

    /**
     * Rewrites `sync.txt` from the database in the background. Calls for the
     * same manga coalesce: while a write is running only the latest request
     * is kept, so flipping pages does not queue an FTP upload per page.
     * [currentChapterId] is the chapter being read or just marked unread.
     */
    fun enqueueWrite(mangaId: Long, currentChapterId: Long? = null) {
        synchronized(stateLock) {
            pendingWrites[mangaId] = currentChapterId ?: pendingWrites[mangaId]
        }
        startWorker(mangaId)
    }

    /** Creates `sync.txt` next to the metadata files, or imports the existing one. */
    fun enqueueEnsure(mangaId: Long) {
        scope.launch(Dispatchers.IO) {
            try {
                mangaLock(mangaId).withLock {
                    importLocked(mangaId, createIfAbsent = true, createEvenIfDeleted = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "sync.txt ensure failed for manga $mangaId" }
            }
            // category.txt is created/imported together with sync.txt and
            // the metadata files when a manga enters the library.
            mangaCategorySynchronizer.enqueueEnsure(mangaId)
        }
    }

    /**
     * Applies `sync.txt` to the database. When the file is absent and was
     * never seen in this destination, [createIfAbsent] creates it from the
     * database (first run/favorite); when it was seen and is now gone, every
     * chapter becomes unread. Errors (FTP unreachable, folder missing) leave
     * the database untouched.
     */
    suspend fun import(mangaId: Long, createIfAbsent: Boolean) {
        try {
            mangaLock(mangaId).withLock {
                importLocked(mangaId, createIfAbsent, createEvenIfDeleted = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "sync.txt import failed for manga $mangaId" }
        }
        // Updating/entering the manga also applies a hand-edited category.txt.
        mangaCategorySynchronizer.import(mangaId, createIfAbsent)
    }

    private fun startWorker(mangaId: Long) {
        val token = Any()
        synchronized(stateLock) {
            if (activeWorkers.containsKey(mangaId)) return
            activeWorkers[mangaId] = token
        }
        scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val request = synchronized(stateLock) {
                        if (pendingWrites.containsKey(mangaId)) {
                            pendingWrites.remove(mangaId)
                        } else {
                            if (activeWorkers[mangaId] === token) {
                                activeWorkers.remove(mangaId)
                            }
                            return@launch
                        }
                    }
                    try {
                        mangaLock(mangaId).withLock { writeLocked(mangaId, request) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "sync.txt write failed for manga $mangaId" }
                    }
                }
            } finally {
                synchronized(stateLock) {
                    if (activeWorkers[mangaId] === token) activeWorkers.remove(mangaId)
                }
            }
        }
    }

    private suspend fun importLocked(
        mangaId: Long,
        createIfAbsent: Boolean,
        createEvenIfDeleted: Boolean,
    ) {
        val manga = mangaOrNull(mangaId) ?: return
        val source = sourceManager.get(manga.source) ?: return
        if (!isEligible(manga, source)) return
        val destination = resolveDestination(manga, source)

        when (val read = readSyncFile(destination)) {
            is ReadResult.Present -> {
                val chapters = sortedChapters(manga)
                val reconciled = MangaSyncFile.reconcile(
                    MangaSyncFile.parse(read.text),
                    chapters.map { it.toProgress() },
                )
                applyProgress(chapters, reconciled.chapters)
                val canonical = MangaSyncFile.format(
                    manga.title,
                    reconciled.chapters,
                    reconciled.currentChapterName,
                    reconciled.currentPage,
                )
                if (canonical != read.text) writeSyncFile(destination, canonical)
                synchronized(stateLock) {
                    lastContent[mangaId] = canonical
                    currentCache[mangaId] = reconciled.currentChapterName?.let {
                        it to (reconciled.currentPage ?: 1)
                    }
                }
                markSeen(mangaId, destination)
            }
            ReadResult.Absent -> {
                val seenHere = seenDestinationKey(manga) == destination.key
                when {
                    seenHere && !createEvenIfDeleted -> {
                        // The user deleted sync.txt: everything is unread
                        // until the next read/mark regenerates the file.
                        val chapters = sortedChapters(manga)
                        applyProgress(
                            chapters,
                            chapters.map {
                                MangaSyncFile.ChapterProgress(it.name, read = false, lastPageRead = 0)
                            },
                        )
                        synchronized(stateLock) {
                            lastContent.remove(mangaId)
                            currentCache[mangaId] = MangaSyncFile.deriveCurrent(
                                chapters.map {
                                    MangaSyncFile.ChapterProgress(it.name, read = false, lastPageRead = 0)
                                },
                            )
                        }
                    }
                    createIfAbsent || createEvenIfDeleted -> writeLocked(mangaId, null)
                    else -> Unit
                }
            }
            ReadResult.Unknown -> Unit
        }
    }

    private suspend fun writeLocked(mangaId: Long, currentChapterId: Long?) {
        val manga = mangaOrNull(mangaId) ?: return
        val source = sourceManager.get(manga.source) ?: return
        if (!isEligible(manga, source)) return
        val destination = resolveDestination(manga, source)
        val chapters = sortedChapters(manga)
        val progress = chapters.map { it.toProgress() }
        val current = currentForWrite(mangaId, chapters, progress, currentChapterId)
        val text = MangaSyncFile.format(manga.title, progress, current?.first, current?.second)
        if (synchronized(stateLock) { lastContent[mangaId] } == text) return
        writeSyncFile(destination, text)
        synchronized(stateLock) {
            lastContent[mangaId] = text
            currentCache[mangaId] = current
        }
        markSeen(mangaId, destination)
    }

    private fun currentForWrite(
        mangaId: Long,
        chapters: List<Chapter>,
        progress: List<MangaSyncFile.ChapterProgress>,
        currentChapterId: Long?,
    ): Pair<String, Int>? {
        if (currentChapterId != null) {
            val index = chapters.indexOfFirst { it.id == currentChapterId }
            if (index >= 0) {
                val chapter = progress[index]
                if (!chapter.read) {
                    return chapter.name to (chapter.lastPageRead + 1).coerceAtLeast(1)
                }
                // Just finished it: continue at the next unread chapter.
                progress.drop(index + 1).firstOrNull { !it.read }?.let {
                    return it.name to (it.lastPageRead + 1).coerceAtLeast(1)
                }
                return MangaSyncFile.deriveCurrent(progress)
            }
        }
        val cached = synchronized(stateLock) { currentCache[mangaId] }
        if (cached != null) {
            val chapter = progress.firstOrNull { it.name == cached.first && !it.read }
            if (chapter != null) {
                return chapter.name to (chapter.lastPageRead + 1).coerceAtLeast(1)
            }
        }
        return MangaSyncFile.deriveCurrent(progress)
    }

    private suspend fun applyProgress(
        chapters: List<Chapter>,
        progress: List<MangaSyncFile.ChapterProgress>,
    ) {
        val updates = chapters.zip(progress).mapNotNull { (chapter, target) ->
            if (chapter.read == target.read && chapter.lastPageRead == target.lastPageRead) {
                null
            } else {
                ChapterUpdate(chapter.id) {
                    read = target.read
                    lastPageRead = target.lastPageRead
                }
            }
        }
        if (updates.isNotEmpty()) chapterRepository.updateAll(updates)
    }

    private suspend fun sortedChapters(manga: Manga): List<Chapter> {
        val chapters = chapterRepository.getChapterByMangaId(manga.id, applyScanlatorFilter = false)
        val comparator = runCatching { getChapterSort(manga, sortDescending = false) }.getOrNull()
        return if (comparator != null) {
            chapters.sortedWith(comparator)
        } else {
            chapters.sortedByDescending { it.sourceOrder }
        }
    }

    private fun Chapter.toProgress() =
        MangaSyncFile.ChapterProgress(name, read, lastPageRead)

    private fun isEligible(manga: Manga, source: Source): Boolean =
        manga.favorite || source.id == LocalSource.ID

    private fun resolveDestination(manga: Manga, source: Source): SyncDestination {
        if (source.id == LocalSource.ID) return SyncDestination.LocalSourceDir(manga.url)
        // An FTP manga keeps sync.txt in its own folder unless the user
        // explicitly picked another destination, mirroring cover.jpg.
        if (manga.url.startsWith("ftp://", ignoreCase = true) &&
            destinationResolver.overrideValue(manga) == null &&
            destinationResolver.globalPath.isBlank()
        ) {
            return SyncDestination.Ftp(manga.url)
        }
        return when (val resolved = destinationResolver.resolve(manga, source)) {
            is DownloadDestinationResolver.Destination.Ftp ->
                SyncDestination.Ftp(resolved.mangaDirectoryUrl)
            is DownloadDestinationResolver.Destination.Local ->
                SyncDestination.LocalDir(resolved.mangaDirectory)
            DownloadDestinationResolver.Destination.Default ->
                SyncDestination.DefaultDownloads(manga.title, source)
        }
    }

    private suspend fun readSyncFile(destination: SyncDestination): ReadResult =
        withContext(Dispatchers.IO) {
            when (destination) {
                is SyncDestination.Ftp -> {
                    val fileUrl = FtpUrlParser.parse(destination.directoryUrl)
                        .childUrl(MangaSyncFile.FILE_NAME)
                    val size = remoteWriter.fileSize(fileUrl)
                    when {
                        size == null -> {
                            // 550 can also mean the folder is gone; only a
                            // listable folder without sync.txt proves deletion.
                            val entries = remoteAccess.listDirectory(destination.directoryUrl)
                            if (entries.any { it.name == MangaSyncFile.FILE_NAME && !it.isDirectory }) {
                                ReadResult.Present(
                                    remoteAccess.readSmallFile(fileUrl, MAX_SYNC_BYTES)
                                        .toString(Charsets.UTF_8),
                                )
                            } else {
                                ReadResult.Absent
                            }
                        }
                        size > MAX_SYNC_BYTES ->
                            throw IOException("sync.txt exceeds the size limit")
                        size == 0L -> ReadResult.Present("")
                        else -> ReadResult.Present(
                            remoteAccess.readSmallFile(fileUrl, MAX_SYNC_BYTES)
                                .toString(Charsets.UTF_8),
                        )
                    }
                }
                is SyncDestination.LocalDir -> {
                    val directory = destination.directory
                    if (!directory.isDirectory) {
                        ReadResult.Unknown
                    } else {
                        val file = File(directory, MangaSyncFile.FILE_NAME)
                        when {
                            !file.isFile -> ReadResult.Absent
                            file.length() > MAX_SYNC_BYTES ->
                                throw IOException("sync.txt exceeds the size limit")
                            else -> ReadResult.Present(file.readText(Charsets.UTF_8))
                        }
                    }
                }
                is SyncDestination.DefaultDownloads -> {
                    val mangaDir = downloadProvider.findMangaDir(
                        destination.mangaTitle,
                        destination.source,
                    ) ?: return@withContext ReadResult.Unknown
                    readUniFile(mangaDir)
                }
                is SyncDestination.LocalSourceDir -> {
                    val mangaDir = localSourceFileSystem.getMangaDirectory(destination.name)
                        ?: return@withContext ReadResult.Unknown
                    readUniFile(mangaDir)
                }
            }
        }

    private fun readUniFile(mangaDir: UniFile): ReadResult {
        val file = mangaDir.findFile(MangaSyncFile.FILE_NAME) ?: return ReadResult.Absent
        if (!file.exists()) return ReadResult.Absent
        if (file.length() > MAX_SYNC_BYTES) throw IOException("sync.txt exceeds the size limit")
        val text = file.openInputStream().use { readLimited(it) }
            ?: throw IOException("sync.txt exceeds the size limit")
        return ReadResult.Present(text)
    }

    private fun readLimited(input: InputStream): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_SYNC_BYTES) return null
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private suspend fun writeSyncFile(destination: SyncDestination, text: String) =
        withContext(Dispatchers.IO) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            when (destination) {
                is SyncDestination.Ftp -> {
                    val fileUrl = FtpUrlParser.parse(destination.directoryUrl)
                        .childUrl(MangaSyncFile.FILE_NAME)
                    ByteArrayInputStream(bytes).use {
                        remoteWriter.uploadFile(fileUrl, it, overwrite = true)
                    }
                }
                is SyncDestination.LocalDir -> writeLocalFile(destination.directory, bytes)
                is SyncDestination.DefaultDownloads -> {
                    val mangaDir = downloadProvider.getMangaDir(
                        destination.mangaTitle,
                        destination.source,
                    ).getOrThrow()
                    writeUniFile(mangaDir, bytes)
                }
                is SyncDestination.LocalSourceDir -> {
                    val mangaDir = localSourceFileSystem.getMangaDirectory(destination.name)
                        ?: throw IOException("Local manga folder is missing")
                    writeUniFile(mangaDir, bytes)
                }
            }
        }

    /** Atomic local write: temporary file in the same folder, then rename over. */
    private fun writeLocalFile(directory: File, bytes: ByteArray) {
        if (!directory.isDirectory) {
            directory.mkdirs()
            if (!directory.isDirectory) {
                throw IOException("Could not create destination manga directory")
            }
        }
        val target = File(directory, MangaSyncFile.FILE_NAME)
        val temporary = File(directory, "${MangaSyncFile.FILE_NAME}.${UUID.randomUUID()}.tmp")
        try {
            temporary.writeBytes(bytes)
            if (!temporary.renameTo(target)) {
                // Some filesystems refuse to rename over an existing file.
                target.delete()
                if (!temporary.renameTo(target)) {
                    throw IOException("Could not finalize sync.txt")
                }
            }
        } finally {
            temporary.delete()
        }
    }

    private fun writeUniFile(mangaDir: UniFile, bytes: ByteArray) {
        val temporaryName = "${MangaSyncFile.FILE_NAME}.${UUID.randomUUID()}.tmp"
        val temporary = mangaDir.createFile(temporaryName)
            ?: throw IOException("Could not create sync.txt")
        try {
            temporary.openOutputStream().use { it.write(bytes) }
            mangaDir.findFile(MangaSyncFile.FILE_NAME)?.delete()
            if (!temporary.renameTo(MangaSyncFile.FILE_NAME)) {
                throw IOException("Could not finalize sync.txt")
            }
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    private suspend fun mangaOrNull(mangaId: Long): Manga? =
        runCatching { mangaRepository.getMangaById(mangaId) }.getOrNull()

    private fun seenDestinationKey(manga: Manga): String? =
        (manga.memo[SEEN_KEY] as? JsonPrimitive)
            ?.takeIf { it.isString }?.contentOrNull?.takeIf(String::isNotBlank)

    /** Records that sync.txt exists in [destination], so its later absence means deletion. */
    private suspend fun markSeen(mangaId: Long, destination: SyncDestination) {
        try {
            // Re-fetch so a concurrent memo write (cover, override) is kept.
            val manga = mangaOrNull(mangaId) ?: return
            if (seenDestinationKey(manga) == destination.key) return
            val memo = buildJsonObject {
                manga.memo.forEach { (key, value) -> if (key != SEEN_KEY) put(key, value) }
                put(SEEN_KEY, JsonPrimitive(destination.key))
            }
            mangaRepository.updateRemote(manga.remoteUpdateWithMemo(memo))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not record sync.txt destination for manga $mangaId" }
        }
    }

    private fun Manga.remoteUpdateWithMemo(memo: JsonObject) = MangaRemoteUpdate(
        id = id,
        title = null,
        author = null,
        artist = null,
        description = null,
        genre = null,
        status = status,
        thumbnailUrl = null,
        altTitles = altTitles,
        banner = banner,
        language = language,
        originalLanguage = originalLanguage,
        contentRating = contentRating,
        rating = rating,
        preferredReadingMode = preferredReadingMode,
        externalLinks = externalLinks,
        extraInfo = extraInfo,
        trackers = trackers,
        stats = stats,
        updateStrategy = updateStrategy,
        memo = memo,
        initialized = initialized,
        coverLastModified = null,
    )

    private fun mangaLock(mangaId: Long): Mutex =
        synchronized(stateLock) { mangaLocks.getOrPut(mangaId) { Mutex() } }

    private sealed interface ReadResult {
        data class Present(val text: String) : ReadResult

        /** The folder exists and sync.txt is not in it. */
        data object Absent : ReadResult

        /** The folder itself could not be confirmed; never treated as deletion. */
        data object Unknown : ReadResult
    }

    private sealed interface SyncDestination {
        /** Identity recorded in the memo; a different destination is a different file. */
        val key: String

        data class Ftp(val directoryUrl: String) : SyncDestination {
            override val key: String get() = "ftp:$directoryUrl"
        }

        data class LocalDir(val directory: File) : SyncDestination {
            override val key: String get() = "local:${directory.absolutePath}"
        }

        data class DefaultDownloads(val mangaTitle: String, val source: Source) : SyncDestination {
            override val key: String get() = "default:${source.id}:$mangaTitle"
        }

        data class LocalSourceDir(val name: String) : SyncDestination {
            override val key: String get() = "localsource:$name"
        }
    }

    companion object {
        const val SEEN_KEY = "mihon_local_sync_file_destination"
        private const val MAX_SYNC_BYTES = 4L * 1024 * 1024
    }
}
