# Codebase Map — Nexo4K

## 1. Tech Stack & Build
- **App Name / ID:** `Nexo4K` (`applicationId = "com.nexo.ai4k"`, `namespace = "com.nexo.ai4k"`)
- **SDKs & Native Toolchain:** `compileSdk = 37`, `targetSdk = 37`, `minSdk = 24`, `ndkVersion = "28.2.13676358"`, CMake `3.22.1`, C++20 (`c++_shared`), ABIs `arm64-v8a` + `x86_64` *(narrow to `arm64-v8a` for personal release builds — see `ghichuphathanh.md`)*
- **UI & Architecture:** Kotlin `2.4.21`, AGP `9.1.1` (built-in Kotlin), Jetpack Compose BOM `2026.06.01`, Material 3, Navigation Compose `2.8.9`, Coil Compose `2.7.0`, Room `2.7.0` (schema v3 with `MIGRATION_1_2` & `MIGRATION_2_3`), DataStore Preferences `1.1.7`, Coroutines `1.10.2`
- **Fonts (bundled locally):** `Plus Jakarta Sans`, `Dancing Script` (`app/src/main/res/font/`)
- **Unused deps commented out in `app/build.gradle.kts`:** Firebase, Retrofit, Moshi, OkHttp

## 2. Module & Folder Map
Currently a single Gradle module (`:app`) organized strictly as **feature-first + API/Impl packages** plus native **C++20 core** (`app/src/main/cpp/`):
- `app/src/main/cpp/` *(C++20 `libnexo4k_native.so`, 16 KB page-aligned `-Wl,-z,max-page-size=16384`)* — `CMakeLists.txt`, `photo_types.hpp`, `photo_filters.hpp`, `photo_parallel.hpp` (persistent reusable `PersistentPool` up to 8 online cores with atomic dynamic work-stealing), `model_registry.{hpp,cpp}` (hardened binary/header/`.safetensors`/NCNN `.param` inspection + `stat()`-keyed model cache + `dlopen` Vulkan loader probe), `photo_upscale.cpp`, `photo_hdr.cpp`, `photo_engine.cpp`, `video_engine.{hpp,cpp}` (parallel Deband + ACES Filmic HDR + AMD CAS 5-tap sharpen, bidirectional 8×8 block-matching interpolation, BT.601 RGBA→NV12/I420 with 16px ARM NEON SIMD), `nexo_jni.cpp` (RAII `BitmapLockGuard`, per-request thread-safe cancellation handles `create/cancel/destroy`, progress callback, `nativeSetWorkerLimit`, `nativeHasNeon`, `nativeHasVulkanLoader`, `nativePrepareModelCache`, `nativeIsModelCached`, `nativeReleaseModelCache`, `nativeInspectModelPack`, `nativeEnhanceVideoFrame`, `nativeInterpolateVideoFrame`, `nativeConvertBitmapToYuv420`)
- `core/model/` *(pure Kotlin — zero `android.*`)* — `MediaType`, `ContentType`, `EnhancementLevel`, `ExportResolution`, `ExportFormat`, `Project`, `PhotoConfig`, `VideoConfig`, `VideoMetadata`, `VideoOutputResolution`, `StepStatus`, `Step`, `ProcessingState`, `DeviceTelemetry`, `ThemeMode`, `LanguageMode`, `GpuBackend`, `AppSettings`, `ModelFileSource`, `ModelPack`
- `core/common/` *(pure Kotlin — zero `android.*`)* — `Formatters` (`formatEta`, `formatDuration`, `formatStorageGb`, `classifyTimestamp`)
- `core/di/` — `NexoAppContainer` (manual constructor DI including `modelFileManager`, `modelDownloader`, and `CompositeProcessingEngine` routing photo vs video projects)
- `core/data/` — `NexoDatabase` (Room v3: `projects` + `photo_configs` + `video_configs` via `MIGRATION_1_2` & `MIGRATION_2_3`, `RoomProjectRepository`), `PhotoMediaHelper`, `VideoMediaHelper` (app-private video import, `MediaMetadataRetriever`/`MediaExtractor` metadata & frame extraction, honest `MediaCodecList` HEVC/Main10 detection, even W×H sizing, zero-permission `MediaStore.Video` export), `ModelFileManager`, `ModelDownloader`, `SettingsDataStore`, `LocaleHelper`, `DeviceTelemetryReader`
- `core/engine/api/` — `ProcessingEngine` (with default `cancel()`), `PhotoEngineContracts` (`PhotoStageId`, `PhotoNativeError`, `PhotoProcessingException`, `NativeProgressListener`, `PhotoProcessor`)
- `core/engine/impl/` — `NativePhotoBridge`, `NativeVideoBridge`, `NativePhotoProcessingEngine`, `NativeVideoProcessingEngine` (`MediaMetadataRetriever` → C++20 enhance + optional 2× 8×8 interpolation + BT.601 YUV420 → `MediaCodec` H.265/H.264 + `MediaMuxer` + lossless audio passthrough), `SimulatedProcessingEngine` *(unused in active routing)*
- `core/designsystem/theme/` — `Color` (`NexoColors`), `Type` (`NexoTypography`), `Theme` (`Nexo4KTheme`, `NexoTheme`)
- `core/designsystem/components/` — `NexoTopBar`, `GradientButton`, `SelectableTile`, `SettingRow`, `ProjectCard`, `NexoBottomBar`, `NexoLogoImage`
- `feature/welcome/impl/` — `WelcomeScreen` (Screen 8)
- `feature/projects/{api,impl}/` — `ProjectsContract`, `ProjectsViewModel`, `ProjectsScreen` (Screen 1)
- `feature/photo/{api,impl}/` — `PhotoContract` (includes `sourceWidth/Height`, `targetWidth/Height`, `isSharing`), `PhotoStudioViewModel` (Room-backed config, EXIF-aware dimension tracking, debounced live C++ preview, MediaStore export, `shareEnhancedPhoto`), `PhotoStudioSheets` (pinch-to-zoom 1×–4× / double-tap reset `BeforeAfterSlider`, real resolution readout, honest HEIF→WebP note, mode-specific recommended pack hint), `PhotoStudioScreen` (Screen 2, Share + Save actions, smart missing-model banner)
- `feature/video/{api,impl}/` — `VideoContract` (metadata, preview bitmaps, export/share/extract states, honest HEVC caps), `VideoStudioViewModel` (Room-backed `VideoConfig`, import, live C++20 preview, `MediaStore` export/share, real PNG frame extraction to Photo Studio), `VideoStudioSheets` (`VideoExportOptionsSheet`, `FullscreenVideoDialog`), `VideoStudioScreen` (Screen 3, real `VideoView`, Before/After toggle, metadata chips, RIFE inline hint, Share + Save + Settings)
- `feature/processing/{api,impl}/` — `ProcessingContract`, `ProcessingViewModel` (real RAM ratio graph + cooperative native cancel), `ProcessingScreen` (Screen 4, displays live `stageDetail`)
- `feature/settings/{api,impl}/` — `SettingsContract` (includes `activeDownload`), `SettingsViewModel` (real disk scanning via `ModelFileManager` + C++20 inspector + `ModelDownloader` live downloads), `ModelsScreen` (Screen 5, Photo Studio starter guide, `Đề xuất` badges, expected filename hints, in-app `Tải về` with live bytes progress & cancel, verified GitHub/Hugging Face `ACTION_VIEW` links, real SAF `OpenDocument` import/replace, per-pack/all delete, real GPU cache cleanup), `GeneralSettingsScreen` (Screen 6)
- `feature/about/impl/` — `AboutScreen` (Screen 7)
- `navigation/` — `NexoNavHost`, `NexoRoutes`

## 3. Entry Points & Core Flows
- `MainActivity` (`enableEdgeToEdge()`, `LocaleHelper.wrapContext`, DataStore-gated `startDestination`)
- Route graph: `welcome` (first launch only) → `projects`; persistent `NexoBottomBar` across `projects | photo | video | settings/models`; `photo/{id}` / `video/{id}` (Room-backed configs, live C++20 preview, `MediaStore` Share/Save, missing-model links to `settings/models`) → `processing/{id}` (`CompositeProcessingEngine` → `NativePhotoProcessingEngine` or `NativeVideoProcessingEngine` → saves result, updates thumbnail & increments `fileCount`) → back to studio; `video/{id}` extracts real PNG frame into `photo/frame_{id}`; `settings/models` (in-app HTTPS download + SAF import/replace/delete/cache) → `settings/general` & `settings/about`

## 4. Key Contracts & Interfaces
- `ProcessingEngine.process(projectId: String): Flow<ProcessingState>` / `cancel()`
- `PhotoProcessor` (`renderPreview`, `enhancePhoto`, `cancelCurrent`)
- `NativePhotoBridge.processBitmap(...) : Result<Bitmap>` / `cancel()` / `inspectModelPack(rootDir, packId) : ModelPackDiskStats?`
- `NativeVideoBridge` (`enhanceFrame`, `interpolateFrame`, `convertRgbaToYuv420`)
- `ModelFileManager` (`scanCatalog`, `importPackFileOrZip`, `deletePack`, `deleteAllModels`, `clearGpuCache`)
- `ModelDownloader` (`downloadPack(pack: ModelPack): Flow<ModelDownloadProgress>`)
- `ProjectRepository` (`observeProjects`, `getProject`, `saveProject`, `renameProject`, `updateThumbnail`, `incrementFileCount`, `deleteProject`, `seedInitialIfNeeded`, `observePhotoConfig`, `getPhotoConfig`, `savePhotoConfig`, `observeVideoConfig`, `getVideoConfig`, `saveVideoConfig`)
- `SettingsDataStore` (persists welcome flag, theme, language, GPU backend, tile size, telemetry visibility)

## 5. Current State
- **Phase 1 (UI & App Structure) implemented:** All 8 screens, dark/light/system themes, Vietnamese & English localization, Room project persistence, DataStore settings, real RAM/temperature telemetry, custom adaptive launcher icon, bundled drawables, always-visible `NexoBottomBar` on `ProjectsScreen` and `ModelsScreen`, smooth finger-tracked overlay `NexoBottomBar` on `PhotoStudioScreen` and `VideoStudioScreen` (hides only when `scrollState.maxValue > 0`).
- **Photo Studio C++20 & Real Model File Management complete:**
  - Full native C++20 pipeline (`libnexo4k_native.so`) with wave-based multi-threading (`photo_parallel.hpp`), real pixel-stat auto-analysis (`ContentType::kAuto`), sRGB↔Linear RGB, Bilateral Denoise, separable Catmull-Rom Bicubic Upscale, Deband, local contrast Clarity, highlight Bloom, ACES Filmic Tone Mapping (Narkowicz fit), adaptive Vibrance, and AMD FidelityFX CAS 5-tap sharpen.
  - Real `ModelFileManager` + C++20 `model_registry` scanning `filesDir/models/` (zero fake installed packs or fake GB totals), SAF `OpenDocument` import/replace with Zip-Slip protection, `StatFs` free-space checks, SHA-256 `manifest.json`, real pack/all delete, and real GPU cache cleanup.
  - Polished Photo Studio: debounced live C++ preview, pinch-to-zoom/double-tap `BeforeAfterSlider`, real `src W×H → dst W×H` readouts, zero-permission `MediaStore` Save & `ACTION_SEND` Share, `project.fileCount` updates, honest HEIF→WebP notice, and missing-model inline guidance linked to `ModelsScreen`.
- **Video Studio C++20 & MediaCodec Pipeline complete:**
  - Full native C++20 video core (`video_engine.{hpp,cpp}`): parallel Deband, ACES Filmic HDR + vibrance, AMD FidelityFX CAS sharpen, bidirectional 8×8 block-matching temporal frame interpolation (30→60fps) with occlusion guard, and BT.601 studio-swing RGBA→NV12/I420 conversion.
  - Real `NativeVideoProcessingEngine` (`MediaMetadataRetriever` frame stepping → C++20 → `MediaCodec` H.265/H.264 → `MediaMuxer` + lossless original audio track passthrough) routed via `CompositeProcessingEngine`, persisting `VideoConfig` in Room v3 (`MIGRATION_2_3`).
  - Full `VideoStudioScreen`: real `VideoView` playback with live seek sync, paused C++20 frame preview with Before/After toggle, real metadata chips (`W×H`, `fps`, duration, audio), real Fullscreen dialog, honest HEVC/H.264/Main10 export sheet (`720p`/`1080p`/`Gốc`, `10–60 Mbps`, keep audio), inline `video_rife` hint pointing to `ModelsScreen`, real frame extraction into Photo Studio (`frame_<projectId>`), and zero-permission `MediaStore.Video` Save & `ACTION_SEND` Share.
- **Snapdragon 778G (SM7325) Max-Performance Optimizations complete:**
  - `CMakeLists.txt`: `-mtune=cortex-a78 -ftree-vectorize -funroll-loops -fno-math-errno` on `arm64-v8a` (safe across all ARM64 devices, scheduled for Kryo 670 A78 cores).
  - `video_engine.cpp`: Parallelized BT.601 studio-swing `convertRgbaToYuv420` with `#if __ARM_NEON` 16-pixel SIMD intrinsics (`vld4_u8`, `vuzp_u8`, `vmull_u8`, `vmlal_u8`, `vst2_u8`) and fine-grained work-stealing chunks (8 rows enhance/interpolate, 2 block rows motion estimation, 16 even rows YUV).
  - `photo_parallel.hpp` + `nexo_jni.cpp` + `DeviceTelemetryReader`: Persistent reusable thread pool (`PersistentPool`) utilizing **all online cores up to 8** (1× A78 Prime + 3× A78 Gold + 4× A55 Silver) with lock-free atomic dynamic work-stealing — no thermal throttling cap; `nativeHasNeon` reporting; `recommendedTileSize = 1024` on ≥ 7 GB RAM (`512` ≥ 5 GB, else `384`).
  - `NativeVideoProcessingEngine`: Prioritizes Qualcomm hardware encoders (`c2.qti.*`, `OMX.qcom.*`) + NV12 (`COLOR_FormatYUV420SemiPlanar`) + `KEY_PRIORITY = 0` + `KEY_OPERATING_RATE = 240` (Venus VPU clock-up hint, safely guarded with `runCatching`).
  - `GeneralSettingsScreen`: Honest real-device `SocProfile` card with detected chip, SIMD, full-core work-stealing count, preferred hardware encoder, tile sizes up to `1024px`, and 1-tap max-performance button (`NCNN + Vulkan`, `1024px` tile on 8 GB RAM).
- **App Versioning & GitHub Workflow Lifecycle Governance complete:**
  - Single source of truth for app versions: `version.json` (+ `version.schema.json`), consumed via `buildSrc/src/main/kotlin/NexoVersioning.kt` (typed, zero-dependency, configuration-cache-safe `ValidateAppVersionTask`, `GenerateChangelogTask`, `PrintVersionInfoTask`). `app/build.gradle.kts` reads `versionCode`/`versionName` from root properties and wires `preBuild → :validateAppVersion` without touching `signingConfigs` or toolchain versions.
  - Independent Workflow Lifecycle system (`.github/workflow-registry.json`, `scripts/ci/workflow_lifecycle.py`, `scripts/ci/release_tools.py`, `scripts/ci/test_system.py`, `docs/VERSIONING_AND_WORKFLOW_LIFECYCLE.md`) using isolated `wf-v*` tags (never mixed with app `v*` tags).
  - Modular GitHub Actions (`.github/actions/{android-setup,write-provenance}/action.yml` and `.github/workflows/{workflow-validation,ci,reusable-android-build,build,release-stable,release-beta,workflow-tag,workflow-rollback}.yml`) with SHA-40 pinned external actions, least-privilege permissions, separate `release-stable` / `release-beta` concurrency locks, and the user's 4 signing secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_PASSWORD`, `RELEASE_KEY_ALIAS` = `upload`).
  - Generated channel-separated changelogs: `docs/CHANGELOG.md`, `docs/CHANGELOG_STABLE.md`, `docs/CHANGELOG_BETA.md`.
- **Not yet implemented (next phases):** Bundled/linked `MNN + OpenCL` / `NCNN + Vulkan` neural inference runtime (loading imported `.mnn` / `.param+.bin` / `.onnx` weights for Real-ESRGAN, CodeFormer, DreamShaper SD 1.5 Img2Img + ControlNet, and RIFE v4.6).

## 6. Conventions & Gotchas
- `core/model` and `core/common` must stay pure Kotlin.
- Keep pixel math strictly inside `app/src/main/cpp/`; Kotlin only handles UI, lifecycle, Room/DataStore, Photo Picker, EXIF decode, and `MediaStore` I/O.
- Keep touch targets ≥ `48.dp` on all interactive controls; add `testTag` on primary controls.
- Use `coil.compose.AsyncImage` with `LocalInspectionMode` preview placeholders for bundled raster drawables.
- Gradle multi-module split (using `com.android.library` / `kotlin-jvm`) is deferred `(unconfirmed)` until AI weights integration.
