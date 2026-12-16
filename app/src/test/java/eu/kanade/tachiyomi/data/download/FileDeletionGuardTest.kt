package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.data.custom.DownloadDestinationResolver
import eu.kanade.tachiyomi.data.remoteftp.FtpDownloadDestination
import eu.kanade.tachiyomi.data.remoteftp.FtpRemoteAccess
import eu.kanade.tachiyomi.data.remotestorage.RemoteStorageEntry
import eu.kanade.tachiyomi.source.Source
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import logcat.LogcatLogger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import java.io.File

/**
 * Regression tests for Kobra's never-delete rule: with the emergency
 * "permitir exclusão" toggle off (the default) nothing on disk is deleted,
 * local or FTP, however deletion was triggered; with it manually on, only
 * the deleted manga's own path goes.
 */
class FileDeletionGuardTest {

    @TempDir
    lateinit var tempDir: File

    @BeforeEach
    fun installLogcat() {
        if (!LogcatLogger.isInstalled) {
            LogcatLogger.install()
        }
    }

    private fun preference(value: Boolean): Preference<Boolean> {
        val preference = mockk<Preference<Boolean>>()
        every { preference.get() } returns value
        return preference
    }

    private class Fixture(
        val manager: DownloadManager,
        val provider: DownloadProvider,
        val cache: DownloadCache,
        val pendingDeleter: DownloadPendingDeleter,
        val ftpDestination: FtpDownloadDestination,
        val ftpRemoteAccess: FtpRemoteAccess,
        val chapterRepository: ChapterRepository,
    )

    private fun fixture(
        allowDeletion: Boolean,
        destination: DownloadDestinationResolver.Destination =
            DownloadDestinationResolver.Destination.Default,
        globalPath: String = "",
    ): Fixture {
        val provider = mockk<DownloadProvider>(relaxed = true)
        coEvery { provider.findMangaDir(any(), any()) } returns null
        coEvery { provider.findSourceDir(any()) } returns null
        val resolver = mockk<DownloadDestinationResolver>()
        every { resolver.resolve(any(), any()) } returns destination
        every { resolver.overrideValue(any()) } returns null
        every { resolver.globalPath } returns globalPath
        val downloadPreferences = mockk<DownloadPreferences>()
        every { downloadPreferences.allowFileDeletion } returns preference(allowDeletion)
        val ftpDestination = mockk<FtpDownloadDestination>(relaxed = true)
        every { ftpDestination.markedChapterUrl(any()) } returns null
        every { ftpDestination.isConfigured } returns false
        val ftpRemoteAccess = mockk<FtpRemoteAccess>()
        val chapterRepository = mockk<ChapterRepository>(relaxed = true)
        coEvery { chapterRepository.getChapterByMangaId(any(), any()) } returns emptyList()
        val cache = mockk<DownloadCache>(relaxed = true)
        val pendingDeleter = mockk<DownloadPendingDeleter>(relaxed = true)
        every { pendingDeleter.getPendingChapters() } returns emptyMap()
        val manager = DownloadManager(
            context = mockk(relaxed = true),
            provider = provider,
            cache = cache,
            getCategories = mockk(relaxed = true),
            getManga = mockk(relaxed = true),
            getChapter = mockk(relaxed = true),
            sourceManager = mockk(relaxed = true),
            downloadPreferences = downloadPreferences,
            downloader = mockk(relaxed = true),
            pendingDeleter = pendingDeleter,
            ftpDownloadDestination = ftpDestination,
            ftpRemoteAccess = ftpRemoteAccess,
            chapterRepository = chapterRepository,
            destinationResolver = resolver,
        )
        return Fixture(manager, provider, cache, pendingDeleter, ftpDestination, ftpRemoteAccess, chapterRepository)
    }

    private fun mangaFolder(parent: File, name: String): File {
        val folder = File(parent, name).apply { mkdirs() }
        File(folder, "Capitulo 1.cbz").writeText("cbz")
        File(folder, "cover.jpg").writeText("cover")
        File(folder, "sinopse.txt").writeText("sinopse")
        File(folder, "others.txt").writeText("others")
        return folder
    }

    private val manga = Manga.create().copy(id = 1L, title = "Exemplo")
    private val source = mockk<Source>(relaxed = true)

    @Test
    fun `allow file deletion defaults to off and only the user turns it on`() {
        val preferences = DownloadPreferences(InMemoryPreferenceStore())
        assertFalse(preferences.allowFileDeletion.get())
        assertFalse(FileDeletionGuard.isDeletionAllowed(preferences.allowFileDeletion))
        preferences.allowFileDeletion.set(true)
        assertTrue(FileDeletionGuard.isDeletionAllowed(preferences.allowFileDeletion))
    }

    @Test
    fun `unreadable preference fails closed`() {
        val broken = mockk<Preference<Boolean>>()
        every { broken.get() } throws IllegalStateException("broken")
        assertFalse(FileDeletionGuard.isDeletionAllowed(broken))
    }

    @Test
    fun `only the fixed metadata files may be rewritten`() {
        assertTrue(FileDeletionGuard.isFixedMetadataFileName("cover.jpg"))
        assertTrue(FileDeletionGuard.isFixedMetadataFileName("sinopse.txt"))
        assertTrue(FileDeletionGuard.isFixedMetadataFileName("others.txt"))
        assertTrue(FileDeletionGuard.isFixedMetadataFileName("sync.txt"))
        assertTrue(FileDeletionGuard.isFixedMetadataFileName("category.txt"))
        assertFalse(FileDeletionGuard.isFixedMetadataFileName("Capitulo 1.cbz"))
        assertFalse(FileDeletionGuard.isFixedMetadataFileName("cover.png"))
        assertFalse(FileDeletionGuard.isFixedMetadataFileName("ComicInfo.xml"))
        assertFalse(FileDeletionGuard.isFixedMetadataFileName(null))
    }

    @Test
    fun `own staging deletion never escapes the staging root`() {
        val stagingRoot = File(tempDir, "download_staging").apply { mkdirs() }
        val staged = File(stagingRoot, "1/2/Capitulo 1.cbz").apply {
            parentFile!!.mkdirs()
            writeText("cbz")
        }
        val outside = File(tempDir, "Biblioteca/Capitulo 1.cbz").apply {
            parentFile!!.mkdirs()
            writeText("cbz")
        }

        assertTrue(FileDeletionGuard.deleteOwnStaging(staged, stagingRoot))
        assertFalse(staged.exists())
        assertFalse(FileDeletionGuard.deleteOwnStaging(outside, stagingRoot))
        assertTrue(outside.isFile)
        assertFalse(
            FileDeletionGuard.deleteOwnStaging(
                File(stagingRoot, "../Biblioteca/Capitulo 1.cbz"),
                stagingRoot,
            ),
        )
        assertTrue(outside.isFile)
        assertFalse(FileDeletionGuard.deleteOwnStaging(stagingRoot, stagingRoot))
        assertTrue(stagingRoot.isDirectory)
    }

    @Test
    fun `complete manga directory check refuses collections and protected roots`() {
        val library = File(tempDir, "downloads/Extensao").apply { mkdirs() }
        val mangaDir = mangaFolder(library, "Exemplo")
        val pageChapter = File(mangaDir, "Capitulo 2").apply { mkdirs() }
        File(pageChapter, "001.jpg").writeText("page")
        mangaFolder(library, "Outro Manga")

        assertTrue(FileDeletionGuard.isSafeCompleteMangaDirectory(mangaDir, listOf(library)))
        // The extension folder holds other manga: never a complete path.
        assertFalse(FileDeletionGuard.isSafeCompleteMangaDirectory(library, emptyList()))
        // The global path itself, and an ancestor of it, are protected.
        assertFalse(FileDeletionGuard.isSafeCompleteMangaDirectory(mangaDir, listOf(mangaDir)))
        assertFalse(
            FileDeletionGuard.isSafeCompleteMangaDirectory(
                library,
                listOf(File(library, "Exemplo")),
            ),
        )
    }

    @Test
    fun `disabled toggle deletes nothing local or remote`() {
        val mangaDir = mangaFolder(tempDir, "Exemplo")
        val chapterFile = File(mangaDir, "Capitulo 1.cbz")
        val fixture = fixture(
            allowDeletion = false,
            destination = DownloadDestinationResolver.Destination.Local(mangaDir),
        )
        val chapter = Chapter.create().copy(
            id = 10L,
            mangaId = 1L,
            name = "Capitulo 1",
            memo = DownloadDestinationResolver.memoWithLocalChapterFile(JsonObject(emptyMap()), chapterFile),
        )

        runBlocking {
            fixture.manager.deleteChapters(listOf(chapter), manga, source)
            fixture.manager.deleteManga(manga, source)
            val refused = fixture.manager.deleteMarkedLocalChapters(listOf(chapter), manga, source)
            assertEquals(setOf(10L), refused)
            fixture.manager.enqueueChaptersToDelete(listOf(chapter), manga)
            fixture.manager.deletePendingChapters()
            fixture.manager.renameManga(manga, "Novo Titulo")
        }

        assertTrue(chapterFile.isFile)
        assertTrue(File(mangaDir, "cover.jpg").isFile)
        assertTrue(File(mangaDir, "sinopse.txt").isFile)
        coVerify(exactly = 0) { fixture.ftpDestination.deleteRemoteChapter(any()) }
        verify(exactly = 0) { fixture.ftpRemoteAccess.listDirectory(any()) }
        verify(exactly = 0) { fixture.pendingDeleter.addChapters(any(), any()) }
        // The pending list is discarded, not kept for a later automatic run.
        verify(exactly = 1) { fixture.pendingDeleter.getPendingChapters() }
        coVerify(exactly = 0) { fixture.chapterRepository.update(any()) }
    }

    @Test
    fun `enabled toggle deletes only the manga complete local path`() {
        val library = File(tempDir, "downloads/Extensao").apply { mkdirs() }
        val mangaDir = mangaFolder(library, "Exemplo")
        val otherManga = mangaFolder(library, "Outro Manga")
        val fixture = fixture(
            allowDeletion = true,
            destination = DownloadDestinationResolver.Destination.Local(mangaDir),
            globalPath = library.absolutePath,
        )

        runBlocking { fixture.manager.deleteManga(manga, source) }

        assertFalse(mangaDir.exists())
        assertTrue(File(otherManga, "Capitulo 1.cbz").isFile)
        assertTrue(File(otherManga, "cover.jpg").isFile)
        assertTrue(library.isDirectory)
    }

    @Test
    fun `enabled toggle refuses a collection as complete local path`() {
        val library = File(tempDir, "Colecao").apply { mkdirs() }
        val otherManga = mangaFolder(library, "Outro Manga")
        val fixture = fixture(
            allowDeletion = true,
            destination = DownloadDestinationResolver.Destination.Local(library),
        )

        runBlocking { fixture.manager.deleteManga(manga, source) }

        assertTrue(File(otherManga, "Capitulo 1.cbz").isFile)
        assertTrue(File(otherManga, "cover.jpg").isFile)
    }

    @Test
    fun `enabled toggle deletes only the manga complete ftp path files`() {
        val mangaUrl = "ftp://example.invalid/downloads/Extensao/Exemplo"
        val fixture = fixture(
            allowDeletion = true,
            destination = DownloadDestinationResolver.Destination.Ftp(mangaUrl),
        )
        every { fixture.ftpRemoteAccess.listDirectory(mangaUrl) } returns listOf(
            RemoteStorageEntry("Capitulo 1.cbz", "$mangaUrl/Capitulo%201.cbz", 3, null, false),
            RemoteStorageEntry("cover.jpg", "$mangaUrl/cover.jpg", 3, null, false),
            RemoteStorageEntry("sinopse.txt", "$mangaUrl/sinopse.txt", 3, null, false),
            RemoteStorageEntry("Capitulo 2", "$mangaUrl/Capitulo%202", 0, null, true),
        )
        every { fixture.ftpRemoteAccess.listDirectory("$mangaUrl/Capitulo%202") } returns listOf(
            RemoteStorageEntry("001.jpg", "$mangaUrl/Capitulo%202/001.jpg", 3, null, false),
        )
        coEvery { fixture.ftpDestination.deleteRemoteChapter(any()) } returns Unit

        runBlocking { fixture.manager.deleteManga(manga, source) }

        coVerify(exactly = 1) { fixture.ftpDestination.deleteRemoteChapter("$mangaUrl/Capitulo%201.cbz") }
        coVerify(exactly = 1) { fixture.ftpDestination.deleteRemoteChapter("$mangaUrl/cover.jpg") }
        coVerify(exactly = 1) { fixture.ftpDestination.deleteRemoteChapter("$mangaUrl/sinopse.txt") }
        coVerify(exactly = 1) { fixture.ftpDestination.deleteRemoteChapter("$mangaUrl/Capitulo%202/001.jpg") }
        coVerify(exactly = 4) { fixture.ftpDestination.deleteRemoteChapter(any()) }
    }

    @Test
    fun `enabled toggle refuses an ftp collection as complete path`() {
        val collectionUrl = "ftp://example.invalid/downloads/Extensao"
        val fixture = fixture(
            allowDeletion = true,
            destination = DownloadDestinationResolver.Destination.Ftp(collectionUrl),
        )
        every { fixture.ftpRemoteAccess.listDirectory(collectionUrl) } returns listOf(
            RemoteStorageEntry("Outro Manga", "$collectionUrl/Outro%20Manga", 0, null, true),
        )
        every { fixture.ftpRemoteAccess.listDirectory("$collectionUrl/Outro%20Manga") } returns listOf(
            RemoteStorageEntry(
                "Capitulo 1.cbz",
                "$collectionUrl/Outro%20Manga/Capitulo%201.cbz",
                3,
                null,
                false,
            ),
        )
        coEvery { fixture.ftpDestination.deleteRemoteChapter(any()) } returns Unit

        runBlocking { fixture.manager.deleteManga(manga, source) }

        coVerify(exactly = 0) { fixture.ftpDestination.deleteRemoteChapter(any()) }
    }
}
