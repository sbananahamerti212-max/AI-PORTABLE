package eu.kanade.tachiyomi.data.custom

import android.content.Context
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.custom.GlobalLibraryStructure.Entry
import eu.kanade.tachiyomi.data.custom.GlobalLibraryStructure.Kind
import eu.kanade.tachiyomi.data.custom.GlobalLibraryStructure.MangaFolder
import eu.kanade.tachiyomi.data.download.DownloadProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.manga.repository.MangaRepository
import java.io.File

class GlobalLibraryStructureTest {

    private fun dir(name: String) = Entry(name, isDirectory = true)

    private fun file(name: String) = Entry(name, isDirectory = false)

    private fun recognize(
        rootSegments: List<String>,
        knownExtensionFolderNames: Set<String> = emptySet(),
        tree: Map<List<String>, List<Entry>>,
    ) = GlobalLibraryStructure.recognize(rootSegments, knownExtensionFolderNames) { segments ->
        tree[segments].orEmpty()
    }

    @Test
    fun `root containing downloads extension manga mounts every manga`() {
        val recognition = recognize(
            rootSegments = listOf("storage", "emulated", "0", "Backup mangás"),
            tree = mapOf(
                emptyList<String>() to listOf(dir("downloads")),
                listOf("downloads") to listOf(dir("MangaFlix (PT-BR)"), dir("Outra Fonte (EN)")),
                listOf("downloads", "MangaFlix (PT-BR)") to listOf(dir("Mangá A"), dir("Mangá B")),
                listOf("downloads", "Outra Fonte (EN)") to listOf(dir("Manga C")),
            ),
        )

        assertEquals(Kind.ROOT, recognition.kind)
        assertFalse(recognition.stripDownloadsSegment)
        assertEquals(
            listOf(
                MangaFolder(
                    "MangaFlix (PT-BR)",
                    "Mangá A",
                    listOf("downloads", "MangaFlix (PT-BR)", "Mangá A"),
                ),
                MangaFolder(
                    "MangaFlix (PT-BR)",
                    "Mangá B",
                    listOf("downloads", "MangaFlix (PT-BR)", "Mangá B"),
                ),
                MangaFolder(
                    "Outra Fonte (EN)",
                    "Manga C",
                    listOf("downloads", "Outra Fonte (EN)", "Manga C"),
                ),
            ),
            recognition.mangaFolders,
        )
    }

    @Test
    fun `root with downloads structure ignores stray folders beside it`() {
        val recognition = recognize(
            rootSegments = listOf("Backup mangás"),
            tree = mapOf(
                emptyList<String>() to listOf(dir("downloads"), dir("capas soltas")),
                listOf("downloads") to listOf(dir("MangaFlix (PT-BR)")),
                listOf("downloads", "MangaFlix (PT-BR)") to listOf(dir("Mangá A")),
            ),
        )

        assertEquals(Kind.ROOT, recognition.kind)
        assertEquals(listOf("Mangá A"), recognition.mangaFolders.map { it.title })
    }

    @Test
    fun `downloads folder itself is a root and strips its segment`() {
        val recognition = recognize(
            rootSegments = listOf("Backup mangás", "downloads"),
            tree = mapOf(
                emptyList<String>() to listOf(dir("MangaFlix (PT-BR)")),
                listOf("MangaFlix (PT-BR)") to listOf(dir("Mangá A")),
            ),
        )

        assertEquals(Kind.ROOT, recognition.kind)
        assertTrue(recognition.stripDownloadsSegment)
        assertEquals(
            listOf(
                MangaFolder(
                    "MangaFlix (PT-BR)",
                    "Mangá A",
                    listOf("MangaFlix (PT-BR)", "Mangá A"),
                ),
            ),
            recognition.mangaFolders,
        )
    }

    @Test
    fun `extension folder inside downloads containing only manga`() {
        val recognition = recognize(
            rootSegments = listOf("Backup mangás", "downloads", "MangaFlix (PT-BR)"),
            tree = mapOf(
                emptyList<String>() to listOf(dir("Mangá B"), dir("Mangá A"), file("leiame.txt")),
            ),
        )

        assertEquals(Kind.EXTENSION, recognition.kind)
        assertEquals(
            listOf(
                MangaFolder("MangaFlix (PT-BR)", "Mangá A", listOf("Mangá A")),
                MangaFolder("MangaFlix (PT-BR)", "Mangá B", listOf("Mangá B")),
            ),
            recognition.mangaFolders,
        )
    }

    @Test
    fun `extension folder outside downloads is recognized by installed name`() {
        val tree = mapOf(emptyList<String>() to listOf(dir("Mangá A")))

        val recognized = recognize(
            rootSegments = listOf("Backup", "MangaFlix (PT-BR)"),
            knownExtensionFolderNames = setOf("MangaFlix (PT-BR)", "MangaFlix"),
            tree = tree,
        )
        assertEquals(Kind.EXTENSION, recognized.kind)
        assertEquals("MangaFlix (PT-BR)", recognized.mangaFolders.single().extensionName)

        // Without the installed extension the same folder still mounts
        // offline, just without an extension name to link to.
        val offline = recognize(
            rootSegments = listOf("Backup", "MangaFlix (PT-BR)"),
            tree = tree,
        )
        assertEquals(Kind.COLLECTION, offline.kind)
        assertEquals(null, offline.mangaFolders.single().extensionName)
        assertEquals("Mangá A", offline.mangaFolders.single().title)
    }

    @Test
    fun `plain collection of manga folders keeps mounting offline`() {
        val recognition = recognize(
            rootSegments = listOf("Meus mangás"),
            tree = mapOf(
                emptyList<String>() to listOf(dir("Mangá A"), dir(".oculto"), file("cover.jpg")),
            ),
        )

        assertEquals(Kind.COLLECTION, recognition.kind)
        assertEquals(
            listOf(MangaFolder(null, "Mangá A", listOf("Mangá A"))),
            recognition.mangaFolders,
        )
    }

    @Test
    fun `manga folder named downloads among others stays a manga folder`() {
        val recognition = recognize(
            rootSegments = listOf("Meus mangás"),
            tree = mapOf(
                emptyList<String>() to listOf(dir("downloads"), dir("Mangá A")),
                listOf("downloads") to listOf(file("Capítulo 1.cbz"), file("cover.jpg")),
            ),
        )

        assertEquals(Kind.COLLECTION, recognition.kind)
        assertEquals(
            listOf("downloads", "Mangá A"),
            recognition.mangaFolders.map { it.title },
        )
    }

    @Test
    fun `single manga folder inside downloads extension`() {
        val recognition = recognize(
            rootSegments = listOf("Backup mangás", "downloads", "MangaFlix (PT-BR)", "Mangá A"),
            tree = mapOf(
                emptyList<String>() to listOf(
                    file("Capítulo 1.cbz"),
                    file("cover.jpg"),
                    file("sinopse.txt"),
                    file("others.txt"),
                ),
            ),
        )

        assertEquals(Kind.SINGLE_MANGA, recognition.kind)
        assertEquals(
            listOf(MangaFolder("MangaFlix (PT-BR)", "Mangá A", emptyList())),
            recognition.mangaFolders,
        )
    }

    @Test
    fun `empty and metadata only folders mount nothing yet`() {
        val empty = recognize(
            rootSegments = listOf("Novo destino"),
            tree = mapOf(emptyList<String>() to emptyList()),
        )
        assertEquals(Kind.EMPTY, empty.kind)
        assertTrue(empty.mangaFolders.isEmpty())

        val metadataOnly = recognize(
            rootSegments = listOf("Novo destino"),
            tree = mapOf(
                emptyList<String>() to listOf(file("cover.jpg"), file("sinopse.txt")),
            ),
        )
        assertEquals(Kind.EMPTY, metadataOnly.kind)

        val emptyDownloads = recognize(
            rootSegments = listOf("Backup mangás"),
            tree = mapOf(
                emptyList<String>() to listOf(dir("downloads")),
                listOf("downloads") to emptyList(),
            ),
        )
        assertEquals(Kind.ROOT, emptyDownloads.kind)
        assertTrue(emptyDownloads.mangaFolders.isEmpty())
    }

    @Test
    fun `root with empty extension folders is still a root not a collection`() {
        val recognition = recognize(
            rootSegments = listOf("Backup mangás"),
            tree = mapOf(
                emptyList<String>() to listOf(dir("downloads"), dir("capas soltas")),
                listOf("downloads") to listOf(dir("MangaFlix (PT-BR)")),
                listOf("downloads", "MangaFlix (PT-BR)") to emptyList(),
            ),
        )

        assertEquals(Kind.ROOT, recognition.kind)
        assertTrue(recognition.mangaFolders.isEmpty())
    }

    @Test
    fun `manga folder with metadata files and chapter subfolders is a single manga`() {
        val recognition = recognize(
            rootSegments = listOf("Meus mangás", "Mangá A"),
            tree = mapOf(
                emptyList<String>() to listOf(
                    dir("Capítulo 1"),
                    file("cover.jpg"),
                    file("sinopse.txt"),
                    file("others.txt"),
                    file("sync.txt"),
                ),
            ),
        )

        assertEquals(Kind.SINGLE_MANGA, recognition.kind)
        assertEquals(
            listOf(MangaFolder(null, "Mangá A", emptyList())),
            recognition.mangaFolders,
        )
    }

    @Test
    fun `manga folder with only metadata files still mounts as a single manga`() {
        val recognition = recognize(
            rootSegments = listOf("Meus mangás", "Mangá A"),
            tree = mapOf(
                emptyList<String>() to listOf(file("cover.jpg"), file("sinopse.txt")),
            ),
        )

        assertEquals(Kind.SINGLE_MANGA, recognition.kind)
        assertEquals("Mangá A", recognition.mangaFolders.single().title)
    }

    @Test
    fun `saved global segments are the root or extension folder never the manga`() {
        fun saved(rootSegments: List<String>, tree: Map<List<String>, List<Entry>>) =
            GlobalLibraryStructure.savedGlobalSegments(
                rootSegments,
                recognize(rootSegments, tree = tree),
            )

        // Root Backup mangás: as pasted.
        assertEquals(
            listOf("Backup mangás"),
            saved(
                listOf("Backup mangás"),
                mapOf(
                    emptyList<String>() to listOf(dir("downloads")),
                    listOf("downloads") to listOf(dir("MangaFlix (PT-BR)")),
                    listOf("downloads", "MangaFlix (PT-BR)") to listOf(dir("Mangá A")),
                ),
            ),
        )
        // downloads folder itself: its parent root.
        assertEquals(
            listOf("Backup mangás"),
            saved(
                listOf("Backup mangás", "downloads"),
                mapOf(
                    emptyList<String>() to listOf(dir("MangaFlix (PT-BR)")),
                    listOf("MangaFlix (PT-BR)") to listOf(dir("Mangá A")),
                ),
            ),
        )
        // Extension folder: as pasted, inside or outside downloads.
        assertEquals(
            listOf("Backup mangás", "downloads", "MangaFlix (PT-BR)"),
            saved(
                listOf("Backup mangás", "downloads", "MangaFlix (PT-BR)"),
                mapOf(emptyList<String>() to listOf(dir("Mangá A"))),
            ),
        )
        // Single manga in downloads/extension/manga: the extension folder.
        assertEquals(
            listOf("Backup mangás", "downloads", "MangaFlix (PT-BR)"),
            saved(
                listOf("Backup mangás", "downloads", "MangaFlix (PT-BR)", "Mangá A"),
                mapOf(emptyList<String>() to listOf(file("Capítulo 1.cbz"), file("sinopse.txt"))),
            ),
        )
        // Single manga folder elsewhere: its parent collection, so downloads
        // never land inside the manga folder itself.
        assertEquals(
            listOf("Meus mangás"),
            saved(
                listOf("Meus mangás", "Mangá A"),
                mapOf(emptyList<String>() to listOf(file("Capítulo 1.cbz"), file("others.txt"))),
            ),
        )
    }

    @Test
    fun `extension folder matching is exact apart from case and spaces`() {
        val candidates = setOf("MangaFlix (PT-BR)", "MangaFlix")
        assertTrue(GlobalLibraryStructure.matchesExtensionFolder("mangaflix (pt-br)", candidates))
        assertTrue(GlobalLibraryStructure.matchesExtensionFolder("MangaFlix", candidates))
        assertFalse(GlobalLibraryStructure.matchesExtensionFolder("MangaFlix (EN)", candidates))
        assertFalse(GlobalLibraryStructure.matchesExtensionFolder("MangaFlix BR", candidates))
    }

    @Test
    fun `title matching allows filename variants but not similar titles`() {
        assertTrue(
            GlobalLibraryStructure.titleMatchesFolder(
                title = "Mangá: A",
                folderName = "Mangá_ A",
                titleFileNameVariants = setOf("Mangá_ A"),
            ),
        )
        assertFalse(
            GlobalLibraryStructure.titleMatchesFolder(
                title = "Mangá A",
                folderName = "Mangá B",
                titleFileNameVariants = setOf("Mangá A"),
            ),
        )
    }

    @Test
    fun `offline mount marks exact name as same index and different name as second`() = runBlocking {
        val chapterRepository = mockk<ChapterRepository>()
        val downloadProvider = mockk<DownloadProvider>()
        val synchronizer = CustomMangaSynchronizer(
            context = mockk<Context>(relaxed = true),
            mangaRepository = mockk<MangaRepository>(relaxed = true),
            chapterRepository = chapterRepository,
            coverCache = mockk<CoverCache>(relaxed = true),
            updateManga = mockk<UpdateManga>(relaxed = true),
            customMangaRepository = mockk<CustomMangaRepository>(relaxed = true),
            downloadProvider = downloadProvider,
        )
        val manga = Manga.create().copy(id = 1L, source = 42L, title = "Mangá A")
        val onlineChapter = Chapter.create().copy(
            id = 10L,
            mangaId = 1L,
            url = "/online/capitulo-1",
            name = "Capítulo 1",
        )
        coEvery { chapterRepository.getChapterByMangaId(1L, false) } returns listOf(onlineChapter)
        every {
            downloadProvider.getValidChapterDirNames(any(), any(), any())
        } answers {
            val name = firstArg<String>()
            listOf(name, "$name.cbz")
        }
        val updates = mutableListOf<ChapterUpdate>()
        coEvery { chapterRepository.update(any()) } answers {
            updates += firstArg<ChapterUpdate>()
        }
        var added: List<Chapter> = emptyList()
        coEvery {
            chapterRepository.updateFromRemote(emptyList(), any(), emptyList())
        } answers {
            added = secondArg()
            added
        }

        val folder = "/Backup mangás/downloads/MangaFlix (PT-BR)/Mangá A"
        fun entry(name: String) = CustomMangaSynchronizer.OfflineChapterEntry(
            name = name,
            url = "$folder/$name",
            localFile = File(folder, name),
            ftpUrl = null,
            isDirectory = false,
            modifiedMillis = 1_000L,
        )
        val mounted = synchronizer.mountOfflineChapters(
            manga,
            listOf(
                entry("Capítulo 1.cbz"),
                entry("Capítulo 01.cbz"),
                entry("cover.jpg"),
                entry("sinopse.txt"),
                entry("others.txt"),
            ),
        )

        assertEquals(2, mounted)
        // Exact download name: same index, only marked downloaded.
        assertEquals(listOf(10L), updates.map { it.id })
        assertEquals(
            "$folder/Capítulo 1.cbz",
            updates.single().memo
                ?.get(DownloadDestinationResolver.LOCAL_CHAPTER_FILE_KEY)
                ?.jsonPrimitive?.content,
        )
        // Different name: a second, offline-only index. Metadata and cover
        // files never become indices, and nothing is removed.
        assertEquals(listOf("Capítulo 01"), added.map { it.name })
        assertEquals(
            "true",
            added.single().memo["mihon_local_offline_index"]?.jsonPrimitive?.content,
        )
    }
}
