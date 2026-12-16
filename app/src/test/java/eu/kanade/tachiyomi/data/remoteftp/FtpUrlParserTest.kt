package eu.kanade.tachiyomi.data.remoteftp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FtpUrlParserTest {
    @Test fun `parses raw spaces parentheses and unicode path`() {
        val parsed = FtpUrlParser.parse("ftp://example.com/Manga/One Piece (日本語)")
        assertEquals("/Manga/One Piece (日本語)", parsed.path)
        assertEquals("ftp://example.com:21/Manga/One%20Piece%20(%E6%97%A5%E6%9C%AC%E8%AA%9E)", parsed.canonicalUrl())
    }

    @Test fun `decodes encoded path while plus remains literal`() {
        val parsed = FtpUrlParser.parse("ftp://example.com/a%20b/c%2Bd")
        assertEquals("/a b/c+d", parsed.path)
        assertEquals("ftp://example.com:21/a%20b/c+d", parsed.canonicalUrl())
    }

    @Test fun `parses optional credentials`() {
        val parsed = FtpUrlParser.parse("ftp://user%20name:p%40ss@example.com:2121/")
        assertEquals("user name", parsed.username)
        assertEquals("p@ss", parsed.password)
        assertEquals(2121, parsed.port)
        assertFalse(parsed.canonicalUrl().contains("user"))
        assertFalse(parsed.canonicalUrl().contains("p%40ss"))
    }

    @Test fun `parses literal user password and reserved path characters`() {
        val parsed = FtpUrlParser.parse("ftp://pc:0@example.com:2222/H/Backup mangás/A?B#C")

        assertEquals("pc", parsed.username)
        assertEquals("0", parsed.password)
        assertEquals("/H/Backup mangás/A?B#C", parsed.path)
        assertEquals("ftp://example.com:2222/H/Backup%20mang%C3%A1s/A%3FB%23C", parsed.canonicalUrl())
    }

    @Test fun `child url encodes child name and defaults apply`() {
        val parsed = FtpUrlParser.parse("ftp://example.com")
        assertEquals(21, parsed.port)
        assertEquals("/", parsed.path)
        assertNull(parsed.username)
        assertEquals("ftp://example.com:21/Some%20file%20(1).cbz", parsed.childUrl("Some file (1).cbz"))
    }

    @Test fun `treats query and fragment punctuation as literal path characters`() {
        val parsed = FtpUrlParser.parse("ftp://example.com/a?q=1#part")

        assertEquals("/a?q=1#part", parsed.path)
        assertEquals("ftp://example.com:21/a%3Fq=1%23part", parsed.canonicalUrl())
    }

    @Test fun `rejects non ftp schemes`() {
        listOf("http://example.com/a", "ftps://example.com/a", "sftp://example.com/a")
            .forEach { input ->
                try {
                    FtpUrlParser.parse(input)
                    throw AssertionError("Expected invalid URL: $input")
                } catch (_: IllegalArgumentException) {
                }
            }
    }
}
