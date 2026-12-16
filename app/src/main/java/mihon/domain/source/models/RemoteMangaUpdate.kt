package mihon.domain.source.models

import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

data class RemoteMangaUpdate(
    val manga: Manga,
    val newChapters: List<Chapter>,
    val coverStatus: RemoteCoverStatus? = null,
    val coverConflict: Boolean = false,
)

enum class RemoteCoverStatus {
    IMPORTED,
    UNCHANGED,
    MISSING,
    INVALID,
    ERROR,
}
