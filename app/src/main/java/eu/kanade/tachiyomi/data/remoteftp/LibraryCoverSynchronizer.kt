package eu.kanade.tachiyomi.data.remoteftp

import android.content.Context
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Size
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.custom.DownloadDestinationResolver
import eu.kanade.tachiyomi.data.custom.MangaMetadataFiles
import eu.kanade.tachiyomi.data.custom.MangaSyncSynchronizer
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Keeps the library cover as `cover.jpg` in the manga's download folder, so the FTP
 * destination and the local downloads directory behave the same:
 * `<destination>/downloads/<source>/<manga>/cover.jpg`, next to the chapters.
 *
 * The destination file is authoritative once it exists. An automatic (online) cover is
 * only written when no `cover.jpg` is there yet and never overwrites it; a custom cover
 * set by the user replaces it. When the cover cache is missing (cache cleared, app
 * reinstalled), the destination file is read back into the cache instead of downloading
 * the online cover again.
 *
 * FTP credentials never appear here: canonical URLs carry none and the FTP reader/writer
 * resolve them from [FtpCredentialStore].
 */
@Inject
@SingleIn(AppScope::class)
class LibraryCoverSynchronizer(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val mangaRepository: MangaRepository,
    private val sourceManager: SourceManager,
    private val remoteWriter: FtpRemoteWriter,
    private val remoteAccess: FtpRemoteAccess,
    private val downloadProvider: DownloadProvider,
    private val coverCache: CoverCache,
    private val destinationResolver: DownloadDestinationResolver,
    private val mangaSyncSynchronizer: MangaSyncSynchronizer,
) {
    private val lock = Any()
    private val queuedFiles = mutableMapOf<Long, String>()
    private val mangaLocks = mutableMapOf<Long, Mutex>()

    /**
     * Writes [file] to the destination `cover.jpg` in the background.
     *
     * Automatic covers ([customCover] and [force] both false) never overwrite an existing
     * destination file. A custom cover replaces a different destination file, and [force]
     * (the user just picked a new custom cover) does the same without waiting for a display.
     */
    fun enqueue(manga: Manga, file: File, customCover: Boolean = false, force: Boolean = false) {
        if (!manga.favorite || !file.isFile) return
        enqueue(manga.id, file, customCover, force) { manga }
    }

    fun enqueue(mangaId: Long, file: File, customCover: Boolean = false, force: Boolean = false) {
        if (!file.isFile) return
        enqueue(mangaId, file, customCover, force) { mangaRepository.getMangaById(mangaId) }
    }

    private fun enqueue(
        mangaId: Long,
        file: File,
        customCover: Boolean,
        force: Boolean,
        getManga: suspend () -> Manga?,
    ) {
        val fileKey = "${file.absolutePath}:${file.length()}:${file.lastModified()}:$customCover:$force"
        synchronized(lock) {
            if (!force && queuedFiles[mangaId] == fileKey) return
            queuedFiles[mangaId] = fileKey
        }

        scope.launch(Dispatchers.IO) {
            var succeeded = false
            try {
                mangaLock(mangaId).withLock {
                    if (synchronized(lock) { queuedFiles[mangaId] != fileKey }) return@withLock
                    val manga = getManga()?.takeIf { it.favorite } ?: return@withLock
                    val source = sourceManager.get(manga.source) ?: return@withLock
                    writeCover(manga, source, file, customCover, force)
                    succeeded = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logcat(LogPriority.ERROR) { "Library cover write failed for manga $mangaId" }
            } finally {
                synchronized(lock) {
                    if (!succeeded && queuedFiles[mangaId] == fileKey) {
                        queuedFiles.remove(mangaId)
                    }
                }
            }
        }
    }

    /**
     * Makes sure a manga that just entered the library has its `cover.jpg` in the
     * destination, without waiting for the cover to be displayed or a chapter downloaded:
     * an existing destination file is imported, a cached/custom cover is written out, and
     * otherwise the online cover is fetched through Coil (which writes it to the cover
     * cache and enqueues the destination write) and then written out.
     */
    fun enqueueEnsureCover(mangaId: Long) {
        // sync.txt is created/imported together with cover.jpg and the
        // metadata files when a manga enters the library.
        mangaSyncSynchronizer.enqueueEnsure(mangaId)
        scope.launch(Dispatchers.IO) {
            try {
                ensureCover(mangaId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logcat(LogPriority.ERROR) { "Library cover sync failed for manga $mangaId" }
            }
            try {
                ensureMetadataFiles(mangaId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logcat(LogPriority.ERROR) { "Library metadata export failed for manga $mangaId" }
            }
        }
    }

    /**
     * Keeps `sinopse.txt` and `others.txt` next to `cover.jpg` when a manga
     * enters the library or its folder changes, following the cover rule: an
     * existing file is imported (synopsis/author/artist mounted from it) and
     * never overwritten; a missing file is written from the online metadata.
     * Only extension manga are exported; local/FTP/SMB manga already keep (and
     * import) these files in their own folder.
     */
    private suspend fun ensureMetadataFiles(mangaId: Long) {
        val manga = mangaRepository.getMangaById(mangaId)?.takeIf { it.favorite } ?: return
        if (manga.url.startsWith("ftp://", ignoreCase = true) ||
            manga.url.startsWith("smb://", ignoreCase = true)
        ) {
            return
        }
        val source = sourceManager.get(manga.source) ?: return
        val coverDestination = resolveDestination(manga, source) ?: return
        mangaLock(mangaId).withLock {
            // The manga folder exists from the moment the manga enters the
            // library, even when there is no synopsis/metadata to export yet
            // (both contents null): create downloads/<extension>/<manga>
            // explicitly instead of only as a side effect of writing a file.
            ensureDestinationDirectory(coverDestination)
            // Files already in the folder are authoritative: mount synopsis,
            // author, artist and the rest from them instead of overwriting.
            val existingSinopse = readMetadataFile(coverDestination, MangaMetadataFiles.SINOPSE_FILE_NAME)
            val existingOthers = readMetadataFile(coverDestination, MangaMetadataFiles.OTHERS_FILE_NAME)
            if (existingSinopse != null || existingOthers != null) {
                val parsed = MangaMetadataFiles.parse(existingSinopse, existingOthers)
                val current = mangaRepository.getMangaById(mangaId)
                MangaMetadataFiles.updateFor(current, parsed)?.let { update ->
                    mangaRepository.updateRemote(update)
                }
            }
            // Export whichever file is still missing, from the freshest data.
            val fresh = mangaRepository.getMangaById(mangaId)
            val files = listOf(
                MangaMetadataFiles.SINOPSE_FILE_NAME to
                    (existingSinopse ?: MangaMetadataFiles.formatSinopse(fresh)),
                MangaMetadataFiles.OTHERS_FILE_NAME to
                    (existingOthers ?: MangaMetadataFiles.formatOthers(fresh)),
            )
            files.forEach { (fileName, content) ->
                if (content == null) return@forEach
                writeMetadataFileIfAbsent(coverDestination, fileName, content)
            }
        }
    }

    /** Existing metadata file content in the destination, or null when absent/unreadable. */
    private suspend fun readMetadataFile(
        coverDestination: CoverDestination,
        fileName: String,
    ): String? {
        return try {
            when (coverDestination) {
                is CoverDestination.Ftp -> {
                    val targetUrl = metadataFtpUrl(coverDestination, fileName)
                    val size = remoteWriter.fileSize(targetUrl)
                    if (size == null || size == 0L) {
                        null
                    } else {
                        remoteAccess.readSmallFile(targetUrl, MAX_METADATA_BYTES)
                            .toString(Charsets.UTF_8)
                    }
                }
                is CoverDestination.Local -> {
                    val mangaDir = downloadProvider.findMangaDir(
                        coverDestination.mangaTitle,
                        coverDestination.source,
                    ) ?: return null
                    val file = mangaDir.findFile(fileName) ?: return null
                    if (!file.exists() || file.length() == 0L) return null
                    file.openInputStream().use { readLimitedMetadata(it) }
                }
                is CoverDestination.LocalDir -> {
                    val file = File(coverDestination.directory, fileName)
                    if (!file.isFile || file.length() == 0L || file.length() > MAX_METADATA_BYTES) {
                        null
                    } else {
                        file.readText(Charsets.UTF_8)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun readLimitedMetadata(input: InputStream): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_METADATA_BYTES) return null
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name()).takeIf(String::isNotEmpty)
    }

    private fun metadataFtpUrl(coverDestination: CoverDestination.Ftp, fileName: String): String =
        ftpSiblingUrl(coverDestination.url, fileName)

    private suspend fun writeMetadataFileIfAbsent(
        coverDestination: CoverDestination,
        fileName: String,
        content: String,
    ) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        when (coverDestination) {
            is CoverDestination.Ftp -> {
                val targetUrl = metadataFtpUrl(coverDestination, fileName)
                // If existence cannot be checked, abort rather than overwrite.
                val size = remoteWriter.fileSize(targetUrl)
                if (size != null && size > 0L) return
                ByteArrayInputStream(bytes).use {
                    remoteWriter.uploadFile(targetUrl, it, overwrite = false)
                }
            }
            is CoverDestination.Local -> {
                val mangaDir = downloadProvider.getMangaDir(
                    coverDestination.mangaTitle,
                    coverDestination.source,
                ).getOrThrow()
                val existing = mangaDir.findFile(fileName)
                if (existing != null && existing.length() > 0L) return
                val file = existing ?: mangaDir.createFile(fileName)
                    ?: throw IOException("Could not create destination metadata file")
                file.openOutputStream().use { it.write(bytes) }
            }
            is CoverDestination.LocalDir -> {
                val directory = coverDestination.directory
                ensureLocalDirectory(directory)
                val file = File(directory, fileName)
                if (file.isFile && file.length() > 0L) return
                // createNewFile keeps the never-overwrite rule if the file
                // appeared after the existence check.
                if (!file.exists() && !file.createNewFile()) return
                if (file.length() > 0L) return
                file.writeBytes(bytes)
            }
        }
    }

    /**
     * Ensures cover.jpg, sinopse.txt and others.txt for every library manga.
     * Used after the global library path is set or changed, so the new default
     * destination is populated (and existing files there are imported) without
     * waiting for each manga to be re-added. Runs in the background.
     */
    fun enqueueEnsureCoverForLibrary() {
        scope.launch(Dispatchers.IO) {
            val favorites = try {
                mangaRepository.getFavorites()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logcat(LogPriority.ERROR) { "Library cover sync could not list favorites" }
                return@launch
            }
            favorites.forEach { manga ->
                mangaSyncSynchronizer.enqueueEnsure(manga.id)
                try {
                    ensureCover(manga.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    logcat(LogPriority.ERROR) { "Library cover sync failed for manga ${manga.id}" }
                }
                try {
                    ensureMetadataFiles(manga.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    logcat(LogPriority.ERROR) { "Library metadata export failed for manga ${manga.id}" }
                }
            }
        }
    }

    private suspend fun ensureCover(mangaId: Long) {
        val manga = mangaRepository.getMangaById(mangaId)?.takeIf { it.favorite } ?: return
        val source = sourceManager.get(manga.source) ?: return
        val coverDestination = resolveDestination(manga, source) ?: return
        // Create downloads/<extension>/<manga> explicitly, before writing
        // anything and even when there is no cover to write (no custom or
        // cached cover and no thumbnail URL): entering the library is what
        // creates the folder, not a later download or display.
        mangaLock(mangaId).withLock {
            ensureDestinationDirectory(coverDestination)
        }

        val customCoverFile = coverCache.getCustomCoverFile(manga.id)
        if (customCoverFile.isFile) {
            mangaLock(mangaId).withLock {
                writeCover(manga, source, customCoverFile, customCover = true, force = false)
            }
            return
        }

        val coverFile = coverCache.getCoverFile(manga.thumbnailUrl) ?: customCoverFile
        if (importDestinationCover(manga, coverFile) != null) return
        if (coverFile.isFile) {
            mangaLock(mangaId).withLock {
                writeCover(manga, source, coverFile, customCover = false, force = false)
            }
            return
        }
        if (manga.thumbnailUrl.isNullOrBlank()) return

        // Fetch the online cover now instead of waiting for it to be displayed. The fetcher
        // re-checks the destination before going to the network and enqueues the write.
        context.imageLoader.execute(
            ImageRequest.Builder(context)
                .data(manga.copy(favoriteAt = manga.favoriteAt ?: Manga.UNKNOWN_FAVORITE_AT))
                .size(Size.ORIGINAL)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .build(),
        )
        if (coverFile.isFile) {
            mangaLock(mangaId).withLock {
                writeCover(manga, source, coverFile, customCover = false, force = false)
            }
        }
    }

    /**
     * Reads the destination `cover.jpg` back into [targetFile] (the cover cache file).
     * Returns [targetFile] when a valid destination cover was imported, or null when there
     * is none, it is not a readable image, or the destination could not be reached. The
     * caller then falls back to the online cover; the automatic write that follows still
     * refuses to overwrite an existing destination file.
     */
    suspend fun importDestinationCover(manga: Manga?, mangaId: Long?, targetFile: File): File? {
        val currentManga = manga ?: mangaId?.let { mangaRepository.getMangaById(it) } ?: return null
        return importDestinationCover(currentManga, targetFile)
    }

    suspend fun importDestinationCover(manga: Manga, targetFile: File): File? = withContext(Dispatchers.IO) {
        if (!manga.favorite) return@withContext null
        val source = sourceManager.get(manga.source) ?: return@withContext null
        val coverDestination = resolveDestination(manga, source) ?: return@withContext null
        try {
            mangaLock(manga.id).withLock {
                val bytes = readDestinationCover(coverDestination) ?: return@withLock null
                if (ImageUtil.findImageType { ByteArrayInputStream(bytes) } == null) {
                    return@withLock null
                }
                writeAtomically(targetFile, bytes)
                targetFile
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            logcat(LogPriority.WARN) { "Could not read destination cover for manga ${manga.id}" }
            null
        }
    }

    private suspend fun writeCover(
        manga: Manga,
        source: Source,
        file: File,
        customCover: Boolean,
        force: Boolean,
    ) {
        val coverDestination = resolveDestination(manga, source) ?: return
        // If the existence check itself fails (e.g. FTP unreachable), abort instead of
        // risking overwriting a destination cover that could not be checked.
        val destinationExists = destinationCoverExists(coverDestination)
        val sameContent = destinationExists && (customCover || force) &&
            readDestinationCover(coverDestination)?.let { sha256(it) == file.sha256() } == true
        val decision = writeDecision(
            destinationExists = destinationExists,
            sameContent = sameContent,
            customCover = customCover,
            force = force,
        )
        if (decision == WriteDecision.SKIP) return
        writeDestinationCover(coverDestination, file, overwrite = customCover || force)
    }

    private fun resolveDestination(manga: Manga, source: Source): CoverDestination? {
        // Local manga already keep cover.jpg in their own folder.
        if (source.id == LocalSource.ID) return null
        // An FTP manga keeps cover.jpg in its own folder unless the user
        // explicitly picked another destination (per-manga override or
        // global library path). A leftover legacy FTP destination must not
        // move it into downloads/<extension>/<manga>.
        if (manga.url.startsWith("ftp://", ignoreCase = true) &&
            destinationResolver.overrideValue(manga) == null &&
            destinationResolver.globalPath.isBlank()
        ) {
            return runCatching {
                CoverDestination.Ftp(FtpUrlParser.parse(manga.url).childUrl(COVER_FILE_NAME))
            }.getOrNull()
        }
        // Override, global path and the explicit legacy FTP URL all resolve
        // in the resolver; Default is the local storage downloads directory
        // and never silently becomes FTP.
        return when (val resolved = destinationResolver.resolve(manga, source)) {
            is DownloadDestinationResolver.Destination.Ftp ->
                CoverDestination.Ftp(
                    FtpUrlParser.parse(resolved.mangaDirectoryUrl).childUrl(COVER_FILE_NAME),
                )
            is DownloadDestinationResolver.Destination.Local ->
                CoverDestination.LocalDir(resolved.mangaDirectory)
            DownloadDestinationResolver.Destination.Default ->
                CoverDestination.Local(manga.title, source)
        }
    }

    /**
     * Creates the manga folder (`downloads/<extension>/<manga>` below the
     * destination root, or the override/global manga folder itself) when it
     * does not exist yet. Throws when it cannot be created, so a failed
     * creation is reported instead of leaving the folder silently missing.
     */
    private suspend fun ensureDestinationDirectory(coverDestination: CoverDestination) {
        when (coverDestination) {
            is CoverDestination.Ftp ->
                remoteWriter.ensureDirectory(ftpMangaDirectoryUrl(coverDestination.url))
            is CoverDestination.Local ->
                downloadProvider.getMangaDir(
                    coverDestination.mangaTitle,
                    coverDestination.source,
                ).getOrThrow()
            is CoverDestination.LocalDir ->
                ensureLocalDirectory(coverDestination.directory)
        }
    }

    private suspend fun destinationCoverExists(coverDestination: CoverDestination): Boolean {
        return when (coverDestination) {
            is CoverDestination.Ftp -> {
                val size = remoteWriter.fileSize(coverDestination.url)
                size != null && size > 0L
            }
            is CoverDestination.Local -> {
                val mangaDir = downloadProvider.findMangaDir(
                    coverDestination.mangaTitle,
                    coverDestination.source,
                ) ?: return false
                val coverFile = mangaDir.findFile(COVER_FILE_NAME) ?: return false
                coverFile.exists() && coverFile.length() > 0L
            }
            is CoverDestination.LocalDir -> {
                val coverFile = File(coverDestination.directory, COVER_FILE_NAME)
                coverFile.isFile && coverFile.length() > 0L
            }
        }
    }

    /** Destination cover bytes, or null when no (non-empty) `cover.jpg` exists there. */
    private suspend fun readDestinationCover(coverDestination: CoverDestination): ByteArray? {
        return when (coverDestination) {
            is CoverDestination.Ftp -> {
                val size = remoteWriter.fileSize(coverDestination.url)
                if (size == null || size == 0L) {
                    null
                } else {
                    // Credentials come from the credential store, never from the URL.
                    remoteAccess.readSmallFile(coverDestination.url, MAX_COVER_BYTES)
                        .takeIf { it.isNotEmpty() }
                }
            }
            is CoverDestination.Local -> {
                // Reading must not create downloads/<source>/<manga>/ for manga that have none.
                val mangaDir = downloadProvider.findMangaDir(
                    coverDestination.mangaTitle,
                    coverDestination.source,
                ) ?: return null
                val coverFile = mangaDir.findFile(COVER_FILE_NAME) ?: return null
                if (!coverFile.exists() || coverFile.length() == 0L) return null
                coverFile.openInputStream().use { readLimited(it) }.takeIf { it.isNotEmpty() }
            }
            is CoverDestination.LocalDir -> {
                // Reading must not create the manga folder.
                val coverFile = File(coverDestination.directory, COVER_FILE_NAME)
                if (!coverFile.isFile || coverFile.length() == 0L) return null
                coverFile.inputStream().use { readLimited(it) }.takeIf { it.isNotEmpty() }
            }
        }
    }

    private suspend fun writeDestinationCover(coverDestination: CoverDestination, file: File, overwrite: Boolean) {
        when (coverDestination) {
            is CoverDestination.Ftp -> {
                // Creates downloads/<source>/<manga>/ on the server when missing.
                file.inputStream().use { remoteWriter.uploadFile(coverDestination.url, it, overwrite = overwrite) }
            }
            is CoverDestination.Local -> {
                val mangaDir = downloadProvider.getMangaDir(
                    coverDestination.mangaTitle,
                    coverDestination.source,
                ).getOrThrow()
                val temporaryName = "$COVER_FILE_NAME.${UUID.randomUUID()}.tmp"
                val temporaryFile = mangaDir.createFile(temporaryName)
                    ?: throw IOException("Could not create destination cover file")
                try {
                    temporaryFile.openOutputStream().use { output ->
                        file.inputStream().use { input -> input.copyTo(output) }
                    }
                    val existingCover = mangaDir.findFile(COVER_FILE_NAME)
                    if (existingCover != null && existingCover.length() > 0L && !overwrite) {
                        // Appeared after the existence check; an automatic cover must not replace it.
                        temporaryFile.delete()
                        return
                    }
                    existingCover?.delete()
                    if (!temporaryFile.renameTo(COVER_FILE_NAME)) {
                        throw IOException("Could not finalize destination cover file")
                    }
                } catch (error: Throwable) {
                    temporaryFile.delete()
                    throw error
                }
            }
            is CoverDestination.LocalDir -> {
                val directory = coverDestination.directory
                ensureLocalDirectory(directory)
                val coverFile = File(directory, COVER_FILE_NAME)
                if (coverFile.isFile && coverFile.length() > 0L && !overwrite) return
                val temporaryFile = File(directory, "$COVER_FILE_NAME.${UUID.randomUUID()}.tmp")
                try {
                    file.inputStream().use { input ->
                        temporaryFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (coverFile.isFile && coverFile.length() > 0L && !overwrite) {
                        temporaryFile.delete()
                        return
                    }
                    coverFile.delete()
                    if (!temporaryFile.renameTo(coverFile)) {
                        throw IOException("Could not finalize destination cover file")
                    }
                } catch (error: Throwable) {
                    temporaryFile.delete()
                    throw error
                }
            }
        }
    }

    private fun mangaLock(mangaId: Long): Mutex =
        synchronized(lock) { mangaLocks.getOrPut(mangaId) { Mutex() } }

    private fun writeAtomically(targetFile: File, bytes: ByteArray) {
        targetFile.parentFile?.mkdirs()
        val temporaryFile = File(targetFile.parentFile, "${targetFile.name}.${UUID.randomUUID()}.tmp")
        try {
            temporaryFile.writeBytes(bytes)
            if (!temporaryFile.renameTo(targetFile)) {
                targetFile.delete()
                if (!temporaryFile.renameTo(targetFile)) {
                    throw IOException("Could not write cover cache file")
                }
            }
        } finally {
            temporaryFile.delete()
        }
    }

    private fun readLimited(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_COVER_BYTES) throw IOException("Destination cover exceeds the size limit")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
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
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private sealed interface CoverDestination {
        data class Ftp(val url: String) : CoverDestination
        data class Local(val mangaTitle: String, val source: Source) : CoverDestination

        /** Manga folder from the per-manga override or the global library path. */
        data class LocalDir(val directory: File) : CoverDestination
    }

    internal enum class WriteDecision {
        WRITE,
        SKIP,
    }

    companion object {
        const val COVER_FILE_NAME = "cover.jpg"
        private const val MAX_COVER_BYTES = 64L * 1024 * 1024
        private const val MAX_METADATA_BYTES = 1024L * 1024

        /**
         * Path of the cover below the destination root, identical for the local downloads
         * directory and the FTP destination.
         */
        internal fun coverPathSegments(sourceDirectory: String, mangaDirectory: String): List<String> =
            listOf("downloads", sourceDirectory, mangaDirectory, COVER_FILE_NAME)

        /**
         * Creates [directory] and any missing parents (`downloads/`,
         * the extension folder and the manga folder). An existing directory
         * is left untouched; a path that exists as a file, or a creation
         * that still leaves no directory, throws instead of being skipped.
         */
        internal fun ensureLocalDirectory(directory: File) {
            if (directory.isDirectory) return
            directory.mkdirs()
            if (!directory.isDirectory) {
                throw IOException("Could not create destination manga directory")
            }
        }

        /** Manga folder URL containing the destination `cover.jpg` at [coverUrl]. */
        internal fun ftpMangaDirectoryUrl(coverUrl: String): String {
            val parsed = FtpUrlParser.parse(coverUrl)
            val parentPath = parsed.path.substringBeforeLast('/').ifEmpty { "/" }
            return parsed.canonicalUrl(parentPath)
        }

        /** URL of [fileName] next to the destination `cover.jpg` at [coverUrl]. */
        internal fun ftpSiblingUrl(coverUrl: String, fileName: String): String =
            FtpUrlParser.parse(ftpMangaDirectoryUrl(coverUrl)).childUrl(fileName)

        internal fun writeDecision(
            destinationExists: Boolean,
            sameContent: Boolean,
            customCover: Boolean,
            force: Boolean,
        ): WriteDecision = when {
            !destinationExists -> WriteDecision.WRITE
            sameContent -> WriteDecision.SKIP
            customCover || force -> WriteDecision.WRITE
            // An automatic online cover never replaces the destination cover.jpg.
            else -> WriteDecision.SKIP
        }

        internal fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
