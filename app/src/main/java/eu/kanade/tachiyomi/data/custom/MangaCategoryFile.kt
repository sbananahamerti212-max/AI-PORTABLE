package eu.kanade.tachiyomi.data.custom

import tachiyomi.domain.category.model.Category

/**
 * `category.txt`: the category of one manga, kept next to `cover.jpg`,
 * `sinopse.txt`, `others.txt` and `sync.txt` in the resolved destination
 * (local folder or FTP). The content is the exact category name, meant to be
 * read and edited by hand:
 *
 * ```
 * oajsn
 * ```
 *
 * An absent or empty file means the default library, with no category. A
 * name that does not exist yet creates that category and puts the manga in
 * it; editing the name and updating in the app moves the manga. Names are
 * exact: case and accents matter, so `acao` and `Ação` are different
 * categories, and no label is stripped (`categoria: oajsn` is a category
 * literally named that). Only the whitespace around a line is ignored, as an
 * editor artifact. The app allows a manga in several categories, so each
 * additional category is one more line with its exact name, in category
 * order; importing sets exactly the listed categories.
 */
object MangaCategoryFile {

    const val FILE_NAME = "category.txt"

    /** Category names in [text], in file order, without duplicates. Empty means default. */
    fun parse(text: String): List<String> =
        text.removePrefix("\uFEFF")
            .lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .toList()

    /** File content for [names]: one exact name per line, empty for the default library. */
    fun format(names: List<String>): String =
        names.map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .joinToString("") { "$it\n" }

    enum class Decision {
        /** The file was edited (or is seen for the first time): apply it to the database. */
        APPLY_FILE,

        /** The category changed in the app and the file is the stale copy: rewrite it. */
        WRITE_DATABASE,

        /** File and database already agree. */
        NO_CHANGE,
    }

    /**
     * Decides which side wins when [fileNames] and [databaseNames] are read
     * together. [lastSyncedNames] is what both sides agreed on at the last
     * sync in this destination, or null when this destination was never
     * synced: then an existing file is an import and wins, exactly like the
     * metadata files. When only the database moved away from the last sync,
     * the app change is rewritten to the file instead of being reverted by
     * it; when the file moved (alone, or together with the database), the
     * hand edit wins on update.
     */
    fun decide(
        fileNames: List<String>,
        databaseNames: List<String>,
        lastSyncedNames: List<String>?,
    ): Decision = when {
        fileNames.toSet() == databaseNames.toSet() -> Decision.NO_CHANGE
        lastSyncedNames != null &&
            fileNames.toSet() == lastSyncedNames.toSet() &&
            databaseNames.toSet() != lastSyncedNames.toSet() -> Decision.WRITE_DATABASE
        else -> Decision.APPLY_FILE
    }

    /**
     * What importing [fileNames] needs: the names that must be created first
     * (no category with that exact name exists) and the ids of the ones that
     * already exist. A name the manga is already in keeps its current id, so
     * a duplicate-named category is never swapped for its twin.
     */
    data class ImportPlan(
        val createNames: List<String>,
        val existingIds: List<Long>,
    )

    fun planImport(
        fileNames: List<String>,
        categories: List<Category>,
        currentCategoryIds: List<Long>,
    ): ImportPlan {
        val createNames = mutableListOf<String>()
        val existingIds = mutableListOf<Long>()
        fileNames.forEach { name ->
            val id = resolveId(name, categories, currentCategoryIds)
            if (id == null) {
                createNames += name
            } else {
                existingIds += id
            }
        }
        return ImportPlan(createNames, existingIds)
    }

    /**
     * The category ids for [fileNames] in file order, or null when a name has
     * no category with that exact name yet (see [planImport]).
     */
    fun resolveIds(
        fileNames: List<String>,
        categories: List<Category>,
        currentCategoryIds: List<Long>,
    ): List<Long>? {
        val ids = fileNames.map { name -> resolveId(name, categories, currentCategoryIds) }
        return if (ids.any { it == null }) null else ids.filterNotNull()
    }

    /** User category names of a manga, in category order, without duplicates. */
    fun databaseNames(categoriesByManga: List<Category>): List<String> =
        categoriesByManga
            .filterNot(Category::isSystemCategory)
            .map(Category::name)
            .filter(String::isNotBlank)
            .distinct()

    private fun resolveId(
        name: String,
        categories: List<Category>,
        currentCategoryIds: List<Long>,
    ): Long? {
        val exact = categories.filter { !it.isSystemCategory && it.name == name }
        return exact.firstOrNull { it.id in currentCategoryIds }?.id
            ?: exact.firstOrNull()?.id
    }
}
