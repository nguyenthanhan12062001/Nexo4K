---
name: firebase-setup-android
description: Step-by-step workflow for integrating Firebase (Auth, Firestore, App Check, and AI Logic) into a Kotlin/Jetpack Compose Android project cleanly and securely.
---

# Firebase Android Integration Workflow

## When to Use
- Adding cloud persistence, multi-device sync, user authentication, or Firebase AI Logic to an Android app.
- Setting up or auditing `firestore.rules`, `google-services.json`, and repository lifecycle bindings.

## Step-by-Step Workflow
1. **Audit Project Configuration**
   - Inspect `gradle/libs.versions.toml`, `build.gradle.kts`, `app/build.gradle.kts`, and `app/src/main/AndroidManifest.xml`.
   - Confirm `com.google.gms.google-services` plugin, Firebase BOM (`firebase-bom`), and required artifacts (`firebase-auth`, `firebase-firestore`, `firebase-appcheck-playintegrity`).
2. **Design Schema & Access Model First**
   - Define every collection/document path, field types, ownership fields (`ownerUid`), and timestamps before writing repository code.
   - Enforce least-privilege ownership: every user-private document must live under `/users/{uid}/...` or carry an immutable `ownerUid == request.auth.uid` check.
3. **Provision & Connect Configuration**
   - Place the real `google-services.json` from Firebase Console into `app/` (never commit fake placeholders or hardcode secrets).
   - Keep `google-services.json` excluded or environment-scoped according to team security policy.
4. **Configure Authentication**
   - Implement sign-in via Jetpack **Credential Manager** (`GetGoogleIdOption` / `GetSignInWithGoogleOption`) and link the ID token to `FirebaseAuth.getInstance().signInWithCredential(...)`.
   - Gate all user-scoped Firestore listeners behind an active `auth.currentUser` state.
5. **Write Zero-Trust Firestore Security Rules**
   - Default-deny everything (`match /{document=**} { allow read, write: if false; }`).
   - Validate `request.auth != null`, `request.auth.uid == userId`, required fields, data types, and string/array bounds on every `create`/`update`.
   - Never rely on client-side checks alone.
6. **Implement the Data Layer**
   - Expose Kotlin `Flow` streams via `callbackFlow` + `addSnapshotListener` and remove listeners cleanly inside `awaitClose { registration.remove() }`.
   - Map Firestore calls through `Result<T>` or typed sealed states (`Loading`, `Success`, `Error`) so UI never crashes on offline/permission errors.
7. **Enable App Check & Verify**
   - Initialize `FirebaseAppCheck` (`PlayIntegrityAppCheckProviderFactory` in release, `DebugAppCheckProviderFactory` in debug builds).
   - Test rules against the Firebase Local Emulator Suite before deploying.

## Guardrails
- Never hardcode API keys, service account JSONs, or admin credentials in Kotlin source files.
- Never deploy `allow read, write: if true;` in `firestore.rules`.
- Keep Firebase SDK calls inside `:core:data` / `:feature:*:impl`, never inside Composables.

## Verification Checklist
- [ ] `google-services.json` matches the app's `applicationId`.
- [ ] `firestore.rules` compiles and passes emulator unit tests.
- [ ] Listeners are unregistered on cancellation (`awaitClose`).
- [ ] Signed-out and offline states render cleanly in UI.
