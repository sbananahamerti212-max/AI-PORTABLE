package eu.kanade.tachiyomi.data.remoteftp

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.displayName
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga

/** Resolves the global FTP download root and deterministic per-source manga paths. */
@Inject
@SingleIn(AppScope::class)
class FtpDownloadDestination(
    private val preferences: DownloadPreferences,
    private val credentialStore: FtpCredentialStore,
    private val writer: FtpRemoteWriter,
    private val libraryPreferences: LibraryPreferences,
) {
    val configuredBaseUrl: String
        get() = preferences.ftpDownloadDestinationUrl.get()

    val isConfigured: Boolean
        get() = configuredBaseUrl.isNotBlank()

    /** Saves only the credential-free canonical URL in preferences. */
    fun configure(literalUrl: String): Boolean {
        if (literalUrl.isBlank()) {
            preferences.ftpDownloadDestinationUrl.set("")
            return true
        }

        return runCatching {
            val parsed = FtpUrlParser.parse(literalUrl.trim())
            if (parsed.username != null || parsed.password != null) credentialStore.save(parsed)
            preferences.ftpDownloadDestinationUrl.set(parsed.canonicalUrl())
        }.isSuccess
    }

    /** FTP directory for `<base>/downloads/<source>/<manga>`. */
    fun mangaDirectoryUrl(sourceName: String, mangaTitle: String): String? {
        val base = configuredBaseUrl.takeIf(String::isNotBlank) ?: return null
        val sourceDirectory = buildValidFilename(sourceName)
        val mangaDirectory = buildValidFilename(mangaTitle)
        return canonicalDirectoryUrl(base, "downloads", sourceDirectory, mangaDirectory)
    }

    fun mangaDirectoryUrl(manga: Manga, source: Source): String? =
        mangaDirectoryUrl(source.displayName, manga.title)

    fun chapterUrl(sourceName: String, mangaTitle: String, chapterFileName: String): String? {
        val directory = mangaDirectoryUrl(sourceName, mangaTitle) ?: return null
        return FtpUrlParser.parse(directory).childUrl(chapterFileName)
    }

    fun chapterUrl(manga: Manga, source: Source, chapterFileName: String): String? =
        chapterUrl(source.displayName, manga.title, chapterFileName)

    /** FTP manga folders own their cover. Other manga use `<base>/downloads/<source>/<title>/cover.jpg`. */
    fun coverUrl(manga: Manga, source: Source): String? = coverUrl(
        baseUrl = configuredBaseUrl,
        mangaUrl = manga.url,
        sourceDirectory = buildValidFilename(source.displayName),
        mangaDirectory = buildValidFilename(manga.title),
    )

    suspend fun uploadChapter(
        manga: Manga,
        source: Source,
        chapterFileName: String,
        input: java.io.InputStream,
        overwrite: Boolean = true,
    ): String {
        val directory = checkNotNull(mangaDirectoryUrl(manga, source)) { "FTP download destination is not configured" }
        val target = FtpUrlParser.parse(directory).childUrl(chapterFileName)
        return writer.uploadFile(target, input, overwrite)
    }

    /** Uploads a chapter CBZ into an explicit FTP manga folder (override/global path). */
    suspend fun uploadChapterToDirectory(
        directoryUrl: String,
        chapterFileName: String,
        input: java.io.InputStream,
        overwrite: Boolean = true,
    ): String {
        val target = FtpUrlParser.parse(directoryUrl).childUrl(chapterFileName)
        return writer.uploadFile(target, input, overwrite)
    }

    suspend fun remoteChapterSize(targetFtpUrl: String): Long? = writer.fileSize(targetFtpUrl)

    suspend fun deleteRemoteChapter(markedUrl: String) = writer.deleteFile(markedUrl)

    fun isRemoteDownloaded(chapterMemo: JsonObject): Boolean = markedChapterUrl(chapterMemo) != null

    fun markedChapterUrl(chapterMemo: JsonObject): String? = Companion.markedChapterUrlFromMemo(chapterMemo)

    fun memoWithRemoteChapterUrl(memo: JsonObject, canonicalFileUrl: String): JsonObject =
        Companion.memoWithRemoteChapterUrl(memo, canonicalFileUrl, REMOTE_CHAPTER_URL_KEY)

    fun memoWithoutRemoteChapterUrl(memo: JsonObject): JsonObject =
        Companion.memoWithoutRemoteChapterUrl(memo, REMOTE_CHAPTER_URL_KEY)

    private fun buildValidFilename(value: String): String = DiskUtil.buildValidFilename(
        value,
        disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames.get(),
    )

    companion object {
        const val REMOTE_CHAPTER_URL_KEY = "mihon_local_ftp_download_url"

        internal fun coverUrl(
            baseUrl: String?,
            mangaUrl: String,
            sourceDirectory: String,
            mangaDirectory: String,
        ): String? {
            if (mangaUrl.startsWith("ftp://", ignoreCase = true)) {
                return runCatching { FtpUrlParser.parse(mangaUrl).childUrl("cover.jpg") }.getOrNull()
            }
            val base = baseUrl?.takeIf(String::isNotBlank) ?: return null
            val directory = canonicalDirectoryUrl(base, "downloads", sourceDirectory, mangaDirectory)
            return FtpUrlParser.parse(directory).childUrl("cover.jpg")
        }

        internal fun canonicalDirectoryUrl(baseUrl: String, vararg segments: String): String =
            segments.fold(FtpUrlParser.parse(baseUrl)) { parent, segment ->
                FtpUrlParser.parse(parent.childUrl(segment))
            }.canonicalUrl()

        internal fun markedChapterUrlFromMemo(memo: JsonObject): String? =
            (memo[REMOTE_CHAPTER_URL_KEY] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        internal fun memoWithRemoteChapterUrl(
            memo: JsonObject,
            canonicalFileUrl: String,
            key: String,
        ): JsonObject = buildJsonObject {
            memo.forEach { (existingKey, value) -> if (existingKey != key) put(existingKey, value) }
            put(key, JsonPrimitive(canonicalFileUrl))
        }

        internal fun memoWithoutRemoteChapterUrl(
            memo: JsonObject,
            key: String,
        ): JsonObject = buildJsonObject {
            memo.forEach { (existingKey, value) -> if (existingKey != key) put(existingKey, value) }
        }
    }
}
