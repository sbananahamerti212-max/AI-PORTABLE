package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.data.custom.DownloadDestinationResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DownloadDestinationCacheQueueTest {

    @TempDir
    lateinit var tempDir: File

    // DownloadCache destination fingerprint

    @Test
    fun `fingerprint is stable for the same destination`() {
        assertEquals(
            DownloadCache.destinationFingerprint("/storage/Mihon", "ftp://host:21/base"),
            DownloadCache.destinationFingerprint("/storage/Mihon", "ftp://host:21/base"),
        )
    }

    @Test
    fun `fingerprint changes with the global path`() {
        assertNotEquals(
            DownloadCache.destinationFingerprint("", ""),
            DownloadCache.destinationFingerprint("/storage/Mihon", ""),
        )
        assertNotEquals(
            DownloadCache.destinationFingerprint("/storage/Mihon", ""),
            DownloadCache.destinationFingerprint("/storage/Outro", ""),
        )
    }

    @Test
    fun `fingerprint changes with the ftp destination`() {
        assertNotEquals(
            DownloadCache.destinationFingerprint("", ""),
            DownloadCache.destinationFingerprint("", "ftp://host:21/base"),
        )
        assertNotEquals(
            DownloadCache.destinationFingerprint("", "ftp://host:21/base"),
            DownloadCache.destinationFingerprint("", "ftp://host:21/outra"),
        )
    }

    @Test
    fun `uri under check accepts children and rejects siblings`() {
        assertTrue(
            DownloadCache.isUriUnder(
                "content://tree/downloads%2FFonte%2FManga",
                "content://tree/downloads%2FFonte",
            ),
        )
        assertTrue(DownloadCache.isUriUnder("file:///storage/downloads/Fonte", "file:///storage/downloads"))
        assertFalse(DownloadCache.isUriUnder("file:///storage/downloads2/Fonte", "file:///storage/downloads"))
        assertFalse(DownloadCache.isUriUnder("/storage/override/Manga", "file:///storage/downloads"))
        assertFalse(DownloadCache.isUriUnder(null, "file:///storage/downloads"))
    }

    // Downloader queue filter, aware of the resolved destination

    private fun alreadyDownloaded(
        destination: DownloadDestinationResolver.Destination,
        defaultDownloadedChapterIds: Set<Long> = emptySet(),
        defaultFtpDirectoryUrl: String? = null,
        localMarkerFile: File? = null,
        remoteMarkerUrl: String? = null,
    ): Boolean = Downloader.isAlreadyDownloadedAtDestination(
        destination = destination,
        chapterId = CHAPTER_ID,
        chapterDirNames = listOf(CHAPTER_DIR),
        defaultDownloadedChapterIds = defaultDownloadedChapterIds,
        defaultFtpDirectoryUrl = defaultFtpDirectoryUrl,
        localMarkerFile = localMarkerFile,
        remoteMarkerUrl = remoteMarkerUrl,
    )

    @Test
    fun `local destination ignores markers and index from other destinations`() {
        val mangaDir = File(tempDir, "destino/Manga").apply { mkdirs() }
        val otherMarker = File(tempDir, "antigo/Manga/$CHAPTER_DIR.cbz").apply {
            parentFile.mkdirs()
            createNewFile()
        }

        assertFalse(
            alreadyDownloaded(
                destination = DownloadDestinationResolver.Destination.Local(mangaDir),
                defaultDownloadedChapterIds = setOf(CHAPTER_ID),
                localMarkerFile = otherMarker,
                remoteMarkerUrl = "ftp://host:21/base/downloads/Fonte/Manga/$CHAPTER_DIR.cbz",
            ),
        )
    }

    @Test
    fun `local destination counts a chapter file already in the resolved folder`() {
        val mangaDir = File(tempDir, "destino/Manga").apply { mkdirs() }
        File(mangaDir, "$CHAPTER_DIR.cbz").createNewFile()

        assertTrue(
            alreadyDownloaded(DownloadDestinationResolver.Destination.Local(mangaDir)),
        )
    }

    @Test
    fun `local destination counts a marker inside the resolved folder`() {
        val mangaDir = File(tempDir, "destino/Manga").apply { mkdirs() }
        val marker = File(mangaDir, "outro-nome.cbz").apply { createNewFile() }

        assertTrue(
            alreadyDownloaded(
                destination = DownloadDestinationResolver.Destination.Local(mangaDir),
                localMarkerFile = marker,
            ),
        )
    }

    @Test
    fun `ftp destination only counts markers inside the resolved folder`() {
        val destination = DownloadDestinationResolver.Destination.Ftp(
            "ftp://host:21/base/downloads/Fonte/Manga",
        )

        assertTrue(
            alreadyDownloaded(
                destination = destination,
                remoteMarkerUrl = "ftp://host:21/base/downloads/Fonte/Manga/$CHAPTER_DIR.cbz",
            ),
        )
        assertFalse(
            alreadyDownloaded(
                destination = destination,
                remoteMarkerUrl = "ftp://host:21/antigo/downloads/Fonte/Manga/$CHAPTER_DIR.cbz",
            ),
        )
        // A sibling folder sharing the prefix is not inside the resolved one
        assertFalse(
            alreadyDownloaded(
                destination = destination,
                remoteMarkerUrl = "ftp://host:21/base/downloads/Fonte/Manga2/$CHAPTER_DIR.cbz",
            ),
        )
    }

    @Test
    fun `default destination with ftp only counts markers at the configured base`() {
        val directoryUrl = "ftp://host:21/base/downloads/Fonte/Manga"

        assertTrue(
            alreadyDownloaded(
                destination = DownloadDestinationResolver.Destination.Default,
                defaultFtpDirectoryUrl = directoryUrl,
                remoteMarkerUrl = "$directoryUrl/$CHAPTER_DIR.cbz",
                defaultDownloadedChapterIds = emptySet(),
            ),
        )
        assertFalse(
            alreadyDownloaded(
                destination = DownloadDestinationResolver.Destination.Default,
                defaultFtpDirectoryUrl = directoryUrl,
                remoteMarkerUrl = "ftp://host:21/antigo/downloads/Fonte/Manga/$CHAPTER_DIR.cbz",
                // Downloaded to the standard folder before FTP was configured
                defaultDownloadedChapterIds = setOf(CHAPTER_ID),
            ),
        )
    }

    @Test
    fun `default destination without ftp counts the standard folder and ignores markers`() {
        val localMarker = File(tempDir, "override/Manga/$CHAPTER_DIR.cbz").apply {
            parentFile.mkdirs()
            createNewFile()
        }

        assertTrue(
            alreadyDownloaded(
                destination = DownloadDestinationResolver.Destination.Default,
                defaultDownloadedChapterIds = setOf(CHAPTER_ID),
            ),
        )
        assertFalse(
            alreadyDownloaded(
                destination = DownloadDestinationResolver.Destination.Default,
                localMarkerFile = localMarker,
                remoteMarkerUrl = "ftp://host:21/base/downloads/Fonte/Manga/$CHAPTER_DIR.cbz",
            ),
        )
    }

    private companion object {
        const val CHAPTER_ID = 42L
        const val CHAPTER_DIR = "Capitulo 1"
    }
}
