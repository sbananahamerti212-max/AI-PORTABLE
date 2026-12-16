package eu.kanade.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.model.copyFromSChapter
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.custom.DownloadDestinationResolver
import eu.kanade.tachiyomi.data.download.DownloadDeleteGuard
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.remoteftp.FtpDownloadDestination
import eu.kanade.tachiyomi.data.remoteftp.FtpRemoteAccess
import eu.kanade.tachiyomi.data.remotestorage.RemoteArchiveSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import tachiyomi.data.chapter.ChapterSanitizer
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterRemoteUpdate
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.isLocal
import java.io.File
import java.lang.Long.max
import java.util.TreeSet
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

@Inject
class SyncChaptersWithSource(
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val chapterRepository: ChapterRepository,
    private val shouldUpdateDbChapter: ShouldUpdateDbChapter,
    private val updateManga: UpdateManga,
    private val getExcludedScanlators: GetExcludedScanlators,
    private val libraryPreferences: LibraryPreferences,
    private val ftpDownloadDestination: FtpDownloadDestination,
    private val ftpRemoteAccess: FtpRemoteAccess,
    private val destinationResolver: DownloadDestinationResolver,
) {

    /**
     * Method to synchronize db chapters with source ones
     *
     * @param rawSourceChapters the chapters from the source.
     * @param manga the manga the chapters belong to.
     * @param source the source the manga belongs to.
     * @return Newly added chapters
     */
    suspend fun await(
        rawSourceChapters: List<SChapter>,
        manga: Manga,
        source: Source,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<Instant>? = null,
    ): List<Chapter> {
        // Local folders and FTP/SMB folders are file-backed: their index is exactly the files
        // that exist, with the exact file name. A successful empty listing therefore clears the
        // index below; a failed listing throws before this sync is reached. Extension sources
        // returning no chapters is an error instead, so their index is never wiped by it.
        val isFileBackedSource = source.isLocal() || source is RemoteArchiveSource
        if (rawSourceChapters.isEmpty() && !isFileBackedSource) {
            throw NoChaptersException()
        }
        val dbChapters = chapterRepository.getChapterByMangaId(manga.id)

        val timeZone = TimeZone.currentSystemDefault()
        val now = Clock.System.now().toLocalDateTime(timeZone)
        val nowInstant = now.toInstant(timeZone)

        val sourceChapters = rawSourceChapters
            .distinctBy { it.url }
            .mapIndexed { i, sChapter ->
                Chapter.create()
                    .copyFromSChapter(sChapter)
                    .copy(
                        name = if (isFileBackedSource) {
                            sChapter.name
                        } else {
                            with(ChapterSanitizer) { sChapter.name.sanitize(manga.title) }
                        },
                    )
                    .copy(
                        mangaId = manga.id,
                        sourceOrder = i.toLong(),
                        language = sChapter.language?.ifEmpty { null }?.lowercase() ?: manga.language,
                    )
            }

        val dbChaptersByUrl = dbChapters.associateBy { it.url }

        val newChapters = mutableListOf<Chapter>()
        val updatedChapters = mutableListOf<ChapterRemoteUpdate>()
        val sourceUrls = mutableSetOf<String>()

        // Used to not set upload date of older chapters
        // to a higher value than newer chapters
        var maxSeenUploadDate: Instant? = null

        // Update metadata from source if necessary.
        val preparedChapters = if (source is HttpSource) {
            val sManga = manga.toSManga()
            sourceChapters.map { chapter ->
                val sChapter = chapter.toSChapter()
                @Suppress("DEPRECATION")
                source.prepareNewChapter(sChapter, sManga)
                chapter.copyFromSChapter(sChapter)
            }
        } else {
            sourceChapters
        }

        // Recognize chapter numbers, from the whole list since names alone don't always tell.
        val recognizedChapters = preparedChapters
            .zip(ChapterRecognition.parseChapterNumbers(manga.title, preparedChapters)) { chapter, numbering ->
                // Only "nan" is recognized; a null number or volume stays unnumbered
                chapter.copy(
                    volume = chapter.volume?.let { numbering.volume },
                    number = chapter.number?.let { numbering.chapter },
                )
            }

        val onlineUrls = recognizedChapters.mapTo(mutableSetOf()) { it.url }

        // Hybrid index for extension manga: a downloaded chapter is an offline index mounted
        // from storage (local downloads folder or the FTP download destination) and has
        // priority over the online index. A chapter that is not downloaded stays an online
        // index. The two are only the same index while the stored file carries one of the
        // exact names this chapter downloads to; nothing is matched by similarity.
        var localListingKnown = true
        val localDownloadNames: Set<String> = if (isFileBackedSource) {
            emptySet()
        } else {
            try {
                val mangaDir = downloadProvider.findMangaDir(manga.title, source)
                if (mangaDir == null) {
                    emptySet()
                } else {
                    val files = mangaDir.listFiles()
                    if (files == null) {
                        localListingKnown = false
                        emptySet()
                    } else {
                        files.mapNotNull { it.name }.toSet()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                localListingKnown = false
                emptySet()
            }
        }

        fun Chapter.hasLocalDownloadFile(): Boolean =
            downloadProvider.getValidChapterDirNames(name, scanlator, url)
                .any { it in localDownloadNames }

        val cachedDownloadedIds = if (isFileBackedSource) {
            emptySet()
        } else {
            downloadManager.getDownloadedChapterIds(dbChapters, manga)
        }
        val downloadedChapterIds: MutableSet<Long> = if (isFileBackedSource) {
            mutableSetOf()
        } else {
            dbChapters.filter { chapter ->
                chapter.id in cachedDownloadedIds ||
                    chapter.hasLocalDownloadFile() ||
                    ftpDownloadDestination.isRemoteDownloaded(chapter.memo) ||
                    DownloadDestinationResolver.isLocalDownloaded(chapter.memo)
            }.mapTo(mutableSetOf()) { it.id }
        }
        // Chapters whose offline file was found by the destination scan below,
        // even though their in-memory memo does not carry the marker yet.
        val scannedDownloadedIds = mutableSetOf<Long>()

        // Hybrid index, refined: scan the manga's download folder (per-manga
        // override, global library path, or the configured FTP destination) and
        // mount every chapter file found there as an offline index, complementing
        // the online index. A file whose name is exactly a name an online chapter
        // downloads to is that same index (marked downloaded, never duplicated);
        // a different name is a second, offline-only index. An online index is
        // never deleted for lack of an offline file: pointing the manga at a new
        // empty or metadata-only folder deletes nothing, and online chapters that
        // are not downloaded stay mounted, readable and downloadable. A failed
        // listing is "unknown" and creates, marks and deletes nothing.
        if (!isFileBackedSource) {
            val offlineFiles = scanOfflineChapterFiles(manga, source)
            if (offlineFiles != null) {
                val dbChapterByDownloadName = mutableMapOf<String, Chapter>()
                dbChapters
                    .filterNot { it.isOfflineIndex() }
                    .forEach { chapter ->
                        downloadProvider.getValidChapterDirNames(
                            chapter.name,
                            chapter.scanlator,
                            chapter.url,
                        ).forEach { name ->
                            if (name !in dbChapterByDownloadName) {
                                dbChapterByDownloadName[name] = chapter
                            }
                        }
                    }
                val onlineDownloadNames = recognizedChapters.flatMapTo(mutableSetOf()) { chapter ->
                    downloadProvider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                }
                val offlineRowsToAdd = mutableListOf<Chapter>()
                offlineFiles.forEach { file ->
                    when {
                        // Already mounted as an offline index.
                        file.url in dbChaptersByUrl -> Unit
                        else -> {
                            val matched = dbChapterByDownloadName[file.fileName]
                                ?: dbChapterByDownloadName[file.baseName]
                            when {
                                matched != null -> {
                                    markChapterDownloaded(matched, file)
                                    downloadedChapterIds += matched.id
                                    scannedDownloadedIds += matched.id
                                }
                                // Same index as an online chapter not inserted yet;
                                // it is marked on the next sync, never duplicated.
                                file.fileName in onlineDownloadNames ||
                                    file.baseName in onlineDownloadNames -> Unit
                                else -> offlineRowsToAdd += Chapter.create().copy(
                                    mangaId = manga.id,
                                    url = file.url,
                                    name = file.baseName,
                                    dateUpload = file.modifiedMillis
                                        ?.let(Instant::fromEpochMilliseconds)
                                        ?: nowInstant,
                                    sourceOrder = recognizedChapters.size.toLong() +
                                        offlineRowsToAdd.size,
                                    memo = file.memo(),
                                )
                            }
                        }
                    }
                }
                if (offlineRowsToAdd.isNotEmpty()) {
                    val numbering = ChapterRecognition.parseChapterNumbers(manga.title, offlineRowsToAdd)
                    offlineRowsToAdd.forEachIndexed { index, chapter ->
                        newChapters += chapter.copy(
                            volume = numbering[index].volume ?: Chapter.NAN,
                            number = numbering[index].chapter ?: Chapter.NAN,
                        )
                    }
                }
            }
        }

        // Verify FTP download markers against one listing per destination folder, but only
        // when the user asked for a refresh or a marked chapter vanished from the online
        // index (where keeping vs removing the offline index depends on it). A failed
        // listing is "unknown" and never deletes or unmarks anything.
        val ftpMarkerParents = if (isFileBackedSource) {
            emptyList()
        } else {
            dbChapters
                .filter { manualFetch || it.url !in onlineUrls }
                .mapNotNull { ftpDownloadDestination.markedChapterUrl(it.memo) }
                .map { it.substringBeforeLast('/') }
                .distinct()
        }
        val ftpDownloadListings: Map<String, Set<String>?> = ftpMarkerParents.associateWith { parent ->
            try {
                withContext(Dispatchers.IO) { ftpRemoteAccess.listDirectory(parent) }
                    .filterNot { it.isDirectory }
                    .mapTo(mutableSetOf()) { it.url }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

        /**
         * True when this chapter's offline file is present, or cannot be proven absent.
         * [verifyCacheOnly] resolves a download-cache claim that the folder listing does
         * not confirm by looking the chapter up on disk directly.
         */
        suspend fun Chapter.hasOfflineFile(verifyCacheOnly: Boolean): Boolean {
            if (id in scannedDownloadedIds) return true
            if (hasLocalDownloadFile()) return true
            // Chapter downloaded to a per-manga override/global local folder:
            // the marked file itself proves presence or absence.
            DownloadDestinationResolver.markedLocalChapterFile(memo)?.let { return it.exists() }
            val marker = ftpDownloadDestination.markedChapterUrl(memo)
            if (marker != null) {
                val listing = ftpDownloadListings[marker.substringBeforeLast('/')]
                // No listing fetched (or it failed): trust the marker. A listing that does
                // not contain the file proves the FTP copy is gone.
                return listing == null || marker in listing
            }
            if (id !in cachedDownloadedIds) {
                // Not claimed downloaded anywhere; only a failed folder listing could hide
                // a manually placed file, so check the disk before deleting the index.
                return verifyCacheOnly && !localListingKnown &&
                    downloadManager.isChapterDownloadedOnDisk(name, scanlator, url, manga.title, source)
            }
            if (!localListingKnown) return true
            return verifyCacheOnly &&
                downloadManager.isChapterDownloadedOnDisk(name, scanlator, url, manga.title, source)
        }

        for (chapter in recognizedChapters) {
            if (!sourceUrls.add(chapter.url)) continue

            val dbChapter = dbChaptersByUrl[chapter.url]
            if (dbChapter?.isExcludedFromIndex() == true) continue

            if (dbChapter == null) {
                val toAddChapter = if (chapter.dateUpload == null) {
                    chapter.copy(dateUpload = maxSeenUploadDate ?: nowInstant)
                } else {
                    maxSeenUploadDate = listOfNotNull(maxSeenUploadDate, chapter.dateUpload).maxOrNull()
                    chapter
                }
                newChapters.add(toAddChapter)
            } else {
                // Memo is compared against the stored one so our own markers (FTP download,
                // legacy availability) do not count as an online change every sync.
                val onlineChanged = shouldUpdateDbChapter.await(
                    dbChapter,
                    chapter.copy(memo = dbChapter.memo),
                )
                val isOfflineIndex = !isFileBackedSource &&
                    dbChapter.id in downloadedChapterIds &&
                    dbChapter.hasOfflineFile(verifyCacheOnly = onlineChanged)
                if (isOfflineIndex) {
                    // The offline index has priority: an online rename, reorder or metadata
                    // change must not rewrite it, and the downloaded file is never renamed
                    // to follow the online name. Only a legacy "unavailable" marker is
                    // cleared, since a downloaded chapter is available by definition.
                    if (dbChapter.isRemoteUnavailable()) {
                        updatedChapters.add(
                            dbChapter.toRemoteUpdate(memo = dbChapter.memo.withoutAvailability()),
                        )
                    }
                } else {
                    val wasSourceUnavailable = isFileBackedSource && dbChapter.isRemoteUnavailable()
                    // Reaching here as a formerly downloaded chapter means its FTP file was
                    // verified absent above: it becomes a plain online index again.
                    val ftpDownloadGone = !isFileBackedSource &&
                        dbChapter.id in downloadedChapterIds &&
                        ftpDownloadDestination.isRemoteDownloaded(dbChapter.memo)
                    if (wasSourceUnavailable || ftpDownloadGone || onlineChanged ||
                        shouldUpdateDbChapter.await(dbChapter, chapter)
                    ) {
                        updatedChapters.add(
                            ChapterRemoteUpdate(
                                id = dbChapter.id,
                                name = chapter.name,
                                volume = chapter.volume,
                                number = chapter.number,
                                scanlators = chapter.scanlators,
                                language = chapter.language,
                                contentAccess = chapter.contentAccess,
                                note = chapter.note,
                                thumbnail = chapter.thumbnail,
                                stats = chapter.stats,
                                hasMusic = chapter.hasMusic,
                                sourceOrder = chapter.sourceOrder,
                                dateUpload = chapter.dateUpload,
                                memo = buildJsonObject {
                                    chapter.memo.forEach { (key, value) ->
                                        if (!key.startsWith(LOCAL_MEMO_PREFIX)) put(key, value)
                                    }
                                    dbChapter.memo.forEach { (key, value) ->
                                        val drop = key == CHAPTER_AVAILABILITY_KEY ||
                                            (ftpDownloadGone &&
                                                key == FtpDownloadDestination.REMOTE_CHAPTER_URL_KEY)
                                        if (key.startsWith(LOCAL_MEMO_PREFIX) && !drop) put(key, value)
                                    }
                                },
                            ),
                        )
                    }
                }
            }
        }

        // File-backed sources keep no ghost index: a chapter whose file is gone is removed,
        // never kept as "unavailable". Extension sources remove chapters that vanished
        // online only when they are not downloaded; a downloaded chapter that vanished
        // online stays as an offline index for as long as its file exists, and a chapter
        // whose file was deleted while it is still online was already turned back into an
        // online index above.
        val missingChapters = dbChapters.filter { it.url !in sourceUrls }
        val removedChapters = if (isFileBackedSource) {
            missingChapters
        } else {
            missingChapters.filter { chapter -> !chapter.hasOfflineFile(verifyCacheOnly = true) }
        }

        // The source no longer lists these, so their queued downloads could only fail
        removedChapters.mapNotNull { downloadManager.getQueuedDownloadOrNull(it.id) }
            .takeIf { it.isNotEmpty() }
            ?.let { downloadManager.cancelQueuedDownloads(it) }

        // Return if there's nothing to add, delete, or update to avoid unnecessary db transactions.
        if (newChapters.isEmpty() && removedChapters.isEmpty() && updatedChapters.isEmpty()) {
            val isNextUpdateBeforeWindow = fetchWindow != null &&
                manga.nextUpdate.let { it == null || it < fetchWindow.start }
            if (manualFetch || manga.fetchInterval == 0 || isNextUpdateBeforeWindow) {
                updateManga.awaitUpdateFetchInterval(
                    manga,
                    timeZone,
                    now,
                    fetchWindow,
                )
            }
            return emptyList()
        }

        val changedOrDuplicateReadUrls = mutableSetOf<String>()

        val deletedChapterNumbers = TreeSet<Double>()
        val deletedReadChapterNumbers = TreeSet<Double>()
        val deletedBookmarkedChapterNumbers = TreeSet<Double>()

        val readChapterNumbers = dbChapters
            .asSequence()
            .filter { it.read && it.isRecognizedNumber }
            .map { it.chapterNumber }
            .toSet()

        removedChapters.forEach { chapter ->
            if (chapter.read) deletedReadChapterNumbers.add(chapter.chapterNumber)
            if (chapter.bookmark) deletedBookmarkedChapterNumbers.add(chapter.chapterNumber)
            deletedChapterNumbers.add(chapter.chapterNumber)
        }

        val deletedChapterNumberDateFetchMap = removedChapters.sortedByDescending { it.dateFetch }
            .associate { it.chapterNumber to it.dateFetch }

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead.get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_NEW)

        // Date fetch is set in such a way that the upper ones will have bigger value than the lower ones
        // Sources MUST return the chapters from most to less recent, which is common.
        var itemCount = newChapters.size
        val toAdd = newChapters.map { toAddItem ->
            var chapter = toAddItem.copy(dateFetch = nowInstant + (itemCount--).milliseconds)

            if (chapter.chapterNumber in readChapterNumbers && markDuplicateAsRead) {
                changedOrDuplicateReadUrls.add(chapter.url)
                chapter = chapter.copy(read = true)
            }

            if (!chapter.isRecognizedNumber || chapter.chapterNumber !in deletedChapterNumbers) return@map chapter

            chapter = chapter.copy(
                read = chapter.chapterNumber in deletedReadChapterNumbers,
                bookmark = chapter.chapterNumber in deletedBookmarkedChapterNumbers,
            )

            // Try to to use the fetch date of the original entry to not pollute 'Updates' tab
            deletedChapterNumberDateFetchMap[chapter.chapterNumber]?.let {
                chapter = chapter.copy(dateFetch = it)
            }

            changedOrDuplicateReadUrls.add(chapter.url)

            chapter
        }

        val added = chapterRepository.updateFromRemote(
            removedIds = removedChapters.map { it.id },
            added = toAdd,
            updated = updatedChapters,
        )

        val excludedScanlators = getExcludedScanlators.await(manga.id).toHashSet()
        fun Chapter.isExcluded() = scanlators.isNotEmpty() && scanlators.all { it in excludedScanlators }

        // A first fetch lists the back catalogue, and chapters coming back under a deleted number were out already
        val foundRelease = dbChapters.isNotEmpty() &&
            toAdd.any { chapter ->
                !chapter.isExcluded() &&
                    !(chapter.isRecognizedNumber && chapter.chapterNumber in deletedChapterNumbers)
            }

        // Set this manga as updated since chapters were changed
        // Note that last_update actually represents last time the chapter list changed at all
        updateManga.awaitUpdateFetchIntervalAndLastUpdate(manga, timeZone, now, fetchWindow, foundRelease)

        return added.filterNot { it.url in changedOrDuplicateReadUrls || it.isExcluded() }
    }

    private fun Chapter.isRemoteUnavailable(): Boolean =
        memo[CHAPTER_AVAILABILITY_KEY]?.jsonPrimitive?.content == "unavailable"

    private fun Chapter.isExcludedFromIndex(): Boolean =
        memo[EXCLUDED_FROM_INDEX_KEY]?.jsonPrimitive?.content == "true"

    private fun JsonObject.withoutAvailability(): JsonObject = buildJsonObject {
        forEach { (key, value) -> if (key != CHAPTER_AVAILABILITY_KEY) put(key, value) }
    }

    private fun Chapter.toRemoteUpdate(memo: JsonObject): ChapterRemoteUpdate = ChapterRemoteUpdate(
        id = id,
        name = name,
        volume = volume,
        number = number,
        scanlators = scanlators,
        language = language,
        contentAccess = contentAccess,
        note = note,
        thumbnail = thumbnail,
        stats = stats,
        hasMusic = hasMusic,
        sourceOrder = sourceOrder,
        dateUpload = dateUpload,
        memo = memo,
    )

    private fun Chapter.isOfflineIndex(): Boolean =
        memo[OFFLINE_INDEX_KEY]?.jsonPrimitive?.content == "true"

    /** A chapter file found in the manga's download folder. */
    private data class OfflineChapterFile(
        val fileName: String,
        val baseName: String,
        val url: String,
        val localFile: File?,
        val ftpUrl: String?,
        val modifiedMillis: Long?,
    ) {
        fun memo(): JsonObject {
            val base = buildJsonObject { put("mihon_local_offline_index", true) }
            return when {
                localFile != null ->
                    DownloadDestinationResolver.memoWithLocalChapterFile(base, localFile)
                ftpUrl != null -> buildJsonObject {
                    base.forEach { (key, value) -> put(key, value) }
                    put(FtpDownloadDestination.REMOTE_CHAPTER_URL_KEY, ftpUrl)
                }
                else -> base
            }
        }
    }

    /**
     * Chapter files in the manga's download folder, or null when the folder
     * cannot be listed (unknown: nothing may be created, marked or deleted).
     * The standard local downloads folder is not scanned for unknown files;
     * chapters there are already matched by name above.
     */
    private suspend fun scanOfflineChapterFiles(manga: Manga, source: Source): List<OfflineChapterFile>? {
        return try {
            when (val destination = destinationResolver.resolve(manga, source)) {
                is DownloadDestinationResolver.Destination.Ftp ->
                    listFtpChapterFiles(destination.mangaDirectoryUrl)
                is DownloadDestinationResolver.Destination.Local -> {
                    val directory = destination.mangaDirectory
                    when {
                        !directory.exists() -> emptyList()
                        !directory.isDirectory -> null
                        else -> directory.listFiles()?.mapNotNull { file ->
                            offlineChapterFile(
                                fileName = file.name,
                                isDirectory = file.isDirectory,
                                localFile = file,
                                ftpUrl = null,
                                modifiedMillis = file.lastModified().takeIf { it > 0L },
                            )
                        }
                    }
                }
                DownloadDestinationResolver.Destination.Default -> {
                    val directoryUrl = if (ftpDownloadDestination.isConfigured) {
                        ftpDownloadDestination.mangaDirectoryUrl(manga, source)
                    } else {
                        null
                    }
                    directoryUrl?.let { listFtpChapterFiles(it) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun listFtpChapterFiles(directoryUrl: String): List<OfflineChapterFile> =
        withContext(Dispatchers.IO) { ftpRemoteAccess.listDirectory(directoryUrl) }
            .mapNotNull { entry ->
                offlineChapterFile(
                    fileName = entry.name,
                    isDirectory = entry.isDirectory,
                    localFile = null,
                    ftpUrl = entry.url,
                    modifiedMillis = entry.modifiedMillis,
                )
            }

    private fun offlineChapterFile(
        fileName: String,
        isDirectory: Boolean,
        localFile: File?,
        ftpUrl: String?,
        modifiedMillis: Long?,
    ): OfflineChapterFile? {
        if (fileName.startsWith(".") || fileName.endsWith("_tmp")) return null
        if (!DownloadDeleteGuard.isValidEntryName(fileName)) return null
        if (DownloadDeleteGuard.isMangaMetadataName(fileName)) return null
        val isCbz = !isDirectory && fileName.endsWith(".cbz", ignoreCase = true)
        // A chapter is a CBZ file, or (locally) a folder of pages. Metadata and
        // cover files never become chapter indices.
        if (!isCbz && !(isDirectory && localFile != null)) return null
        val baseName = if (isCbz) fileName.dropLast(4) else fileName
        if (baseName.isBlank() ||
            baseName.equals("cover", ignoreCase = true) ||
            baseName.equals("capa", ignoreCase = true)
        ) {
            return null
        }
        // Fail closed: a directory is only mounted as a chapter when it is a
        // flat folder of page images. A manga/collection folder (subfolders,
        // CBZ files, cover or sinopse/others of another manga inside) or an
        // unlistable/empty folder is never mounted, so it can never gain a
        // deletion marker. When in doubt, do not mark.
        if (isDirectory && localFile != null &&
            !DownloadDeleteGuard.looksLikeChapterDirectory(localFile, requirePages = true)
        ) {
            return null
        }
        return OfflineChapterFile(
            fileName = fileName,
            baseName = baseName,
            url = localFile?.absolutePath ?: ftpUrl ?: return null,
            localFile = localFile,
            ftpUrl = ftpUrl,
            modifiedMillis = modifiedMillis,
        )
    }

    /** Marks [chapter] as downloaded from [file] when its marker is missing or stale. */
    private suspend fun markChapterDownloaded(chapter: Chapter, file: OfflineChapterFile) {
        val memo = when {
            file.localFile != null -> {
                if (DownloadDestinationResolver.markedLocalChapterFile(chapter.memo) == file.localFile) {
                    return
                }
                DownloadDestinationResolver.memoWithLocalChapterFile(chapter.memo, file.localFile)
            }
            file.ftpUrl != null -> {
                if (ftpDownloadDestination.markedChapterUrl(chapter.memo) == file.ftpUrl) return
                ftpDownloadDestination.memoWithRemoteChapterUrl(chapter.memo, file.ftpUrl)
            }
            else -> return
        }
        chapterRepository.update(ChapterUpdate(chapter.id) { this.memo = memo })
    }

    private companion object {
        const val CHAPTER_AVAILABILITY_KEY = "mihon_local_chapter_availability"
        const val OFFLINE_INDEX_KEY = "mihon_local_offline_index"
        const val EXCLUDED_FROM_INDEX_KEY = "mihon_local_excluded_from_index"
        const val LOCAL_MEMO_PREFIX = "mihon_local_"
    }
}
