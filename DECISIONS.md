# Decisions

## Keep Mihon's reader and data model

Local, FTP, and SMB chapters enter the existing Mihon chapter model and reader. FTP/SMB adapt a read-only seekable archive channel; no parallel reader or WebView chapter reader is introduced.

## Keep media safe during synchronization

Synchronization never deletes physical files. Missing local/remote chapters are retained with an unavailable marker and their reading state remains intact. Ambiguous empty remote listings with existing rows fail instead of clearing the index. Removing an index row is an explicit UI operation.

## Keep custom titles separate from files

Regex and chapter metadata edits write only chapter database fields and memo. Chapter URLs remain the physical file identity. Custom names/indexes persist across source refreshes. Any future physical rename must be a separate explicit operation with preview and conflict checks.

## Keep credentials out of identifiers and backups

FTP/SMB URLs stored in manga/chapter rows omit user information. Credentials use AES-GCM with an Android Keystore key in no-backup storage. Plain FTP does not encrypt traffic; SMB transport security is negotiated/configured by the server and is not claimed unless verified.

## Keep imported covers available offline

Synchronization stages and validates cover bytes before replacing the previous internal cover. The source path identifies the cover; a content fingerprint only detects replacement. Backups include actual bytes.

## Extend, do not replace, `.tachibk`

Custom cover bytes use optional ProtoBuf field 128. Custom manga force their chapter index, categories, history/progress, and cover bytes into backups while older conventional entries remain decodable.
