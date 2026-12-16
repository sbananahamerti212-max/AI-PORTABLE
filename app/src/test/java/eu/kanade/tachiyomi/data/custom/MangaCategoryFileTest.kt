package eu.kanade.tachiyomi.data.custom

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category

class MangaCategoryFileTest {

    private val default = Category(Category.UNCATEGORIZED_ID, "", -1, 0)
    private val action = Category(1, "Ação", 0, 0)
    private val favorites = Category(2, "Favoritos", 1, 0)
    private val categories = listOf(default, action, favorites)

    @Test
    fun `parse reads the exact category name`() {
        assertEquals(listOf("oajsn"), MangaCategoryFile.parse("oajsn\n"))
        assertEquals(listOf("oajsn"), MangaCategoryFile.parse("oajsn"))
        // Editor artifacts around the name are ignored, the name itself is exact.
        assertEquals(listOf("oajsn"), MangaCategoryFile.parse("\uFEFF  oajsn \r\n\r\n"))
        assertEquals(
            listOf("Minha Categoria 2"),
            MangaCategoryFile.parse("  Minha Categoria 2  \n"),
        )
    }

    @Test
    fun `absent content and empty file mean the default library`() {
        assertEquals(emptyList<String>(), MangaCategoryFile.parse(""))
        assertEquals(emptyList<String>(), MangaCategoryFile.parse("  \n\n \t\n"))
        assertEquals("", MangaCategoryFile.format(emptyList()))
        // Importing an empty file moves the manga out of every category.
        val plan = MangaCategoryFile.planImport(emptyList(), categories, listOf(action.id))
        assertTrue(plan.createNames.isEmpty())
        assertEquals(emptyList<Long>(), MangaCategoryFile.resolveIds(emptyList(), categories, listOf(action.id)))
    }

    @Test
    fun `format writes the exact name and roundtrips`() {
        assertEquals("oajsn\n", MangaCategoryFile.format(listOf("oajsn")))
        assertEquals("Ação\n", MangaCategoryFile.format(listOf("Ação")))
        assertEquals(
            listOf("Ação", "Favoritos"),
            MangaCategoryFile.parse(MangaCategoryFile.format(listOf("Ação", "Favoritos"))),
        )
    }

    @Test
    fun `unknown name is planned for automatic creation`() {
        val plan = MangaCategoryFile.planImport(listOf("oajsn"), categories, emptyList())

        assertEquals(listOf("oajsn"), plan.createNames)
        assertTrue(plan.existingIds.isEmpty())
        // Until the category is created there is no id to move the manga to.
        assertNull(MangaCategoryFile.resolveIds(listOf("oajsn"), categories, emptyList()))

        val created = categories + Category(3, "oajsn", 2, 0)
        assertEquals(
            listOf(3L),
            MangaCategoryFile.resolveIds(listOf("oajsn"), created, emptyList()),
        )
    }

    @Test
    fun `editing the name moves the manga to that category only`() {
        val plan = MangaCategoryFile.planImport(
            fileNames = listOf("Favoritos"),
            categories = categories,
            currentCategoryIds = listOf(action.id),
        )

        assertTrue(plan.createNames.isEmpty())
        assertEquals(listOf(favorites.id), plan.existingIds)
        assertEquals(
            listOf(favorites.id),
            MangaCategoryFile.resolveIds(listOf("Favoritos"), categories, listOf(action.id)),
        )
    }

    @Test
    fun `name matching is exact in case and accents`() {
        // "acao" is not "Ação": it creates its own category instead of reusing it.
        assertEquals(
            listOf("acao"),
            MangaCategoryFile.planImport(listOf("acao"), categories, emptyList()).createNames,
        )
        assertEquals(
            listOf("favoritos"),
            MangaCategoryFile.planImport(listOf("favoritos"), categories, emptyList()).createNames,
        )
        assertEquals(
            listOf(action.id),
            MangaCategoryFile.resolveIds(listOf("Ação"), categories, emptyList()),
        )
        // No label is stripped: the whole line is the exact name.
        assertEquals(
            listOf("categoria: oajsn"),
            MangaCategoryFile.parse("categoria: oajsn\n"),
        )
    }

    @Test
    fun `several categories are one exact name per line`() {
        assertEquals(
            listOf("Ação", "Favoritos"),
            MangaCategoryFile.parse("Ação\nFavoritos\nAção\n"),
        )
        assertEquals(
            listOf(action.id, favorites.id),
            MangaCategoryFile.resolveIds(
                listOf("Ação", "Favoritos"),
                categories,
                listOf(action.id),
            ),
        )
        assertEquals(
            listOf("Ação", "Favoritos"),
            MangaCategoryFile.databaseNames(listOf(default, action, favorites)),
        )
    }

    @Test
    fun `hand edit wins, stale file after an app change is rewritten`() {
        // First sync in this destination: the existing file is an import.
        assertEquals(
            MangaCategoryFile.Decision.APPLY_FILE,
            MangaCategoryFile.decide(listOf("oajsn"), emptyList(), lastSyncedNames = null),
        )
        // Only the file moved away from the last sync: apply the edit.
        assertEquals(
            MangaCategoryFile.Decision.APPLY_FILE,
            MangaCategoryFile.decide(
                fileNames = listOf("Favoritos"),
                databaseNames = listOf("Ação"),
                lastSyncedNames = listOf("Ação"),
            ),
        )
        // Only the database moved (category changed in the app, rewrite
        // failed): rewrite the file instead of reverting the app change.
        assertEquals(
            MangaCategoryFile.Decision.WRITE_DATABASE,
            MangaCategoryFile.decide(
                fileNames = listOf("Ação"),
                databaseNames = listOf("Favoritos"),
                lastSyncedNames = listOf("Ação"),
            ),
        )
        // Both moved: the hand edit wins on update.
        assertEquals(
            MangaCategoryFile.Decision.APPLY_FILE,
            MangaCategoryFile.decide(
                fileNames = listOf("oajsn"),
                databaseNames = listOf("Favoritos"),
                lastSyncedNames = listOf("Ação"),
            ),
        )
        // Empty file after a sync moves back to the default library.
        assertEquals(
            MangaCategoryFile.Decision.APPLY_FILE,
            MangaCategoryFile.decide(
                fileNames = emptyList(),
                databaseNames = listOf("Ação"),
                lastSyncedNames = listOf("Ação"),
            ),
        )
        assertEquals(
            MangaCategoryFile.Decision.NO_CHANGE,
            MangaCategoryFile.decide(
                fileNames = listOf("Favoritos", "Ação"),
                databaseNames = listOf("Ação", "Favoritos"),
                lastSyncedNames = listOf("Ação", "Favoritos"),
            ),
        )
    }
}
