package eu.kanade.tachiyomi.data.custom

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.FileDeletionGuard
import eu.kanade.tachiyomi.data.remotestorage.RemoteArchiveSource
import eu.kanade.tachiyomi.data.remotestorage.RemoteStorageEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.channels.SeekableByteChannel
import java.security.MessageDigest
import java.util.Locale

@Inject
@SingleIn(AppScope::class)
class RemoteCoverSynchronizer(
    private val context: Context,
    private val coverCache: CoverCache,
    private val updateManga: UpdateManga,
    private val mangaRepository: MangaRepository,
) {
    private val coverExtensions = (ImageUtil.ImageType.entries.map { it.extension } + "jpeg" + "cbz")
        .mapTo(mutableSetOf()) { it.lowercase(Locale.ROOT) }

    suspend fun sync(manga: Manga, source: RemoteArchiveSource): Result = withContext(Dispatchers.IO) {
        val entries = try {
            source.archiveAccess.listDirectory(manga.url)
        } catch (_: Exception) {
            return@withContext Result(Status.ERROR, conflict = false)
        }

        val candidates = entries.asSequence()
            .filterNot { it.isDirectory }
            .filter(::isCoverCandidate)
            .sortedWith(
                compareByDescending<RemoteStorageEntry> { it.modifiedMillis ?: Long.MIN_VALUE }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
                    .thenBy { it.name },
            )
            .toList()
        if (candidates.isEmpty()) return@withContext Result(Status.MISSING, conflict = false)

        var hadReadFailure = false
        for (candidate in candidates) {
            val staged = try {
                stageCover(source, candidate)
            } catch (_: InvalidCoverException) {
                continue
            } catch (_: Exception) {
                hadReadFailure = true
                continue
            }

            try {
                val unchanged = coverCache.getCustomCoverFile(manga.id).isFile &&
                    manga.memo[CustomCoverMetadata.SOURCE_PATH_KEY]?.jsonPrimitive?.content == candidate.url &&
                    manga.memo[CustomCoverMetadata.FINGERPRINT_KEY]?.jsonPrimitive?.content == staged.fingerprint
                if (unchanged) return@withContext Result(Status.UNCHANGED, candidates.size > 1)

                staged.file.inputStream().use { coverCache.setCustomCoverToCache(manga, it) }
                updateManga.awaitUpdateCoverLastModified(manga.id)
                if (!saveCoverSource(manga, candidate.url, staged.fingerprint)) {
                    return@withContext Result(Status.ERROR, candidates.size > 1)
                }
                return@withContext Result(Status.IMPORTED, candidates.size > 1)
            } finally {
                // Own isolated staging file in cacheDir (see stageStream).
                FileDeletionGuard.deleteOwnStaging(staged.file, context.cacheDir)
            }
        }

        Result(if (hadReadFailure) Status.ERROR else Status.INVALID, candidates.size > 1)
    }

    private fun isCoverCandidate(entry: RemoteStorageEntry): Boolean {
        val extension = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val baseName = entry.name.substringBeforeLast('.', entry.name)
        return (baseName.equals("capa", ignoreCase = true) || baseName.equals("cover", ignoreCase = true)) &&
            extension in coverExtensions
    }

    private fun stageCover(source: RemoteArchiveSource, entry: RemoteStorageEntry): StagedCover {
        return if (entry.name.substringAfterLast('.', "").equals("cbz", ignoreCase = true)) {
            stageArchiveCover(source, entry)
        } else {
            val bytes = source.archiveAccess.readSmallFile(entry.url, MAX_COVER_BYTES)
            if (ImageUtil.findImageType { ByteArrayInputStream(bytes) } == null) throw InvalidCoverException()
            stageStream(ByteArrayInputStream(bytes))
        }
    }

    private fun stageArchiveCover(source: RemoteArchiveSource, entry: RemoteStorageEntry): StagedCover {
        val channel = source.openArchiveChannel(entry.url)
        try {
            val archive = ZipFile.builder().setSeekableByteChannel(channel).get()
            try {
                val image = archive.entries.asSequence()
                    .filterNot { it.isDirectory }
                    .sortedWith(
                        compareBy<ZipArchiveEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
                            .thenBy { it.name },
                    )
                    .firstOrNull { candidate ->
                        ImageUtil.isImage(candidate.name) { archive.getInputStream(candidate) }
                    } ?: throw InvalidCoverException()
                val imageStream = archive.getInputStream(image) ?: throw InvalidCoverException()
                return stageStream(imageStream)
            } finally {
                archive.close()
            }
        } finally {
            channel.close()
        }
    }

    private fun stageStream(input: InputStream): StagedCover {
        val staged = File.createTempFile("mihon-remote-cover-", ".img", context.cacheDir)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            input.buffered().use { source ->
                staged.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_COVER_BYTES) throw IOException("Remote cover exceeds the size limit")
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (staged.length() == 0L) throw InvalidCoverException()
            val fingerprint = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            return StagedCover(staged, fingerprint)
        } catch (error: Exception) {
            FileDeletionGuard.deleteOwnStaging(staged, context.cacheDir)
            throw error
        }
    }

    private suspend fun saveCoverSource(manga: Manga, sourceUrl: String, fingerprint: String): Boolean {
        val memo = buildJsonObject {
            manga.memo.forEach { (key, value) ->
                if (key != CustomCoverMetadata.SOURCE_PATH_KEY && key != CustomCoverMetadata.FINGERPRINT_KEY) {
                    put(key, value)
                }
            }
            put(CustomCoverMetadata.SOURCE_PATH_KEY, sourceUrl)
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
                // Preserve the timestamp written when the new image was imported.
                coverLastModified = null,
            ),
        )
    }

    data class Result(val status: Status, val conflict: Boolean)

    enum class Status {
        IMPORTED,
        UNCHANGED,
        MISSING,
        INVALID,
        ERROR,
    }

    private data class StagedCover(val file: File, val fingerprint: String)

    private class InvalidCoverException : IOException()

    private companion object {
        const val MAX_COVER_BYTES = 64L * 1024 * 1024
    }
}
