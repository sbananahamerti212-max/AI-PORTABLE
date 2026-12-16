package eu.kanade.tachiyomi.data.download

import tachiyomi.core.common.preference.Preference
import java.io.File

/**
 * Central, fail-closed gate for every deletion of user files.
 *
 * Kobra's absolute rule: the app only downloads, reads, mounts and syncs. It
 * may create or rewrite only the fixed metadata files in
 * [FIXED_METADATA_FILE_NAMES] (and `cover.jpg` only when he changes the
 * cover), and it must never delete or move chapters, folders or indexes on
 * disk. The single exception is the emergency "permitir exclusão" toggle in
 * the library ([tachiyomi.domain.download.service.DownloadPreferences.allowFileDeletion],
 * off by default, manual only, never automatic): while it is off, no file or
 * folder deletion of user data may run at all; while it is on, deleting a
 * manga/index from the library may delete that manga's complete path, and
 * nothing else.
 *
 * The only deletions allowed while the toggle is off are the app's own
 * isolated staging/cache files, proven by [isOwnStagingFile] /
 * [deleteOwnStaging]: a canonical path strictly inside a staging root the
 * app owns (internal `noBackupFilesDir`/`cacheDir` staging), never a folder
 * the user pointed the app at.
 */
object FileDeletionGuard {

    /** The only files the app may create/rewrite in a manga folder. */
    val FIXED_METADATA_FILE_NAMES = setOf(
        "cover.jpg",
        "sinopse.txt",
        "others.txt",
        "sync.txt",
        "category.txt",
    )

    /**
     * True only when the user manually enabled deletion. Any failure to read
     * the preference counts as disabled.
     */
    fun isDeletionAllowed(preference: Preference<Boolean>): Boolean =
        try {
            preference.get()
        } catch (_: Exception) {
            false
        }

    fun isFixedMetadataFileName(name: String?): Boolean =
        name != null && name.lowercase() in FIXED_METADATA_FILE_NAMES

    /**
     * True only when [file] is canonically strictly inside [stagingRoot]:
     * never the root itself, never a sibling, never an escape through `..`
     * or a symlink. This is the proof that a staging file is the app's own
     * isolated temporary file and not user data.
     */
    fun isOwnStagingFile(file: File, stagingRoot: File): Boolean {
        val canonicalFile = canonicalOrNull(file) ?: return false
        val canonicalRoot = canonicalOrNull(stagingRoot) ?: return false
        if (canonicalFile == canonicalRoot) return false
        return canonicalFile.path.startsWith(canonicalRoot.path + File.separator)
    }

    /**
     * Deletes [file] only when it is proven own staging (see
     * [isOwnStagingFile]). Returns true when the file is gone afterwards
     * (including when it never existed inside staging).
     */
    fun deleteOwnStaging(file: File, stagingRoot: File): Boolean {
        if (!isOwnStagingFile(file, stagingRoot)) return false
        if (!file.exists()) return true
        return if (file.isDirectory) file.deleteRecursively() else file.delete()
    }

    /**
     * True only when [target] may be deleted recursively as one manga's
     * complete path while deletion is manually enabled:
     *
     * - a real directory with a valid name and a parent (never a root);
     * - never equal to, or an ancestor of, a protected root (the global
     *   library path, the downloads root, ...), so a mispointed path can
     *   never wipe a collection or the whole library;
     * - never a collection folder: if any direct subfolder looks like a
     *   manga folder (it holds a CBZ, a fixed metadata file, a cover image
     *   or a nested folder), [target] holds other manga and is refused.
     *   A chapter page folder is flat page images, so it passes.
     */
    fun isSafeCompleteMangaDirectory(target: File, protectedRoots: Collection<File>): Boolean {
        val canonical = canonicalOrNull(target) ?: return false
        if (!canonical.isDirectory) return false
        if (canonical.parentFile == null) return false
        if (!DownloadDeleteGuard.isValidEntryName(canonical.name)) return false
        if (DownloadDeleteGuard.isEqualOrAncestorOfAny(canonical, protectedRoots)) return false

        val children = canonical.listFiles() ?: return false
        return children.none { child -> child.isDirectory && looksLikeMangaDirectory(child) }
    }

    /**
     * Whether [directory]'s direct entries look like a manga folder rather
     * than one chapter's flat page folder. Used for both local directories
     * and, through entry names, remote listings.
     */
    fun looksLikeMangaEntries(entries: List<Pair<String, Boolean>>): Boolean =
        entries.any { (name, isDirectory) ->
            isDirectory ||
                name.endsWith(".cbz", ignoreCase = true) ||
                isFixedMetadataFileName(name) ||
                DownloadDeleteGuard.isMangaMetadataName(name)
        }

    private fun looksLikeMangaDirectory(directory: File): Boolean {
        val children = directory.listFiles() ?: return true
        return looksLikeMangaEntries(children.map { it.name to it.isDirectory })
    }

    private fun canonicalOrNull(file: File): File? = try {
        file.canonicalFile
    } catch (_: Exception) {
        null
    }
}
