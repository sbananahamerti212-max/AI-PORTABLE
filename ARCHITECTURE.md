# Mihon Local architecture

## Base and identity

The checkout is based on Mihon commit `2cf5477dd03632af1ba30b5a1a5da0dfaedb8637`. The independent application ID is `app.mihon.local`. Manga, chapters, reader state, covers, and backups use Mihon's existing models and integration points.

## Local manga

`LibraryTab` and `LibraryToolbar` open `AddLocalMangaDialog`, backed by `CustomMangaViewModel`. `CustomMangaSynchronizer` keeps the supplied absolute path literal, and `LocalChapterScanner` indexes top-level CBZ files while reserving `capa.*` and `cover.*`. Chapter metadata is stored in Mihon's existing SQLDelight tables. `ChapterLoader` uses Mihon's existing local archive reader.

Local synchronization imports a valid reserved cover into `CoverCache`, records its literal source path and content fingerprint in manga memo, and retains the last valid image when the source is missing or unreadable. Missing chapter files remain indexed and are marked unavailable; no physical chapter is deleted. User-excluded rows remain excluded from later scans.

## FTP and SMB

`RemoteArchiveAccess` is the shared seam for FTP and SMB. `FtpRemoteAccess` and `SmbRemoteAccess` list directory metadata, read bounded cover files, and open read-only seekable channels. `FtpSource` and `SmbSource` expose remote CBZ chapters to Mihon's normal source update flow. `RemoteArchivePageLoader` uses Commons Compress over those channels, so Mihon's original reader handles gestures, modes, history, and progress.

FTP reads require verified `SIZE` and `REST` behavior and use 256 KiB ranges, at most three simultaneous range operations, and a bounded 64 MiB block cache. SMB negotiates SMB2/SMB3 only. Both providers keep credentials out of manga and chapter URLs and encrypt saved credentials with Android Keystore in no-backup app storage. Plain FTP traffic is unencrypted; SMB signing/encryption depends on server configuration.

`RemoteCoverSynchronizer` scans `capa.*`/`cover.*` during the same index update operation, supports image files and CBZ cover archives, stages and validates bytes before replacing the cached cover, and preserves the previous image on errors or missing files.

## Chapter metadata and sync

The Regex editor previews all chapter names, reports duplicate/collision conflicts, supports replacement groups and `{n}` numbering, and applies names through `ChapterUpdate`. Apply and undo change only database metadata; they do not rename CBZ files. Custom chapter names are preserved on later source updates. Local and remote missing chapters remain in the index with an unavailable memo status. Explicit index removal is separate from physical-file deletion.

## Backup

The app retains `.tachibk` compatibility and adds optional ProtoBuf field 128 for real custom-cover bytes. Custom manga backups force inclusion of their chapter index, categories, history/progress, and cover bytes even if the corresponding standard backup options are disabled. Canonical remote URLs contain no credentials; FTP/SMB secrets are outside backups.

## Verification boundary

The previous release build is version 0.1.1 and predates the current FTP/SMB, Regex and sync-safety integration. The new source state must pass `./gradlew check` and a release build before a new APK is reported. There is no connected Android device or reachable test FTP/SMB server in the current workspace, so installation, UI permission behavior, and real server range behavior remain unverified.

## Main integration files

- `app/src/main/java/eu/kanade/tachiyomi/data/custom/CustomMangaSynchronizer.kt`
- `app/src/main/java/eu/kanade/tachiyomi/data/custom/RemoteCoverSynchronizer.kt`
- `app/src/main/java/eu/kanade/tachiyomi/data/remotestorage/RemoteArchiveAccess.kt`
- `app/src/main/java/eu/kanade/tachiyomi/data/remoteftp/FtpRemoteAccess.kt`
- `app/src/main/java/eu/kanade/tachiyomi/data/remotesmb/SmbRemoteAccess.kt`
- `app/src/main/java/eu/kanade/tachiyomi/data/chapteredit/ChapterNameRegexPreview.kt`
- `app/src/main/java/eu/kanade/domain/chapter/interactor/SyncChaptersWithSource.kt`
- `app/src/main/java/eu/kanade/tachiyomi/ui/reader/loader/RemoteArchivePageLoader.kt`
- `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/BackupManga.kt`
