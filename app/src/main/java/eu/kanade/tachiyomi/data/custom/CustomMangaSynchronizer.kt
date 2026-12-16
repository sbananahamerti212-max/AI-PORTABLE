package eu.kanade.tachiyomi.data.custom

import android.content.Context
import android.os.Build
import android.os.Environment
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadDeleteGuard
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.remoteftp.FtpDownloadDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mihon.core.archive.archiveReader
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterRemoteUpdate
import tachiyomi.domain.chapter.model.ChapterStats
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.ContentAccess
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.source.local.LocalSource
import java.io.File
import java.security.MessageDigest
import kotlin.time.Clock
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
class CustomMangaSynchronizer(
    private val context: Context,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val coverCache: CoverCache,
    private val updateManga: UpdateManga,
    private val customMangaRepository: CustomMangaRepository,
    private val downloadProvider: DownloadProvider,
) {

    suspend fun createAndSync(title: String, description: String, path: String): SyncResult =
        withContext(Dispatchers.IO) {
            require(title.isNotBlank()) { "Enter a manga name." }
            val directory = validateDirectory(path)
            val existing = mangaRepository.getMangaByUrlAndSourceId(path, LocalSource.ID)
            val manga = existing ?: mangaRepository.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = LocalSource.ID,
                        url = path,
                        title = title,
                        description = description.ifBlank { null },
                        favoriteAt = Clock.System.now(),
                        initialized = true,
                    ),
                ),
            ).single()

            sync(manga, directory)
        }

    suspend fun sync(manga: Manga): SyncResult = withContext(Dispatchers.IO) {
        require(manga.source == LocalSource.ID && File(manga.url).isAbsolute) {
            "This entry is not a manually registered local folder."
        }
        val directory = validateDirectory(manga.url)
        sync(manga, directory)
    }

    suspend fun updateLocalManga(manga: Manga, title: String, description: String, path: String): SyncResult =
        withContext(Dispatchers.IO) {
            require(manga.source == LocalSource.ID && File(manga.url).isAbsolute) {
                "This entry is not a manually registered local folder."
            }
            require(title.isNotBlank()) { "Enter a manga name." }
            val directory = validateDirectory(path)
            val duplicate = mangaRepository.getMangaByUrlAndSourceId(path, LocalSource.ID)
            require(duplicate == null || duplicate.id == manga.id) { "A manga is already registered for this folder." }

            val oldPrefix = manga.url.trimEnd(File.separatorChar) + File.separator
            val chapterUrlUpdates = chapterRepository.getChapterByMangaId(manga.id, applyScanlatorFilter = false)
                .mapNotNull { chapter ->
                    val relativePath =
                        chapter.url.removePrefix(oldPrefix).takeIf { it != chapter.url } ?: return@mapNotNull null
                    val newUrl = File(path, relativePath).absolutePath
                    val conflict = chapterRepository.getChapterByUrlAndMangaId(newUrl, manga.id)
                    require(conflict == null || conflict.id == chapter.id) {
                        "Changing this folder would create a duplicate chapter path."
                    }
                    chapter.id to newUrl
                }

            customMangaRepository.updateLocalManga(
                mangaId = manga.id,
                url = path,
                title = title,
                description = description.ifBlank { null },
                chapterUrlUpdates = chapterUrlUpdates.toMap(),
            )

            sync(
                manga.copy(url = path, title = title, description = description.ifBlank { null }),
                directory,
            )
        }

    suspend fun excludeChaptersFromIndex(manga: Manga, chapters: List<Chapter>) = withContext(Dispatchers.IO) {
        require(manga.source == LocalSource.ID && File(manga.url).isAbsolute) {
            "This entry is not a manually registered local folder."
        }
        val updated = chapters.map { chapter ->
            val memo = buildJsonObject {
                chapter.memo.forEach { (key, value) -> put(key, value) }
                put(EXCLUDED_FROM_INDEX_KEY, true)
            }
            ChapterRemoteUpdate(
                id = chapter.id,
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
                dateUpload = chapter.dateUpload,
                sourceOrder = chapter.sourceOrder,
                memo = memo,
            )
        }
        val _ = chapterRepository.updateFromRemote(
            removedIds = emptyList(),
            added = emptyList(),
            updated = updated,
        )
    }

    suspend fun excludeRemoteChaptersFromIndex(chapters: List<Chapter>) = withContext(Dispatchers.IO) {
        val updated = chapters.map { chapter ->
            val memo = buildJsonObject {
                chapter.memo.forEach { (key, value) -> put(key, value) }
                put(EXCLUDED_FROM_INDEX_KEY, true)
            }
            ChapterRemoteUpdate(
                id = chapter.id,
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
                dateUpload = chapter.dateUpload,
                sourceOrder = chapter.sourceOrder,
                memo = memo,
            )
        }
        val _ = chapterRepository.updateFromRemote(
            removedIds = emptyList(),
            added = emptyList(),
            updated = updated,
        )
    }

    fun isExcludedFromIndex(chapter: Chapter): Boolean =
        chapter.memo[EXCLUDED_FROM_INDEX_KEY]?.jsonPrimitive?.content == "true"

    private suspend fun sync(manga: Manga, directory: File): SyncResult {
        val scanned = LocalChapterScanner.scanChapters(directory, manga.title)
        val existing = chapterRepository.getChapterByMangaId(manga.id, applyScanlatorFilter = false)
            .associateBy { it.url }
        val added = mutableListOf<Chapter>()
        val updated = mutableListOf<ChapterRemoteUpdate>()
        val currentUrls = scanned.mapTo(mutableSetOf()) { it.file.absolutePath }
        val missing = existing.values.filter { it.url !in currentUrls }
        val unclaimedFiles = scanned.filter { it.file.absolutePath !in existing }
        val renamedPairs = uniqueMemoMatches(missing, unclaimedFiles)
        val renamedByUrl = renamedPairs.associate { (old, scannedChapter) -> scannedChapter.file.absolutePath to old }
        val renamedIds = renamedPairs.mapTo(mutableSetOf()) { it.first.id }

        scanned.forEach { chapterFile ->
            val file = chapterFile.file
            val url = file.absolutePath
            val current = existing[url] ?: renamedByUrl[url]
            val modifiedAt = Instant.fromEpochMilliseconds(file.lastModified())
            val memo = fileMemo(current?.memo, file)

            if (current == null) {
                added += Chapter.create().copy(
                    mangaId = manga.id,
                    url = url,
                    name = chapterFile.name,
                    dateUpload = modifiedAt,
                    volume = chapterFile.volume ?: Chapter.NAN,
                    number = chapterFile.number ?: Chapter.NAN,
                    sourceOrder = chapterFile.order,
                    contentAccess = ContentAccess.Open,
                    stats = ChapterStats(),
                    dateFetch = Clock.System.now(),
                    memo = memo,
                )
            } else if (current.url != url) {
                updated += ChapterRemoteUpdate(
                    id = current.id,
                    name = chapterFile.name,
                    volume = chapterFile.volume ?: Chapter.NAN,
                    number = chapterFile.number ?: Chapter.NAN,
                    scanlators = current.scanlators,
                    language = current.language,
                    contentAccess = current.contentAccess,
                    note = current.note,
                    thumbnail = current.thumbnail,
                    stats = current.stats,
                    hasMusic = current.hasMusic,
                    dateUpload = modifiedAt,
                    sourceOrder = chapterFile.order,
                    memo = memo,
                )
            } else if (
                wasModified(current, file) || current.isFileUnavailable() ||
                current.name != chapterFile.name ||
                current.sourceOrder != chapterFile.order ||
                current.volume != (chapterFile.volume ?: Chapter.NAN) ||
                current.number != (chapterFile.number ?: Chapter.NAN)
            ) {
                // The folder is the index: exact file name and folder order, always.
                updated += ChapterRemoteUpdate(
                    id = current.id,
                    name = chapterFile.name,
                    volume = chapterFile.volume ?: Chapter.NAN,
                    number = chapterFile.number ?: Chapter.NAN,
                    scanlators = current.scanlators,
                    language = current.language,
                    contentAccess = current.contentAccess,
                    note = current.note,
                    thumbnail = current.thumbnail,
                    stats = current.stats,
                    hasMusic = current.hasMusic,
                    dateUpload = modifiedAt,
                    sourceOrder = chapterFile.order,
                    memo = memo,
                )
            }
        }

        // No ghost index: a chapter whose file is gone is removed from the index, never
        // kept as "unavailable". The only missing chapters kept are the ones matched to a
        // renamed file above, which still have a file in the folder.
        val removedIds = missing.filter { it.id !in renamedIds }.map { it.id }

        val urlUpdates = renamedPairs.associate { (old, scannedChapter) -> old.id to scannedChapter.file.absolutePath }
        if (urlUpdates.isNotEmpty()) customMangaRepository.updateChapterUrls(urlUpdates)
        val inserted = chapterRepository.updateFromRemote(
            removedIds = removedIds,
            added = added,
            updated = updated,
        )

        val numberConflicts = scanned
            .mapNotNull { it.number?.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() }
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .values
            .sum()

        // sinopse.txt / others.txt in the manga folder fill description, author,
        // artist and the remaining metadata. Absent files change nothing.
        importMetadataFiles(manga, directory)

        val (coverStatus, coverConflict) = importCoverFromDirectory(manga, directory)
        val removed = removedIds.size

        updateManga.await(
            MangaUpdate(manga.id) {
                lastUpdate = Clock.System.now()
            },
        )

        return SyncResult(
            mangaId = manga.id,
            newChapters = inserted,
            discovered = scanned.size,
            added = added.size,
            updated = updated.size,
            kept = scanned.size - added.size - updated.size,
            numberConflicts = numberConflicts,
            removed = removed,
            coverStatus = coverStatus,
            coverConflict = coverConflict,
        )
    }

    /**
     * Imports `cover.jpg`/`capa.*` from [directory] when present. The file in
     * the folder has priority and is only read, never rewritten. Returns the
     * status and whether more than one cover candidate exists.
     */
    suspend fun importCoverFromDirectory(manga: Manga, directory: File): Pair<CoverStatus, Boolean> =
        withContext(Dispatchers.IO) {
            val current = mangaRepository.getMangaById(manga.id) ?: manga
            val coverFiles = LocalChapterScanner.findCoverFiles(directory)
                .sortedWith(
                    compareByDescending<File> { it.lastModified() }
                        .thenBy { it.name.lowercase() }
                        .thenBy { it.name },
                )
            val coverStatus = when {
                coverFiles.isEmpty() -> CoverStatus.MISSING
                else -> {
                    var status = CoverStatus.INVALID
                    for (chosen in coverFiles) {
                        try {
                            val fingerprint = chosen.sha256()
                            val unchanged = coverCache.getCustomCoverFile(current.id).isFile &&
                                current.memo[CustomCoverMetadata.SOURCE_PATH_KEY]?.jsonPrimitive?.content ==
                                chosen.absolutePath &&
                                current.memo[CustomCoverMetadata.FINGERPRINT_KEY]?.jsonPrimitive?.content ==
                                fingerprint
                            if (unchanged) {
                                status = CoverStatus.UNCHANGED
                                break
                            } else if (importCover(current, chosen)) {
                                status = if (saveCoverSource(current, chosen, fingerprint)) {
                                    CoverStatus.IMPORTED
                                } else {
                                    CoverStatus.ERROR
                                }
                                break
                            }
                        } catch (_: Exception) {
                            // Try the next newest cover candidate.
                        }
                    }
                    status
                }
            }
            coverStatus to (coverFiles.size > 1)
        }

    /**
     * Mounts the chapter files of a manga folder as offline indices of an
     * extension manga, without touching the online index: a file whose name
     * is exactly a name an existing chapter downloads to is that same index
     * (marked downloaded, never duplicated); a different name becomes a
     * second, offline-only index. Nothing is deleted, renamed or rewritten,
     * and no network is needed, so this also works with the extension
     * installed but no internet. Returns how many indices were added or
     * marked downloaded.
     */
    suspend fun mountOfflineChapters(manga: Manga, directory: File): Int = withContext(Dispatchers.IO) {
        val entries = directory.listFiles()?.map { file ->
            OfflineChapterEntry(
                name = file.name,
                url = file.absolutePath,
                localFile = file,
                ftpUrl = null,
                isDirectory = file.isDirectory,
                modifiedMillis = file.lastModified().takeIf { it > 0L },
            )
        } ?: return@withContext 0
        mountOfflineChapters(manga, entries)
    }

    /** FTP counterpart of [mountOfflineChapters]: [entries] are one folder listing. */
    suspend fun mountOfflineChapters(manga: Manga, entries: List<OfflineChapterEntry>): Int =
        withContext(Dispatchers.IO) {
            val chapterFiles = entries.mapNotNull(::offlineChapterFile)
            if (chapterFiles.isEmpty()) return@withContext 0

            val existing = chapterRepository.getChapterByMangaId(manga.id, applyScanlatorFilter = false)
            val existingByUrl = existing.associateBy { it.url }
            // Same index only on an exact download-name match, never by
            // similarity: "Capítulo 1.cbz" and "Capítulo 01.cbz" are two
            // indices unless one of them is the exact download name.
            val chapterByDownloadName = mutableMapOf<String, Chapter>()
            existing
                .filterNot { it.isOfflineIndex() }
                .forEach { chapter ->
                    downloadProvider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                        .forEach { name ->
                            if (name !in chapterByDownloadName) chapterByDownloadName[name] = chapter
                        }
                }

            var mounted = 0
            val offlineRowsToAdd = mutableListOf<Chapter>()
            chapterFiles.forEach { file ->
                val alreadyMounted = existingByUrl[file.url]
                when {
                    alreadyMounted != null -> {
                        // Already an offline index; only refresh a missing marker.
                        if (!isExcludedFromIndex(alreadyMounted) &&
                            markChapterDownloaded(alreadyMounted, file)
                        ) {
                            mounted++
                        }
                    }
                    else -> {
                        val matched = chapterByDownloadName[file.fileName]
                            ?: chapterByDownloadName[file.baseName]
                        when {
                            matched == null -> offlineRowsToAdd += Chapter.create().copy(
                                mangaId = manga.id,
                                url = file.url,
                                name = file.baseName,
                                dateUpload = file.modifiedMillis
                                    ?.let(Instant::fromEpochMilliseconds)
                                    ?: Clock.System.now(),
                                dateFetch = Clock.System.now(),
                                sourceOrder = (existing.maxOfOrNull { it.sourceOrder } ?: -1L) +
                                    1L + offlineRowsToAdd.size,
                                contentAccess = ContentAccess.Open,
                                stats = ChapterStats(),
                                memo = file.memo(),
                            )
                            isExcludedFromIndex(matched) -> Unit
                            markChapterDownloaded(matched, file) -> mounted++
                            else -> Unit
                        }
                    }
                }
            }
            if (offlineRowsToAdd.isNotEmpty()) {
                val numbering = ChapterRecognition.parseChapterNumbers(manga.title, offlineRowsToAdd)
                val numbered = offlineRowsToAdd.mapIndexed { index, chapter ->
                    chapter.copy(
                        volume = numbering[index].volume ?: Chapter.NAN,
                        number = numbering[index].chapter ?: Chapter.NAN,
                    )
                }
                chapterRepository.updateFromRemote(
                    removedIds = emptyList(),
                    added = numbered,
                    updated = emptyList(),
                )
                mounted += numbered.size
            }
            mounted
        }

    private fun Chapter.isOfflineIndex(): Boolean =
        memo[OFFLINE_INDEX_KEY]?.jsonPrimitive?.content == "true"

    private data class OfflineChapterFile(
        val fileName: String,
        val baseName: String,
        val url: String,
        val localFile: File?,
        val ftpUrl: String?,
        val modifiedMillis: Long?,
    ) {
        fun memo(): JsonObject {
            val base = buildJsonObject { put(OFFLINE_INDEX_KEY, true) }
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

    private fun offlineChapterFile(entry: OfflineChapterEntry): OfflineChapterFile? {
        val fileName = entry.name
        if (fileName.startsWith(".") || fileName.endsWith("_tmp")) return null
        if (!DownloadDeleteGuard.isValidEntryName(fileName)) return null
        if (DownloadDeleteGuard.isMangaMetadataName(fileName)) return null
        val isCbz = !entry.isDirectory && fileName.endsWith(".cbz", ignoreCase = true)
        // A chapter is a CBZ file, or (locally) a flat folder of page images.
        // Metadata and cover files never become chapter indices, and a
        // manga/collection folder is never mounted as a chapter.
        if (!isCbz && !(entry.isDirectory && entry.localFile != null)) return null
        val baseName = if (isCbz) fileName.dropLast(4) else fileName
        if (baseName.isBlank() ||
            baseName.equals("cover", ignoreCase = true) ||
            baseName.equals("capa", ignoreCase = true)
        ) {
            return null
        }
        if (entry.isDirectory && entry.localFile != null &&
            !DownloadDeleteGuard.looksLikeChapterDirectory(entry.localFile, requirePages = true)
        ) {
            return null
        }
        return OfflineChapterFile(
            fileName = fileName,
            baseName = baseName,
            url = entry.url,
            localFile = entry.localFile,
            ftpUrl = entry.ftpUrl,
            modifiedMillis = entry.modifiedMillis,
        )
    }

    /** Marks [chapter] as downloaded from [file]; false when the marker is already exact. */
    private suspend fun markChapterDownloaded(chapter: Chapter, file: OfflineChapterFile): Boolean {
        val memo = when {
            file.localFile != null -> {
                if (DownloadDestinationResolver.markedLocalChapterFile(chapter.memo) == file.localFile) {
                    return false
                }
                DownloadDestinationResolver.memoWithLocalChapterFile(chapter.memo, file.localFile)
            }
            file.ftpUrl != null -> {
                val markedUrl = chapter.memo[FtpDownloadDestination.REMOTE_CHAPTER_URL_KEY]
                    ?.jsonPrimitive?.content
                if (markedUrl == file.ftpUrl) {
                    return false
                }
                buildJsonObject {
                    chapter.memo.forEach { (key, value) ->
                        if (key != FtpDownloadDestination.REMOTE_CHAPTER_URL_KEY) put(key, value)
                    }
                    put(FtpDownloadDestination.REMOTE_CHAPTER_URL_KEY, file.ftpUrl)
                }
            }
            else -> return false
        }
        chapterRepository.update(ChapterUpdate(chapter.id) { this.memo = memo })
        return true
    }

    /** One entry of a manga folder listing, local or FTP. */
    data class OfflineChapterEntry(
        val name: String,
        val url: String,
        val localFile: File?,
        val ftpUrl: String?,
        val isDirectory: Boolean,
        val modifiedMillis: Long?,
    )

    /**
     * Imports `sinopse.txt`/`others.txt` from [directory]. Existing files
     * have priority over whatever is in the database (including metadata an
     * online update just fetched) and are only read, never rewritten.
     */
    suspend fun importMetadataFiles(manga: Manga, directory: File) {
        try {
            val sinopse = readMetadataFile(File(directory, MangaMetadataFiles.SINOPSE_FILE_NAME))
            val others = readMetadataFile(File(directory, MangaMetadataFiles.OTHERS_FILE_NAME))
            applyMetadataFiles(manga, sinopse, others)
        } catch (_: Exception) {
            // Metadata files are optional; a broken one must not fail the sync.
        }
    }

    /** Applies already-read `sinopse.txt`/`others.txt` contents, files first. */
    suspend fun applyMetadataFiles(manga: Manga, sinopse: String?, others: String?) {
        try {
            if (sinopse == null && others == null) return
            val parsed = MangaMetadataFiles.parse(sinopse, others)
            // Re-fetch so the memo written by a concurrent cover import is kept.
            val current = mangaRepository.getMangaById(manga.id) ?: manga
            MangaMetadataFiles.updateFor(current, parsed)?.let { update ->
                mangaRepository.updateRemote(update)
            }
        } catch (_: Exception) {
            // Metadata files are optional; a broken one must not fail the sync.
        }
    }

    private fun readMetadataFile(file: File): String? {
        if (!file.isFile || file.length() > MAX_METADATA_BYTES) return null
        return file.readText(Charsets.UTF_8)
    }

    private fun validateDirectory(path: String): File {
        val directory = File(path)
        require(directory.isAbsolute && path.isNotBlank()) {
            "Enter an absolute folder path."
        }
        val sharedStorageRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd(File.separatorChar)
        val directoryPath = directory.absolutePath
        val isInSharedStorage = directoryPath == sharedStorageRoot ||
            directoryPath.startsWith(sharedStorageRoot + File.separator)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isInSharedStorage &&
            !Environment.isExternalStorageManager()
        ) {
            throw StorageAccessRequiredException()
        }
        require(directory.isDirectory && directory.canRead()) {
            "The folder is missing or cannot be read."
        }
        if (directory.listFiles() == null) {
            throw IllegalArgumentException("The folder contents cannot be listed.")
        }
        return directory
    }

    private fun fileMemo(previous: JsonObject?, file: File): JsonObject = buildJsonObject {
        previous.orEmpty().forEach { (key, value) ->
            if (key != FILE_SIZE_KEY && key != FILE_MODIFIED_KEY && key != FILE_AVAILABILITY_KEY) put(key, value)
        }
        put(FILE_SIZE_KEY, file.length())
        put(FILE_MODIFIED_KEY, file.lastModified())
    }

    private fun Chapter.isFileUnavailable(): Boolean =
        memo[FILE_AVAILABILITY_KEY]?.jsonPrimitive?.content == "unavailable"

    private fun wasModified(chapter: Chapter, file: File): Boolean {
        val recordedSize = chapter.memo[FILE_SIZE_KEY]?.jsonPrimitive?.content?.toLongOrNull()
        val recordedModified = chapter.memo[FILE_MODIFIED_KEY]?.jsonPrimitive?.content?.toLongOrNull()
        return recordedSize != file.length() ||
            (recordedModified ?: chapter.dateUpload?.toEpochMilliseconds()) != file.lastModified()
    }

    private fun uniqueMemoMatches(
        missing: List<Chapter>,
        unclaimedFiles: List<ScannedLocalChapter>,
    ): List<Pair<Chapter, ScannedLocalChapter>> {
        fun memoKey(chapter: Chapter): Pair<Long, Long>? {
            val size = chapter.memo[FILE_SIZE_KEY]?.jsonPrimitive?.content?.toLongOrNull() ?: return null
            val modified = chapter.memo[FILE_MODIFIED_KEY]?.jsonPrimitive?.content?.toLongOrNull() ?: return null
            return size to modified
        }
        fun fileKey(chapter: ScannedLocalChapter): Pair<Long, Long> =
            chapter.file.length() to chapter.file.lastModified()

        val oldByKey = missing.mapNotNull { chapter -> memoKey(chapter)?.let { it to chapter } }
            .groupBy({ it.first }, { it.second })
        val filesByKey = unclaimedFiles.groupBy(::fileKey)
        return oldByKey.mapNotNull { (key, oldChapters) ->
            val files = filesByKey[key].orEmpty()
            if (oldChapters.size == 1 && files.size == 1) oldChapters.single() to files.single() else null
        }
    }

    private suspend fun importCover(manga: Manga, file: File): Boolean {
        return try {
            if (file.extension.equals("cbz", ignoreCase = true)) {
                val archive = UniFile.fromFile(file) ?: return false
                val reader = archive.archiveReader(context)
                reader.use {
                    val imageName = reader.useEntries { entries ->
                        entries
                            .filter { it.isFile }
                            .map { it.name }
                            .sortedWith(String.CASE_INSENSITIVE_ORDER)
                            .firstOrNull { name ->
                                ImageUtil.findImageType {
                                    reader.getInputStream(name) ?: error("Image entry disappeared")
                                } != null
                            }
                    } ?: return false
                    val stream = reader.getInputStream(imageName) ?: return false
                    stream.use { coverCache.setCustomCoverToCache(manga, it) }
                }
            } else {
                if (ImageUtil.findImageType { file.inputStream() } == null) return false
                file.inputStream().use { coverCache.setCustomCoverToCache(manga, it) }
            }
            updateManga.awaitUpdateCoverLastModified(manga.id)
            true
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun saveCoverSource(manga: Manga, file: File, fingerprint: String): Boolean {
        val memo = buildJsonObject {
            manga.memo.forEach { (key, value) ->
                if (key != CustomCoverMetadata.SOURCE_PATH_KEY && key != CustomCoverMetadata.FINGERPRINT_KEY) put(key, value)
            }
            put(CustomCoverMetadata.SOURCE_PATH_KEY, file.absolutePath)
            put(CustomCoverMetadata.FINGERPRINT_KEY, fingerprint)
        }
        return mangaRepository.updateRemote(
            MangaRemoteUpdate(
                id = manga.id,
                title = null,
                author = null,
                artist = null,
                description = null,
                genre = null,
                status = manga.status,
                thumbnailUrl = null,
                altTitles = manga.altTitles,
                banner = manga.banner,
                language = manga.language,
                originalLanguage = manga.originalLanguage,
                contentRating = manga.contentRating,
                rating = manga.rating,
                preferredReadingMode = manga.preferredReadingMode,
                externalLinks = manga.externalLinks,
                extraInfo = manga.extraInfo,
                trackers = manga.trackers,
                stats = manga.stats,
                updateStrategy = manga.updateStrategy,
                memo = memo,
                initialized = manga.initialized,
                // Preserve the freshly updated timestamp instead of restoring the stale value
                // from the Manga object loaded before this cover import.
                coverLastModified = null,
            ),
        )
    }

    data class SyncResult(
        val mangaId: Long,
        val newChapters: List<Chapter>,
        val discovered: Int,
        val added: Int,
        val updated: Int,
        val kept: Int,
        val numberConflicts: Int,
        val removed: Int,
        val coverStatus: CoverStatus,
        val coverConflict: Boolean,
    )

    enum class CoverStatus {
        IMPORTED,
        UNCHANGED,
        MISSING,
        INVALID,
        ERROR,
    }

    class StorageAccessRequiredException : IllegalStateException()

    companion object {
        private const val FILE_SIZE_KEY = "mihon_local_file_size"
        private const val FILE_MODIFIED_KEY = "mihon_local_file_modified"
        private const val FILE_AVAILABILITY_KEY = "mihon_local_chapter_availability"
        private const val EXCLUDED_FROM_INDEX_KEY = "mihon_local_excluded_from_index"
        private const val OFFLINE_INDEX_KEY = "mihon_local_offline_index"
        private const val MAX_METADATA_BYTES = 1024L * 1024
    }
}

private fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
}

/**
 * Recognizes what a pasted global library path is, from folder names and
 * listings only. It never writes anything: the indicated folder is mounted
 * as found, never deleted or rewritten.
 *
 * - [Kind.ROOT]: a root containing `downloads/<extension>/<manga>/...`
 *   (e.g. `.../Backup mangás`), or the `downloads` folder itself. The
 *   extension is named by its subfolder and the manga title is its folder.
 * - [Kind.EXTENSION]: an extension folder containing only manga folders,
 *   recognized by a `downloads` parent (`.../downloads/MangaFlix (PT-BR)`)
 *   or by its name matching an installed extension folder name.
 * - [Kind.SINGLE_MANGA]: one manga folder (`downloads/<extension>/<manga>`,
 *   or a folder holding chapter files directly).
 * - [Kind.COLLECTION]: any other folder of manga subfolders (the previous
 *   global behavior), with no extension name.
 * - [Kind.EMPTY]: nothing to mount yet; the path can still become the
 *   default download destination.
 *
 * A `downloads` subfolder only makes a root when it actually holds the
 * `downloads/<extension>/<manga>` structure (extension folders, even ones
 * with no manga yet), or when nothing else is there; a manga folder that
 * happens to be named `downloads` among other manga folders, holding
 * chapter files directly, stays a manga folder. A folder holding the
 * reserved metadata files (`sinopse.txt`/`others.txt`/`sync.txt`) is one
 * manga folder, even when its chapters are subfolders or not there yet.
 */
internal object GlobalLibraryStructure {

    data class Entry(val name: String, val isDirectory: Boolean)

    enum class Kind { ROOT, EXTENSION, COLLECTION, SINGLE_MANGA, EMPTY }

    /** One manga folder to mount; [relativeSegments] is below the pasted path. */
    data class MangaFolder(
        val extensionName: String?,
        val title: String,
        val relativeSegments: List<String>,
    )

    data class Recognition(
        val kind: Kind,
        val mangaFolders: List<MangaFolder>,
        /**
         * True when the pasted path is the `downloads` folder itself: the
         * saved global path must be its parent, or downloads would land in
         * `downloads/downloads/<extension>/<manga>`.
         */
        val stripDownloadsSegment: Boolean = false,
    )

    /**
     * @param rootSegments segments of the pasted path (local path or FTP URL
     * path), without empty segments.
     * @param knownExtensionFolderNames folder names of installed extensions
     * (display name and filename-safe variants), for recognizing an
     * extension folder that is not inside `downloads/`.
     * @param listChildren listing of the folder at the given segments below
     * the pasted path; an empty list when it cannot be listed. The root
     * listing itself is the caller's responsibility to validate.
     */
    fun recognize(
        rootSegments: List<String>,
        knownExtensionFolderNames: Set<String>,
        listChildren: (List<String>) -> List<Entry>,
    ): Recognition {
        val rootName = rootSegments.lastOrNull().orEmpty()
        val parentName = rootSegments.dropLast(1).lastOrNull()
        val grandparentName = rootSegments.dropLast(2).lastOrNull()
        val children = listChildren(emptyList())
        val directories = children.visibleDirectories()

        if (rootName.isDownloadsName()) {
            return Recognition(
                kind = Kind.ROOT,
                mangaFolders = extensionMangaFolders(emptyList(), directories, listChildren),
                stripDownloadsSegment = true,
            )
        }

        val downloadsDirectory = directories.firstOrNull { it.name.isDownloadsName() }
        if (downloadsDirectory != null) {
            val extensionDirectories = listChildren(listOf(downloadsDirectory.name))
                .visibleDirectories()
            val mangaFolders = extensionMangaFolders(
                listOf(downloadsDirectory.name),
                extensionDirectories,
                listChildren,
            )
            val otherDirectories = directories.filter { it !== downloadsDirectory }
            if (mangaFolders.isNotEmpty() || extensionDirectories.isNotEmpty() ||
                otherDirectories.isEmpty()
            ) {
                // Extension folders under downloads/ make this a root even
                // before any manga is inside them; stray folders beside
                // downloads/ are not manga of this library.
                return Recognition(Kind.ROOT, mangaFolders)
            }
            // Otherwise `downloads` is just one manga folder among others.
        }

        if (parentName.isDownloadsName() ||
            knownExtensionFolderNames.any { it.equals(rootName, ignoreCase = true) }
        ) {
            return Recognition(
                kind = Kind.EXTENSION,
                mangaFolders = directories.map { directory ->
                    MangaFolder(
                        extensionName = rootName,
                        title = directory.name,
                        relativeSegments = listOf(directory.name),
                    )
                },
            )
        }

        if (grandparentName.isDownloadsName()) {
            return Recognition(
                kind = Kind.SINGLE_MANGA,
                mangaFolders = listOf(
                    MangaFolder(
                        extensionName = parentName,
                        title = rootName,
                        relativeSegments = emptyList(),
                    ),
                ),
            )
        }

        val hasMetadataFiles = children.any { entry ->
            !entry.isDirectory && entry.name.lowercase() in METADATA_FILE_NAMES
        }
        if (hasMetadataFiles && rootName.isNotEmpty()) {
            return Recognition(
                kind = Kind.SINGLE_MANGA,
                mangaFolders = listOf(
                    MangaFolder(
                        extensionName = null,
                        title = rootName,
                        relativeSegments = emptyList(),
                    ),
                ),
            )
        }

        if (directories.isEmpty()) {
            val hasChapterFiles = children.any { entry ->
                !entry.isDirectory &&
                    entry.name.endsWith(".cbz", ignoreCase = true) &&
                    !entry.name.substringBeforeLast('.').let { baseName ->
                        baseName.equals("cover", ignoreCase = true) ||
                            baseName.equals("capa", ignoreCase = true)
                    }
            }
            return if (hasChapterFiles && rootName.isNotEmpty()) {
                Recognition(
                    kind = Kind.SINGLE_MANGA,
                    mangaFolders = listOf(
                        MangaFolder(
                            extensionName = null,
                            title = rootName,
                            relativeSegments = emptyList(),
                        ),
                    ),
                )
            } else {
                Recognition(Kind.EMPTY, emptyList())
            }
        }

        return Recognition(
            kind = Kind.COLLECTION,
            mangaFolders = directories.map { directory ->
                MangaFolder(
                    extensionName = null,
                    title = directory.name,
                    relativeSegments = listOf(directory.name),
                )
            },
        )
    }

    private fun extensionMangaFolders(
        prefix: List<String>,
        extensionDirectories: List<Entry>,
        listChildren: (List<String>) -> List<Entry>,
    ): List<MangaFolder> =
        extensionDirectories.flatMap { extensionDirectory ->
            listChildren(prefix + extensionDirectory.name)
                .visibleDirectories()
                .map { mangaDirectory ->
                    MangaFolder(
                        extensionName = extensionDirectory.name,
                        title = mangaDirectory.name,
                        relativeSegments = prefix + extensionDirectory.name + mangaDirectory.name,
                    )
                }
        }

    private fun List<Entry>.visibleDirectories(): List<Entry> =
        filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedBy { it.name.lowercase() }

    private fun String?.isDownloadsName(): Boolean =
        this?.equals("downloads", ignoreCase = true) == true

    /**
     * Segments of the path to save as the global library path for a pasted
     * path recognized as [recognition], so the saved destination is the
     * root/extension folder the structure implies, never a manga folder
     * itself (downloads would land inside that manga):
     *
     * - `downloads` folder itself: its parent (the root).
     * - Single manga in `downloads/<extension>/<manga>`: the extension
     *   folder, so this manga and its siblings resolve back here.
     * - Single manga folder anywhere else: its parent collection folder.
     * - Root, extension folder, collection and empty destination: as pasted.
     */
    fun savedGlobalSegments(
        rootSegments: List<String>,
        recognition: Recognition,
    ): List<String> = when {
        recognition.stripDownloadsSegment -> rootSegments.dropLast(1)
        // In downloads/<extension>/<manga> the parent is the extension
        // folder; anywhere else it is the collection holding this manga.
        recognition.kind == Kind.SINGLE_MANGA -> rootSegments.dropLast(1)
        else -> rootSegments
    }

    private val METADATA_FILE_NAMES = setOf(
        MangaMetadataFiles.SINOPSE_FILE_NAME,
        MangaMetadataFiles.OTHERS_FILE_NAME,
        "sync.txt",
    )

    /**
     * Whether [folderName] names the extension whose folder-name candidates
     * are [candidates] (display name, plain name and filename-safe
     * variants). Exact apart from case and repeated spaces: a similar name
     * is a different extension.
     */
    fun matchesExtensionFolder(folderName: String, candidates: Set<String>): Boolean {
        val normalizedFolder = normalizeName(folderName)
        return candidates.any { normalizeName(it) == normalizedFolder }
    }

    /**
     * Whether a library manga [title] is the manga in [folderName], allowing
     * the filename-safe variants of the title the download folder was
     * created from. Exact apart from case and repeated spaces.
     */
    fun titleMatchesFolder(
        title: String,
        folderName: String,
        titleFileNameVariants: Set<String>,
    ): Boolean {
        val normalizedFolder = normalizeName(folderName)
        return normalizeName(title) == normalizedFolder ||
            titleFileNameVariants.any { normalizeName(it) == normalizedFolder }
    }

    private fun normalizeName(name: String): String =
        name.trim().lowercase().replace(Regex("\\s+"), " ")
}
