# F-Droid port: full-featured, source-built edition

Status: active engineering branch. Monetization gates have been removed and GitHub CI now source-builds the local PHP/MariaDB runtime for Android ARM64. Build success, device parity, and F-Droid-host integration remain unverified.

## Product requirement

Firmament is one fully featured, free application. Remove the free/Premium feature split across all distributions. Every feature, including account sync and site upload/synchronization, is available without a paid entitlement.

- No Google Play Billing.
- No Premium tier, licence-key unlock, subscription, or feature gate.
- Optional voluntary support links may remain, but must not unlock functionality.
- Do not retain store-specific feature variants.
- Keep application ID `com.firmament.browser` unless a signing/upgrade review proves that impossible.

The Play, F-Droid, and GitHub APKs should have the same feature set and shared application code. Distribution differences should be limited to update/signing metadata and any unavoidable store integration. There is no payment or entitlement adapter architecture.

## Required architecture

1. Remove `PlayBilling`, licence-key activation/verification, Premium offer dialogs, entitlement persistence, and all `Premium.requirePro`/related feature gates.
2. Convert every currently gated operation into an ordinary available operation. Specifically verify account sync, bookmarks/settings/notes sync, remote lock, uploading projects, FTP/SFTP deployment, and phone-to-phone site sharing.
3. Keep all browser and developer functionality in the shared application source.
4. Build all native components from pinned source releases for the supported Android ABI. Do not stage Termux .deb executables into the F-Droid build.
5. Preserve the native runtime file layout and app-facing process/configuration contracts so the local server UI and workflows remain unchanged.
6. Pin source revisions, hashes, toolchains, licenses, and build inputs. Make the F-Droid build reproducible and network-independent after source preparation wherever practical.
7. Keep Play Billing out of every distribution; remove its Gradle dependency and imports rather than creating a flavor-specific billing implementation.

## Repository-specific blockers and solutions

### A. PHP + MariaDB runtime — critical source-build project

The former `native/fetch-termux-runtime.sh` downloader has been deleted. The new `native/build-source-runtime.sh` pins the Termux package-recipe commit and builder image digest, uses the Termux build system's `-F` mode to compile PHP, MariaDB, and their complete package dependency closure from source for aarch64, then extracts only the locally generated .deb build outputs and stages their ELF/data files. The Android APK workflow now runs this source build before Gradle. The first build and on-device parity tests are still pending. The current implementation uses Docker; F-Droid integration still requires running the same pinned source recipes in F-Droid's non-Docker build environment, without consuming CI-produced binaries.

**Target solution: a pinned Android native toolchain build using Termux package recipes as engineering references, not as a source of precompiled package binaries.**

1. Inventory the exact current runtime: PHP/MariaDB versions, PHP configure flags/extensions, MariaDB plugins, shared libraries, symlinks, data files, startup arguments, environment variables, and hard-coded Termux paths.
2. Create a dependency graph from the current runtime manifest and ELF dynamic dependencies. Separate build-time tools from target ARM64 libraries.
3. Pin upstream source tarballs/commits and SHA-256 hashes for PHP, MariaDB, and every dependency.
4. Build the dependency closure for Android ARM64 using a documented Android NDK/Clang toolchain and a consistent Android-compatible libc/sysroot. Reuse/adapt Termux build recipes where their patches and configure flags are applicable, but do not download their resulting .deb binaries.
5. Build PHP with the same extensions and runtime options the app currently uses. Build MariaDB server/client and required storage engines/plugins with compatible options.
6. Stage the resulting libraries, executables, PHP modules, configuration, SQL support files, and data assets into the exact layout expected by the current app.
7. Replace hard-coded Termux paths with a deterministic app-private prefix. Preserve any compatibility symlinks only where needed by upstream software.
8. Run ELF inspection and runtime tests on an actual ARM64 Android device. Test server start/stop, PHP execution, database initialization, user/database management, imports/exports, WordPress-like projects, and existing templates.
9. Compare outputs and behavior with the current Termux-derived runtime before switching the normal build.

Do not assume MariaDB will cross-compile cleanly just because PHP does. Treat portability patches, pthread/dlopen behavior, filesystem semantics, and storage-engine support as explicit engineering work. If a dependency cannot be built, investigate an equivalent FLOSS source-built dependency before considering any feature change.

Do not replace local PHP/MariaDB with a remote server, require users to install Termux, or remove local development-server features.

### B. GeckoView — maintainer acceptance gate, then source-build fallback

The app currently consumes `org.mozilla.geckoview:geckoview:161.0.20261118180411` from Mozilla Maven. GeckoView is MPL-2.0, but the F-Droid inclusion policy's trusted Maven examples do not explicitly list Mozilla's repository. A license alone does not guarantee acceptance.

**First choice:** ask F-Droid maintainers whether this exact Mozilla Maven artifact, its native libraries, and its source correspondence can be accepted. Provide the exact coordinates, POM, license, source revision, and artifact provenance.

**Fallback:** build GeckoView from Mozilla's Firefox source tree using Mozilla's `mach` build system, pinned to the exact corresponding Firefox revision. Publish the locally built AAR into the Gradle build as a generated artifact. This is a large build and maintenance commitment; prototype it separately before integrating it into the F-Droid build.

Do not replace GeckoView with Android WebView merely to make F-Droid submission easier. Do not silently downgrade GeckoView.

### C. Media Grabber — source and artifact audit

The project uses `youtubedl-android:library:0.18.1`. Its upstream documentation says the library bundles yt-dlp and Python 3.8. The current app Gradle file does not declare the separate `ffmpeg` or `aria2c` artifacts.

1. Inspect the exact 0.18.1 source tag and AAR contents, not only the current README.
2. Record every bundled executable, Python runtime file, native library, license, source location, checksum, and update mechanism.
3. Determine whether the exact Maven Central artifact and all bundled binary contents meet F-Droid's source and licensing rules. Trusted Maven hosting does not waive the requirement that included binaries be freely licensed and auditable.
4. Preferred route if not accepted: build the Android-compatible Python runtime from source, package yt-dlp from pinned source (it is primarily Python), and build only the required native components from source.
5. Keep the existing Media Grabber integration and UI. No Termux install or manual Python setup should be required.
6. Include FFmpeg only if the existing feature actually uses it; if required, build it from source with a documented configuration and license inventory.
7. No silent executable self-updater. Any optional executable update must be a clearly explained, explicit user action and must not be required for normal F-Droid operation.

### D. Dependency and asset inventory

Generate a complete direct/transitive dependency inventory and inspect licenses for Maven artifacts, native libraries, fonts, icons, JavaScript bundles, templates, and downloaded components. Do not infer compatibility from top-level library names alone.

### E. Network, privacy, and permissions

Document every network endpoint and data flow, including optional AI providers, sync, relay, email, downloads, and update checks. Distinguish user-configured third-party services from tracking/analytics. Review every manifest permission against the feature that uses it. Preserve legitimate feature permissions; remove only genuinely unused ones.

### F. Signing and upgrade continuity

The repository contains a public test keystore fallback. Never use it for production. Determine which certificate signed each existing public release. Prefer reproducible-build verification/upstream signing if F-Droid's current process supports the exact build; otherwise document the signing identity and upgrade implications before release. Do not publish a second signature under the same application ID without an explicit migration plan.

## Proposed source layout

```
app/src/main/       all shared app functionality; no paid-feature gates
native/src/         pinned PHP/MariaDB/dependency source inputs
native/build/       reproducible Android NDK build scripts
fdroid/             build notes, metadata, policy and audit records
```

No play/fdroid/github feature source sets are needed for entitlements. If later required for a genuinely distribution-specific technical integration, keep that integration narrow and ensure it does not change feature availability.

## Work plan and acceptance criteria

### Phase 0 — inventory
- [ ] Record current commit, application ID, version, SDK/NDK/toolchain.
- [ ] Inventory all Gradle configurations and transitive dependencies.
- [ ] Locate all Play Billing imports, Premium references, licence-key code, and feature gates.
- [ ] Trace native runtime inputs and outputs.
- [ ] Trace media executable contents, downloads, and licenses.
- [ ] Record release signing certificates without exposing private keys.
- [ ] Produce network/permission/asset inventory.
- [ ] Map every currently gated operation to its newly unconditional behavior.

### Phase 1 — remove monetization gates
- [ ] Remove Play Billing dependency, PlayBilling.kt, and billing initialization.
- [ ] Remove Premium.kt payment/key activation and all entitlement storage.
- [ ] Replace all Premium gates with direct access to the feature.
- [ ] Make sync, upload, site sharing, and deployment available to every user.
- [ ] Remove obsolete premium copy, purchase settings, and product configuration.
- [ ] Verify no feature code is accidentally deleted along with the gates.
- [ ] Build and test the unchanged application ID and data migration.

### Phase 2 — native source build
- [ ] Pin PHP, MariaDB, and native dependency sources and checksums.
- [ ] Build ARM64 Android binaries with a documented NDK/toolchain.
- [ ] Reproduce the current runtime file layout.
- [ ] Compare server startup, PHP extensions, SQL import/export, and representative projects against the current build.

### Phase 3 — GeckoView and media approval
- [ ] Obtain F-Droid maintainer guidance on Mozilla Maven artifact acceptance.
- [ ] Prototype GeckoView source build as fallback if needed.
- [ ] Resolve yt-dlp/Python/FFmpeg executable and licensing model.
- [ ] Verify offline build behavior and eliminate silent executable downloads.

### Phase 4 — F-Droid build and regression
- [ ] Build in the F-Droid buildserver environment from a tagged source commit.
- [ ] Run unit tests, lint, dependency/license checks, and feature regression tests.
- [ ] Compare upstream and F-Droid APKs for reproducibility where supported.
- [ ] Test install, upgrade, data retention, and signature continuity.
- [ ] Prepare metadata, screenshots, changelog, and privacy disclosures.

## Feature-parity test matrix

The F-Droid release is not ready until each applicable item is exercised on-device:

- [ ] GeckoView and Blink tabs, profiles, user-agent/screen emulation
- [ ] Downloads, uploads, print/save/share, intent handling
- [ ] Developer inspector, source view/edit, playground, editor, assets
- [ ] Local PHP server, extensions, project import/export
- [ ] MariaDB startup, users, databases, SQL editor, import/export
- [ ] SQLite and remote database workflows
- [ ] FTP, FTPS, SFTP and Git
- [ ] Email IMAP/SMTP
- [ ] PDF text tools and QR generation
- [ ] Media Grabber, playback, conversion/download paths
- [ ] AI provider configuration, permissions, relay connection and user approvals
- [ ] Account sync, bookmarks/settings/notes sync, remote lock, project upload and phone-to-phone site sharing with no paid unlock
- [ ] Settings, backups, notifications, background services

## Guardrails

- Never remove a feature to satisfy a build error without first proposing a compatible implementation.
- Never silently replace GeckoView or the local server.
- Never ship opaque/prebuilt native executables in the F-Droid build.
- Never include Google Play Billing or paid entitlement code.
- Never retain feature restrictions based on store, purchase, or license state.
- Never change the production signing key or application ID casually.
- Treat F-Droid inclusion as a maintainer review outcome, not something this branch can guarantee.
