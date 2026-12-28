# F-Droid port work

Firmament is intended to be one fully featured, free application. There is no Premium tier, payment SDK, license-key unlock, or purchase-based feature gate.

Read these documents in order:

- [Dependency audit and repository-specific findings](../docs/FDROID_DEPENDENCY_AUDIT.md)
- [Port architecture, source-build strategy, blockers, phases, and feature-parity criteria](../docs/FDROID_PORT_PLAN.md)

The F-Droid build is not ready to submit. Current blockers:

- **PHP/MariaDB:** CI still downloads precompiled Termux .deb packages. Replace this with pinned, reproducible Android ARM64 source builds.
- **GeckoView:** obtain maintainer guidance on the exact Mozilla Maven artifact. Keep GeckoView; source-build from Mozilla's matching Firefox revision if required.
- **Media Grabber:** inspect the exact youtubedl-android 0.18.1 AAR and provenance. Remove its silent yt-dlp executable updater; any executable update must be an explicit, informed user action.
- **Legacy monetization cleanup:** migrate remaining Premium compatibility call sites and remove stale purchase instructions without deleting feature behavior.
- **Release signing:** ensure public releases cannot fall back to the public test keystore.

Do not submit this branch until the blockers and on-device feature-regression checklist are resolved. Do not create a reduced-feature F-Droid edition.