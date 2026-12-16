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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.library.service.LibraryPreferences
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
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Keeps `category.txt` (see [MangaCategoryFile]) in the manga folder, next to
 * `cover.jpg`/`sinopse.txt`/`others.txt`/`sync.txt`, synchronized in both
 * directions with the exact category name:
 *
 * - [enqueueEnsure] runs when a manga enters the library (together with the
 *   cover, metadata and `sync.txt`): an existing file is imported, creating
 *   its category when needed, and a missing one is generated from the
 *   category the manga was favorited into (empty for the default library).
 * - [import] runs where `sync.txt` is imported (opening the manga,
 *   pull-to-refresh, opening the reader) and where remote metadata is
 *   imported, so a hand edit takes effect on update and moves the manga. A
 *   deleted file moves it back to the default library, but only when the
 *   file was seen before in this same destination (memo [MEMO_KEY]) and the
 *   folder itself is still there: an unreachable FTP server or a missing
 *   folder never changes the category, and a file that was never created
 *   leaves an existing category alone.
 * - Changing the category in the app (moving, renaming or deleting the
 *   category) rewrites the file right away: the library flow is observed
 *   and only changes after the first snapshot are written, so a file edited
 *   while the app was closed is never overwritten before it can be
 *   imported. The memo records the last synced names, so an import can tell
 *   a stale file after an app change (rewrite it) from a hand edit (apply
 *   it) even when the rewrite itself failed, e.g. FTP was unreachable.
 *
 * The destination mirrors `sync.txt`: the manga's own folder for local and
 * FTP manga, otherwise the resolved download destination (per-manga
 * override, global library path, legacy FTP URL, or the local downloads
 * directory). Nothing is ever deleted except this file's own temporary
 * copy: local writes are atomic (temporary file plus rename), FTP writes go
 * through [FtpRemoteWriter], which uploads to a temporary name and renames,
 * and removing a category from a manga rewrites the file empty instead of
 * deleting it. Non-library manga are skipped, except local-source manga,
 * whose folder is their own.
 */
@Inject
@SingleIn(AppScope::class)
class MangaCategorySynchronizer(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val mangaRepository: MangaRepository,
    private val categoryRepository: CategoryRepository,
    private val sourceManager: SourceManager,
    private val destinationResolver: DownloadDestinationResolver,
    private val downloadProvider: DownloadProvider,
    private val remoteWriter: FtpRemoteWriter,
    private val remoteAccess: FtpRemoteAccess,
    private val localSourceFileSystem: LocalSourceFileSystem,
    private val libraryPreferences: LibraryPreferences,
) {
    private val stateLock = Any()
    private val mangaLocks = mutableMapOf<Long, Mutex>()
    private val categoryCreationLock = Mutex()
    private val pendingWrites = mutableSetOf<Long>()
    private val activeWorkers = mutableMapOf<Long, Any>()

    /** Last library snapshot, manga id to category names; null until the first emission. */
    private var librarySnapshot: Map<Long, Set<String>>? = null

    /** Database changes this synchronizer itself applied, so the observer skips them. */
    private val suppressedChanges = mutableMapOf<Long, Set<String>>()

    init {
        observeLibraryCategoryChanges()
    }

    /**
     * Creates `category.txt` next to the metadata files from the current
     * category, or imports the existing one. Runs when a manga enters the
     * library and when its destination changes.
     */
    fun enqueueEnsure(mangaId: Long) {
        scope.launch(Dispatchers.IO) {
            try {
                mangaLock(mangaId).withLock {
                    reconcileLocked(mangaId, Mode.Ensure)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "category.txt ensure failed for manga $mangaId" }
            }
        }
    }

    /**
     * Applies `category.txt` to the database, creating its category when the
     * name is new. When the file is absent and was never seen in this
     * destination, [createIfAbsent] creates it from the database; when it was
     * seen and is now gone, the manga returns to the default library and the
     * file is only regenerated by the next app change or ensure. Errors (FTP
     * unreachable, folder missing) leave the category untouched.
     */
    suspend fun import(mangaId: Long, createIfAbsent: Boolean) {
        try {
            mangaLock(mangaId).withLock {
                reconcileLocked(mangaId, Mode.Import(createIfAbsent))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "category.txt import failed for manga $mangaId" }
        }
    }

    /** Rewrites `category.txt` from the database in the background, coalescing repeats. */
    fun enqueueWrite(mangaId: Long) {
        synchronized(stateLock) {
            pendingWrites += mangaId
        }
        startWorker(mangaId)
    }

    private fun observeLibraryCategoryChanges() {
        scope.launch(Dispatchers.IO) {
            try {
                combine(
                    mangaRepository.getLibraryMangaAsFlow(),
                    categoryRepository.getAllAsFlow(),
                ) { library, categories ->
                    val namesById = categories
                        .filterNot(Category::isSystemCategory)
                        .associate { it.id to it.name }
                    library.associate { libraryManga ->
                        libraryManga.id to libraryManga.categories
                            .mapNotNull(namesById::get)
                            .toSet()
                    }
                }.collect { current ->
                    val changed = synchronized(stateLock) {
                        val previous = librarySnapshot
                        librarySnapshot = current
                        suppressedChanges.keys.retainAll(current.keys)
                        if (previous == null) {
                            // First snapshot is the baseline: a hand-edited file
                            // must survive until the next import applies it.
                            emptyList()
                        } else {
                            current.entries.mapNotNull { (mangaId, names) ->
                                val before = previous[mangaId]
                                // A manga that just entered the library is
                                // handled by the ensure on favorite, which
                                // imports an existing file instead of
                                // overwriting it with the database category.
                                if (before == null || before == names) {
                                    null
                                } else if (suppressedChanges[mangaId] == names) {
                                    suppressedChanges.remove(mangaId)
                                    null
                                } else {
                                    suppressedChanges.remove(mangaId)
                                    mangaId
                                }
                            }
                        }
                    }
                    changed.forEach(::enqueueWrite)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Imports still reconcile through the memo without the observer.
                logcat(LogPriority.ERROR, e) { "category.txt library observer failed" }
            }
        }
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
                    synchronized(stateLock) {
                        if (pendingWrites.remove(mangaId)) {
                            Unit
                        } else {
                            if (activeWorkers[mangaId] === token) {
                                activeWorkers.remove(mangaId)
                            }
                            return@launch
                        }
                    }
                    try {
                        mangaLock(mangaId).withLock { writeLocked(mangaId) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "category.txt write failed for manga $mangaId" }
                    }
                }
            } finally {
                synchronized(stateLock) {
                    if (activeWorkers[mangaId] === token) activeWorkers.remove(mangaId)
                }
            }
        }
    }

    private suspend fun reconcileLocked(mangaId: Long, mode: Mode) {
        val manga = mangaOrNull(mangaId) ?: return
        val source = sourceManager.get(manga.source) ?: return
        if (!isEligible(manga, source)) return
        val destination = resolveDestination(manga, source)
        val currentCategories = categoryRepository.getCategoriesByMangaId(mangaId)
        val databaseNames = MangaCategoryFile.databaseNames(currentCategories)
        val memo = memoState(manga)
        val lastSyncedNames = memo?.takeIf { it.destinationKey == destination.key }?.names

        when (val read = readCategoryFile(destination)) {
            is ReadResult.Present -> {
                val fileNames = MangaCategoryFile.parse(read.text)
                when (MangaCategoryFile.decide(fileNames, databaseNames, lastSyncedNames)) {
                    MangaCategoryFile.Decision.APPLY_FILE -> {
                        applyFileNames(mangaId, fileNames, currentCategories)
                        val canonical = MangaCategoryFile.format(fileNames)
                        if (canonical != read.text) writeCategoryFile(destination, canonical)
                        recordMemo(mangaId, destination, fileNames)
                    }
                    MangaCategoryFile.Decision.WRITE_DATABASE -> {
                        writeCategoryFile(destination, MangaCategoryFile.format(databaseNames))
                        recordMemo(mangaId, destination, databaseNames)
                    }
                    MangaCategoryFile.Decision.NO_CHANGE -> {
                        val canonical = MangaCategoryFile.format(fileNames)
                        if (canonical != read.text) writeCategoryFile(destination, canonical)
                        if (lastSyncedNames?.toSet() != fileNames.toSet()) {
                            recordMemo(mangaId, destination, fileNames)
                        }
                    }
                }
            }
            ReadResult.Absent -> {
                when {
                    mode is Mode.Import && memo?.destinationKey == destination.key -> {
                        // The user deleted category.txt: back to the default
                        // library until the next app change or ensure
                        // regenerates the file.
                        if (databaseNames.isNotEmpty()) {
                            suppressObserverChange(mangaId, emptySet())
                            mangaRepository.setMangaCategories(mangaId, emptyList())
                        }
                        if (lastSyncedNames?.isNotEmpty() == true) {
                            recordMemo(mangaId, destination, emptyList())
                        }
                    }
                    mode is Mode.Ensure || (mode is Mode.Import && mode.createIfAbsent) ->
                        exportLocked(mangaId, destination, databaseNames)
                    else -> Unit
                }
            }
            ReadResult.Unknown -> {
                // The folder could not be confirmed: never treat it as a
                // deletion. An ensure may still create the destination,
                // exactly like the cover and sync.txt ensures do.
                if (mode is Mode.Ensure) {
                    exportLocked(mangaId, destination, databaseNames)
                }
            }
        }
    }

    private suspend fun exportLocked(
        mangaId: Long,
        destination: CategoryDestination,
        databaseNames: List<String>,
    ) {
        writeCategoryFile(destination, MangaCategoryFile.format(databaseNames))
        recordMemo(mangaId, destination, databaseNames)
    }

    private suspend fun writeLocked(mangaId: Long) {
        val manga = mangaOrNull(mangaId) ?: return
        val source = sourceManager.get(manga.source) ?: return
        if (!isEligible(manga, source)) return
        val destination = resolveDestination(manga, source)
        val databaseNames = MangaCategoryFile.databaseNames(
            categoryRepository.getCategoriesByMangaId(mangaId),
        )
        val text = MangaCategoryFile.format(databaseNames)
        val existing = try {
            readCategoryFile(destination)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (existing is ReadResult.Present && existing.text == text) {
            recordMemo(mangaId, destination, databaseNames)
            return
        }
        writeCategoryFile(destination, text)
        recordMemo(mangaId, destination, databaseNames)
    }

    /**
     * Puts the manga in exactly the categories named by the file, creating
     * each missing exact name first. The creation check is serialized so two
     * manga importing the same new name cannot create it twice.
     */
    private suspend fun applyFileNames(
        mangaId: Long,
        fileNames: List<String>,
        currentCategories: List<Category>,
    ) {
        val currentIds = currentCategories
            .filterNot(Category::isSystemCategory)
            .map(Category::id)
        val targetIds = categoryCreationLock.withLock {
            val categories = categoryRepository.getAll()
            val plan = MangaCategoryFile.planImport(fileNames, categories, currentIds)
            plan.createNames.forEach { name ->
                categoryRepository.insert(NewCategory(name = name, flags = initialCategoryFlags()))
            }
            val refreshed = if (plan.createNames.isEmpty()) {
                categories
            } else {
                categoryRepository.getAll()
            }
            MangaCategoryFile.resolveIds(fileNames, refreshed, currentIds)
                ?: throw IOException("Could not create category from category.txt")
        }
        if (targetIds.toSet() != currentIds.toSet()) {
            suppressObserverChange(mangaId, fileNames.toSet())
            mangaRepository.setMangaCategories(mangaId, targetIds)
        }
    }

    /** Same initial flags as creating a category by hand in the app. */
    private fun initialCategoryFlags(): Long {
        val sort = libraryPreferences.sortingMode.get()
        return sort.type.flag or sort.direction.flag
    }

    private fun suppressObserverChange(mangaId: Long, names: Set<String>) {
        synchronized(stateLock) {
            suppressedChanges[mangaId] = names
        }
    }

    private fun isEligible(manga: Manga, source: Source): Boolean =
        manga.favorite || source.id == LocalSource.ID

    private fun resolveDestination(manga: Manga, source: Source): CategoryDestination {
        if (source.id == LocalSource.ID) return CategoryDestination.LocalSourceDir(manga.url)
        // An FTP manga keeps category.txt in its own folder unless the user
        // explicitly picked another destination, mirroring cover.jpg/sync.txt.
        if (manga.url.startsWith("ftp://", ignoreCase = true) &&
            destinationResolver.overrideValue(manga) == null &&
            destinationResolver.globalPath.isBlank()
        ) {
            return CategoryDestination.Ftp(manga.url)
        }
        return when (val resolved = destinationResolver.resolve(manga, source)) {
            is DownloadDestinationResolver.Destination.Ftp ->
                CategoryDestination.Ftp(resolved.mangaDirectoryUrl)
            is DownloadDestinationResolver.Destination.Local ->
                CategoryDestination.LocalDir(resolved.mangaDirectory)
            DownloadDestinationResolver.Destination.Default ->
                CategoryDestination.DefaultDownloads(manga.title, source)
        }
    }

    private suspend fun readCategoryFile(destination: CategoryDestination): ReadResult =
        withContext(Dispatchers.IO) {
            when (destination) {
                is CategoryDestination.Ftp -> {
                    val fileUrl = FtpUrlParser.parse(destination.directoryUrl)
                        .childUrl(MangaCategoryFile.FILE_NAME)
                    val size = remoteWriter.fileSize(fileUrl)
                    when {
                        size == null -> {
                            // 550 can also mean the folder is gone; only a
                            // listable folder without category.txt proves deletion.
                            val entries = remoteAccess.listDirectory(destination.directoryUrl)
                            if (entries.any { it.name == MangaCategoryFile.FILE_NAME && !it.isDirectory }) {
                                ReadResult.Present(
                                    remoteAccess.readSmallFile(fileUrl, MAX_CATEGORY_BYTES)
                                        .toString(Charsets.UTF_8),
                                )
                            } else {
                                ReadResult.Absent
                            }
                        }
                        size > MAX_CATEGORY_BYTES ->
                            throw IOException("category.txt exceeds the size limit")
                        size == 0L -> ReadResult.Present("")
                        else -> ReadResult.Present(
                            remoteAccess.readSmallFile(fileUrl, MAX_CATEGORY_BYTES)
                                .toString(Charsets.UTF_8),
                        )
                    }
                }
                is CategoryDestination.LocalDir -> {
                    val directory = destination.directory
                    if (!directory.isDirectory) {
                        ReadResult.Unknown
                    } else {
                        val file = File(directory, MangaCategoryFile.FILE_NAME)
                        when {
                            !file.isFile -> ReadResult.Absent
                            file.length() > MAX_CATEGORY_BYTES ->
                                throw IOException("category.txt exceeds the size limit")
                            else -> ReadResult.Present(file.readText(Charsets.UTF_8))
                        }
                    }
                }
                is CategoryDestination.DefaultDownloads -> {
                    val mangaDir = downloadProvider.findMangaDir(
                        destination.mangaTitle,
                        destination.source,
                    ) ?: return@withContext ReadResult.Unknown
                    readUniFile(mangaDir)
                }
                is CategoryDestination.LocalSourceDir -> {
                    val mangaDir = localSourceFileSystem.getMangaDirectory(destination.name)
                        ?: return@withContext ReadResult.Unknown
                    readUniFile(mangaDir)
                }
            }
        }

    private fun readUniFile(mangaDir: UniFile): ReadResult {
        val file = mangaDir.findFile(MangaCategoryFile.FILE_NAME) ?: return ReadResult.Absent
        if (!file.exists()) return ReadResult.Absent
        if (file.length() > MAX_CATEGORY_BYTES) {
            throw IOException("category.txt exceeds the size limit")
        }
        val text = file.openInputStream().use { readLimited(it) }
            ?: throw IOException("category.txt exceeds the size limit")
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
            if (total > MAX_CATEGORY_BYTES) return null
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private suspend fun writeCategoryFile(destination: CategoryDestination, text: String) =
        withContext(Dispatchers.IO) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            when (destination) {
                is CategoryDestination.Ftp -> {
                    val fileUrl = FtpUrlParser.parse(destination.directoryUrl)
                        .childUrl(MangaCategoryFile.FILE_NAME)
                    ByteArrayInputStream(bytes).use {
                        remoteWriter.uploadFile(fileUrl, it, overwrite = true)
                    }
                }
                is CategoryDestination.LocalDir -> writeLocalFile(destination.directory, bytes)
                is CategoryDestination.DefaultDownloads -> {
                    val mangaDir = downloadProvider.getMangaDir(
                        destination.mangaTitle,
                        destination.source,
                    ).getOrThrow()
                    writeUniFile(mangaDir, bytes)
                }
                is CategoryDestination.LocalSourceDir -> {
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
        val target = File(directory, MangaCategoryFile.FILE_NAME)
        val temporary = File(directory, "${MangaCategoryFile.FILE_NAME}.${UUID.randomUUID()}.tmp")
        try {
            temporary.writeBytes(bytes)
            try {
                Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } finally {
            temporary.delete()
        }
    }

    private fun writeUniFile(mangaDir: UniFile, bytes: ByteArray) {
        val temporaryName = "${MangaCategoryFile.FILE_NAME}.${UUID.randomUUID()}.tmp"
        val temporary = mangaDir.createFile(temporaryName)
            ?: throw IOException("Could not create category.txt")
        try {
            temporary.openOutputStream().use { it.write(bytes) }
            if (!temporary.renameTo(MangaCategoryFile.FILE_NAME)) {
                // Some document providers refuse to rename over an existing
                // file; only category.txt itself is replaced, nothing else.
                mangaDir.findFile(MangaCategoryFile.FILE_NAME)?.delete()
                if (!temporary.renameTo(MangaCategoryFile.FILE_NAME)) {
                    throw IOException("Could not finalize category.txt")
                }
            }
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    private suspend fun mangaOrNull(mangaId: Long): Manga? =
        runCatching { mangaRepository.getMangaById(mangaId) }.getOrNull()

    private data class MemoState(val destinationKey: String, val names: List<String>)

    private fun memoState(manga: Manga): MemoState? {
        val memo = manga.memo[MEMO_KEY] as? JsonObject ?: return null
        val destinationKey = (memo["destination"] as? JsonPrimitive)
            ?.takeIf { it.isString }?.contentOrNull?.takeIf(String::isNotBlank)
            ?: return null
        val names = (memo["names"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }?.contentOrNull }
            ?: return null
        return MemoState(destinationKey, names)
    }

    /**
     * Records the destination and names both sides agreed on, so a later
     * absence means deletion and a stale file after an app change can be
     * told apart from a hand edit.
     */
    private suspend fun recordMemo(
        mangaId: Long,
        destination: CategoryDestination,
        names: List<String>,
    ) {
        try {
            // Re-fetch so a concurrent memo write (cover, override, sync.txt) is kept.
            val manga = mangaOrNull(mangaId) ?: return
            val current = memoState(manga)
            if (current?.destinationKey == destination.key && current.names == names) return
            val memo = buildJsonObject {
                manga.memo.forEach { (key, value) -> if (key != MEMO_KEY) put(key, value) }
                put(
                    MEMO_KEY,
                    buildJsonObject {
                        put("destination", destination.key)
                        put(
                            "names",
                            buildJsonArray {
                                names.forEach { add(JsonPrimitive(it)) }
                            },
                        )
                    },
                )
            }
            mangaRepository.updateRemote(manga.remoteUpdateWithMemo(memo))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not record category.txt state for manga $mangaId" }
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

    private sealed interface Mode {
        data object Ensure : Mode
        data class Import(val createIfAbsent: Boolean) : Mode
    }

    private sealed interface ReadResult {
        data class Present(val text: String) : ReadResult

        /** The folder exists and category.txt is not in it. */
        data object Absent : ReadResult

        /** The folder itself could not be confirmed; never treated as deletion. */
        data object Unknown : ReadResult
    }

    private sealed interface CategoryDestination {
        /** Identity recorded in the memo; a different destination is a different file. */
        val key: String

        data class Ftp(val directoryUrl: String) : CategoryDestination {
            override val key: String get() = "ftp:$directoryUrl"
        }

        data class LocalDir(val directory: File) : CategoryDestination {
            override val key: String get() = "local:${directory.absolutePath}"
        }

        data class DefaultDownloads(val mangaTitle: String, val source: Source) :
            CategoryDestination {
            override val key: String get() = "default:${source.id}:$mangaTitle"
        }

        data class LocalSourceDir(val name: String) : CategoryDestination {
            override val key: String get() = "localsource:$name"
        }
    }

    companion object {
        const val MEMO_KEY = "mihon_local_category_file"
        private const val MAX_CATEGORY_BYTES = 1024L * 1024
    }
}
