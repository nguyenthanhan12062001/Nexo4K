---
name: app-icon-generation
description: Step-by-step workflow for designing and configuring a custom Android Adaptive Launcher Icon (API 26+) with foreground, background, monochrome layers, and legacy fallbacks.
---

# Android Adaptive App Icon Workflow

## When to Use
- Replacing the default Android launcher icon in a new or existing app.
- Updating branding colors, adaptive layers, or themed monochrome icons (Android 13+).

## Step-by-Step Workflow
1. **Plan Icon Geometry & Safe Zone**
   - Adaptive icon canvas is `108dp x 108dp`; the visible masked area is `72dp x 72dp`, and the guaranteed **safe zone** is the centered **`66dp` circle** (~61% of total width).
   - Keep the focal emblem centered inside the inner `66dp` safe zone so OEM masks (circle, squircle, rounded square, teardrop) never clip key details.
2. **Prepare Foreground, Background & Monochrome Assets**
   - **Background layer (`ic_launcher_background`)**: solid color, subtle gradient vector, or full-bleed square texture (`108dp` / `432x432px` xxxhdpi).
   - **Foreground layer (`ic_launcher_foreground`)**: transparent background with centered emblem inside the inner 61% safe zone (vector XML or `432x432px` PNG/WebP).
   - **Monochrome layer (`ic_launcher_monochrome`)** *(recommended for Android 13+ Material You themed icons)*: single-color alpha silhouette matching the foreground geometry.
3. **Wire Adaptive XML Descriptors**
   - Create `res/mipmap-anydpi-v26/ic_launcher.xml` and `res/mipmap-anydpi-v26/ic_launcher_round.xml`:
     ```xml
     <?xml version="1.0" encoding="utf-8"?>
     <adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
         <background android:drawable="@drawable/ic_launcher_background" />
         <foreground android:drawable="@drawable/ic_launcher_foreground" />
         <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
     </adaptive-icon>
     ```
4. **Provide Legacy Mipmap Fallbacks (API < 26)**
   - Generate square & round flattened PNG/WebP icons for `mipmap-mdpi` (48px), `mipmap-hdpi` (72px), `mipmap-xhdpi` (96px), `mipmap-xxhdpi` (144px), and `mipmap-xxxhdpi` (192px) if `minSdk < 26`.
5. **Update `AndroidManifest.xml`**
   - Confirm `<application>` references:
     - `android:icon="@mipmap/ic_launcher"`
     - `android:roundIcon="@mipmap/ic_launcher_round"`
   - Remove any conflicting template `ic_launcher*.xml` drawables that are no longer referenced.

## Guardrails
- Never put raster photos inside `res/drawable-v24` or mix vector/raster filename collisions across densities.
- Never place text, thin borders, or logo edges outside the 66dp safe zone.
- Avoid overly intricate micro-details that blur at `48dp` launcher size.

## Verification Checklist
- [ ] `ic_launcher.xml` and `ic_launcher_round.xml` exist in `res/mipmap-anydpi-v26/`.
- [ ] Foreground artwork fits cleanly within the centered 66% safe zone.
- [ ] `AndroidManifest.xml` points to `@mipmap/ic_launcher` and `@mipmap/ic_launcher_round`.
- [ ] App compiles cleanly and launcher preview renders without clipping.
