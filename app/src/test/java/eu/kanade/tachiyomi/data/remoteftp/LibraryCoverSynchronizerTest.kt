package eu.kanade.tachiyomi.data.remoteftp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

class LibraryCoverSynchronizerTest {
    @Test
    fun `local cover path mirrors the ftp downloads layout`() {
        assertEquals(
            listOf("downloads", "MangaFlix (PT-BR)", "Título (PT-BR)", "cover.jpg"),
            LibraryCoverSynchronizer.coverPathSegments("MangaFlix (PT-BR)", "Título (PT-BR)"),
        )
    }

    @Test
    fun `automatic cover is written only when destination cover is absent`() {
        assertEquals(
            LibraryCoverSynchronizer.WriteDecision.WRITE,
            LibraryCoverSynchronizer.writeDecision(
                destinationExists = false,
                sameContent = false,
                customCover = false,
                force = false,
            ),
        )
        assertEquals(
            LibraryCoverSynchronizer.WriteDecision.SKIP,
            LibraryCoverSynchronizer.writeDecision(
                destinationExists = true,
                sameContent = false,
                customCover = false,
                force = false,
            ),
        )
    }

    @Test
    fun `custom cover replaces a different destination cover but not an identical one`() {
        assertEquals(
            LibraryCoverSynchronizer.WriteDecision.WRITE,
            LibraryCoverSynchronizer.writeDecision(
                destinationExists = true,
                sameContent = false,
                customCover = true,
                force = false,
            ),
        )
        assertEquals(
            LibraryCoverSynchronizer.WriteDecision.WRITE,
            LibraryCoverSynchronizer.writeDecision(
                destinationExists = true,
                sameContent = false,
                customCover = true,
                force = true,
            ),
        )
        assertEquals(
            LibraryCoverSynchronizer.WriteDecision.SKIP,
            LibraryCoverSynchronizer.writeDecision(
                destinationExists = true,
                sameContent = true,
                customCover = true,
                force = true,
            ),
        )
    }

    @Test
    fun `ensure local directory creates downloads extension manga even without files to write`(
        @TempDir root: File,
    ) {
        val mangaDirectory = File(root, "mihon edge2/downloads/MangaFlix (PT-BR)/Exemplo")
        assertFalse(mangaDirectory.exists())

        LibraryCoverSynchronizer.ensureLocalDirectory(mangaDirectory)

        assertTrue(mangaDirectory.isDirectory)
        // No placeholder cover/metadata files: a later sync must still be
        // able to import or export the real ones.
        assertEquals(emptyList<File>(), mangaDirectory.listFiles()?.toList().orEmpty())

        // Idempotent: entering the library again keeps the folder.
        LibraryCoverSynchronizer.ensureLocalDirectory(mangaDirectory)
        assertTrue(mangaDirectory.isDirectory)
    }

    @Test
    fun `ensure local directory fails when the manga path is a file`(@TempDir root: File) {
        val file = File(root, "downloads/MangaFlix (PT-BR)/Exemplo")
        file.parentFile?.mkdirs()
        file.writeText("not a directory")

        assertThrows(IOException::class.java) {
            LibraryCoverSynchronizer.ensureLocalDirectory(file)
        }
    }

    @Test
    fun `ftp manga directory and metadata urls sit next to cover jpg`() {
        val coverUrl = "ftp://host:21/mihon/downloads/MangaFlix%20(PT-BR)/Exemplo/cover.jpg"

        assertEquals(
            "ftp://host:21/mihon/downloads/MangaFlix%20(PT-BR)/Exemplo",
            LibraryCoverSynchronizer.ftpMangaDirectoryUrl(coverUrl),
        )
        assertEquals(
            "ftp://host:21/mihon/downloads/MangaFlix%20(PT-BR)/Exemplo/sinopse.txt",
            LibraryCoverSynchronizer.ftpSiblingUrl(coverUrl, "sinopse.txt"),
        )
        assertEquals(
            "ftp://host:21/mihon/downloads/MangaFlix%20(PT-BR)/Exemplo/others.txt",
            LibraryCoverSynchronizer.ftpSiblingUrl(coverUrl, "others.txt"),
        )
    }
}
