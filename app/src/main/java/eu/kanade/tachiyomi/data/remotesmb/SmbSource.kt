package eu.kanade.tachiyomi.data.remotesmb

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.remotestorage.RemoteArchiveSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.channels.SeekableByteChannel

@Inject
@SingleIn(AppScope::class)
class SmbSource(override val archiveAccess: SmbRemoteAccess) : RemoteArchiveSource {
    override val id: Long = ID
    override val name: String = "SMB"
    override val lang: String = "other"
    override val supportsLatest: Boolean = false

    override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)

    override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) =
        MangasPage(emptyList(), false)

    override fun openArchiveChannel(canonicalChapterUrl: String): SeekableByteChannel =
        archiveAccess.openSeekableChannel(canonicalChapterUrl)

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ) = SMangaUpdate(
        manga = manga,
        chapters = if (fetchChapters) {
            withContext(Dispatchers.IO) { archiveAccess.listDirectory(manga.url) }
                .asSequence()
                .filterNot { it.isDirectory }
                .filter { it.name.endsWith(".cbz", ignoreCase = true) }
                .filterNot { entry -> entry.name.substringBeforeLast('.', entry.name).isReservedCoverName() }
                .sortedWith { first, second -> first.name.compareToCaseInsensitiveNaturalOrder(second.name) }
                .map { entry ->
                    SChapter.create().apply {
                        name = entry.name.dropLast(4)
                        url = entry.url
                        date_upload = entry.modifiedMillis ?: 0L
                    }
                }
                .toList()
        } else {
            chapters
        },
    )

    override suspend fun getPageList(chapter: SChapter): List<Page> =
        throw UnsupportedOperationException("SMB chapters are opened as remote archives")

    companion object {
        const val ID = 0x534d424d49484fL
    }
}

private fun String.isReservedCoverName(): Boolean =
    equals("capa", ignoreCase = true) || equals("cover", ignoreCase = true)
