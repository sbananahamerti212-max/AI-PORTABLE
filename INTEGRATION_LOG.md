# Integration log

## 2026-12-15 — Context recovery and code audit

- Recovered the previous session from `/storage/emulated/0/Download/codex-session-01a27935-b2a6-7aa3-b925-a8b14d3d7ecc.md`.
- Confirmed checkout base commit `2cf5477dd03632af1ba30b5a1a5da0dfaedb8637` and an in-progress release build.
- Confirmed a detached build monitor (PID 19678, parent PID 1) is waiting for Gradle PID 19677 and is configured to copy the ARM64 release APK after success.
- Read-only parallel audits found no SMB implementation, no remote cover scan, and no network/device verification. They also found that FTP block-cache keys do not include the password and local folder identity is stored without path normalization.
- No code was changed by the audit agents. Current build has not yet reported `BUILD SUCCESSFUL` in the checked log tail.

## 2026-12-15 — Release build and detached transfer

- `:app:assembleRelease` completed successfully (`390 actionable tasks`, 70 executed).
- Added `scripts/transfer-release-apk-after-build.sh`: waits for a Gradle success marker, selects the device ABI or universal APK, verifies the copied bytes and signature when available, and atomically replaces the destination.
- The existing detached monitor completed the current copy before it needed replacement. The reusable script was then run against the completed build and atomically copied the same ARM64 artifact.
- Verified destination byte-for-byte against `app/build/outputs/apk/release/app-arm64-v8a-release.apk`; SHA-256 is `e983164193f9bcdb91dc0ee7b4d4070d01faa60248fe01f2ab0bafa205c249b0`.
- `apksigner` confirmed v2 signature; `aapt` confirmed `app.mihon.local`, version `0.1.1`, and `arm64-v8a`. `adb devices -l` returned no connected device.

## 2026-12-15 — FTP/SMB, covers, Regex, and sync safety integration

- Generalized remote archive access behind `RemoteArchiveAccess` and routed FTP and SMB through Mihon's existing chapter and reader paths.
- Added SMB2/SMB3 transport, secure credential storage, literal URL parser, and tests for URL parsing.
- Added FTP/SMB reserved cover scanning to index updates and localized cover status reporting. Invalid/missing/transient failures retain the previous cover.
- Added Regex chapter-name preview/apply/undo. Database updates write display names and memo only; physical chapter URLs remain unchanged.
- Prevented remote chapters from entering Mihon's normal full-download actions.
- Changed local/remote missing-chapter behavior to retain index/progress and expose an unavailable state. Empty remote listings with existing rows fail safely.
- Expanded custom manga backups to include chapter index, categories, history/progress, and real cover bytes even when standard backup options are disabled.
- Bumped source target to version 0.1.2. Current `check`, release build, and copied artifact verification are pending.
- Audited integration read-only. No Android device or FTP/SMB server was available, so live transport and installation remain unverified.
