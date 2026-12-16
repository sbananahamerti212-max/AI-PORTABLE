# Test report

## Previously verified artifact

On 2026-12-15, source state before the current integration passed `:app:assembleRelease` (390 tasks, 70 executed). ARM64 output was copied to `/storage/emulated/0/Download/Mihon-Local.apk`, byte-compared, and SHA-256 checked as `e983164193f9bcdb91dc0ee7b4d4070d01faa60248fe01f2ab0bafa205c249b0`. `aapt` reported `app.mihon.local`, version `0.1.1`, ABI `arm64-v8a`; `apksigner` verified its v2 signature. This artifact does not include the current source changes.

## Current source tests present

- `LocalChapterScannerTest`: CBZ numeric filename recognition, cover reservation and stable cover priority.
- `FtpUrlParserTest`: literal paths, Unicode, escaping, credentials omission and unsupported protocols.
- `FtpCacheNamespaceTest`: cache namespace changes when the password changes.
- `SmbUrlParserTest`: SMB paths, credentials omission, host/share validation and Unicode.
- `ChapterNameRegexPreviewTest`: capture groups, sequence padding, conflicts, invalid expressions and unchanged rows.
- `BackupMangaCoverTest`: optional custom-cover ProtoBuf round trip and old entry defaults.

These tests have not yet been run against the current source state.

## Current source verification

- Read-only app integration audit: completed; identified and addressed the empty-remote-list deletion risk.
- Regex UI static review by its implementation agent: scoped `git diff --check`, XML parsing and resource key validation passed before root integration changes.
- Current whole-repository `git diff --check`: pending after final code edits.
- Current Gradle `check`: pending.
- Current release APK build, ABI/package/signature inspection and transfer: pending.
- Android device install/UI and live FTP/SMB range-transfer checks: not run; no device or servers are connected.
