package eu.kanade.tachiyomi.data.custom

import eu.kanade.tachiyomi.data.remoteftp.FtpRemoteAccess
import eu.kanade.tachiyomi.data.remotestorage.RemoteStorageEntry
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.model.StubSource
import java.io.File
import java.nio.file.Files
import kotlin.time.Clock

class ActiveMangaFolderRefresherTest {

    private val source = StubSource(id = 42L, language = "pt-br", name = "MangaFlix")
    private val manga = Manga.create().copy(
        id = 1L,
        source = 42L,
        title = "Mangá A",
        favoriteAt = Clock.System.now(),
    )

    private fun refresher(
        synchronizer: CustomMangaSynchronizer,
        resolver: DownloadDestinationResolver,
        ftpRemoteAccess: FtpRemoteAccess = mockk(relaxed = true),
    ): ActiveMangaFolderRefresher {
        val mangaRepository = mockk<MangaRepository>()
        coEvery { mangaRepository.getMangaById(1L) } returns manga
        return ActiveMangaFolderRefresher(
            synchronizer = synchronizer,
            destinationResolver = resolver,
            ftpRemoteAccess = ftpRemoteAccess,
            mangaRepository = mangaRepository,
        )
    }

    private fun synchronizer(): CustomMangaSynchronizer {
        val synchronizer = mockk<CustomMangaSynchronizer>()
        coEvery { synchronizer.mountOfflineChapters(any<Manga>(), any<File>()) } returns 1
        coEvery {
            synchronizer.mountOfflineChapters(
                any<Manga>(),
                any<List<CustomMangaSynchronizer.OfflineChapterEntry>>(),
            )
        } returns 1
        coEvery { synchronizer.importMetadataFiles(any(), any()) } returns Unit
        coEvery { synchronizer.applyMetadataFiles(any(), any(), any()) } returns Unit
        coEvery { synchronizer.importCoverFromDirectory(any(), any()) } returns
            (CustomMangaSynchronizer.CoverStatus.IMPORTED to false)
        return synchronizer
    }

    @Test
    fun `refresh mounts the folder the resolver says is active`() = runBlocking {
        val globalMangaFolder = Files.createTempDirectory("global-manga").toFile()
        try {
            val synchronizer = synchronizer()
            val resolver = mockk<DownloadDestinationResolver>()
            // Local path saved but not in use: the resolver already falls
            // back to the global folder, and that is what gets mounted.
            every { resolver.resolve(any(), any()) } returns
                DownloadDestinationResolver.Destination.Local(globalMangaFolder)

            assertTrue(refresher(synchronizer, resolver).refresh(manga, source))
            coVerify { synchronizer.mountOfflineChapters(manga, globalMangaFolder) }
            coVerify { synchronizer.importMetadataFiles(manga, globalMangaFolder) }
            coVerify { synchronizer.importCoverFromDirectory(manga, globalMangaFolder) }
        } finally {
            globalMangaFolder.delete()
        }
    }

    @Test
    fun `refresh does nothing for the default destination`() = runBlocking {
        val synchronizer = synchronizer()
        val resolver = mockk<DownloadDestinationResolver>()
        every { resolver.resolve(any(), any()) } returns
            DownloadDestinationResolver.Destination.Default

        assertFalse(refresher(synchronizer, resolver).refresh(manga, source))
        coVerify(exactly = 0) { synchronizer.mountOfflineChapters(any<Manga>(), any<File>()) }
    }

    @Test
    fun `refresh mounts an ftp active folder and applies its metadata files`() = runBlocking {
        val synchronizer = synchronizer()
        val resolver = mockk<DownloadDestinationResolver>()
        every { resolver.resolve(any(), any()) } returns
            DownloadDestinationResolver.Destination.Ftp("ftp://host:21/backup/Mang%C3%A1%20A")
        val ftpRemoteAccess = mockk<FtpRemoteAccess>()
        every { ftpRemoteAccess.listDirectory(any()) } returns listOf(
            RemoteStorageEntry(
                name = "Capítulo 1.cbz",
                url = "ftp://host:21/backup/Mang%C3%A1%20A/Cap%C3%ADtulo%201.cbz",
                isDirectory = false,
                size = 10L,
                modifiedMillis = 1_000L,
            ),
            RemoteStorageEntry(
                name = "sinopse.txt",
                url = "ftp://host:21/backup/Mang%C3%A1%20A/sinopse.txt",
                isDirectory = false,
                size = 5L,
                modifiedMillis = 1_000L,
            ),
        )
        every { ftpRemoteAccess.readSmallFile(any(), any()) } returns "Sinopse".toByteArray()

        assertTrue(refresher(synchronizer, resolver, ftpRemoteAccess).refresh(manga, source))
        coVerify {
            synchronizer.mountOfflineChapters(
                manga,
                match<List<CustomMangaSynchronizer.OfflineChapterEntry>> { entries ->
                    entries.map { it.name } == listOf("Capítulo 1.cbz", "sinopse.txt")
                },
            )
        }
        coVerify { synchronizer.applyMetadataFiles(manga, "Sinopse", null) }
    }

    @Test
    fun `refresh survives an unreachable ftp folder`() = runBlocking {
        val synchronizer = synchronizer()
        val resolver = mockk<DownloadDestinationResolver>()
        every { resolver.resolve(any(), any()) } returns
            DownloadDestinationResolver.Destination.Ftp("ftp://host:21/backup/Manga")
        val ftpRemoteAccess = mockk<FtpRemoteAccess>()
        every { ftpRemoteAccess.listDirectory(any()) } throws RuntimeException("offline")

        assertFalse(refresher(synchronizer, resolver, ftpRemoteAccess).refresh(manga, source))
    }
}
