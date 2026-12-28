# F-Droid port work

Firmament is intended to be one fully featured, free application. There is no Premium tier, payment SDK, license-key unlock, or purchase-based feature gate.

See [FDROID_PORT_PLAN.md](../docs/FDROID_PORT_PLAN.md) for the architecture, source-build strategy, blockers, phases, and feature-parity acceptance criteria.

The F-Droid build is not yet ready to submit. The main blockers are:

- The current PHP/MariaDB pipeline stages precompiled Termux .deb binaries; it must be replaced with pinned Android source builds.
- F-Droid maintainers must confirm whether the exact GeckoView artifact from Mozilla Maven is acceptable; a Mozilla source-build is the fallback.
- The exact youtubedl-android AAR contents, bundled Python/yt-dlp executables, licenses, and update behavior must be audited; source-build components if the artifact is not accepted.

Do not submit this branch until the blockers and feature-regression checklist are resolved.
