package eu.kanade.tachiyomi.data.custom

import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.ChapterRecognition
import java.io.File

internal data class ScannedLocalChapter(
    val file: File,
    val name: String,
    val number: String?,
    val volume: String?,
    val order: Long,
)

internal object LocalChapterScanner {
    private val coverExtensions = (ImageUtil.ImageType.entries.map { it.extension } + "jpeg" + "cbz").toSet()

    fun findCoverFiles(directory: File): List<File> {
        return directory.listFiles()
            .orEmpty()
            .filter { it.isFile && isReservedCover(it.name) }
            .sortedWith(
                compareBy<File> { coverPriority(it.extension) }
                    .thenBy { it.name.lowercase() },
            )
    }

    fun scanChapters(directory: File, mangaTitle: String): List<ScannedLocalChapter> {
        val files = directory.listFiles()
            ?.filter { file ->
                file.isFile &&
                    file.extension.equals("cbz", ignoreCase = true) &&
                    !isReservedCover(file.name)
            }
            .orEmpty()
            .sortedWith { first, second ->
                second.name.compareToCaseInsensitiveNaturalOrder(first.name)
            }

        val chapters = files.map { file ->
            Chapter.create().copy(name = file.nameWithoutExtension)
        }
        val numbering = ChapterRecognition.parseChapterNumbers(mangaTitle, chapters)

        return files.mapIndexed { index, file ->
            ScannedLocalChapter(
                file = file,
                name = file.nameWithoutExtension,
                number = numbering[index].chapter,
                volume = numbering[index].volume,
                order = index.toLong(),
            )
        }
    }

    private fun isReservedCover(name: String): Boolean {
        val baseName = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "").lowercase()
        return (baseName.equals("capa", ignoreCase = true) || baseName.equals("cover", ignoreCase = true)) &&
            extension in coverExtensions
    }

    private fun coverPriority(extension: String): Int = when (extension.lowercase()) {
        "jpg" -> 0
        "jpeg" -> 1
        "png" -> 2
        "webp" -> 3
        "cbz" -> 4
        else -> 5
    }
}
