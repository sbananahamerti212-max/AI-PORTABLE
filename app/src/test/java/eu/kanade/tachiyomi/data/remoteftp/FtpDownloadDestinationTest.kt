package eu.kanade.tachiyomi.data.remoteftp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class FtpDownloadDestinationTest {
    @Test
    fun `builds source and manga directories under downloads preserving unicode and punctuation`() {
        val directory = FtpDownloadDestination.canonicalDirectoryUrl(
            "ftp://pc:0@example.com:2222/H/Backup mangás",
            "downloads",
            "MangaFlix (PT-BR)",
            "A Calamidade Desceu, Eu Evolui para o Rei Carmesim",
        )

        assertEquals(
            "ftp://example.com:2222/H/Backup%20mang%C3%A1s/downloads/MangaFlix%20(PT-BR)/" +
                "A%20Calamidade%20Desceu,%20Eu%20Evolui%20para%20o%20Rei%20Carmesim",
            directory,
        )
    }

    @Test
    fun `child chapter urls remain credential free and encode spaces`() {
        val directory = FtpDownloadDestination.canonicalDirectoryUrl(
            "ftp://pc:0@example.com:2222/H/Backup mangás",
            "downloads",
            "MangaFlix (PT-BR)",
            "Título (PT-BR)",
        )

        val chapter = FtpUrlParser.parse(directory).childUrl("Capítulo 001.cbz")

        assertEquals(
            "ftp://example.com:2222/H/Backup%20mang%C3%A1s/downloads/MangaFlix%20(PT-BR)/" +
                "T%C3%ADtulo%20(PT-BR)/Cap%C3%ADtulo%20001.cbz",
            chapter,
        )
    }

    @Test
    fun `extension manga cover goes to downloads source manga cover jpg`() {
        val coverUrl = FtpDownloadDestination.coverUrl(
            baseUrl = "ftp://example.com:2222/H/Backup mangás",
            mangaUrl = "/manga/example",
            sourceDirectory = "MangaFlix (PT-BR)",
            mangaDirectory = "Título (PT-BR)",
        )

        assertEquals(
            "ftp://example.com:2222/H/Backup%20mang%C3%A1s/downloads/MangaFlix%20(PT-BR)/" +
                "T%C3%ADtulo%20(PT-BR)/cover.jpg",
            coverUrl,
        )
    }

    @Test
    fun `ftp manga cover stays in its own folder and unconfigured destination has no cover url`() {
        assertEquals(
            "ftp://example.com:2222/H/Manga/cover.jpg",
            FtpDownloadDestination.coverUrl(
                baseUrl = "",
                mangaUrl = "ftp://example.com:2222/H/Manga",
                sourceDirectory = "FTP",
                mangaDirectory = "Manga",
            ),
        )
        assertNull(
            FtpDownloadDestination.coverUrl(
                baseUrl = "",
                mangaUrl = "/manga/example",
                sourceDirectory = "Source",
                mangaDirectory = "Manga",
            ),
        )
    }

    @Test
    fun `remote download marker preserves unrelated chapter memo and contains no credentials`() {
        val original = buildJsonObject { put("custom", "keep") }
        val url = "ftp://example.com:2222/H/downloads/Source/Manga/Chapter.cbz"

        val updated = FtpDownloadDestination.memoWithRemoteChapterUrl(
            original,
            url,
            FtpDownloadDestination.REMOTE_CHAPTER_URL_KEY,
        )

        assertEquals("keep", updated["custom"]?.toString()?.trim('"'))
        assertEquals(url, FtpDownloadDestination.markedChapterUrlFromMemo(updated))
        assertTrue(updated.toString().contains(url))
        assertFalse(updated.toString().contains("user:pass@"))
    }
}
