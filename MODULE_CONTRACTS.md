# Module contracts

These additions use Mihon's existing manga, chapter, reader, cover-cache, and backup contracts.

## Manga identity and storage

- Local manga use `LocalSource.ID` and the exact absolute directory string in `Manga.url`.
- FTP and SMB manga use their own source IDs and canonical URLs without credentials.
- A manga has one storage root. Its child CBZ URLs remain the source file identities; display names and chapter metadata are separate.
- `RemoteArchiveAccess.listDirectory` returns entries without reading file contents. `readSmallFile` enforces the caller's byte limit. `openSeekableChannel` must support positional ZIP reads or fail clearly.
- Implementations must not silently download a whole CBZ when random access is unsupported.

```kotlin
data class RemoteStorageEntry(
    val name: String,
    val url: String,
    val size: Long,
    val modifiedMillis: Long?,
    val isDirectory: Boolean,
)

interface RemoteArchiveAccess {
    fun listDirectory(folderUrl: String): List<RemoteStorageEntry>
    fun openSeekableChannel(fileUrl: String): SeekableByteChannel
    fun readSmallFile(fileUrl: String, maximumBytes: Long): ByteArray
}
```

## Synchronization and chapter state

- Local and remote sync list directory entries before changing the index.
- Missing chapters remain indexed with `mihon_local_chapter_availability=unavailable`; sync does not delete physical files or discard read/bookmark/progress state.
- An ambiguous empty remote listing with existing active rows is treated as a failed sync.
- `mihon_local_excluded_from_index` persists explicit user exclusion across sync.
- `mihon_local_custom_chapter_name` protects edited display names from source updates.
- Regex apply/undo uses `ChapterUpdate.name` and `.memo`. It never updates the chapter URL or physical archive.

## Cover behavior

- `capa.*` is reserved; `cover.*` is accepted as an alias.
- Cover discovery is part of index synchronization, not a separate registration field.
- The chosen image is staged, decoded/validated, fingerprinted, then atomically written through `CoverCache`.
- Missing, invalid, permission, and connection failures keep the previous internal cover.
- Manga memo stores the source path and a change-detection fingerprint; identity remains the physical source path.
- `.tachibk` stores actual cover bytes and the metadata source path, never just a cache identifier.

## Reader

`RemoteArchivePageLoader` receives a credential-free chapter URL, opens a read-only seekable channel, and gives it to Commons Compress. Recycling the loader closes both ZIP and provider resources. Provider details do not enter the Mihon reader UI.

## Backup and credentials

- Preserve the conventional `.tachibk` format and optional ProtoBuf defaults.
- Custom manga always include chapter index/progress, categories, history and real custom-cover bytes.
- Chapter archive contents are excluded by default.
- Credentials live encrypted in `noBackupFilesDir`; they are excluded from manga/chapter URLs and backup payloads.
- Restore writes covers using temporary files and atomic replacement where supported.
