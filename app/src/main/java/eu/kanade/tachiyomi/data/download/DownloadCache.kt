package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.util.AtomicFile
import androidx.core.net.toUri
import androidx.core.util.writeBytes
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.custom.DownloadDestinationResolver
import eu.kanade.tachiyomi.data.remoteftp.FtpDownloadDestination
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Contextual
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import java.io.File
import java.security.MessageDigest
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * Cache where we dump the downloads directory from the filesystem. This class is needed because
 * directory checking is expensive and it slows down the app. The cache is invalidated by the time
 * defined in [renewInterval] as we don't have any control over the filesystem and the user can
 * delete the folders at any time without the app noticing.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadCache(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val provider: DownloadProvider,
    private val sourceManager: SourceManager,
    private val storageManager: StorageManager,
    private val ftpDownloadDestination: FtpDownloadDestination,
    private val downloadPreferences: DownloadPreferences,
) {

    private val _changes: Channel<Unit> = Channel(Channel.UNLIMITED)
    val changes = _changes.receiveAsFlow()
        .onStart { emit(Unit) }
        .shareIn(scope, SharingStarted.Lazily, 1)

    /**
     * The interval after which this cache should be invalidated. 1 hour shouldn't cause major
     * issues, as the cache is only used for UI feedback.
     */
    private val renewInterval = 1.hours.inWholeMilliseconds

    /**
     * The last time the cache was refreshed.
     */
    private var lastRenew = 0L
    private var renewalJob: Job? = null
    private var updateDiskCacheJob: Job? = null
    private val initJob: Job

    private val _isInitializing = MutableStateFlow(false)
    val isInitializing = _isInitializing
        .debounce(1.seconds) // Don't notify if it finishes quickly enough
        .stateIn(scope, SharingStarted.WhileSubscribed(), false)

    // The app's own index cache inside cacheDir; deleting/rewriting it is
    // the isolated-cache exception to the never-delete rule and can never
    // touch chapters, folders or indexes in user storage.
    private val diskCacheFile: AtomicFile
        get() = AtomicFile(File(context.cacheDir, "dl_index_cache_v3"))

    private val protoBuf = ProtoBuf {
        serializersModule = SerializersModule {
            // Registered as non-null, but decodes an unresolvable uri to null so only that dir is dropped
            @Suppress("UNCHECKED_CAST")
            contextual(UniFile::class, UniFileAsStringSerializer(context) as KSerializer<UniFile>)
        }
    }

    private val rootDownloadsDirMutex = Mutex()

    @Volatile
    private var rootDownloadsDir = RootDirectory(null)

    init {
        // Attempt to read cache file
        initJob = scope.launch(Dispatchers.IO) {
            rootDownloadsDirMutex.withLock {
                try {
                    if (diskCacheFile.baseFile.exists()) {
                        val diskCache = diskCacheFile.openRead().use {
                            protoBuf.decodeFromByteArray<RootDirectory>(it.readBytes())
                        }
                        // An index built for another destination (global path, FTP
                        // destination or storage folder) describes folders the
                        // downloads no longer go to, so it is discarded instead
                        // of being served until the next renewal.
                        val sameDestination = diskCache.destinationFingerprint ==
                            currentDestinationFingerprint() &&
                            (diskCache.dir == null ||
                                diskCache.dir.uri.toString() ==
                                storageManager.getDownloadsDirectory()?.uri?.toString())
                        if (sameDestination) {
                            rootDownloadsDir = diskCache
                            // Freshness is measured from when the index was
                            // built, not from when it was read back.
                            lastRenew = minOf(diskCache.savedAtMillis, System.currentTimeMillis())
                        } else {
                            diskCacheFile.delete()
                        }
                    }
                } catch (e: Throwable) {
                    logcat(LogPriority.ERROR, e) { "Failed to initialize from disk cache" }
                    diskCacheFile.delete()
                }
            }
        }

        storageManager.changes
            .onEach { invalidateCache() }
            .launchIn(scope)

        // The per-manga override lives in the manga memo, not in preferences,
        // so only the global path and the FTP destination can be observed here.
        combine(
            downloadPreferences.libraryGlobalPath.changes(),
            downloadPreferences.ftpDownloadDestinationUrl.changes(),
        ) { globalPath, ftpUrl -> destinationFingerprint(globalPath, ftpUrl) }
            .distinctUntilChanged()
            .drop(1)
            .onEach { invalidateCache() }
            .launchIn(scope)
    }

    private fun currentDestinationFingerprint(): String = destinationFingerprint(
        downloadPreferences.libraryGlobalPath.get(),
        downloadPreferences.ftpDownloadDestinationUrl.get(),
    )

    /**
     * The indexed root, or null while it still describes a previous
     * destination and the renewal triggered by the change hasn't replaced it.
     */
    private fun indexedRoot(): RootDirectory? =
        rootDownloadsDir.takeIf { it.destinationFingerprint == currentDestinationFingerprint() }

    /**
     * Returns the ids of the downloaded chapters among the given chapters of one manga.
     *
     * @param chapters the chapters to query, all of the same manga.
     * @param mangaTitle the title of the manga to query.
     * @param sourceId the id of the source of the chapters.
     */
    fun getDownloadedChapterIds(chapters: List<Chapter>, mangaTitle: String, sourceId: Long): Set<Long> {
        renewCache()

        val root = indexedRoot()
        val remoteChapterUrls = root?.remoteChapterUrlsByManga?.get(remoteMangaKey(sourceId, mangaTitle)).orEmpty()
        val remoteIds = chapters.asSequence()
            .filter {
                ftpDownloadDestination.isRemoteDownloaded(it.memo) ||
                    DownloadDestinationResolver.isLocalDownloaded(it.memo) ||
                    it.url in remoteChapterUrls
            }
            .mapTo(HashSet()) { it.id }

        val mangaDir = root?.sourceDirs?.get(sourceId)?.mangaDirs?.get(provider.getMangaDirName(mangaTitle))
        if (mangaDir == null || mangaDir.chapterDirs.isEmpty()) return remoteIds

        remoteIds += chapters
            .filter { chapter ->
                provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                    .any { it in mangaDir.chapterDirs }
            }
            .mapTo(HashSet()) { it.id }
        return remoteIds
    }

    /**
     * Returns true if the chapter is downloaded.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param chapterUrl the url of the chapter to query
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
        renewCache()

        val root = indexedRoot() ?: return false
        if (chapterUrl in root.remoteChapterUrlsByManga[remoteMangaKey(sourceId, mangaTitle)].orEmpty()) {
            return true
        }

        val sourceDir = root.sourceDirs[sourceId]
        if (sourceDir != null) {
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(mangaTitle)]
            if (mangaDir != null) {
                return provider.getValidChapterDirNames(
                    chapterName,
                    chapterScanlator,
                    chapterUrl,
                ).any { it in mangaDir.chapterDirs }
            }
        }
        return false
    }

    /**
     * Returns the amount of downloaded chapters.
     */
    fun getTotalDownloadCount(): Int {
        renewCache()

        val root = indexedRoot() ?: return 0
        // The disk index stores a folder shared by several ids once per id
        val localCount = root.sourceDirs.values.distinctBy { it.dir?.uri }.sumOf { sourceDir ->
            sourceDir.mangaDirs.values.sumOf { mangaDir ->
                mangaDir.chapterDirs.size
            }
        }
        return localCount + root.remoteChapterUrlsByManga.values.sumOf { it.size }
    }

    /**
     * Returns the amount of downloaded chapters for a manga.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCount(manga: Manga): Int {
        renewCache()

        val root = indexedRoot() ?: return 0
        val sourceDir = root.sourceDirs[manga.source]
        val localCount = if (sourceDir != null) {
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(manga.title)]
            mangaDir?.chapterDirs?.size ?: 0
        } else {
            0
        }
        return localCount + root.remoteChapterUrlsByManga[remoteMangaKey(manga.source, manga.title)].orEmpty().size
    }

    /**
     * Returns the amount of downloaded chapters for each of the given manga, keyed by manga id.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCounts(manga: List<Manga>): Map<Long, Int> {
        renewCache()

        val root = indexedRoot()
        val sourceDirs = root?.sourceDirs.orEmpty()
        return manga.associate {
            val mangaDirs = sourceDirs[it.source]?.mangaDirs
            // Building the directory name is the costly part, so it's skipped for sources without downloads
            val mangaDir = if (mangaDirs.isNullOrEmpty()) {
                null
            } else {
                mangaDirs[provider.getMangaDirName(it.title)]
            }
            val remoteCount = root?.remoteChapterUrlsByManga?.get(remoteMangaKey(it.source, it.title)).orEmpty().size
            it.id to ((mangaDir?.chapterDirs?.size ?: 0) + remoteCount)
        }
    }

    /**
     * Adds a chapter that has just been download to this cache.
     *
     * @param chapterDirName the downloaded chapter's directory name.
     * @param mangaUniFile the directory of the manga.
     * @param manga the manga of the chapter.
     */
    suspend fun addChapter(chapterDirName: String, mangaUniFile: UniFile, manga: Manga) {
        rootDownloadsDirMutex.withLock {
            stampDestinationIfUnindexed()
            // Retrieve the cached source directory or cache a new one
            var sourceDir = rootDownloadsDir.sourceDirs[manga.source]
            if (sourceDir == null) {
                val source = sourceManager.get(manga.source) ?: return
                // Downloads to a per-manga override/global folder live outside the
                // standard downloads directory; register the manga folder's parent
                // so the chapter still counts as downloaded in this session. The
                // chapter memo marker keeps it recognized across restarts.
                val sourceUniFile = provider.findSourceDir(source) ?: mangaUniFile
                sourceDir = SourceDirectory(sourceUniFile)
                rootDownloadsDir.sourceDirs += manga.source to sourceDir
            }

            // Retrieve the cached manga directory or cache a new one
            val mangaDirName = provider.getMangaDirName(manga.title)
            var mangaDir = sourceDir.mangaDirs[mangaDirName]
            if (mangaDir == null) {
                mangaDir = MangaDirectory(mangaUniFile)
                sourceDir.mangaDirs += mangaDirName to mangaDir
            }

            // Save the chapter directory
            mangaDir.chapterDirs += chapterDirName
        }

        notifyChanges()
    }

    /** Records a chapter whose CBZ was committed to the configured FTP destination. */
    suspend fun addRemoteChapter(manga: Manga, chapter: Chapter) {
        val key = remoteMangaKey(manga.source, manga.title)
        rootDownloadsDirMutex.withLock {
            stampDestinationIfUnindexed()
            rootDownloadsDir.remoteChapterUrlsByManga = rootDownloadsDir.remoteChapterUrlsByManga.toMutableMap().apply {
                put(key, get(key).orEmpty() + chapter.url)
            }
        }
        notifyChanges()
    }

    /**
     * Removes a chapter that has been deleted from this cache.
     *
     * @param chapter the chapter to remove.
     * @param manga the manga of the chapter.
     */
    suspend fun removeChapter(chapter: Chapter, manga: Manga) {
        rootDownloadsDirMutex.withLock {
            val key = remoteMangaKey(manga.source, manga.title)
            rootDownloadsDir.remoteChapterUrlsByManga[key]?.let { remoteUrls ->
                val updatedRemoteUrls = remoteUrls - chapter.url
                rootDownloadsDir.remoteChapterUrlsByManga =
                    rootDownloadsDir.remoteChapterUrlsByManga.toMutableMap().apply {
                        if (updatedRemoteUrls.isEmpty()) {
                            remove(key)
                        } else {
                            put(key, updatedRemoteUrls)
                        }
                    }
            }
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return@withLock
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(manga.title)] ?: return@withLock
            mangaDir.chapterDirs -=
                provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url).toSet()
        }

        notifyChanges()
    }

    /** Notifies download-state observers after an FTP upload has been committed. */
    fun notifyRemoteDownloadChanged() {
        notifyChanges()
    }

    /**
     * Removes a list of chapters that have been deleted from this cache.
     *
     * @param chapters the list of chapter to remove.
     * @param manga the manga of the chapter.
     */
    suspend fun removeChapters(chapters: List<Chapter>, manga: Manga) {
        rootDownloadsDirMutex.withLock {
            val key = remoteMangaKey(manga.source, manga.title)
            rootDownloadsDir.remoteChapterUrlsByManga[key]?.let { remoteUrls ->
                val updatedRemoteUrls = remoteUrls - chapters.map { it.url }.toSet()
                rootDownloadsDir.remoteChapterUrlsByManga =
                    rootDownloadsDir.remoteChapterUrlsByManga.toMutableMap().apply {
                        if (updatedRemoteUrls.isEmpty()) {
                            remove(key)
                        } else {
                            put(key, updatedRemoteUrls)
                        }
                    }
            }
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return@withLock
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(manga.title)] ?: return@withLock
            mangaDir.chapterDirs -= chapters
                .flatMap { provider.getValidChapterDirNames(it.name, it.scanlator, it.url) }
                .toSet()
        }

        notifyChanges()
    }

    /**
     * Removes a manga that has been deleted from this cache.
     *
     * @param manga the manga to remove.
     */
    suspend fun removeManga(manga: Manga) {
        rootDownloadsDirMutex.withLock {
            rootDownloadsDir.remoteChapterUrlsByManga -= remoteMangaKey(manga.source, manga.title)
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return@withLock
            val mangaDirName = provider.getMangaDirName(manga.title)
            if (sourceDir.mangaDirs.containsKey(mangaDirName)) {
                sourceDir.mangaDirs -= mangaDirName
            }
        }

        notifyChanges()
    }

    /**
     * Renames a manga in this cache.
     *
     * @param manga the manga being renamed.
     * @param mangaUniFile the manga's new directory.
     * @param newTitle the manga's new title.
     */
    suspend fun renameManga(manga: Manga, mangaUniFile: UniFile, newTitle: String) {
        rootDownloadsDirMutex.withLock {
            val oldRemoteKey = remoteMangaKey(manga.source, manga.title)
            val newRemoteKey = remoteMangaKey(manga.source, newTitle)
            rootDownloadsDir.remoteChapterUrlsByManga[oldRemoteKey]?.let { remoteUrls ->
                rootDownloadsDir.remoteChapterUrlsByManga = rootDownloadsDir.remoteChapterUrlsByManga.toMutableMap().apply {
                    remove(oldRemoteKey)
                    put(newRemoteKey, get(newRemoteKey).orEmpty() + remoteUrls)
                }
            }
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return@withLock
            val oldMangaDirName = provider.getMangaDirName(manga.title)
            var oldChapterDirs: Set<String>? = null
            // Save the old name's cached chapter dirs
            if (sourceDir.mangaDirs.containsKey(oldMangaDirName)) {
                oldChapterDirs = sourceDir.mangaDirs[oldMangaDirName]?.chapterDirs
                sourceDir.mangaDirs -= oldMangaDirName
            }

            // Retrieve/create the cached manga directory for new name
            val newMangaDirName = provider.getMangaDirName(newTitle)
            var mangaDir = sourceDir.mangaDirs[newMangaDirName]
            if (mangaDir == null) {
                mangaDir = MangaDirectory(mangaUniFile)
                sourceDir.mangaDirs += newMangaDirName to mangaDir
            }

            // Add the old chapters to new name's cache
            if (!oldChapterDirs.isNullOrEmpty()) {
                mangaDir.chapterDirs += oldChapterDirs
            }
        }

        notifyChanges()
    }

    suspend fun removeSource(source: Source) {
        rootDownloadsDirMutex.withLock {
            rootDownloadsDir.sourceDirs -= source.id
            val remoteKeyPrefix = "${source.id}:"
            rootDownloadsDir.remoteChapterUrlsByManga =
                rootDownloadsDir.remoteChapterUrlsByManga.filterKeys { !it.startsWith(remoteKeyPrefix) }
        }

        notifyChanges()
    }

    fun invalidateCache() {
        lastRenew = 0L
        renewalJob?.cancel()
        updateDiskCacheJob?.cancel()
        renewCache(deleteDiskCache = true)
    }

    // Only an empty fingerprint is stamped: a root indexed for a previous
    // destination keeps its fingerprint so queries keep ignoring it.
    private fun stampDestinationIfUnindexed() {
        if (rootDownloadsDir.destinationFingerprint.isEmpty()) {
            rootDownloadsDir.destinationFingerprint = currentDestinationFingerprint()
        }
    }

    /**
     * Renews the downloads cache.
     */
    private fun renewCache(deleteDiskCache: Boolean = false) {
        // Avoid renewing cache if in the process nor too often
        if (lastRenew + renewInterval >= System.currentTimeMillis() || renewalJob?.isActive == true) {
            return
        }

        renewalJob = scope.launch(Dispatchers.IO) {
            // The disk index is older than this scan and would replace it if read afterwards
            initJob.join()
            if (deleteDiskCache) diskCacheFile.delete()

            if (lastRenew == 0L) {
                _isInitializing.emit(true)
            }

            // Try to wait until extensions and sources have loaded
            var sources = emptyList<Source>()
            withTimeoutOrNull(30.seconds) {
                sources = getSources()
            }

            // A stored stub can share its name with an installed source, so a folder can belong to several ids
            val sourceIdsByDirName = sources.groupBy({ provider.getSourceDirName(it).lowercase() }, { it.id })

            val fingerprint = currentDestinationFingerprint()
            rootDownloadsDirMutex.withLock {
                val updatedRootDir = RootDirectory(
                    storageManager.getDownloadsDirectory(),
                    // Remote chapters indexed under a previous destination
                    // don't exist at the new one; only carry them over when
                    // the destination didn't change.
                    remoteChapterUrlsByManga = if (
                        rootDownloadsDir.destinationFingerprint == fingerprint
                    ) {
                        rootDownloadsDir.remoteChapterUrlsByManga
                    } else {
                        emptyMap()
                    },
                    destinationFingerprint = fingerprint,
                )

                updatedRootDir.sourceDirs = updatedRootDir.dir?.listFiles().orEmpty()
                    .filter { it.isDirectory && !it.name.isNullOrBlank() }
                    .flatMap { dir ->
                        val sourceDir = SourceDirectory(dir)
                        sourceIdsByDirName[dir.name!!.lowercase()].orEmpty().map { it to sourceDir }
                    }
                    .toMap()

                updatedRootDir.sourceDirs.values.distinct().map { sourceDir ->
                    async {
                        sourceDir.mangaDirs = sourceDir.dir?.listFiles().orEmpty()
                            .filter { it.isDirectory && !it.name.isNullOrBlank() }
                            .associate { it.name!! to MangaDirectory(it) }

                        sourceDir.mangaDirs.values.forEach { mangaDir ->
                            val chapterDirs = mangaDir.dir?.listFiles().orEmpty()
                                .mapNotNull {
                                    when {
                                        // Ignore incomplete downloads
                                        it.name?.endsWith(Downloader.TMP_DIR_SUFFIX) == true -> null
                                        // Folder of images
                                        it.isDirectory -> it.name
                                        // CBZ files
                                        it.isFile && it.extension == "cbz" -> it.nameWithoutExtension
                                        // Anything else is irrelevant
                                        else -> null
                                    }
                                }
                                .toSet()

                            mangaDir.chapterDirs = chapterDirs
                        }
                    }
                }
                    .awaitAll()

                updatedRootDir.savedAtMillis = System.currentTimeMillis()
                rootDownloadsDir = updatedRootDir
            }

            _isInitializing.emit(false)
        }.also {
            it.invokeOnCompletion(onCancelling = true) { exception ->
                if (exception != null && exception !is CancellationException) {
                    logcat(LogPriority.ERROR, exception) { "DownloadCache: failed to create cache" }
                }
                // A cancelled renewal (e.g. from invalidateCache) must not hold off the one replacing it
                if (exception !is CancellationException) lastRenew = System.currentTimeMillis()
                notifyChanges()
            }
        }

        // Mainly to notify the indexing notifier UI
        notifyChanges()
    }

    private suspend fun getSources(): List<Source> {
        return sourceManager.getOnlineSources() + sourceManager.getStubSources()
    }

    private fun remoteMangaKey(sourceId: Long, mangaTitle: String): String =
        "$sourceId:${provider.getMangaDirName(mangaTitle)}"

    private fun notifyChanges() {
        _changes.trySend(Unit)
        updateDiskCache()
    }

    private fun updateDiskCache() {
        updateDiskCacheJob?.cancel()
        updateDiskCacheJob = scope.launch(Dispatchers.IO) {
            delay(1.seconds)
            val bytes = rootDownloadsDirMutex.withLock {
                // Never persist an index of a previous destination over the
                // current one; it would only be discarded on the next start.
                if (rootDownloadsDir.destinationFingerprint != currentDestinationFingerprint()) {
                    return@launch
                }
                protoBuf.encodeToByteArray(rootDownloadsDir.persistableCopy())
            }
            ensureActive()
            try {
                diskCacheFile.writeBytes(bytes)
            } catch (e: Throwable) {
                logcat(
                    priority = LogPriority.ERROR,
                    throwable = e,
                    message = { "Failed to write disk cache file" },
                )
            }
        }
    }

    /**
     * Copy safe to persist: manga folders registered from a per-manga
     * override or the global path live outside the indexed downloads
     * directory and are dropped, so changing or removing the override can't
     * resurrect them from the disk index on the next start. Their chapters
     * stay recognized through the chapter memo marker.
     */
    private fun RootDirectory.persistableCopy(): RootDirectory = RootDirectory(
        dir = dir,
        sourceDirs = sourceDirs
            .filterValues { sourceDir ->
                isUriUnder(sourceDir.dir?.uri?.toString(), dir?.uri?.toString())
            }
            .mapValues { (_, sourceDir) ->
                SourceDirectory(
                    dir = sourceDir.dir,
                    mangaDirs = sourceDir.mangaDirs.filterValues { mangaDir ->
                        isUriUnder(mangaDir.dir?.uri?.toString(), sourceDir.dir?.uri?.toString())
                    },
                )
            },
        remoteChapterUrlsByManga = remoteChapterUrlsByManga,
        destinationFingerprint = destinationFingerprint,
        savedAtMillis = savedAtMillis,
    )

    companion object {
        /**
         * Identifies the destination configuration an index was built for.
         * Hashed so the stored index doesn't carry the raw paths or URLs.
         */
        internal fun destinationFingerprint(globalPath: String, ftpDestinationUrl: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$globalPath\u0000$ftpDestinationUrl".toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        internal fun isUriUnder(childUri: String?, parentUri: String?): Boolean {
            if (childUri == null || parentUri == null) return childUri == parentUri
            val parent = parentUri.trimEnd('/')
            return childUri == parent || childUri.startsWith("$parent/") ||
                childUri.startsWith("$parent%2F", ignoreCase = true)
        }
    }
}

/**
 * Class to store the files under the root downloads directory.
 */
@Serializable
private class RootDirectory(
    @Contextual
    val dir: UniFile?,
    @Volatile
    var sourceDirs: Map<Long, SourceDirectory> = mapOf(),
    @Volatile
    var remoteChapterUrlsByManga: Map<String, Set<String>> = mapOf(),
    // Empty in indexes written before destination fingerprinting; those are discarded on load
    @Volatile
    var destinationFingerprint: String = "",
    @Volatile
    var savedAtMillis: Long = 0L,
)

/**
 * Class to store the files under a source directory.
 */
@Serializable
private class SourceDirectory(
    @Contextual
    val dir: UniFile?,
    @Volatile
    var mangaDirs: Map<String, MangaDirectory> = mapOf(),
)

/**
 * Class to store the files under a manga directory.
 */
@Serializable
private class MangaDirectory(
    @Contextual
    val dir: UniFile?,
    // Replaced rather than changed in place, so the lock-free lookups always read a consistent set
    @Volatile
    var chapterDirs: Set<String> = emptySet(),
)

private class UniFileAsStringSerializer(private val context: Context) : KSerializer<UniFile?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("UniFile", PrimitiveKind.STRING)

    // Null fields are skipped by ProtoBuf before reaching this serializer
    override fun serialize(encoder: Encoder, value: UniFile?) {
        encoder.encodeString(value!!.uri.toString())
    }

    override fun deserialize(decoder: Decoder): UniFile? {
        return UniFile.fromUri(context, decoder.decodeString().toUri())
    }
}
