# F-Droid port: full-featured, source-built edition

Status: planning and audit branch. No production behavior is changed by this document.

## Product requirement

The F-Droid edition must retain the Android application's existing feature set. Do not remove GeckoView, the local PHP/MariaDB server, developer tooling, FTP/SFTP, Git, email, PDF, QR, media, AI connectors, downloads, or Premium entitlements merely to make a build pass.

The intended design is one shared application with distribution-specific adapters:

- `play`: Google Play Billing and Play distribution behavior.
- `fdroid`: no proprietary Play Billing SDK; existing signed offline licence-key entitlement path.
- `github`: existing direct-distribution licence-key behavior.

Keep the application ID `com.firmament.browser` unless an installation/signature compatibility review demonstrates that a separate ID is unavoidable.

## Required architecture

1. Move store/payment decisions behind an entitlement interface. Shared UI and Premium gates must not import or reference `BillingClient`.
2. Keep the Play Billing implementation and dependency in the Play flavor only.
3. Implement F-Droid and GitHub entitlement adapters using the existing FM1 signed licence-key verifier. Do not change premium feature gates or licensing semantics as part of the initial port.
4. Keep all common browser and developer features in `src/main`; only store-specific adapters and resources belong in flavor source sets.
5. Build all native components from pinned source releases for the supported Android ABI. Do not stage Termux .deb executables into the F-Droid build.
6. Keep native runtime layout and app-facing process/configuration contracts stable so the local server UI and workflows remain unchanged.
7. Make F-Droid build inputs offline/reproducible where practical; pin source revisions, hashes, toolchains, and licenses.

## Repository-specific blockers to resolve

### A. PHP + MariaDB runtime — critical

Current `native/fetch-termux-runtime.sh` downloads prebuilt Termux package-index entries and .deb files, extracts them, then flattens ELF files into JNI libraries. This is not a source build. Replace it with a source-build pipeline (or a reviewed, policy-acceptable source package build) for PHP, MariaDB, and every native dependency. Preserve ARM64 behavior, modules, configuration, data files, startup paths, and database compatibility.

Do not silently replace local services with a remote server or remove the local server feature.

### B. GeckoView — acceptance gate

The app uses `org.mozilla.geckoview:geckoview:161.0.20261118180411` from Mozilla Maven. GeckoView is open source, but F-Droid acceptance of this exact prebuilt artifact/repository must be confirmed with maintainers. Preferred order:

1. Retain the current GeckoView version if its artifact is accepted.
2. Otherwise evaluate a maintainable source-build route.
3. Do not replace it with Android WebView without a separate feature-parity decision.

### C. Media Grabber — audit gate

Inspect `youtubedl-android` 0.18.1 and its full runtime behavior, including yt-dlp/FFmpeg executable acquisition, bundled artifacts, licences, hashes, and update behavior. Any additional executable download must be explicit, informed, user-initiated consent and must not be disguised as app content. Prefer source-built, pinned components.

### D. Dependency and asset inventory

Generate a complete direct/transitive dependency inventory and inspect licenses for Maven artifacts, native libraries, fonts, icons, JavaScript bundles, templates, and downloaded components. Do not infer compatibility from top-level library names alone.

### E. Network, privacy, and permissions

Document every network endpoint and data flow, including optional AI providers, sync, relay, email, downloads, and update checks. Distinguish user-configured third-party services from tracking/analytics. Review every manifest permission against the feature that uses it. Preserve legitimate feature permissions; remove only genuinely unused ones.

### F. Signing and upgrade continuity

The repository contains a public test keystore fallback. Never use it for production. Determine which certificate signed each existing public release. Prefer reproducible-build verification/upstream signing if F-Droid's current process supports the exact build; otherwise document the signing identity and upgrade implications before release. Do not publish a second signature under the same application ID without an explicit migration plan.

## Proposed source layout

```
app/src/main/       shared browser, developer tools, native runtime integration
app/src/play/       Play Billing adapter and Play-only resources
app/src/fdroid/     offline licence-key adapter and F-Droid-only resources
app/src/github/     direct-release licence-key adapter
native/src/         pinned PHP/MariaDB/dependency source inputs
native/build/       reproducible Android NDK build scripts
fdroid/             audit, build notes, metadata preparation
```

This is a target layout, not a claim that these directories already exist.

## Work plan and acceptance criteria

### Phase 0 — inventory (current branch)
- [ ] Record current commit, application ID, version, SDK/NDK/toolchain.
- [ ] Inventory all Gradle configurations and transitive dependencies.
- [ ] Locate all Play Billing imports and call sites.
- [ ] Trace native runtime inputs and outputs.
- [ ] Trace media executable downloads and licenses.
- [ ] Record release signing certificates without exposing private keys.
- [ ] Produce network/permission/asset inventory.

### Phase 1 — distribution separation
- [ ] Add Play/F-Droid/GitHub product flavors.
- [ ] Isolate BillingClient classes and dependency in `playImplementation`.
- [ ] Add F-Droid/GitHub adapters that preserve the current licence-key path.
- [ ] Verify no Play Billing classes or proprietary Play SDKs enter the F-Droid dependency graph.
- [ ] Build and test all variants.

### Phase 2 — native source build
- [ ] Pin PHP, MariaDB, and native dependency sources and checksums.
- [ ] Build ARM64 Android binaries with a documented NDK/toolchain.
- [ ] Reproduce the current runtime file layout.
- [ ] Compare server startup, PHP extensions, SQL import/export, and representative projects against the current build.

### Phase 3 — GeckoView and media approval
- [ ] Obtain F-Droid maintainer guidance on Mozilla Maven artifact acceptance.
- [ ] Resolve yt-dlp/FFmpeg executable and licensing model.
- [ ] Verify offline build behavior and user consent for any optional executable acquisition.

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
- [ ] Premium license activation, offline verification, entitlement persistence
- [ ] Settings, sync, backups, notifications, background services

## Guardrails

- Never remove a feature to satisfy a build error without first proposing a compatible implementation.
- Never silently replace GeckoView or the local server.
- Never ship opaque/prebuilt native executables in the F-Droid variant.
- Never include Play Billing in the F-Droid runtime classpath.
- Never change the production signing key or application ID casually.
- Treat F-Droid inclusion as a maintainer review outcome, not something this branch can guarantee.
