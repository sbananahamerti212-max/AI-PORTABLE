package tachiyomi.domain.manga.repository

interface CustomMangaRepository {

    suspend fun updateLocalManga(
        mangaId: Long,
        url: String,
        title: String,
        description: String?,
        chapterUrlUpdates: Map<Long, String>,
    )

    suspend fun updateChapterUrls(chapterUrlUpdates: Map<Long, String>)
}
