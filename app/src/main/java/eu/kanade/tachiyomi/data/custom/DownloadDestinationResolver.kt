package eu.kanade.tachiyomi.data.custom

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.remoteftp.FtpCredentialStore
import eu.kanade.tachiyomi.data.remoteftp.FtpUrlParser
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.displayName
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import java.io.File

/**
 * Resolves where a manga's downloaded chapters, `cover.jpg`, `sinopse.txt` and
 * `others.txt` live, in priority order:
 *
 * 1. Per-manga local path (manga memo [OVERRIDE_KEY]), when it is in use
 *    ([OVERRIDE_ACTIVE_KEY] absent or true): the manga folder itself, as an
 *    absolute local path or a complete `ftp://` URL. The user can keep it
 *    saved without using it, or remove it completely; both fall back to the
 *    global path below, and every consumer reading [overrideValue] or
 *    [resolve] sees that immediately, with no cache to clear.
 * 2. Global library path ([DownloadPreferences.libraryGlobalPath]): the folder
 *    pasted in the library, which is an extension folder containing one
 *    subfolder per manga (e.g. `.../downloads/MangaFlix (PT-BR)` or the FTP
 *    equivalent). Downloads keep the `downloads/<extension>/<manga>` structure
 *    below the root that contains `downloads/`; a global path that is not
 *    inside a `downloads/` folder is treated as the root itself (e.g.
 *    `/storage/emulated/0/mihon edge2` resolves to
 *    `/storage/emulated/0/mihon edge2/downloads/<extension>/<manga>`).
 * 3. Legacy FTP download destination
 *    ([DownloadPreferences.ftpDownloadDestinationUrl]), only when it holds an
 *    explicit `ftp://` URL and no global path is set:
 *    `<base>/downloads/<extension>/<manga>`.
 * 4. [Destination.Default]: the storage downloads directory. Default is
 *    always local; it never silently becomes FTP. FTP is only ever reached
 *    through an explicit URL (override, global path or the legacy
 *    destination), and saving any one destination clears the competing one
 *    (see [configureGlobal] and [configureFtpDestination]), so the two
 *    preferences cannot fight over where downloads go.
 *
 * FTP credentials never appear in stored values: canonical URLs carry none and
 * credentials are resolved from [FtpCredentialStore].
 */
@Inject
@SingleIn(AppScope::class)
class DownloadDestinationResolver(
    private val preferences: DownloadPreferences,
    private val credentialStore: FtpCredentialStore,
    private val libraryPreferences: LibraryPreferences,
    private val mangaRepository: MangaRepository,
) {

    sealed interface Destination {
        /** Manga folder on FTP, as a credential-free canonical URL. */
        data class Ftp(val mangaDirectoryUrl: String) : Destination

        /** Manga folder on local storage. */
        data class Local(val mangaDirectory: File) : Destination

        /**
         * No override, no global path and no explicit FTP URL: the local
         * storage downloads directory. Never FTP.
         */
        data object Default : Destination
    }

    val globalPath: String
        get() = preferences.libraryGlobalPath.get()

    /** Legacy FTP destination URL, credential-free, or blank when unset. */
    val ftpDestinationUrl: String
        get() = preferences.ftpDownloadDestinationUrl.get()

    fun resolve(manga: Manga, source: Source): Destination {
        val sourceDirectory = buildValidFilename(source.displayName)
        val mangaDirectory = buildValidFilename(manga.title)
        val destination = resolveDestination(
            override = overrideValue(manga),
            globalPath = globalPath,
            legacyFtpUrl = ftpDestinationUrl,
            sourceDirectory = sourceDirectory,
            mangaDirectory = mangaDirectory,
        )
        if (destination == Destination.Default && ftpDestinationUrl.isNotBlank()) {
            // A stored legacy value that is not a usable explicit FTP URL
            // (corrupt or restored from an old backup) must not linger:
            // other download paths still read that preference directly and
            // would turn this local Default back into an FTP attempt.
            preferences.ftpDownloadDestinationUrl.set("")
        }
        return destination
    }

    /**
     * The per-manga local path as the user left it: [savedPath] is kept even
     * when [useSavedPath] is false, so the dialog can show exactly which of
     * the local path and the global path is active right now.
     */
    data class PathChoice(
        val savedPath: String?,
        val useSavedPath: Boolean,
    ) {
        /** True when the saved local path is the active destination. */
        val isLocalActive: Boolean
            get() = useSavedPath && !savedPath.isNullOrBlank()
    }

    fun pathChoice(manga: Manga): PathChoice = pathChoiceFromMemo(manga.memo)

    /** Saved per-manga local path, whether or not it is currently in use. */
    fun savedOverrideValue(manga: Manga): String? = pathChoice(manga).savedPath

    /**
     * The per-manga local path only when it is in use. Null when it was
     * never saved, was removed, or is saved but not in use: in all three
     * cases the global path (or the default) is what applies.
     */
    fun overrideValue(manga: Manga): String? =
        pathChoice(manga).takeIf { it.isLocalActive }?.savedPath

    /**
     * Saves the global library path (also the default download destination).
     * Blank clears it. A non-blank local path or FTP URL also clears the
     * legacy FTP destination, so a stale FTP URL can never take over again
     * once the user picked a global destination. Returns false for an
     * invalid path/URL, leaving both previous values untouched.
     */
    fun configureGlobal(rawPath: String): Boolean {
        val input = rawPath.trim()
        if (input.isEmpty()) {
            preferences.libraryGlobalPath.set("")
            return true
        }
        val stored = normalizeStoredPath(input) ?: return false
        preferences.libraryGlobalPath.set(stored)
        preferences.ftpDownloadDestinationUrl.set("")
        return true
    }

    /**
     * Saves the legacy FTP download destination (a complete `ftp://` URL).
     * Blank clears it. A non-blank URL also clears the global library path,
     * the mirror image of [configureGlobal]: whichever destination the user
     * saved last is the only one kept. Returns false for an invalid URL,
     * leaving both previous values untouched.
     */
    fun configureFtpDestination(rawUrl: String): Boolean {
        val input = rawUrl.trim()
        if (input.isEmpty()) {
            preferences.ftpDownloadDestinationUrl.set("")
            return true
        }
        if (!input.startsWith("ftp://", ignoreCase = true)) return false
        val stored = normalizeStoredPath(input) ?: return false
        preferences.ftpDownloadDestinationUrl.set(stored)
        preferences.libraryGlobalPath.set("")
        return true
    }

    /**
     * Saves the per-manga local path and whether it is in use. With
     * [useSavedPath] false the path stays saved but the global path applies
     * until the user turns it back on. A blank [rawPath] removes the saved
     * path completely (see [removeOverride]). Returns false for an invalid
     * path/URL, leaving the previous choice untouched. Existing downloaded
     * files are never moved or deleted.
     */
    suspend fun setOverride(
        manga: Manga,
        rawPath: String,
        useSavedPath: Boolean = true,
    ): Boolean {
        val input = rawPath.trim()
        val stored = if (input.isEmpty()) null else normalizeStoredPath(input) ?: return false
        return updatePathChoice(manga, stored, useSavedPath && stored != null)
    }

    /**
     * Removes the saved per-manga local path completely: the global path
     * (or the default) applies and nothing is kept to turn back on. Files
     * in the removed folder are not touched.
     */
    suspend fun removeOverride(manga: Manga): Boolean =
        updatePathChoice(manga, savedPath = null, useSavedPath = false)

    private suspend fun updatePathChoice(
        manga: Manga,
        savedPath: String?,
        useSavedPath: Boolean,
    ): Boolean {
        // Re-fetch so a concurrent memo write (cover source, sync state) is kept.
        val current = runCatching { mangaRepository.getMangaById(manga.id) }.getOrNull() ?: manga
        return mangaRepository.updateRemote(
            MangaRemoteUpdate(
                id = current.id,
                title = null,
                author = null,
                artist = null,
                description = null,
                genre = null,
                status = current.status,
                thumbnailUrl = null,
                altTitles = current.altTitles,
                banner = current.banner,
                language = current.language,
                originalLanguage = current.originalLanguage,
                contentRating = current.contentRating,
                rating = current.rating,
                preferredReadingMode = current.preferredReadingMode,
                externalLinks = current.externalLinks,
                extraInfo = current.extraInfo,
                trackers = current.trackers,
                stats = current.stats,
                updateStrategy = current.updateStrategy,
                memo = memoWithPathChoice(current.memo, savedPath, useSavedPath),
                initialized = current.initialized,
                coverLastModified = null,
            ),
        )
    }

    /** Validates [input] and returns the value safe to store, or null if invalid. */
    private fun normalizeStoredPath(input: String): String? {
        if (input.startsWith("ftp://", ignoreCase = true)) {
            return runCatching {
                val parsed = FtpUrlParser.parse(input)
                if (parsed.username != null || parsed.password != null) {
                    credentialStore.save(parsed)
                }
                parsed.canonicalUrl()
            }.getOrNull()
        }
        val file = File(input)
        return file.absolutePath.takeIf { file.isAbsolute }
    }

    private fun buildValidFilename(value: String): String = DiskUtil.buildValidFilename(
        value,
        disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames.get(),
    )

    companion object {
        const val OVERRIDE_KEY = "mihon_local_download_path_override"

        /**
         * Whether the saved per-manga local path is in use. Absent means in
         * use, so paths saved before this choice existed stay active.
         */
        const val OVERRIDE_ACTIVE_KEY = "mihon_local_download_path_override_active"

        /** Pure parse behind [pathChoice]; an absent active flag means in use. */
        internal fun pathChoiceFromMemo(memo: JsonObject): PathChoice {
            val savedPath = (memo[OVERRIDE_KEY] as? JsonPrimitive)
                ?.takeIf { it.isString }?.contentOrNull?.takeIf(String::isNotBlank)
            val active = (memo[OVERRIDE_ACTIVE_KEY] as? JsonPrimitive)
                ?.contentOrNull?.toBooleanStrictOrNull() ?: true
            return PathChoice(savedPath = savedPath, useSavedPath = active && savedPath != null)
        }

        /**
         * Memo with the path choice replaced and every other entry kept. A
         * null [savedPath] removes both keys (removed completely); a saved
         * path with [useSavedPath] false keeps the path and records the
         * choice not to use it.
         */
        internal fun memoWithPathChoice(
            memo: JsonObject,
            savedPath: String?,
            useSavedPath: Boolean,
        ): JsonObject = buildJsonObject {
            memo.forEach { (key, value) ->
                if (key != OVERRIDE_KEY && key != OVERRIDE_ACTIVE_KEY) put(key, value)
            }
            if (!savedPath.isNullOrBlank()) {
                put(OVERRIDE_KEY, JsonPrimitive(savedPath))
                put(OVERRIDE_ACTIVE_KEY, JsonPrimitive(useSavedPath))
            }
        }
        const val LOCAL_CHAPTER_FILE_KEY = "mihon_local_download_file_path"

        /**
         * Pure resolution behind [resolve]: per-manga override, then the
         * global library path, then the legacy FTP destination (explicit
         * `ftp://` URL only), otherwise [Destination.Default] (local).
         * A global path always wins over a leftover legacy URL, and a blank
         * global path with no legacy URL is Default, never FTP.
         */
        internal fun resolveDestination(
            override: String?,
            globalPath: String,
            legacyFtpUrl: String,
            sourceDirectory: String,
            mangaDirectory: String,
        ): Destination {
            override?.takeIf(String::isNotBlank)?.let { return destinationForMangaFolder(it) }
            globalPath.takeIf(String::isNotBlank)?.let { global ->
                return globalDestination(global, sourceDirectory, mangaDirectory)
            }
            return legacyFtpDestination(legacyFtpUrl, sourceDirectory, mangaDirectory)
                ?: Destination.Default
        }

        internal fun destinationForMangaFolder(stored: String): Destination =
            if (stored.startsWith("ftp://", ignoreCase = true)) {
                Destination.Ftp(stored)
            } else {
                Destination.Local(File(stored))
            }

        /**
         * Manga folder below the legacy FTP base URL:
         * `<base>/downloads/<extension>/<manga>`. Null when [legacyFtpUrl]
         * is blank, not an `ftp://` URL or unparseable, so a corrupt or
         * absent legacy value falls back to local Default instead of
         * failing (or silently logging in to) FTP.
         */
        internal fun legacyFtpDestination(
            legacyFtpUrl: String,
            sourceDirectory: String,
            mangaDirectory: String,
        ): Destination.Ftp? {
            val base = legacyFtpUrl.trim().takeIf(String::isNotBlank) ?: return null
            if (!base.startsWith("ftp://", ignoreCase = true)) return null
            return runCatching {
                val directory = listOf("downloads", sourceDirectory, mangaDirectory)
                    .fold(FtpUrlParser.parse(base)) { parent, segment ->
                        FtpUrlParser.parse(parent.childUrl(segment))
                    }
                Destination.Ftp(directory.canonicalUrl())
            }.getOrNull()
        }

        /**
         * Manga folder below the global library path, keeping the
         * `downloads/<extension>/<manga>` structure:
         *
         * - Global path is the extension folder itself (its last segment is
         *   this extension's folder name, inside `downloads/` or copied
         *   anywhere else, e.g. `.../Backup/MangaFlix (PT-BR)`): the manga
         *   folder is directly below it, never a parallel
         *   `downloads/<extension>` tree inside it.
         * - Global path is another extension's folder inside `downloads/`:
         *   this extension becomes its sibling under the same `downloads/`.
         * - Otherwise the global path is a root (e.g. `.../Backup mangás`):
         *   `<root>/downloads/<extension>/<manga>`.
         */
        internal fun globalDestination(
            globalPath: String,
            sourceDirectory: String,
            mangaDirectory: String,
        ): Destination {
            if (globalPath.startsWith("ftp://", ignoreCase = true)) {
                val parsed = FtpUrlParser.parse(globalPath)
                // FtpUrl.path is already percent-decoded.
                val decodedSegments = parsed.path.split('/').filter(String::isNotEmpty)
                val directorySegments = when {
                    decodedSegments.lastOrNull()
                        ?.equals(sourceDirectory, ignoreCase = true) == true ->
                        decodedSegments + mangaDirectory
                    decodedSegments.size >= 2 &&
                        decodedSegments[decodedSegments.size - 2]
                            .equals("downloads", ignoreCase = true) ->
                        decodedSegments.dropLast(1) + sourceDirectory + mangaDirectory
                    else -> decodedSegments + "downloads" + sourceDirectory + mangaDirectory
                }
                val directory = directorySegments
                    .fold(FtpUrlParser.parse(parsed.canonicalUrl("/"))) { parent, segment ->
                        FtpUrlParser.parse(parent.childUrl(segment))
                    }
                return Destination.Ftp(directory.canonicalUrl())
            }
            val global = File(globalPath)
            val parent = global.parentFile
            return when {
                global.name.equals(sourceDirectory, ignoreCase = true) ->
                    Destination.Local(File(global, mangaDirectory))
                parent != null && parent.name.equals("downloads", ignoreCase = true) ->
                    Destination.Local(File(File(parent, sourceDirectory), mangaDirectory))
                else -> Destination.Local(
                    File(File(File(global, "downloads"), sourceDirectory), mangaDirectory),
                )
            }
        }

        /** Local file (or folder) a downloaded chapter was committed to, if marked. */
        fun markedLocalChapterFile(chapterMemo: JsonObject): File? =
            (chapterMemo[LOCAL_CHAPTER_FILE_KEY] as? JsonPrimitive)
                ?.takeIf { it.isString }?.contentOrNull
                ?.takeIf(String::isNotBlank)
                ?.let(::File)

        fun isLocalDownloaded(chapterMemo: JsonObject): Boolean =
            markedLocalChapterFile(chapterMemo)?.exists() == true

        fun memoWithLocalChapterFile(memo: JsonObject, file: File): JsonObject = buildJsonObject {
            memo.forEach { (key, value) -> if (key != LOCAL_CHAPTER_FILE_KEY) put(key, value) }
            put(LOCAL_CHAPTER_FILE_KEY, JsonPrimitive(file.absolutePath))
        }

        fun memoWithoutLocalChapterFile(memo: JsonObject): JsonObject = buildJsonObject {
            memo.forEach { (key, value) -> if (key != LOCAL_CHAPTER_FILE_KEY) put(key, value) }
        }
    }
}
