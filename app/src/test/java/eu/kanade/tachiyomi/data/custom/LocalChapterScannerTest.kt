package eu.kanade.tachiyomi.data.custom

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class LocalChapterScannerTest {

    @Test
    fun scansCbzNumericallyAndReservesCapaArchive() {
        val directory = Files.createTempDirectory("mangá local (teste)").toFile()
        try {
            listOf(
                "Capítulo 2.cbz",
                "Capítulo 10.cbz",
                "Capítulo 2.5.cbz",
                "capa.cbz",
                "extras.zip",
            ).forEach { directory.resolve(it).writeBytes(byteArrayOf()) }

            val chapters = LocalChapterScanner.scanChapters(directory, "Título")
            val covers = LocalChapterScanner.findCoverFiles(directory)

            assertEquals(
                listOf("Capítulo 10", "Capítulo 2.5", "Capítulo 2"),
                chapters.map { it.name },
            )
            assertEquals("2.5", chapters.first { it.name == "Capítulo 2.5" }.number)
            assertEquals(listOf("capa.cbz"), covers.map { it.name })
            assertFalse(chapters.any { it.name.equals("capa", ignoreCase = true) })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun coverChoiceUsesStableExtensionPriority() {
        val directory = Files.createTempDirectory("capa (cover)").toFile()
        try {
            listOf("capa.webp", "capa.jpeg", "capa.png", "capa.jpg").forEach {
                directory.resolve(it).writeBytes(byteArrayOf())
            }

            assertEquals(
                listOf("capa.jpg", "capa.jpeg", "capa.png", "capa.webp"),
                LocalChapterScanner.findCoverFiles(directory).map { it.name },
            )
            assertTrue(LocalChapterScanner.findCoverFiles(directory).size > 1)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun recognizesReservedCoverVariantsWithoutIndexingThemAsChapters() {
        val directory = Files.createTempDirectory("capa (reserved)").toFile()
        try {
            listOf("capa.jpg", "capa.jpeg", "capa.png", "capa.webp", "capa.cbz", "Capítulo 1.cbz")
                .forEach { directory.resolve(it).writeBytes(byteArrayOf()) }

            assertEquals(
                listOf("capa.jpg", "capa.jpeg", "capa.png", "capa.webp", "capa.cbz"),
                LocalChapterScanner.findCoverFiles(directory).map { it.name },
            )
            assertEquals(listOf("Capítulo 1"), LocalChapterScanner.scanChapters(directory, "Manga").map { it.name })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun recognizesMihonCoverAliasesWithoutIndexingCbzAsChapters() {
        val directory = Files.createTempDirectory("cover (reserved)").toFile()
        try {
            listOf("cover.jpg", "cover.jpeg", "cover.png", "cover.webp", "cover.cbz", "Chapter 1.cbz")
                .forEach { directory.resolve(it).writeBytes(byteArrayOf()) }

            assertEquals(
                listOf("cover.jpg", "cover.jpeg", "cover.png", "cover.webp", "cover.cbz"),
                LocalChapterScanner.findCoverFiles(directory).map { it.name },
            )
            assertEquals(listOf("Chapter 1"), LocalChapterScanner.scanChapters(directory, "Manga").map { it.name })
        } finally {
            directory.deleteRecursively()
        }
    }
}
