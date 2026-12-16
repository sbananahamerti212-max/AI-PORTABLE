package eu.kanade.tachiyomi.data.custom

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.remoteftp.FtpRemoteAccess
import eu.kanade.tachiyomi.data.remotestorage.RemoteArchiveSource
import eu.kanade.tachiyomi.data.remotestorage.RemoteStorageEntry
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.source.local.LocalSource

/**
 * Re-mounts a library manga from whichever folder is active right now: the
 * per-manga local path when it is in use, otherwise the global library
 * path. The destination is resolved fresh from the saved choice and the
 * global preference on every call, so turning the local path on, off or
 * removing it takes effect on entering the manga, pulling to refresh, or
 * updating the library/category, with no force-stop or cache to clear.
 *
 * Mounting is the offline half of the global import: chapter files become
 * offline indices (exact download name = same index, different name = a
 * second index, nothing deleted), and existing `cover.jpg`, `sinopse.txt`
 * and `others.txt` (synopsis, authors and the rest) are imported with
 * priority over online metadata. It needs no internet for a local folder;
 * an unreachable FTP folder simply mounts nothing this time.
 */
@Inject
@SingleIn(AppScope::class)
class ActiveMangaFolderRefresher(
    private val synchronizer: CustomMangaSynchronizer,
    private val destinationResolver: DownloadDestinationResolver,
    private val ftpRemoteAccess: FtpRemoteAccess,
    private val mangaRepository: MangaRepository,
) {

    /**
     * Refreshes [manga] from its active folder. Returns true when an
     * explicit local/global folder was read; false for the default
     * destination, a manga that syncs its own folder (manual local, FTP or
     * SMB), or a folder that cannot be read right now. Never throws except
     * on cancellation, so callers can run it before an online update that
     * may still fail without internet.
     */
    suspend fun refresh(manga: Manga, source: Source): Boolean {
        if (!manga.favorite || source.id == LocalSource.ID || source is RemoteArchiveSource) {
            return false
        }
        return try {
            // Re-fetch so a path choice saved moments ago is the one used.
            val current = runCatching { mangaRepository.getMangaById(manga.id) }
                .getOrNull() ?: manga
            if (!current.favorite) return false
            when (val destination = destinationResolver.resolve(current, source)) {
                is DownloadDestinationResolver.Destination.Local -> {
                    val directory = destination.mangaDirectory
                    if (!directory.isDirectory) return false
                    synchronizer.mountOfflineChapters(current, directory)
                    synchronizer.importMetadataFiles(current, directory)
                    synchronizer.importCoverFromDirectory(current, directory)
                    true
                }
                is DownloadDestinationResolver.Destination.Ftp -> {
                    val entries = withContext(Dispatchers.IO) {
                        ftpRemoteAccess.listDirectory(destination.mangaDirectoryUrl)
                    }
                    synchronizer.mountOfflineChapters(
                        current,
                        entries.map { entry ->
                            CustomMangaSynchronizer.OfflineChapterEntry(
                                name = entry.name,
                                url = entry.url,
                                localFile = null,
                                ftpUrl = entry.url,
                                isDirectory = entry.isDirectory,
                                modifiedMillis = entry.modifiedMillis,
                            )
                        },
                    )
                    val sinopse = readFtpMetadata(entries, MangaMetadataFiles.SINOPSE_FILE_NAME)
                    val others = readFtpMetadata(entries, MangaMetadataFiles.OTHERS_FILE_NAME)
                    synchronizer.applyMetadataFiles(current, sinopse, others)
                    // The existing FTP cover.jpg is imported by the cover
                    // sync the caller enqueues; it resolves the same
                    // active destination.
                    true
                }
                DownloadDestinationResolver.Destination.Default -> false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun readFtpMetadata(
        entries: List<RemoteStorageEntry>,
        fileName: String,
    ): String? {
        val entry = entries.firstOrNull {
            !it.isDirectory && it.name.equals(fileName, ignoreCase = true)
        } ?: return null
        return try {
            withContext(Dispatchers.IO) {
                ftpRemoteAccess.readSmallFile(entry.url, MAX_METADATA_BYTES)
                    .toString(Charsets.UTF_8)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val MAX_METADATA_BYTES = 1024L * 1024
    }
}
