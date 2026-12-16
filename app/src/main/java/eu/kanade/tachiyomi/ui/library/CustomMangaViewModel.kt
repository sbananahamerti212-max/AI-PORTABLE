package eu.kanade.tachiyomi.ui.library

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.tachiyomi.data.custom.CustomMangaSynchronizer
import eu.kanade.tachiyomi.data.custom.CustomMangaSynchronizer.CoverStatus
import eu.kanade.tachiyomi.data.custom.DownloadDestinationResolver
import eu.kanade.tachiyomi.data.custom.GlobalLibraryStructure
import eu.kanade.tachiyomi.data.custom.MangaMetadataFiles
import eu.kanade.tachiyomi.data.remoteftp.FtpCredentialStore
import eu.kanade.tachiyomi.data.remoteftp.FtpRemoteAccess
import eu.kanade.tachiyomi.data.remoteftp.FtpRemoteWriter
import eu.kanade.tachiyomi.data.remoteftp.LibraryCoverSynchronizer
import eu.kanade.tachiyomi.data.remoteftp.FtpSource
import eu.kanade.tachiyomi.data.remoteftp.FtpUrlParser
import eu.kanade.tachiyomi.data.remotestorage.RemoteStorageEntry
import eu.kanade.tachiyomi.data.remotesmb.SmbCredentialStore
import eu.kanade.tachiyomi.data.remotesmb.SmbSource
import eu.kanade.tachiyomi.data.remotesmb.SmbUrlParser
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.displayName
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.domain.source.models.RemoteCoverStatus
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import kotlin.time.Clock

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CustomMangaViewModel(
    private val context: Context,
    private val synchronizer: CustomMangaSynchronizer,
    private val ftpCredentialStore: FtpCredentialStore,
    private val smbCredentialStore: SmbCredentialStore,
    private val mangaRepository: MangaRepository,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    private val destinationResolver: DownloadDestinationResolver,
    private val ftpRemoteAccess: FtpRemoteAccess,
    private val ftpRemoteWriter: FtpRemoteWriter,
    private val libraryCoverSynchronizer: LibraryCoverSynchronizer,
    private val sourceManager: SourceManager,
) : ViewModel() {

    /** Saved global library path, used to prefill the global import field. */
    val globalPath: String
        get() = destinationResolver.globalPath

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    private val eventChannel = Channel<Event>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    fun add(title: String, description: String, path: String) {
        if (mutableState.value.isBusy) return
        mutableState.update { it.copy(isBusy = true, error = null) }
        val inputPath = path

        viewModelScope.launch {
            try {
                val remoteLocation = when {
                    inputPath.startsWith("ftp://", ignoreCase = true) -> {
                        val parsed = FtpUrlParser.parse(inputPath)
                        ftpCredentialStore.save(parsed)
                        parsed.canonicalUrl() to FtpSource.ID
                    }
                    inputPath.startsWith("smb://", ignoreCase = true) -> {
                        val parsed = SmbUrlParser.parse(inputPath)
                        smbCredentialStore.save(parsed)
                        parsed.canonicalUrl() to SmbSource.ID
                    }
                    else -> null
                }

                if (remoteLocation != null) {
                    val (canonicalUrl, sourceId) = remoteLocation
                    val manga = mangaRepository.getMangaByUrlAndSourceId(canonicalUrl, sourceId)
                        ?: mangaRepository.insertNetworkManga(
                            listOf(
                                Manga.create().copy(
                                    source = sourceId,
                                    url = canonicalUrl,
                                    title = title,
                                    description = description.ifBlank { null },
                                    favoriteAt = Clock.System.now(),
                                    initialized = true,
                                ),
                            ),
                        ).single()
                    val update = updateMangaFromRemote(
                        manga = manga,
                        updateChapters = true,
                        manualFetch = true,
                    ).getOrThrow()
                    val coverMessage = when (update.coverStatus) {
                        null -> ""
                        RemoteCoverStatus.IMPORTED -> context.stringResource(MR.strings.local_manga_cover_updated)
                        RemoteCoverStatus.UNCHANGED -> context.stringResource(MR.strings.local_manga_cover_unchanged)
                        RemoteCoverStatus.MISSING -> context.stringResource(MR.strings.local_manga_cover_missing)
                        RemoteCoverStatus.INVALID -> context.stringResource(MR.strings.local_manga_cover_invalid)
                        RemoteCoverStatus.ERROR -> context.stringResource(MR.strings.local_manga_cover_error)
                    }
                    val conflictMessage = if (update.coverConflict) {
                        " ${context.stringResource(MR.strings.local_manga_cover_conflict)}"
                    } else {
                        ""
                    }
                    val message = context.stringResource(
                        if (sourceId == FtpSource.ID) MR.strings.ftp_manga_sync_result else MR.strings.smb_manga_sync_result,
                        update.newChapters.size,
                        coverMessage + conflictMessage,
                    )
                    eventChannel.send(Event.Added(update.manga.id, message))
                    mutableState.update { it.copy(isBusy = false) }
                    return@launch
                }
                val result = synchronizer.createAndSync(title, description, inputPath)
                val coverMessage = when (result.coverStatus) {
                    CoverStatus.IMPORTED -> context.stringResource(MR.strings.local_manga_cover_updated)
                    CoverStatus.UNCHANGED -> context.stringResource(MR.strings.local_manga_cover_unchanged)
                    CoverStatus.MISSING -> context.stringResource(MR.strings.local_manga_cover_missing)
                    CoverStatus.INVALID -> context.stringResource(MR.strings.local_manga_cover_invalid)
                    CoverStatus.ERROR -> context.stringResource(MR.strings.local_manga_cover_error)
                }
                val ambiguity = if (result.coverConflict) {
                    " ${context.stringResource(MR.strings.local_manga_cover_conflict)}"
                } else {
                    ""
                }
                val message = context.stringResource(
                    MR.strings.local_manga_sync_result,
                    result.discovered,
                    result.added,
                    result.updated,
                    result.removed,
                    result.kept,
                    result.numberConflicts,
                    coverMessage + ambiguity,
                )
                eventChannel.send(Event.Added(result.mangaId, message))
                mutableState.update { it.copy(isBusy = false) }
            } catch (e: Exception) {
                val error = when (e) {
                    is CustomMangaSynchronizer.StorageAccessRequiredException -> {
                        context.stringResource(MR.strings.local_manga_access_required)
                    }
                    else -> when {
                        inputPath.startsWith("ftp://", ignoreCase = true) -> context.stringResource(MR.strings.ftp_manga_error)
                        inputPath.startsWith("smb://", ignoreCase = true) -> context.stringResource(MR.strings.smb_manga_error)
                        else -> e.message ?: context.stringResource(MR.strings.local_manga_path_error)
                    }
                }
                mutableState.update { it.copy(isBusy = false, error = error) }
            }
        }
    }

    /**
     * Global import: [path] is a text path (absolute local path or complete
     * FTP URL) whose structure is recognized automatically
     * ([GlobalLibraryStructure]): a root containing
     * `downloads/<extension>/<manga>/...`, an extension folder containing
     * only manga folders (e.g. `.../downloads/MangaFlix (PT-BR)`), a single
     * manga folder, or a plain collection of manga folders. The extension
     * is named by its subfolder and the manga title is its folder; chapters,
     * `cover.jpg`/`capa.*`, `sinopse.txt` and `others.txt` mount offline
     * exactly as found. Existing metadata files have priority and are never
     * overwritten, and the indicated folder is never deleted or rewritten.
     *
     * When the named extension is installed and the manga is already known
     * from that extension, the folder is linked to that manga instead of
     * creating a duplicate: chapter files mount as offline indices (same
     * exact download name = same index, different name = a second index)
     * and the online index is complemented when reachable, without ever
     * deleting offline indices. With no extension or no internet the manga
     * still mounts fully offline and nothing online is required.
     *
     * Re-running is idempotent. The path is also saved as the global
     * library path / default download destination once validated, even when
     * still empty (the root folder is created when missing), so favoriting
     * right after pasting a new destination already lands there instead of
     * falling back to a leftover FTP destination. A blank [path] clears the
     * saved global path for real, leaving the field empty.
     */
    fun addGlobal(path: String) {
        if (mutableState.value.isBusy) return
        val inputPath = path.trim()
        mutableState.update { it.copy(isBusy = true, error = null) }

        viewModelScope.launch {
            try {
                if (inputPath.isEmpty()) {
                    check(destinationResolver.configureGlobal("")) {
                        context.stringResource(MR.strings.global_library_error)
                    }
                    eventChannel.send(
                        Event.GlobalAdded(
                            context.stringResource(MR.strings.pref_global_library_path_clear),
                        ),
                    )
                    mutableState.update { it.copy(isBusy = false) }
                    return@launch
                }
                val (found, synced, failed) = when {
                    inputPath.startsWith("ftp://", ignoreCase = true) ->
                        addGlobalFtp(inputPath)
                    inputPath.startsWith("smb://", ignoreCase = true) ->
                        throw IllegalArgumentException(
                            context.stringResource(MR.strings.global_library_smb_unsupported),
                        )
                    else -> addGlobalLocal(inputPath)
                }
                // The global path was saved as the default download
                // destination even when nothing was found to import yet:
                // populate cover.jpg/sinopse.txt/others.txt for library manga
                // there (importing existing files instead of overwriting).
                // The result message reports the counts, including zero.
                libraryCoverSynchronizer.enqueueEnsureCoverForLibrary()
                val message = context.stringResource(
                    MR.strings.global_library_sync_result,
                    found,
                    synced,
                    failed,
                )
                eventChannel.send(Event.GlobalAdded(message))
                mutableState.update { it.copy(isBusy = false) }
            } catch (e: Exception) {
                val error = when (e) {
                    is CustomMangaSynchronizer.StorageAccessRequiredException ->
                        context.stringResource(MR.strings.local_manga_access_required)
                    else -> e.message
                        ?: context.stringResource(MR.strings.global_library_error)
                }
                mutableState.update { it.copy(isBusy = false, error = error) }
            }
        }
    }

    /** Clears the saved global path, leaving the field truly empty. */
    fun clearGlobalPath() = addGlobal("")

    private suspend fun addGlobalLocal(path: String): Triple<Int, Int, Int> {
        val directory = java.io.File(path)
        require(directory.isAbsolute) {
            context.stringResource(MR.strings.local_manga_path_error)
        }
        // Create the root when missing and validate access (including the
        // all-files permission) before the path becomes the global default.
        // A path that exists as a file, or a root that cannot be created or
        // listed, is rejected without touching the saved destination. An
        // existing folder is only read, never deleted or rewritten.
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IllegalArgumentException(
                context.stringResource(
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
                        !android.os.Environment.isExternalStorageManager()
                    ) {
                        MR.strings.local_manga_access_required
                    } else {
                        MR.strings.local_manga_path_error
                    },
                ),
            )
        }
        if (directory.listFiles() == null) {
            throw IllegalArgumentException(
                context.stringResource(
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
                        !android.os.Environment.isExternalStorageManager()
                    ) {
                        MR.strings.local_manga_access_required
                    } else {
                        MR.strings.local_manga_path_error
                    },
                ),
            )
        }
        val installedSources = installedExtensionSources()
        val recognition = GlobalLibraryStructure.recognize(
            rootSegments = directory.absolutePath
                .split(java.io.File.separatorChar)
                .filter(String::isNotEmpty),
            knownExtensionFolderNames = installedSources
                .flatMapTo(mutableSetOf()) { extensionFolderNameCandidates(it) },
        ) { segments ->
            val folder = segments.fold(directory) { parent, segment ->
                java.io.File(parent, segment)
            }
            folder.listFiles()
                ?.map { GlobalLibraryStructure.Entry(it.name, it.isDirectory) }
                .orEmpty()
        }
        // Save always after validation, even with no manga folders yet: the
        // pasted folder is the default download destination from now on
        // (and any legacy FTP destination is cleared by the resolver). The
        // saved path is the root/extension folder the recognized structure
        // implies, never a single manga folder itself.
        val rootSegments = directory.absolutePath
            .split(java.io.File.separatorChar)
            .filter(String::isNotEmpty)
        val savedSegments = GlobalLibraryStructure.savedGlobalSegments(rootSegments, recognition)
        val savedPath = java.io.File.separator + savedSegments.joinToString(java.io.File.separator)
        check(destinationResolver.configureGlobal(savedPath)) {
            context.stringResource(MR.strings.local_manga_path_error)
        }
        if (recognition.mangaFolders.isEmpty()) return Triple(0, 0, 0)
        val knownManga = knownLibraryManga()
        var synced = 0
        var failed = 0
        recognition.mangaFolders.forEach { mangaFolder ->
            try {
                importGlobalMangaLocal(directory, mangaFolder, installedSources, knownManga)
                synced++
            } catch (e: CustomMangaSynchronizer.StorageAccessRequiredException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        return Triple(recognition.mangaFolders.size, synced, failed)
    }

    private suspend fun importGlobalMangaLocal(
        root: java.io.File,
        mangaFolder: GlobalLibraryStructure.MangaFolder,
        installedSources: List<Source>,
        knownManga: List<Manga>,
    ) {
        val mangaDirectory = mangaFolder.relativeSegments.fold(root) { parent, segment ->
            java.io.File(parent, segment)
        }
        val linked = linkedManga(mangaFolder, installedSources, knownManga)
        if (linked == null) {
            // No installed extension, or the manga is not known from it yet:
            // mount fully offline as a local manga. Nothing online is
            // required, and re-running after the extension manga enters the
            // library links the same folder to it.
            synchronizer.createAndSync(mangaFolder.title, "", mangaDirectory.absolutePath)
            return
        }
        val (source, manga) = linked
        val favoriteManga = ensureFavorite(manga)
        synchronizer.mountOfflineChapters(favoriteManga, mangaDirectory)
        synchronizer.importMetadataFiles(favoriteManga, mangaDirectory)
        synchronizer.importCoverFromDirectory(favoriteManga, mangaDirectory)
        complementOnline(favoriteManga)
        // After the online complement, which may rewrite the manga memo:
        // pin the exact folder when the destination would resolve elsewhere
        // (folder name differs from the filename-safe title/extension), so
        // cover/metadata sync and downloads use this folder and never
        // create a parallel tree. A user's own override is respected.
        pinExactFolder(favoriteManga, source, mangaDirectory.absolutePath)
        // Existing metadata files and cover keep priority over the online
        // complement.
        synchronizer.importMetadataFiles(favoriteManga, mangaDirectory)
        synchronizer.importCoverFromDirectory(favoriteManga, mangaDirectory)
    }

    private suspend fun addGlobalFtp(url: String): Triple<Int, Int, Int> {
        val parsed = FtpUrlParser.parse(url)
        ftpCredentialStore.save(parsed)
        val canonicalUrl = parsed.canonicalUrl()
        // Create the root when missing; this also validates the login
        // before the URL becomes the global default. A login or creation
        // failure leaves the saved destination untouched. An existing
        // folder is only read, never deleted or rewritten.
        ftpRemoteWriter.ensureDirectory(canonicalUrl)
        val listings = mutableMapOf<List<String>, List<RemoteStorageEntry>>()
        fun listSegments(segments: List<String>): List<RemoteStorageEntry> =
            listings.getOrPut(segments) {
                val folderUrl = segments.fold(canonicalUrl) { parent, segment ->
                    FtpUrlParser.parse(parent).childUrl(segment)
                }
                ftpRemoteAccess.listDirectory(folderUrl)
            }
        // The root listing validates access and must fail loudly; a
        // subfolder that cannot be listed is skipped, never emptied.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            listSegments(emptyList())
        }
        val installedSources = installedExtensionSources()
        val recognition = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            GlobalLibraryStructure.recognize(
                rootSegments = parsed.path.split('/').filter(String::isNotEmpty),
                knownExtensionFolderNames = installedSources
                    .flatMapTo(mutableSetOf()) { extensionFolderNameCandidates(it) },
            ) { segments ->
                try {
                    listSegments(segments).map {
                        GlobalLibraryStructure.Entry(it.name, it.isDirectory)
                    }
                } catch (_: Exception) {
                    emptyList()
                }
            }
        }
        // Save always after validation, even with no manga folders yet (and
        // clear any competing legacy FTP destination via the resolver). The
        // saved URL is the root/extension folder the recognized structure
        // implies, never a single manga folder itself.
        val rootSegments = parsed.path.split('/').filter(String::isNotEmpty)
        val savedSegments = GlobalLibraryStructure.savedGlobalSegments(rootSegments, recognition)
        val savedUrl = parsed.canonicalUrl("/" + savedSegments.joinToString("/"))
        check(destinationResolver.configureGlobal(savedUrl)) {
            context.stringResource(MR.strings.ftp_manga_error)
        }
        if (recognition.mangaFolders.isEmpty()) return Triple(0, 0, 0)
        val knownManga = knownLibraryManga()
        var synced = 0
        var failed = 0
        recognition.mangaFolders.forEach { mangaFolder ->
            try {
                importGlobalMangaFtp(canonicalUrl, mangaFolder, installedSources, knownManga)
                synced++
            } catch (_: Exception) {
                failed++
            }
        }
        return Triple(recognition.mangaFolders.size, synced, failed)
    }

    private suspend fun importGlobalMangaFtp(
        rootUrl: String,
        mangaFolder: GlobalLibraryStructure.MangaFolder,
        installedSources: List<Source>,
        knownManga: List<Manga>,
    ) {
        val mangaUrl = mangaFolder.relativeSegments.fold(rootUrl) { parent, segment ->
            FtpUrlParser.parse(parent).childUrl(segment)
        }
        val linked = linkedManga(mangaFolder, installedSources, knownManga)
        if (linked == null) {
            // No installed extension, or the manga is not known from it yet:
            // mount fully offline from the FTP folder itself.
            val manga = mangaRepository.getMangaByUrlAndSourceId(mangaUrl, FtpSource.ID)
                ?: mangaRepository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = FtpSource.ID,
                            url = mangaUrl,
                            title = mangaFolder.title,
                            favoriteAt = Clock.System.now(),
                            initialized = true,
                        ),
                    ),
                ).single()
            updateMangaFromRemote(
                manga = manga,
                updateChapters = true,
                manualFetch = true,
            ).getOrThrow()
            return
        }
        val (source, manga) = linked
        val favoriteManga = ensureFavorite(manga)
        val entries = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            ftpRemoteAccess.listDirectory(mangaUrl)
        }
        synchronizer.mountOfflineChapters(
            favoriteManga,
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
        applyFtpMetadataFiles(favoriteManga, entries)
        complementOnline(favoriteManga)
        // See the local counterpart: pin after the online complement, and
        // keep existing metadata files ahead of it. The existing cover.jpg
        // is imported by the cover sync enqueued after the global import.
        pinExactFolder(favoriteManga, source, mangaUrl)
        applyFtpMetadataFiles(favoriteManga, entries)
    }

    private suspend fun applyFtpMetadataFiles(
        manga: Manga,
        entries: List<RemoteStorageEntry>,
    ) {
        try {
            suspend fun readEntry(fileName: String): String? {
                val entry = entries.firstOrNull {
                    !it.isDirectory && it.name.equals(fileName, ignoreCase = true)
                } ?: return null
                return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ftpRemoteAccess.readSmallFile(entry.url, MAX_METADATA_BYTES)
                        .toString(Charsets.UTF_8)
                }
            }
            synchronizer.applyMetadataFiles(
                manga,
                readEntry(MangaMetadataFiles.SINOPSE_FILE_NAME),
                readEntry(MangaMetadataFiles.OTHERS_FILE_NAME),
            )
        } catch (_: Exception) {
            // Metadata files are optional; a broken one must not fail the import.
        }
    }

    /**
     * The installed extension named by the folder and the manga already
     * known from it, or null when the extension is not installed, the name
     * is ambiguous, or no known manga matches the folder title exactly.
     * A manga URL cannot be invented from a folder name, so an unknown
     * manga mounts offline instead of guessing an online entry.
     */
    private fun linkedManga(
        mangaFolder: GlobalLibraryStructure.MangaFolder,
        installedSources: List<Source>,
        knownManga: List<Manga>,
    ): Pair<Source, Manga>? {
        val extensionName = mangaFolder.extensionName ?: return null
        val source = installedSources
            .filter {
                GlobalLibraryStructure.matchesExtensionFolder(
                    extensionName,
                    extensionFolderNameCandidates(it),
                )
            }
            .singleOrNull() ?: return null
        val matches = knownManga.filter { manga ->
            manga.source == source.id &&
                GlobalLibraryStructure.titleMatchesFolder(
                    title = manga.title,
                    folderName = mangaFolder.title,
                    titleFileNameVariants = fileNameVariants(manga.title),
                )
        }
        val favoriteMatches = matches.filter { it.favorite }
        val manga = when {
            favoriteMatches.size == 1 -> favoriteMatches.single()
            favoriteMatches.isNotEmpty() -> return null
            matches.size == 1 -> matches.single()
            else -> return null
        }
        return source to manga
    }

    private suspend fun installedExtensionSources(): List<Source> =
        try {
            sourceManager.getOnlineSources()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // No extension list means no linking; offline mounting still works.
            emptyList()
        }

    private suspend fun knownLibraryManga(): List<Manga> =
        (mangaRepository.getFavorites() + mangaRepository.getReadMangaNotInLibrary())
            .distinctBy { it.id }

    private suspend fun ensureFavorite(manga: Manga): Manga {
        if (manga.favorite) return manga
        val now = Clock.System.now()
        mangaRepository.update(
            tachiyomi.domain.manga.model.MangaUpdate(manga.id) { favoriteAt = now },
        )
        return manga.copy(favoriteAt = now)
    }

    /**
     * Complements the online index when the extension is reachable. The
     * offline index is already mounted and is never deleted by this; with
     * no internet it simply stays offline-only until the next library
     * update, so a failure here never fails the import.
     */
    private suspend fun complementOnline(manga: Manga) {
        try {
            updateMangaFromRemote(
                manga = manga,
                updateChapters = true,
                manualFetch = true,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline-only until the next update; see above.
        }
    }

    private suspend fun pinExactFolder(manga: Manga, source: Source, exactFolder: String) {
        try {
            val current = mangaRepository.getMangaById(manga.id) ?: manga
            // A saved per-manga path is the user's choice, including saved
            // but not in use: pinning must never reactivate or replace it.
            if (destinationResolver.savedOverrideValue(current) != null) return
            val resolved = when (val destination = destinationResolver.resolve(current, source)) {
                is DownloadDestinationResolver.Destination.Local ->
                    destination.mangaDirectory.absolutePath
                is DownloadDestinationResolver.Destination.Ftp ->
                    destination.mangaDirectoryUrl
                DownloadDestinationResolver.Destination.Default -> null
            }
            if (resolved != exactFolder) {
                destinationResolver.setOverride(current, exactFolder)
            }
        } catch (_: Exception) {
            // The folder is mounted either way; pinning only keeps future
            // downloads and cover/metadata sync in this exact folder.
        }
    }

    private fun extensionFolderNameCandidates(source: Source): Set<String> =
        fileNameVariants(source.displayName) + fileNameVariants(source.name)

    private fun fileNameVariants(value: String): Set<String> = setOf(
        value,
        eu.kanade.tachiyomi.util.storage.DiskUtil.buildValidFilename(value),
        eu.kanade.tachiyomi.util.storage.DiskUtil.buildValidFilename(
            value,
            disallowNonAscii = true,
        ),
    )

    private companion object {
        const val MAX_METADATA_BYTES = 1024L * 1024
    }

    data class State(
        val isBusy: Boolean = false,
        val error: String? = null,
    )

    sealed interface Event {
        data class Added(val mangaId: Long, val message: String) : Event
        data class GlobalAdded(val message: String) : Event
    }
}
