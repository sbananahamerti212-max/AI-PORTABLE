package mihon.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.custom.CustomMangaSynchronizer
import eu.kanade.tachiyomi.data.custom.MangaCategorySynchronizer
import eu.kanade.tachiyomi.data.custom.MangaMetadataFiles
import eu.kanade.tachiyomi.data.custom.RemoteCoverSynchronizer
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.remotestorage.RemoteArchiveSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.domain.manga.model.toDomain
import mihon.domain.source.models.RemoteMangaUpdate
import mihon.domain.source.models.RemoteCoverStatus
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.isLocal
import java.io.File
import kotlin.time.Clock
import kotlin.time.Instant

@Inject
class UpdateMangaFromRemote(
    private val sourceManager: SourceManager,
    private val chapterRepository: ChapterRepository,
    private val mangaRepository: MangaRepository,
    private val syncChaptersWithSource: SyncChaptersWithSource,
    private val coverCache: CoverCache,
    private val libraryPreferences: LibraryPreferences,
    private val downloadManager: DownloadManager,
    private val customMangaSynchronizer: CustomMangaSynchronizer,
    private val remoteCoverSynchronizer: RemoteCoverSynchronizer,
    private val mangaCategorySynchronizer: MangaCategorySynchronizer,
) {
    suspend operator fun invoke(
        manga: Manga,
        updateDetails: Boolean = false,
        updateChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<Instant>? = null,
    ): Result<RemoteMangaUpdate> {
        val source = sourceManager.getOrStub(manga.source)
        return invoke(
            source = source,
            manga = manga,
            updateDetails = updateDetails,
            updateChapters = updateChapters,
            manualFetch = manualFetch,
            fetchWindow = fetchWindow,
        )
    }

    suspend operator fun invoke(
        source: Source,
        manga: Manga,
        updateDetails: Boolean = false,
        updateChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<Instant>? = null,
    ): Result<RemoteMangaUpdate> = withContext(Dispatchers.IO) {
        try {
            if (manga.source == LocalSource.ID && File(manga.url).isAbsolute) {
                val syncResult = customMangaSynchronizer.sync(manga)
                // Updating a local manga also applies its category.txt.
                mangaCategorySynchronizer.import(manga.id, createIfAbsent = false)
                val updatedManga = mangaRepository.getMangaById(manga.id)
                return@withContext Result.success(
                    RemoteMangaUpdate(
                        manga = updatedManga,
                        newChapters = syncResult.newChapters,
                    ),
                )
            }

            val chapters = chapterRepository.getChapterByMangaId(manga.id)
                .sortedBy { it.sourceOrder }
            val update = source.getMangaUpdate(
                manga = manga.toSManga(),
                chapters = chapters.map(Chapter::toSChapter),
                fetchDetails = true,
                fetchChapters = updateChapters,
            )
            val newChapters = coroutineScope {
                val sourceChapters = async { update.chapters() }
                val fetchedManga = update.manga()
                val remoteManga = if (updateDetails) {
                    fetchedManga
                } else {
                    manga.toSManga().apply { memo = fetchedManga.memo }
                }
                val language = (remoteManga.language?.takeIf { it.isNotEmpty() } ?: source.language).lowercase()
                awaitUpdateFromSource(manga, remoteManga, language, manualFetch)
                syncChaptersWithSource.await(
                    rawSourceChapters = sourceChapters.await(),
                    manga = manga.copy(language = language),
                    source = source,
                    manualFetch = manualFetch,
                    fetchWindow = fetchWindow,
                )
            }
            var updatedManga = mangaRepository.getMangaById(manga.id)
            val coverSync = if (updateChapters && source is RemoteArchiveSource) {
                remoteCoverSynchronizer.sync(updatedManga, source)
            } else {
                null
            }
            if (updateChapters && source is RemoteArchiveSource) {
                // sinopse.txt / others.txt in the remote manga folder fill
                // description, author, artist and the remaining metadata.
                importRemoteMetadataFiles(manga.id, source)
                // category.txt next to them moves the manga on update.
                mangaCategorySynchronizer.import(manga.id, createIfAbsent = false)
                updatedManga = mangaRepository.getMangaById(manga.id)
            }

            Result.success(
                RemoteMangaUpdate(
                    manga = updatedManga,
                    newChapters = newChapters,
                    coverStatus = coverSync?.status?.let { status ->
                        when (status) {
                            RemoteCoverSynchronizer.Status.IMPORTED -> RemoteCoverStatus.IMPORTED
                            RemoteCoverSynchronizer.Status.UNCHANGED -> RemoteCoverStatus.UNCHANGED
                            RemoteCoverSynchronizer.Status.MISSING -> RemoteCoverStatus.MISSING
                            RemoteCoverSynchronizer.Status.INVALID -> RemoteCoverStatus.INVALID
                            RemoteCoverSynchronizer.Status.ERROR -> RemoteCoverStatus.ERROR
                        }
                    },
                    coverConflict = coverSync?.conflict ?: false,
                ),
            )
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            Result.failure(e)
        }
    }

    private suspend fun importRemoteMetadataFiles(mangaId: Long, source: RemoteArchiveSource) {
        try {
            val manga = mangaRepository.getMangaById(mangaId) ?: return
            val entries = source.archiveAccess.listDirectory(manga.url)
            fun readEntry(fileName: String): String? {
                val entry = entries.firstOrNull {
                    !it.isDirectory && it.name.equals(fileName, ignoreCase = true)
                } ?: return null
                return source.archiveAccess
                    .readSmallFile(entry.url, MAX_METADATA_BYTES)
                    .toString(Charsets.UTF_8)
            }
            val sinopse = readEntry(MangaMetadataFiles.SINOPSE_FILE_NAME)
            val others = readEntry(MangaMetadataFiles.OTHERS_FILE_NAME)
            if (sinopse == null && others == null) return
            val parsed = MangaMetadataFiles.parse(sinopse, others)
            // Re-fetch so the memo written by the cover sync above is kept.
            val current = mangaRepository.getMangaById(mangaId) ?: manga
            MangaMetadataFiles.updateFor(current, parsed)?.let { update ->
                mangaRepository.updateRemote(update)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Metadata files are optional; a broken one must not fail the update.
            logcat(LogPriority.WARN, e) { "Could not import metadata files for manga $mangaId" }
        }
    }

    @IgnorableReturnValue
    private suspend fun awaitUpdateFromSource(
        localManga: Manga,
        remoteManga: SManga,
        language: String,
        manualFetch: Boolean,
    ): Boolean {
        val remoteTitle = remoteManga.title

        // if the manga isn't a favorite (or 'update titles' preference is enabled), set its title from source and update in db
        val title =
            if (remoteTitle.isNotEmpty() && (!localManga.favorite || libraryPreferences.updateMangaTitles.get())) {
                remoteTitle
            } else {
                null
            }

        val coverLastModified = when {
            // Never refresh covers if the url is empty to avoid "losing" existing covers
            remoteManga.thumbnail_url.isNullOrEmpty() -> null
            !manualFetch && localManga.thumbnailUrl == remoteManga.thumbnail_url -> null
            localManga.isLocal() -> Clock.System.now()
            localManga.hasCustomCover(coverCache) -> {
                coverCache.deleteFromCache(localManga, false)
                null
            }
            else -> {
                coverCache.deleteFromCache(localManga, false)
                Clock.System.now()
            }
        }

        val thumbnailUrl = remoteManga.thumbnail_url?.takeIf { it.isNotEmpty() }

        val success = mangaRepository.updateRemote(
            MangaRemoteUpdate(
                id = localManga.id,
                title = title,
                coverLastModified = coverLastModified,
                author = remoteManga.author,
                artist = remoteManga.artist,
                description = remoteManga.description,
                genre = remoteManga.genres.ifEmpty { null },
                thumbnailUrl = thumbnailUrl,
                altTitles = remoteManga.altTitles,
                banner = remoteManga.banner?.takeIf { it.isNotEmpty() },
                language = language,
                contentRating = remoteManga.contentRating?.toDomain(),
                rating = remoteManga.rating?.toDomain(),
                preferredReadingMode = remoteManga.readingMode?.toDomain(),
                originalLanguage = remoteManga.originalLanguage?.ifEmpty { null }?.lowercase(),
                externalLinks = remoteManga.externalLinks.toDomain(),
                extraInfo = remoteManga.extraInfo.toDomain(),
                trackers = remoteManga.trackers.toDomain(),
                stats = remoteManga.stats.toDomain(),
                status = MangaStatus.fromCode(remoteManga.status),
                updateStrategy = remoteManga.update_strategy,
                initialized = true,
                memo = remoteManga.memo,
            ),
        )
        if (success && title != null) {
            downloadManager.renameManga(localManga, title)
        }
        return success
    }

    private companion object {
        const val MAX_METADATA_BYTES = 1024L * 1024
    }
}
