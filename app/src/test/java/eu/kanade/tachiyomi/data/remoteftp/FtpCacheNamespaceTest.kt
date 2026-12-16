package eu.kanade.tachiyomi.data.remoteftp

import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class FtpCacheNamespaceTest {
    @Test
    fun `cache namespace changes when the password changes`() {
        val first = ftpCacheNamespace(
            canonicalUrl = "ftp://example.com:21/chapter.cbz",
            size = 1024,
            modifiedAt = "20261215120000",
            username = "pc",
            password = "0",
        )
        val second = ftpCacheNamespace(
            canonicalUrl = "ftp://example.com:21/chapter.cbz",
            size = 1024,
            modifiedAt = "20261215120000",
            username = "pc",
            password = "changed",
        )

        assertNotNull(first)
        assertNotEquals(first, second)
    }
}
