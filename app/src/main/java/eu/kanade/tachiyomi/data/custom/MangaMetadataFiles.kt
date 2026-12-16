package eu.kanade.tachiyomi.data.custom

import tachiyomi.domain.manga.model.ExtraInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaStatus
import java.text.Normalizer

/**
 * Plain-text manga metadata kept next to the chapters, so a library folder is
 * self-describing offline and on FTP:
 *
 * - `sinopse.txt`: the synopsis as free text (an optional leading
 *   `sinopse:`/`descrição:`/`description:` label is stripped on import).
 * - `others.txt`: one `chave: valor` per line. Recognized keys (Portuguese or
 *   English, case/accent-insensitive): titulo/title, autor/author,
 *   artista/artist, escritor/writer/roteirista, generos/genres/tags,
 *   status, idioma/language, idioma original/original language,
 *   titulos alternativos/alt titles. Any other `chave: valor` line is kept
 *   as extra info. Lines without a colon and blank values are ignored.
 *
 * Import only fills fields the files actually provide; export never
 * overwrites an existing file (the same rule as `cover.jpg`), so hand-edited
 * files survive. The title is exported for reference but never imported:
 * the folder name (global import) or the name typed by the user stays
 * authoritative.
 */
object MangaMetadataFiles {

    const val SINOPSE_FILE_NAME = "sinopse.txt"
    const val OTHERS_FILE_NAME = "others.txt"

    /** Metadata read from the files; null/empty means "not provided". */
    data class Parsed(
        val description: String? = null,
        val author: String? = null,
        val artist: String? = null,
        val genre: List<String>? = null,
        val status: MangaStatus? = null,
        val language: String? = null,
        val originalLanguage: String? = null,
        val altTitles: List<String>? = null,
        val extraInfo: List<ExtraInfo> = emptyList(),
    ) {
        val isEmpty: Boolean
            get() = description == null && author == null && artist == null &&
                genre == null && status == null && language == null &&
                originalLanguage == null && altTitles == null && extraInfo.isEmpty()
    }

    fun parse(sinopseText: String?, othersText: String?): Parsed {
        var description = sinopseText?.let(::parseSinopse)
        var author: String? = null
        var artist: String? = null
        var writer: String? = null
        var genre: List<String>? = null
        var status: MangaStatus? = null
        var language: String? = null
        var originalLanguage: String? = null
        var altTitles: List<String>? = null
        val extraInfo = mutableListOf<ExtraInfo>()

        othersText?.lineSequence()?.forEach { rawLine ->
            val line = rawLine.trim()
            val separator = line.indexOf(':')
            if (line.isEmpty() || separator <= 0) return@forEach
            val key = normalizeKey(line.substring(0, separator))
            val value = line.substring(separator + 1).trim()
            if (value.isEmpty()) return@forEach
            when (key) {
                "titulo", "title" -> Unit // Reference only; see class doc.
                "sinopse", "descricao", "description", "resumo" ->
                    if (description == null) description = value
                "autor", "author" -> author = value
                "artista", "artist", "desenhista", "ilustrador" -> artist = value
                "escritor", "writer", "roteirista", "roteiro" -> writer = value
                "generos", "genero", "genres", "genre", "tags", "categorias" ->
                    genre = splitList(value)
                "status", "situacao", "estado" -> status = parseStatus(value)
                "idioma", "language", "lingua" -> language = value.lowercase()
                "idioma original", "original language", "lingua original" ->
                    originalLanguage = value.lowercase()
                "titulos alternativos", "titulo alternativo", "alt titles", "alternative titles" ->
                    altTitles = value.split(';').map(String::trim).filter(String::isNotEmpty)
                else -> extraInfo += ExtraInfo(line.substring(0, separator).trim(), value)
            }
        }

        // A writer with no separate author is the author for display purposes;
        // with both, the writer is kept as extra info instead of being lost.
        if (writer != null) {
            if (author == null) {
                author = writer
            } else if (writer != author) {
                extraInfo += ExtraInfo("Escritor", writer)
            }
        }

        return Parsed(
            description = description,
            author = author,
            artist = artist,
            genre = genre?.takeIf { it.isNotEmpty() },
            status = status,
            language = language,
            originalLanguage = originalLanguage,
            altTitles = altTitles?.takeIf { it.isNotEmpty() },
            extraInfo = extraInfo,
        )
    }

    /**
     * Builds the remote update applying [parsed] over [manga], or null when the
     * files provide nothing. Fields the files do not provide keep their current
     * values (null in [MangaRemoteUpdate] means "keep" for text fields, and the
     * remaining fields are copied from [manga] unchanged).
     */
    fun updateFor(manga: Manga, parsed: Parsed): MangaRemoteUpdate? {
        if (parsed.isEmpty) return null
        return MangaRemoteUpdate(
            id = manga.id,
            title = null,
            author = parsed.author,
            artist = parsed.artist,
            description = parsed.description,
            genre = parsed.genre,
            status = parsed.status ?: manga.status,
            thumbnailUrl = null,
            altTitles = parsed.altTitles ?: manga.altTitles,
            banner = manga.banner,
            language = parsed.language ?: manga.language,
            originalLanguage = parsed.originalLanguage ?: manga.originalLanguage,
            contentRating = manga.contentRating,
            rating = manga.rating,
            preferredReadingMode = manga.preferredReadingMode,
            externalLinks = manga.externalLinks,
            extraInfo = parsed.extraInfo.ifEmpty { manga.extraInfo },
            trackers = manga.trackers,
            stats = manga.stats,
            updateStrategy = manga.updateStrategy,
            memo = manga.memo,
            initialized = manga.initialized,
            coverLastModified = null,
        )
    }

    /** `sinopse.txt` content for [manga], or null when there is no synopsis. */
    fun formatSinopse(manga: Manga): String? =
        manga.description?.trim()?.takeIf(String::isNotEmpty)?.plus("\n")

    /** `others.txt` content for [manga], or null when there is nothing to write. */
    fun formatOthers(manga: Manga): String? {
        val lines = mutableListOf<String>()
        lines += "titulo: ${manga.title}"
        manga.author?.takeIf(String::isNotBlank)?.let { lines += "autor: $it" }
        manga.artist?.takeIf(String::isNotBlank)?.let { lines += "artista: $it" }
        manga.genre?.filter(String::isNotBlank)?.takeIf { it.isNotEmpty() }
            ?.let { lines += "generos: ${it.joinToString(", ")}" }
        if (manga.status != MangaStatus.Unknown) {
            lines += "status: ${formatStatus(manga.status)}"
        }
        manga.language?.takeIf(String::isNotBlank)?.let { lines += "idioma: $it" }
        manga.originalLanguage?.takeIf(String::isNotBlank)
            ?.let { lines += "idioma original: $it" }
        manga.altTitles.filter(String::isNotBlank).takeIf { it.isNotEmpty() }
            ?.let { lines += "titulos alternativos: ${it.joinToString("; ")}" }
        manga.extraInfo.forEach { info ->
            if (info.label.isNotBlank() && info.value.isNotBlank() && ':' !in info.label) {
                lines += "${info.label}: ${info.value}"
            }
        }
        // The title alone is not worth creating the file for.
        return if (lines.size > 1) lines.joinToString("\n", postfix = "\n") else null
    }

    private fun parseSinopse(text: String): String? {
        var content = text.trim().trimStart('\uFEFF').trim()
        val firstLineEnd = content.indexOf('\n')
        val firstLine = if (firstLineEnd < 0) content else content.substring(0, firstLineEnd)
        val separator = firstLine.indexOf(':')
        if (separator > 0) {
            val label = normalizeKey(firstLine.substring(0, separator))
            if (label in SINOPSE_LABELS) {
                val restOfLine = firstLine.substring(separator + 1).trim()
                val rest = if (firstLineEnd < 0) "" else content.substring(firstLineEnd + 1).trim()
                content = listOf(restOfLine, rest).filter(String::isNotEmpty).joinToString("\n")
            }
        }
        return content.takeIf(String::isNotEmpty)
    }

    private fun splitList(value: String): List<String> =
        value.split(',', ';').map(String::trim).filter(String::isNotEmpty).distinct()

    private fun parseStatus(value: String): MangaStatus? = when (normalizeKey(value)) {
        "em andamento", "ongoing", "publicando", "ativo" -> MangaStatus.Ongoing
        "concluido", "completed", "complete", "finalizado", "terminado" -> MangaStatus.Completed
        "licenciado", "licensed" -> MangaStatus.Licensed
        "publicacao finalizada", "publishing finished", "encerrado" ->
            MangaStatus.PublishingFinished
        "cancelado", "cancelled", "canceled" -> MangaStatus.Cancelled
        "hiato", "on hiatus", "pausado" -> MangaStatus.OnHiatus
        "abandonado", "dropped", "dropado" -> MangaStatus.Dropped
        "em breve", "upcoming", "anunciado" -> MangaStatus.Upcoming
        else -> null
    }

    private fun formatStatus(status: MangaStatus): String = when (status) {
        MangaStatus.Unknown -> "desconhecido"
        MangaStatus.Ongoing -> "em andamento"
        MangaStatus.Completed -> "concluído"
        MangaStatus.Licensed -> "licenciado"
        MangaStatus.PublishingFinished -> "publicação finalizada"
        MangaStatus.Cancelled -> "cancelado"
        MangaStatus.OnHiatus -> "hiato"
        MangaStatus.Dropped -> "abandonado"
        MangaStatus.Upcoming -> "em breve"
    }

    /** Lowercase, accent-free, single-spaced key for tolerant matching. */
    internal fun normalizeKey(key: String): String =
        Normalizer.normalize(key.trim().lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("\\s+"), " ")

    private val SINOPSE_LABELS = setOf("sinopse", "descricao", "description", "resumo", "synopsis")
}
