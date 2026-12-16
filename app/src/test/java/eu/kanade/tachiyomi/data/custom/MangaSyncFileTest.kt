package eu.kanade.tachiyomi.data.custom

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MangaSyncFileTest {

    private val chapters = listOf(
        MangaSyncFile.ChapterProgress("Capítulo 1", read = true, lastPageRead = 19),
        MangaSyncFile.ChapterProgress("Capítulo 2", read = false, lastPageRead = 4),
        MangaSyncFile.ChapterProgress("Capítulo 3", read = false, lastPageRead = 0),
    )

    @Test
    fun `format writes the exact readable layout`() {
        val text = MangaSyncFile.format("Exemplo", chapters, "Capítulo 2", 5)

        assertEquals(
            """
            # sync.txt - histórico de leitura (Mihon Local)
            # Edite e atualize os capítulos no app para aplicar. Apagar este arquivo marca tudo como não lido.
            # [x] = lido, [ ] = não lido. "pagina" é a página onde parou naquele capítulo (começa em 1).
            # Capítulo fora da lista mantém o estado atual; para marcar não lido, use [ ].
            titulo: Exemplo
            total_capitulos: 3
            lidos: 1
            nao_lidos: 2
            parei_em_capitulo: Capítulo 2
            parei_na_pagina: 5

            [capitulos]
            [x] Capítulo 1 | pagina: 20
            [ ] Capítulo 2 | pagina: 5
            [ ] Capítulo 3
            """.trimIndent() + "\n",
            text,
        )
    }

    @Test
    fun `format and parse roundtrip`() {
        val parsed = MangaSyncFile.parse(
            MangaSyncFile.format("Exemplo", chapters, "Capítulo 2", 5),
        )

        assertEquals("Exemplo", parsed.title)
        assertEquals(3, parsed.totalChapters)
        assertEquals("Capítulo 2", parsed.currentChapterName)
        assertEquals(5, parsed.currentPage)
        assertEquals(
            listOf(
                MangaSyncFile.Entry("Capítulo 1", read = true, page = 20),
                MangaSyncFile.Entry("Capítulo 2", read = false, page = 5),
                MangaSyncFile.Entry("Capítulo 3", read = false, page = null),
            ),
            parsed.entries,
        )

        val reconciled = MangaSyncFile.reconcile(parsed, chapters)
        assertEquals(chapters, reconciled.chapters)
        assertEquals("Capítulo 2", reconciled.currentChapterName)
        assertEquals(5, reconciled.currentPage)
    }

    @Test
    fun `manual edit applies read flags, page and current chapter`() {
        val edited = """
            titulo: Exemplo
            total_capitulos: 99
            parei_em_capitulo: Capítulo 3
            parei_na_pagina: 7

            [capitulos]
            [x] Capítulo 1
            [x] Capítulo 2
            [x] Capítulo 3
        """.trimIndent()

        val reconciled = MangaSyncFile.reconcile(MangaSyncFile.parse(edited), chapters)

        // The current chapter is in progress even though its line says [x],
        // and the wrong total in the header is ignored.
        assertEquals(
            listOf(
                MangaSyncFile.ChapterProgress("Capítulo 1", read = true, lastPageRead = 19),
                MangaSyncFile.ChapterProgress("Capítulo 2", read = true, lastPageRead = 4),
                MangaSyncFile.ChapterProgress("Capítulo 3", read = false, lastPageRead = 6),
            ),
            reconciled.chapters,
        )
        assertEquals("Capítulo 3", reconciled.currentChapterName)
        assertEquals(7, reconciled.currentPage)
    }

    @Test
    fun `manual edit can unmark and move the page back`() {
        val edited = """
            parei em: Capítulo 1
            página atual: 2
            [ ] Capítulo 1 | pagina: 2
            [não lido] Capítulo 2
            [lido] Capítulo 3 (pagina 12)
        """.trimIndent()

        val reconciled = MangaSyncFile.reconcile(MangaSyncFile.parse(edited), chapters)

        assertEquals(
            listOf(
                MangaSyncFile.ChapterProgress("Capítulo 1", read = false, lastPageRead = 1),
                MangaSyncFile.ChapterProgress("Capítulo 2", read = false, lastPageRead = 0),
                MangaSyncFile.ChapterProgress("Capítulo 3", read = true, lastPageRead = 11),
            ),
            reconciled.chapters,
        )
        assertEquals("Capítulo 1", reconciled.currentChapterName)
        assertEquals(2, reconciled.currentPage)
    }

    @Test
    fun `chapter missing from the file keeps its database state`() {
        // A new or renamed chapter, or a removed line, is not an unmark:
        // only [ ] unmarks, and only deleting the whole file resets all.
        val parsed = MangaSyncFile.parse("[ ] Capítulo 1\n")
        val reconciled = MangaSyncFile.reconcile(parsed, chapters)

        assertEquals(listOf(false, false, false), reconciled.chapters.map { it.read })
        assertEquals(listOf(0, 4, 0), reconciled.chapters.map { it.lastPageRead })
        assertEquals("Capítulo 1", reconciled.currentChapterName)
        assertEquals(1, reconciled.currentPage)
    }

    @Test
    fun `empty file keeps database state instead of resetting`() {
        // Deleting sync.txt is handled by the synchronizer (everything
        // unread); an empty/truncated file must not wipe history by itself.
        val reconciled = MangaSyncFile.reconcile(MangaSyncFile.parse(""), chapters)

        assertEquals(chapters, reconciled.chapters)
        assertEquals("Capítulo 2", reconciled.currentChapterName)
        assertEquals(5, reconciled.currentPage)
    }

    @Test
    fun `duplicate names match in order`() {
        val duplicates = listOf(
            MangaSyncFile.ChapterProgress("Capítulo 1", read = false, lastPageRead = 0),
            MangaSyncFile.ChapterProgress("Capítulo 1", read = false, lastPageRead = 0),
        )
        val parsed = MangaSyncFile.parse("[x] Capítulo 1\n[ ] Capítulo 1 | pagina: 3\n")
        val reconciled = MangaSyncFile.reconcile(parsed, duplicates)

        assertEquals(listOf(true, false), reconciled.chapters.map { it.read })
        assertEquals(listOf(0, 2), reconciled.chapters.map { it.lastPageRead })
    }

    @Test
    fun `all read has no current chapter`() {
        val allRead = chapters.map { it.copy(read = true) }
        assertNull(MangaSyncFile.deriveCurrent(allRead))

        val text = MangaSyncFile.format("Exemplo", allRead, null, null)
        assertTrue("parei_em_capitulo" !in text)
        assertTrue("lidos: 3" in text)
    }

    @Test
    fun `chapter names with colons survive`() {
        val named = listOf(
            MangaSyncFile.ChapterProgress("Capítulo 1: O começo", read = false, lastPageRead = 2),
        )
        val parsed = MangaSyncFile.parse(
            MangaSyncFile.format("Exemplo: Parte 1", named, "Capítulo 1: O começo", 3),
        )

        assertEquals("Exemplo: Parte 1", parsed.title)
        assertEquals("Capítulo 1: O começo", parsed.currentChapterName)
        assertEquals("Capítulo 1: O começo", parsed.entries.single().name)
        assertEquals(3, parsed.entries.single().page)
    }
}
