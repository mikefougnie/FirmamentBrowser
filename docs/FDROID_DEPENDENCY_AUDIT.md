# F-Droid dependency audit

Audit target: branch `fdroid/source-build-foundation`, repository state inspected 2026-12-28.

This is an engineering inventory, not a declaration of F-Droid approval. Maintainer decisions and device tests remain necessary.

## Findings at a glance

| Area | Current implementation | F-Droid issue | Required action |
|---|---|---|---|
| PHP + MariaDB | `native/build-source-runtime.sh` checks out pinned Termux recipes and builds PHP/MariaDB plus the dependency closure from source with `-F`; locally generated `.deb` files are unpacked and staged | GitHub CI source build is implemented, but it has not yet completed or passed Android runtime parity tests; Docker-based builder still needs an F-Droid-host build path | Run CI build, verify all ELF dependencies, test on ARM64 device, then port the same pinned recipe build to F-Droid's non-Docker build environment |
| GeckoView | `org.mozilla.geckoview:geckoview:161.0.20261118180411` from `https://maven.mozilla.org/maven2/` | Mozilla Maven is not among the trusted Maven examples explicitly listed in current F-Droid policy | Ask maintainers about this exact artifact; retain GeckoView and prepare Mozilla source-build fallback |
| Media Grabber | `io.github.junkfood02.youtubedl-android:library:0.18.1` from Maven Central | Library bundles executable/runtime payloads; automatic yt-dlp updates download executable code without explicit opt-in | Verify exact artifact provenance and licenses; remove silent updater and make any executable update explicit |
| Billing / paid access | Billing dependency, PlayBilling source, Premium shim, and license-key generator are removed on this branch | Build/test the now-unconditional feature paths and finish a full repository-wide stale-copy scan | Verify sync, remote lock, AI, site creation, site sharing, and FTP/SFTP deployment without any entitlement state |
| Signing | Public test keystore is configured for debug only; release signing is attached only when all four production variables are supplied | Must verify both Gradle paths and ensure unsigned release outputs are not accidentally published | Build-test with and without production secrets and verify upgrade continuity |

## 1. PHP and MariaDB

The old live-index downloader has been removed. The replacement is:

- `native/termux-build.lock` pins the Termux package-recipe commit, package-builder container digest, target architecture, PHP version, and MariaDB version.
- `native/build-source-runtime.sh` checks out that exact Termux recipe revision, verifies the PHP/MariaDB recipe versions and source SHA-256 declarations, then invokes the Termux build system with `-F` so the complete package dependency closure is built from source rather than fetched as prebuilt packages.
- The Termux package builder container is pinned by immutable SHA-256 digest. ELF rewriting (`patchelf`) and runtime archive generation (`zip`) also run inside that pinned container rather than relying on mutable runner-installed tool versions. Build environment variables normalize locale, timezone, and source epoch.
- The generated .deb files are local build intermediates only. The script records package versions and hashes, extracts them, flattens the Android ARM64 ELF files, fails on unresolved shared-library dependencies, checks the expected PHP GD/LDAP/PostgreSQL/sodium modules, and generates the exact `runtime-share.zip` asset consumed by `DevServer.ensureRuntime()`. A small, recorded local recipe patch adds `libgd`, `openldap`, and `libsodium` to the PHP dependency closure because the pinned upstream PHP recipe enables those external modules without declaring those runtime packages.
- `.github/workflows/android.yml` now builds and stages this source-built runtime before Gradle. The manual native-runtime workflow uses the same script.
- `native/fetch-termux-runtime.sh`, which downloaded the live Termux package index and prebuilt .deb files, has been deleted.

Pinned initial source inputs are Termux packages commit `828cece5915f88a60bf648186d57d3d654eb9842`, PHP `8.5.14`, MariaDB `13.1.2`, and builder image digest `sha256:44999857244619e25bc8e3427904a16d36cc0c0e087704af039e5bdf94814ac9`.

**Important status:** the source-build pipeline is implemented in the repository, but its first GitHub Actions build has not yet been confirmed successful and no Android device regression has been run. The exact runtime contract remains the one already consumed by `DevServer.kt`: `libphp_exe.so`, `libmariadbd_exe.so`, `libmariadb_exe.so`, PHP extensions, MariaDB system SQL/charsets, and TLS certificates under the existing app-private runtime layout. Do not call server parity verified until tests cover PHP extensions, server startup/shutdown, DB initialization, root password setup, database operations, imports/exports, and representative existing projects.

**F-Droid integration remains a separate required step:** the current CI invokes Termux's documented Docker builder. F-Droid's build server must compile the same pinned recipes within its own build environment without relying on a nested Docker daemon or on CI-produced native binaries. Port the recipe/build invocation to that host environment before submitting the app.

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

The branch now uses the committed test keystore for debug builds only. Release builds attach the production signing configuration only when all four production signing environment variables are present; otherwise the release artifact remains unsigned so F-Droid can sign it independently.

**Still required:** build-test both paths, ensure GitHub release publishing cannot accidentally publish an unsigned artifact, compare certificate fingerprints of existing public releases, and document upgrade continuity. Do not change the application ID or production key as part of the F-Droid port without a migration plan.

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
7. Build and run the pinned PHP/MariaDB source pipeline, then test server parity on an ARM64 Android device.\n8. Port the native source build to F-Droid's non-Docker build environment.\n9. Build-test the new release-signing behavior with and without production secrets, then verify upgrade continuity.
