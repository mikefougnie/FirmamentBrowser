# F-Droid port work

Firmament is intended to be one fully featured, free application. There is no Premium tier, payment SDK, license-key unlock, or purchase-based feature gate.

Read these documents in order:

- [Dependency audit and repository-specific findings](../docs/FDROID_DEPENDENCY_AUDIT.md)
- [Port architecture, source-build strategy, blockers, phases, and feature-parity criteria](../docs/FDROID_PORT_PLAN.md)

The F-Droid build is not ready to submit. The Android CI workflow now builds PHP/MariaDB and the full Termux recipe dependency closure from pinned source revisions for Android ARM64. The generated .deb files are local build intermediates, not downloaded binaries. The first build and device regression tests are still pending. Current blockers:

- **PHP/MariaDB:** confirm the source-build workflow succeeds, verify server behavior on a real ARM64 device, and port the same pinned source build to F-Droid's non-Docker build environment.
- **GeckoView:** obtain maintainer guidance on the exact Mozilla Maven artifact. Keep GeckoView; source-build from Mozilla's matching Firefox revision if required.
- **Media Grabber:** inspect the exact youtubedl-android 0.18.1 AAR and provenance. Remove its silent yt-dlp executable updater; any executable update must be an explicit, informed user action.
- **Feature parity:** build and device-test all formerly gated features, including sync, remote lock, AI, site sharing, and FTP/SFTP deployment.
- **Release signing:** verify the new debug-only test key and unsigned/no-production-secret release behavior, plus upgrade continuity.

Do not submit this branch until the blockers and on-device feature-regression checklist are resolved. Do not create a reduced-feature F-Droid edition.