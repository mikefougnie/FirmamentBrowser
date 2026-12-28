# F-Droid dependency audit

Audit target: branch `fdroid/source-build-foundation`, repository state inspected 2026-12-28.

This is an engineering inventory, not a declaration of F-Droid approval. Maintainer decisions and device tests remain necessary.

## Findings at a glance

| Area | Current implementation | F-Droid issue | Required action |
|---|---|---|---|
| PHP + MariaDB | CI downloads Termux package index and prebuilt .deb files, then repackages ELF binaries | Not a source build; package versions and hashes are not pinned by the script | Replace with pinned source builds and a complete Android ARM64 dependency closure |
| GeckoView | `org.mozilla.geckoview:geckoview:161.0.20261118180411` from `https://maven.mozilla.org/maven2/` | Mozilla Maven is not among the trusted Maven examples explicitly listed in current F-Droid policy | Ask maintainers about this exact artifact; retain GeckoView and prepare Mozilla source-build fallback |
| Media Grabber | `io.github.junkfood02.youtubedl-android:library:0.18.1` from Maven Central | Library bundles executable/runtime payloads; automatic yt-dlp updates download executable code without explicit opt-in | Verify exact artifact provenance and licenses; remove silent updater and make any executable update explicit |
| Billing / paid access | Billing dependency, PlayBilling source, Premium shim, and license-key generator are removed on this branch | Build/test the now-unconditional feature paths and finish a full repository-wide stale-copy scan | Verify sync, remote lock, AI, site creation, site sharing, and FTP/SFTP deployment without any entitlement state |
| Signing | Gradle falls back to a public test keystore when production environment variables are absent | That fallback must never be used for a public release | Require production signing for release artifacts; keep debug signing separate |

## 1. PHP and MariaDB

The current `native/fetch-termux-runtime.sh`:

- Downloads the live Termux package index.
- Resolves package dependencies from that moving index.
- Downloads precompiled Termux `.deb` packages.
- Extracts them and runs `flatten-elf.py` to rewrite ELF names and stage native libraries.
- Does not verify a pinned package-index snapshot or per-package SHA-256 manifest.

The current Android and Play workflows invoke this script to stage the local server runtime. The F-Droid build cannot use this pipeline as-is.

**Decision:** preserve local PHP and MariaDB. Build from pinned upstream source using Android NDK/Clang and adapted Termux build recipes. Generate a lock manifest for source revisions, source URLs, hashes, patches, configure flags, toolchain versions, and produced artifacts. Do not treat Termux .deb files as source inputs.

**First proof of concept:** build one small PHP configuration for ARM64 Android and run it on-device before attempting the full PHP extension set. In parallel, prove MariaDB's configure/build/link/start path with the required storage engine. Do not switch CI until the native server parity matrix passes.

## 2. GeckoView

The app currently resolves GeckoView from Mozilla's Maven repository. The artifact is MPL-2.0, but F-Droid's current inclusion policy names a specific set of trusted Maven repositories and Mozilla Maven is not explicitly among the examples.

**Decision:** do not replace GeckoView with Android WebView. Ask F-Droid maintainers to rule on the exact GeckoView coordinate, POM, AAR/native payload, license, source revision, and provenance. Keep a Mozilla `mach` source build as the fallback. The source-build fallback must be pinned to the matching Firefox revision and tested as a separate prototype because of its substantial build requirements.

## 3. Media Grabber / yt-dlp

The app uses only the `library:0.18.1` artifact; it does not declare the optional `ffmpeg` or `aria2c` artifacts. Upstream's current README describes a bundled yt-dlp and Python runtime, but that README text should not be treated as an exact inventory for the pinned release.

A third-party inspection of the 0.18.1 release reports bundled yt-dlp, CPython 3.12.11, QuickJS, and Termux-built native runtime components. This makes exact AAR inspection and provenance records necessary; the Maven Central location alone does not prove that every payload is acceptable.

The app previously invoked `YoutubeDL.updateYoutubeDL(..., STABLE)` automatically every 12 hours and after download failures. That was a silent executable update path. F-Droid policy requires explicit, informed opt-in before an app downloads additional executable binaries.

**Implemented on this branch:** Media Grabber now shows an unchecked-by-default opt-in labeled "Allow yt-dlp executable updates outside app updates". Enabling it opens a confirmation explaining that the app will download and replace executable code independently of Firmament updates. The preference is saved only after confirmation. With the default setting, downloads use the yt-dlp executable bundled in the reviewed app build and neither the periodic updater nor the failure-retry updater runs. This change needs a successful Android build and device test before it can be considered verified.

Do not bundle FFmpeg unless the current feature demonstrably needs it.

## 4. Monetization cleanup

The branch has now removed the Play Billing Gradle dependency, `PlayBilling.kt`, the `Premium.kt` shim, the license-key generator, and the obsolete `PREMIUM_URL` Gradle property. All discovered Kotlin call sites have been migrated: sync, remote lock, AI access, site creation/import, phone-to-phone site sharing, and FTP/SFTP deployment no longer check an entitlement. The activity lifecycle callback was moved to `AppUiLifecycle.kt`. The start page no longer displays a tier label, the Premium menu entry and help section are removed, and the README, Play setup guide, and legal page describe the free product.

**Still required:** build and device-test every formerly gated path, then scan the entire branch for any missed premium wording or feature restrictions. Do not claim parity until those tests pass.

## 5. Signing

The inspected Gradle configuration uses `signing/firmament-test.jks` and public test credentials as a fallback when production signing variables are missing. This is acceptable only for local/testing workflows. A release workflow must fail closed when production signing secrets are absent; never publish an APK/AAB signed with the public test key.

Before changing release signing, compare the certificate fingerprints of existing public releases and document upgrade continuity. Do not change the application ID or production key as part of the F-Droid port without a migration plan.

## Policy references

- F-Droid Inclusion Policy: https://f-droid.org/docs/Inclusion_Policy/
- GeckoView source/build documentation: https://firefox-source-docs.mozilla.org/mobile/android/geckoview/
- youtubedl-android pinned release: https://github.com/yausername/youtubedl-android/releases/tag/0.18.1
- youtubedl-android source: https://github.com/yausername/youtubedl-android/tree/0.18.1

## Next engineering sequence

1. Build and device-test the new yt-dlp executable-update consent flow.
2. Move lifecycle behavior out of `Premium.kt`, migrate every remaining caller, and remove the compatibility shim.
3. README and Play setup text have been updated to describe one fully free app; finish checking all in-app and legal copy.
4. Create pinned PHP/MariaDB source manifests and build the first ARM64 proof of concept.
5. Obtain maintainer guidance on GeckoView and record the decision.
6. Inspect and record the exact 0.18.1 AAR contents, hashes, licenses, and corresponding source/build inputs.
7. Make release signing fail closed and verify upgrade continuity.
