# Mihon Local

This fork is based on Mihon commit `2cf5477dd03632af1ba30b5a1a5da0dfaedb8637`. It uses the independent Android application ID `app.mihon.local`, with its own database, preferences, and app storage.

## Local manga

From the library overflow menu, choose **Add local manga**. Enter a display name, optional synopsis, and the exact absolute path to the chapter folder. The folder may contain CBZ chapters and a reserved cover together. `capa.*` is supported; `cover.*` is also accepted as an alias. Image formats supported by Mihon's image decoder are recognized, and `capa.cbz`/`cover.cbz` use the first valid image entry.

On Android 11 and later, arbitrary shared-storage access requires Android's all-files-access permission. Mihon Local provides the system settings shortcut; Android may still restrict protected system or app-private paths. Paths remain text fields and preserve Unicode and spaces.

The existing Mihon library and reader handle chapters. Sync updates the index, imports covers, and marks missing chapters unavailable while retaining their progress. It never deletes physical CBZ files. Index exclusion is a separate action. The manga detail overflow menu includes the Regex name preview and one-step undo; those edits change chapter metadata only.

## FTP and SMB

The add dialog accepts an FTP URL such as `ftp://user:password@host:2121/folder` or an SMB URL such as `smb://user:password@host:445/share/folder`. Credentials are encrypted with Android Keystore and stored outside backups. Canonical manga/chapter URLs omit credentials.

FTP is unencrypted and exposes credentials and data to the network. FTPS and SFTP are different protocols and are unsupported. SMB2/SMB3 are used; signing and encryption depend on server configuration. FTP random reads require working `SIZE` and `REST` support. Unsupported or interrupted access fails explicitly; chapters are not silently downloaded in full. Remote chapter downloading is disabled so reads use the remote archive reader.

## Backup

Mihon's `.tachibk` format remains in use. Custom manga backups include chapter index, progress/history, categories, and actual custom-cover bytes. Chapter archive bytes and saved FTP/SMB credentials are excluded.

## Build and verification

Run checks with `./gradlew check`; build with `./gradlew :app:assembleRelease`. The current source target is version `0.1.2` (`app.mihon.local`). The existing file `/storage/emulated/0/Download/Mihon-Local.apk` is an earlier 0.1.1 build and does not contain the pending source changes. Do not replace it with a new artifact until the current check/release build passes and the package, ABI, copied bytes, and signature have been verified.

No Android device or reachable FTP/SMB test server is currently attached. Installation, storage permission screens, and live server random-access behavior remain unverified until those resources are available. Release signing uses the local Mihon debug signing config unless `keystore.properties` is present; installing future updates requires the same signing key.
