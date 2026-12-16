package eu.kanade.tachiyomi.data.custom

/**
 * `sync.txt`: the reading history of one manga, kept next to `cover.jpg`,
 * `sinopse.txt`, `others.txt` and the chapters, in the resolved destination
 * (local folder or FTP). It is the source of truth for read/unread state and
 * for the exact chapter and page where reading stopped, and it is meant to be
 * read and edited by hand:
 *
 * ```
 * # sync.txt - histórico de leitura (Mihon Local)
 * # Edite e atualize os capítulos no app para aplicar. Apagar este arquivo marca tudo como não lido.
 * # [x] = lido, [ ] = não lido. "pagina" é a página onde parou naquele capítulo (começa em 1).
 * # Capítulo fora da lista mantém o estado atual; para marcar não lido, use [ ].
 * titulo: Exemplo
 * total_capitulos: 3
 * lidos: 1
 * nao_lidos: 2
 * parei_em_capitulo: Capítulo 2
 * parei_na_pagina: 5
 *
 * [capitulos]
 * [x] Capítulo 1
 * [ ] Capítulo 2 | pagina: 5
 * [ ] Capítulo 3
 * ```
 *
 * Chapters are keyed by their exact index name. Parsing is tolerant: comment
 * lines (`#...`), blank lines and unknown `chave: valor` lines are ignored,
 * header keys are accent/case-insensitive, and the checkbox also accepts
 * `[lido]`/`[nao lido]`. The header counts are informational; the chapter
 * lines decide. A chapter missing from the file (new, renamed, or a line
 * the user removed) keeps its database state; only deleting the whole file
 * resets everything to unread. The `parei_em_capitulo` chapter is in
 * progress, so it counts as unread at
 * `parei_na_pagina` even if its line is marked `[x]`.
 *
 * Pages in the file are 1-based, as a person counts them; [ChapterProgress]
 * keeps the app's 0-based `lastPageRead` index.
 */
object MangaSyncFile {

    const val FILE_NAME = "sync.txt"

    /** One chapter's progress, in index (reading) order. */
    data class ChapterProgress(
        val name: String,
        val read: Boolean,
        val lastPageRead: Int,
    )

    data class Entry(
        val name: String,
        val read: Boolean,
        /** 1-based page where reading stopped in this chapter, if recorded. */
        val page: Int?,
    )

    data class Parsed(
        val title: String?,
        val totalChapters: Int?,
        val currentChapterName: String?,
        /** 1-based page in [currentChapterName], if recorded. */
        val currentPage: Int?,
        val entries: List<Entry>,
    )

    data class Reconciled(
        val chapters: List<ChapterProgress>,
        val currentChapterName: String?,
        /** 1-based page in [currentChapterName], if there is a current chapter. */
        val currentPage: Int?,
    )

    fun format(
        title: String,
        chapters: List<ChapterProgress>,
        currentChapterName: String?,
        currentPage: Int?,
    ): String {
        val readCount = chapters.count { it.read }
        val lines = mutableListOf(
            "# sync.txt - histórico de leitura (Mihon Local)",
            "# Edite e atualize os capítulos no app para aplicar. " +
                "Apagar este arquivo marca tudo como não lido.",
            "# [x] = lido, [ ] = não lido. \"pagina\" é a página onde parou " +
                "naquele capítulo (começa em 1).",
            "# Capítulo fora da lista mantém o estado atual; " +
                "para marcar não lido, use [ ].",
            "titulo: $title",
            "total_capitulos: ${chapters.size}",
            "lidos: $readCount",
            "nao_lidos: ${chapters.size - readCount}",
        )
        if (currentChapterName != null) {
            lines += "parei_em_capitulo: $currentChapterName"
            lines += "parei_na_pagina: ${(currentPage ?: 1).coerceAtLeast(1)}"
        }
        lines += ""
        lines += "[capitulos]"
        chapters.forEach { chapter ->
            val checkbox = if (chapter.read) "[x]" else "[ ]"
            val page = when {
                chapter.name == currentChapterName && currentPage != null ->
                    currentPage.coerceAtLeast(1)
                chapter.lastPageRead > 0 -> chapter.lastPageRead + 1
                else -> null
            }
            lines += if (page != null) {
                "$checkbox ${chapter.name} | pagina: $page"
            } else {
                "$checkbox ${chapter.name}"
            }
        }
        return lines.joinToString("\n", postfix = "\n")
    }

    fun parse(text: String): Parsed {
        var title: String? = null
        var totalChapters: Int? = null
        var currentChapterName: String? = null
        var currentPage: Int? = null
        val entries = mutableListOf<Entry>()

        text.removePrefix("\uFEFF").lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach

            val entry = parseEntryLine(line)
            if (entry != null) {
                entries += entry
                return@forEach
            }
            if (line.equals("[capitulos]", ignoreCase = true) ||
                MangaMetadataFiles.normalizeKey(line) == "[capitulos]"
            ) {
                return@forEach
            }

            val separator = line.indexOf(':')
            if (separator <= 0) return@forEach
            val key = MangaMetadataFiles.normalizeKey(line.substring(0, separator))
                .replace(' ', '_')
            val value = line.substring(separator + 1).trim()
            if (value.isEmpty()) return@forEach
            when (key) {
                "titulo", "title" -> title = value
                "total_capitulos", "total", "capitulos" ->
                    totalChapters = value.filter(Char::isDigit).toIntOrNull()
                "parei_em_capitulo", "parei_em", "capitulo_atual", "continuar_em" ->
                    currentChapterName = value.takeUnless {
                        MangaMetadataFiles.normalizeKey(it) in NO_CURRENT_VALUES
                    }
                "parei_na_pagina", "pagina_atual", "continuar_na_pagina", "pagina" ->
                    currentPage = value.filter(Char::isDigit).toIntOrNull()
                        ?.takeIf { it >= 1 }
            }
        }

        return Parsed(title, totalChapters, currentChapterName, currentPage, entries)
    }

    /**
     * Applies [parsed] over [chapters] (the file wins): matched chapters take
     * the file's read flag and page, chapters absent from the file keep their
     * database state, and the current chapter becomes unread at its page so
     * "continue reading" opens exactly there. Duplicate names match in order.
     */
    fun reconcile(parsed: Parsed, chapters: List<ChapterProgress>): Reconciled {
        val unmatched = parsed.entries.toMutableList()
        val reconciled = chapters.map { chapter ->
            val entryIndex = unmatched.indexOfFirst { it.name == chapter.name }
            val entry = if (entryIndex >= 0) unmatched.removeAt(entryIndex) else null
            when {
                entry == null -> chapter
                entry.page != null -> chapter.copy(
                    read = entry.read,
                    lastPageRead = (entry.page - 1).coerceAtLeast(0),
                )
                entry.read -> chapter.copy(read = true)
                else -> chapter.copy(read = false, lastPageRead = 0)
            }
        }.toMutableList()

        var currentChapterName: String? = null
        var currentPage: Int? = null
        val currentName = parsed.currentChapterName
        if (currentName != null) {
            // With duplicate names, the in-progress copy is the first unread one.
            val index = reconciled.indexOfFirst { it.name == currentName && !it.read }
                .takeIf { it >= 0 }
                ?: reconciled.indexOfFirst { it.name == currentName }
            if (index >= 0) {
                val page = (parsed.currentPage ?: (reconciled[index].lastPageRead + 1))
                    .coerceAtLeast(1)
                reconciled[index] = reconciled[index].copy(
                    read = false,
                    lastPageRead = page - 1,
                )
                currentChapterName = currentName
                currentPage = page
            }
        }
        if (currentChapterName == null) {
            deriveCurrent(reconciled)?.let { (name, page) ->
                currentChapterName = name
                currentPage = page
            }
        }
        return Reconciled(reconciled, currentChapterName, currentPage)
    }

    /**
     * Where "continue reading" lands for [chapters]: the first unread chapter
     * in reading order, at its recorded page. Null when everything is read.
     */
    fun deriveCurrent(chapters: List<ChapterProgress>): Pair<String, Int>? =
        chapters.firstOrNull { !it.read }
            ?.let { it.name to (it.lastPageRead + 1).coerceAtLeast(1) }

    private fun parseEntryLine(line: String): Entry? {
        val match = ENTRY_REGEX.matchEntire(line) ?: return null
        val marker = MangaMetadataFiles.normalizeKey(match.groupValues[1])
        val read = when (marker) {
            "x", "lido", "sim" -> true
            "", "nao lido", "nao", "em andamento" -> false
            else -> return null
        }
        var name = match.groupValues[2].trim()
        var page: Int? = null
        PAGE_SUFFIX_REGEX.find(name)?.let { suffix ->
            page = suffix.groupValues[1].toIntOrNull()?.takeIf { it >= 1 }
            if (page != null) name = name.removeRange(suffix.range).trim()
        }
        if (name.isEmpty()) return null
        return Entry(name, read, page)
    }

    private val ENTRY_REGEX = Regex("""\[([^\]]*)\]\s+(.+)""")
    private val PAGE_SUFFIX_REGEX =
        Regex("""\s*(?:\||\()\s*p[aá]gina\s*:?\s*(\d+)\s*\)?\s*$""", RegexOption.IGNORE_CASE)
    private val NO_CURRENT_VALUES = setOf("nenhum", "nenhuma", "none", "-", "fim", "concluido")
}
