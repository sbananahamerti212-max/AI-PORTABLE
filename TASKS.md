# Mihon Local task state

Base commit: `2cf5477dd03632af1ba30b5a1a5da0dfaedb8637`  
Target release: `0.1.2` (`app.mihon.local`)  
Last updated: 2026-12-15

| Area | Implementation state | Verification still needed |
| --- | --- | --- |
| Independent package and local manga | Implemented | Compile; path aliases, Android permission and edit failure flows need device coverage. |
| Local CBZ index and covers | Implemented; absent rows retained | Compile and run scanner/synchronizer tests; test valid `capa.cbz`, replacement, and unavailable storage on device. |
| FTP | URL parser, encrypted credentials, listing and seekable reader implemented | Compile/tests; real server must verify `SIZE`, `REST`, `ABOR`, interrupted reads and measured range transfer. |
| SMB | SMB2/3 URL parser, Keystore credential store, listing and seekable reader implemented | Compile/parser tests; real SMB2/3 server and Android device needed for auth, dialect, range reads and disconnect behavior. |
| Remote covers | FTP/SMB cover scan and import integrated after successful chapter sync | Compile; tests needed for image/CBZ, replacement and failure retention; remote server validation pending. |
| Chapter missing/excluded state | Missing rows retained and marked; explicit index exclusion persists | Compile; sync tests needed for empty listing, partial listing, recovery and preserved progress. |
| Regex chapter names | Preview, conflicts, groups, `{n}` sequence, apply and snackbar undo implemented as metadata only | Compile and run focused tests; no file rename occurs. |
| Backup | Custom cover bytes and custom manga chapters/categories/history forced into `.tachibk` | Compile/tests; clean-install restore and failure-path validation pending. |
| Global sync | Uses Mihon's existing library update pipeline and remote source registration | Compile; device/network end-to-end validation pending. |
| APK | Version 0.1.1 exists at `/storage/emulated/0/Download/Mihon-Local.apk` | That APK predates current changes. Run `check`, build 0.1.2 release, inspect/signature-check and atomically transfer new APK. |

Do not report real FTP/SMB streaming or installation as validated until exercised against a reachable server/device. `TEST_REPORT.md` tracks executed checks separately from pending server/device tests.
