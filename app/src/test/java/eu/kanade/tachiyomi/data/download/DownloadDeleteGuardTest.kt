package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.data.custom.DownloadDestinationResolver
import eu.kanade.tachiyomi.source.Source
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import logcat.LogcatLogger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import java.io.File

class DownloadDeleteGuardTest {

    @TempDir
    lateinit var tempDir: File

    @BeforeEach
    fun installLogcat() {
        // No Android logger in unit tests; refusals only log.
        if (!LogcatLogger.isInstalled) {
            LogcatLogger.install()
        }
    }

    private fun mangaFolder(parent: File, name: String): File {
        val folder = File(parent, name).apply { mkdirs() }
        File(folder, "Capitulo 1.cbz").writeText("cbz")
        File(folder, "Capitulo 2.cbz").writeText("cbz")
        File(folder, "cover.jpg").writeText("cover")
        File(folder, "sinopse.txt").writeText("sinopse")
        return folder
    }

    private fun managerFor(
        mangaDir: File,
        chapterRepository: ChapterRepository,
    ): DownloadManager {
        val provider = mockk<DownloadProvider>()
        coEvery { provider.findMangaDir(any(), any()) } returns null
        val resolver = mockk<DownloadDestinationResolver>()
        every { resolver.resolve(any(), any()) } returns
            DownloadDestinationResolver.Destination.Local(mangaDir)
        every { resolver.overrideValue(any()) } returns mangaDir.absolutePath
        every { resolver.globalPath } returns ""
        // These tests exercise deletion itself, so the emergency toggle is
        // manually enabled; the disabled case is covered in
        // FileDeletionGuardTest.
        val downloadPreferences = mockk<DownloadPreferences>()
        val allowFileDeletion = mockk<Preference<Boolean>>()
        every { allowFileDeletion.get() } returns true
        every { downloadPreferences.allowFileDeletion } returns allowFileDeletion
        return DownloadManager(
            context = mockk(relaxed = true),
            provider = provider,
            cache = mockk(relaxed = true),
            getCategories = mockk(relaxed = true),
            getManga = mockk(relaxed = true),
            getChapter = mockk(relaxed = true),
            sourceManager = mockk(relaxed = true),
            downloadPreferences = downloadPreferences,
            downloader = mockk(relaxed = true),
            pendingDeleter = mockk(relaxed = true),
            ftpDownloadDestination = mockk(relaxed = true),
            ftpRemoteAccess = mockk(relaxed = true),
            chapterRepository = chapterRepository,
            destinationResolver = resolver,
        )
    }

    private fun markedChapter(target: File): Chapter = Chapter.create().copy(
        id = 10L,
        mangaId = 1L,
        name = target.name,
        memo = DownloadDestinationResolver.memoWithLocalChapterFile(
            JsonObject(emptyMap()),
            target,
        ),
    )

    private fun deleteMarked(mangaDir: File, target: File, repository: ChapterRepository) =
        runBlocking {
            managerFor(mangaDir, repository).deleteMarkedLocalChapters(
                chapters = listOf(markedChapter(target)),
                manga = Manga.create().copy(id = 1L, title = "Exemplo"),
                source = mockk<Source>(relaxed = true),
            )
        }

    @Test
    fun `collection folder marked as chapter is never deleted`() {
        // Regression: an override pointing at a collection folder mounted its
        // manga subfolders as chapters, and deleting one wiped the library.
        val collection = File(tempDir, "Colecao").apply { mkdirs() }
        val otherManga = mangaFolder(collection, "Outro Manga")
        mangaFolder(collection, "Mais Um Manga")
        val repository = mockk<ChapterRepository>(relaxed = true)

        val refused = deleteMarked(collection, otherManga, repository)

        assertEquals(setOf(10L), refused)
        assertTrue(otherManga.isDirectory)
        assertEquals(
            setOf("Capitulo 1.cbz", "Capitulo 2.cbz", "cover.jpg", "sinopse.txt"),
            otherManga.listFiles()!!.map { it.name }.toSet(),
        )
        assertTrue(File(collection, "Mais Um Manga/Capitulo 1.cbz").isFile)
        coVerify(exactly = 0) { repository.update(any()) }
    }

    @Test
    fun `override folder itself marked as chapter is never deleted`() {
        val collection = File(tempDir, "Colecao").apply { mkdirs() }
        mangaFolder(collection, "Outro Manga")
        val repository = mockk<ChapterRepository>(relaxed = true)

        val refused = deleteMarked(collection, collection, repository)

        assertEquals(setOf(10L), refused)
        assertTrue(File(collection, "Outro Manga/Capitulo 1.cbz").isFile)
        coVerify(exactly = 0) { repository.update(any()) }
    }

    @Test
    fun `cbz chapter in the manga folder is deleted and marker cleared`() {
        val mangaDir = mangaFolder(tempDir, "Exemplo")
        val chapterFile = File(mangaDir, "Capitulo 1.cbz")
        val repository = mockk<ChapterRepository>(relaxed = true)

        val refused = deleteMarked(mangaDir, chapterFile, repository)

        assertEquals(emptySet<Long>(), refused)
        assertFalse(chapterFile.exists())
        assertTrue(File(mangaDir, "cover.jpg").isFile)
        coVerify(exactly = 1) { repository.update(any()) }
    }

    @Test
    fun `flat page folder chapter is deleted`() {
        val mangaDir = File(tempDir, "Exemplo").apply { mkdirs() }
        val chapterDir = File(mangaDir, "Capitulo 1").apply { mkdirs() }
        File(chapterDir, "001.jpg").writeText("page")
        File(chapterDir, "002.png").writeText("page")
        val repository = mockk<ChapterRepository>(relaxed = true)

        val refused = deleteMarked(mangaDir, chapterDir, repository)

        assertEquals(emptySet<Long>(), refused)
        assertFalse(chapterDir.exists())
        coVerify(exactly = 1) { repository.update(any()) }
    }

    @Test
    fun `chapter outside the manga folder or nested below it is refused`() {
        val mangaDir = mangaFolder(tempDir, "Exemplo")
        val outside = File(tempDir, "Fora.cbz").apply { writeText("cbz") }
        val nested = File(mangaDir, "Sub/Capitulo 9.cbz").apply {
            parentFile!!.mkdirs()
            writeText("cbz")
        }

        assertFalse(
            DownloadDeleteGuard.isSafeChapterTarget(
                target = outside,
                mangaDirs = listOf(mangaDir),
                protectedRoots = listOf(mangaDir),
            ),
        )
        assertFalse(
            DownloadDeleteGuard.isSafeChapterTarget(
                target = nested,
                mangaDirs = listOf(mangaDir),
                protectedRoots = listOf(mangaDir),
            ),
        )
        assertTrue(outside.isFile)
        assertTrue(nested.isFile)
    }

    @Test
    fun `scan predicate only mounts flat page folders as chapters`() {
        val mangaDir = mangaFolder(tempDir, "Outro Manga")
        val pageFolder = File(tempDir, "Capitulo 1").apply { mkdirs() }
        File(pageFolder, "001.jpg").writeText("page")
        val emptyFolder = File(tempDir, "Vazia").apply { mkdirs() }
        val nestedFolder = File(tempDir, "Aninhada").apply { mkdirs() }
        File(nestedFolder, "001.jpg").writeText("page")
        File(nestedFolder, "sub").mkdirs()

        assertFalse(DownloadDeleteGuard.looksLikeChapterDirectory(mangaDir, requirePages = true))
        assertTrue(DownloadDeleteGuard.looksLikeChapterDirectory(pageFolder, requirePages = true))
        assertFalse(DownloadDeleteGuard.looksLikeChapterDirectory(emptyFolder, requirePages = true))
        assertFalse(DownloadDeleteGuard.looksLikeChapterDirectory(nestedFolder, requirePages = true))
    }

    @Test
    fun `invalid entry names are refused`() {
        assertFalse(DownloadDeleteGuard.isValidEntryName(null))
        assertFalse(DownloadDeleteGuard.isValidEntryName(""))
        assertFalse(DownloadDeleteGuard.isValidEntryName("."))
        assertFalse(DownloadDeleteGuard.isValidEntryName(".."))
        assertFalse(DownloadDeleteGuard.isValidEntryName("a/b"))
        assertTrue(DownloadDeleteGuard.isValidEntryName("Capitulo 1.cbz"))
    }
}
