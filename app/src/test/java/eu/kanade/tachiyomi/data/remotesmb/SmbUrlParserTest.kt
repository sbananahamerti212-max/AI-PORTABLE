package eu.kanade.tachiyomi.data.remotesmb

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SmbUrlParserTest {
    @Test
    fun `parses credentials and literal unicode path and canonicalizes without credentials`() {
        val url = SmbUrlParser.parse("smb://reader:p%40ss@nas.example:1445/Comics/青い 空/%23cover.cbz")

        assertEquals("nas.example", url.host)
        assertEquals(1445, url.port)
        assertEquals("Comics", url.share)
        assertEquals("/青い 空/#cover.cbz", url.path)
        assertEquals("reader", url.username)
        assertEquals("p@ss", url.password)
        assertEquals("smb://nas.example:1445/Comics/%E9%9D%92%E3%81%84%20%E7%A9%BA/%23cover.cbz", url.canonicalUrl())
        assertFalse(url.canonicalUrl().contains("reader"))
        assertFalse(url.canonicalUrl().contains("p%40ss"))
        assertFalse(url.toString().contains("p@ss"))
    }

    @Test
    fun `canonical url keeps share and encodes child names`() {
        val url = SmbUrlParser.parse("smb://[2001:db8::4]/manga/vol 1")

        assertEquals("smb://[2001:db8::4]:445/manga/vol%201", url.canonicalUrl())
        assertEquals("smb://[2001:db8::4]:445/manga/vol%201/%E7%AC%AC%202%20%E8%A9%B1.cbz", url.childUrl("第 2 話.cbz"))
        assertNull(url.username)
        assertNull(url.password)
    }

    @Test
    fun `preserves query and fragment punctuation as path characters`() {
        val url = SmbUrlParser.parse("smb://nas.example/share/file?token=#part")

        assertEquals("/file?token=#part", url.path)
        assertEquals("smb://nas.example:445/share/file%3Ftoken=%23part", url.canonicalUrl())
    }

    @Test
    fun `rejects missing share malformed authority and invalid encoded utf8`() {
        listOf(
            "smb://nas.example",
            "smb://nas.example/",
            "smb://nas.example:0/share",
            "smb://[2001:db8::4/share",
            "smb://nas.example/share/%C3%28",
        ).forEach { input ->
            assertThrows(IllegalArgumentException::class.java) { SmbUrlParser.parse(input) }
        }
    }
}
