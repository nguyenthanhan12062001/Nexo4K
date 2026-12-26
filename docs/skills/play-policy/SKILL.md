---
name: play-policy
description: Workflow for ensuring Android permissions, storage access, media pickers, foreground services, and app metadata comply with Google Play Developer Program policies.
---

# Google Play Developer Policy Workflow

## When to Use
- Adding any `<uses-permission>`, runtime permission request, file/media picker, background worker, or foreground service.
- Preparing app metadata, store listing strings, or release builds.

## Step-by-Step Workflow
1. **Minimize Permissions (Least Privilege)**
   - List every capability the feature truly needs.
   - Replace broad storage permissions (`READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`) with:
     - **Android Photo Picker** (`ActivityResultContracts.PickVisualMedia` / `PickMultipleVisualMedia`) for user-selected images/videos.
     - **Storage Access Framework (SAF)** (`OpenDocument` / `CreateDocument`) for arbitrary documents or model weights.
     - **`MediaStore` scoped inserts** (API 29+) for exporting images/videos to shared gallery without storage permissions.
2. **Audit Manifest & Runtime Flows**
   - Declare install-time normal permissions (`INTERNET`, `ACCESS_NETWORK_STATE`) only in `AndroidManifest.xml`.
   - For dangerous runtime permissions (`CAMERA`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `ACCESS_FINE_LOCATION`), implement:
     1. Pre-rationale explaining *why* the permission is needed.
     2. `ActivityResultContracts.RequestPermission()`.
     3. Graceful fallback UI when denied or permanently denied.
3. **Verify Foreground Services & Background Execution**
   - Use `WorkManager` for deferrable background tasks instead of persistent foreground services.
   - If a `Service` is strictly required for user-visible active work (e.g., long media export), declare an explicit `android:foregroundServiceType` (e.g., `dataSync` or `mediaProcessing`) and matching `FOREGROUND_SERVICE_*` permission in `AndroidManifest.xml`.
4. **Prohibit Dynamic Code Loading (DCL)**
   - Never download executable `.dex`, `.jar`, `.apk`, or `.so` binaries from the network at runtime.
   - Only download non-executable data assets (e.g., JSON configs, ML weights like `.mnn`, `.onnx`, `.safetensors`) into app-private `filesDir` with integrity/size checks.
5. **Check App Metadata & Naming**
   - Keep `app_name` concise (<= 30 characters), free of emojis, ALL-CAPS spam, or misleading claims ("Best", "#1", "Free").
   - Ensure privacy policy disclosures match actual network/analytics/SDK behavior (Data Safety alignment).

## Guardrails
- Never request `MANAGE_EXTERNAL_STORAGE`, `QUERY_ALL_PACKAGES`, or `REQUEST_INSTALL_PACKAGES` unless core app functionality genuinely requires an approved Play Console declaration.
- Always test permission-denied paths without crashing or looping permission dialogs.

## Verification Checklist
- [ ] Zero broad `READ_MEDIA_*` or `READ_EXTERNAL_STORAGE` when Photo Picker / SAF works.
- [ ] `MediaStore` exports work on Android 10–15 without `WRITE_EXTERNAL_STORAGE`.
- [ ] No runtime downloading of `.so` / `.dex` / `.jar` executables.
- [ ] `AndroidManifest.xml` permissions match actual runtime usage 1:1.
