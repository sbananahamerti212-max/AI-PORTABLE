package eu.kanade.tachiyomi.data.custom

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.MangaStatus

class MangaMetadataFilesTest {

    @Test
    fun `parses sinopse and others tolerantly`() {
        val parsed = MangaMetadataFiles.parse(
            sinopseText = "Sinopse: Um herói improvável.\nSegunda linha.",
            othersText = """
                titulo: Exemplo
                Autor: Fulano
                artista: Ciclana
                escritor: Beltrano
                gêneros: Ação, Aventura; Drama
                status: em andamento
                idioma: PT-BR
                titulos alternativos: Example; Exemple
                editora: Editora X
                linha sem dois pontos
                vazio:
            """.trimIndent(),
        )

        assertEquals("Um herói improvável.\nSegunda linha.", parsed.description)
        assertEquals("Fulano", parsed.author)
        assertEquals("Ciclana", parsed.artist)
        assertEquals(listOf("Ação", "Aventura", "Drama"), parsed.genre)
        assertEquals(MangaStatus.Ongoing, parsed.status)
        assertEquals("pt-br", parsed.language)
        assertEquals(listOf("Example", "Exemple"), parsed.altTitles)
        assertTrue(parsed.extraInfo.any { it.label == "Escritor" && it.value == "Beltrano" })
        assertTrue(parsed.extraInfo.any { it.label == "editora" && it.value == "Editora X" })
    }

    @Test
    fun `writer becomes author when author is absent`() {
        val parsed = MangaMetadataFiles.parse(null, "escritor: Beltrano")
        assertEquals("Beltrano", parsed.author)
        assertTrue(parsed.extraInfo.isEmpty())
    }

    @Test
    fun `absent files parse to empty`() {
        assertTrue(MangaMetadataFiles.parse(null, null).isEmpty)
        assertNull(MangaMetadataFiles.parse("  ", "").description)
    }
}
