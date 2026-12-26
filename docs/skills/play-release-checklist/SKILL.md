---
name: play-release-checklist
description: Release-readiness audit workflow for Android apps targeting Google Play distribution, covering SDK targets, 16 KB page alignment, native ABIs, signing, and SDK hygiene.
---

# Google Play Release Readiness Workflow

## When to Use
- Auditing an Android project before building a release AAB/APK or submitting to Play Console tracks.
- Reviewing third-party SDKs, native NDK binaries, and release configurations.

## Step-by-Step Workflow
1. **Verify Target & Compile SDK Levels**
   - Confirm `compileSdk` and `targetSdk` meet current Google Play API level requirements.
   - Check deprecated behavior changes for the target SDK (predictive back, foreground service types, edge-to-edge on Android 15+).
2. **Audit Native Libraries & 16 KB Page Alignment**
   - For any NDK/C++ module (`CMakeLists.txt` or prebuilt `.so`), ensure linker flags include `-Wl,-z,max-page-size=16384` (NDK r28+ or explicit linker flags).
   - Restrict release `abiFilters` intentionally (e.g., `arm64-v8a`, `armeabi-v7a` as required) so unused architectures do not bloat the AAB.
3. **Audit Third-Party Dependencies**
   - Remove unused dependencies from `gradle/libs.versions.toml` and `app/build.gradle.kts`.
   - Confirm every included SDK is actively maintained, Play-compliant, and accurately reflected in the app's Data Safety disclosure.
4. **Verify Signing, Versioning & Shrinking**
   - Ensure `versionCode` is strictly monotonic and `versionName` matches the release manifest.
   - Keep signing credentials out of source control (read from CI secrets or protected keystore env vars).
   - Enable `isMinifyEnabled = true` and `isShrinkResources = true` on `release` builds with tested `proguard-rules.pro` rules (keep JNI methods, `@Serializable` models, Room entities).
5. **Run Clean Verification**
   - Build release bundle (`./gradlew :app:bundleRelease` or `assembleDebug` for smoke verification).
   - Run unit tests and Android Lint (`./gradlew :app:lintDebug :app:testDebugUnitTest`).

## Guardrails
- Never hardcode keystore passwords, aliases, or API tokens in `build.gradle.kts` or Kotlin code.
- Never ship debug logging, test endpoints, or sample/mock placeholder data in release builds.

## Verification Checklist
- [ ] All `.so` binaries are 16 KB page-aligned.
- [ ] Unused libraries and sample assets are removed.
- [ ] R8/ProGuard keep rules preserve JNI, Room, and Serialization classes.
- [ ] `versionCode` incremented and release notes/Data Safety updated.
