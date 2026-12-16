package tachiyomi.data.manga

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.data.Database
import tachiyomi.domain.manga.repository.CustomMangaRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class CustomMangaRepositoryImpl(
    private val database: Database,
) : CustomMangaRepository {

    override suspend fun updateLocalManga(
        mangaId: Long,
        url: String,
        title: String,
        description: String?,
        chapterUrlUpdates: Map<Long, String>,
    ) {
        database.transaction {
            chapterUrlUpdates.forEach { (chapterId, chapterUrl) ->
                val _ = database.chapterQueries.updateCustomChapterUrl(remoteUrl = chapterUrl, id = chapterId)
            }
            val _ = database.mangaQueries.updateCustomManga(
                remoteUrl = url,
                remoteTitle = title,
                remoteDescription = description,
                id = mangaId,
            )
        }
    }

    override suspend fun updateChapterUrls(chapterUrlUpdates: Map<Long, String>) {
        database.transaction {
            chapterUrlUpdates.forEach { (chapterId, chapterUrl) ->
                val _ = database.chapterQueries.updateCustomChapterUrl(remoteUrl = chapterUrl, id = chapterId)
            }
        }
    }
}
