---
name: android-typography
description: Workflow for bundling local TTF/OTF fonts in res/font/, building a Material 3 Typography scale in Jetpack Compose, and preserving system font-scaling accessibility.
---

# Android Typography & Bundled Fonts Workflow

## When to Use
- Applying custom display/headline/body typefaces in Jetpack Compose.
- Auditing font weights, line heights, tabular numerals, or accessibility font scaling.

## Step-by-Step Workflow
1. **Bundle Font Files Locally (`res/font/`)**
   - Prefer locally bundled `.ttf` or `.otf` font files in `app/src/main/res/font/` over runtime Downloadable Fonts so typography works 100% offline with zero first-frame layout shift.
   - Name files strictly in lowercase `snake_case` (`plus_jakarta_sans_regular.ttf`, `plus_jakarta_sans_bold.ttf`).
2. **Define `FontFamily` Mappings**
   - In `core/designsystem/theme/Type.kt`, map each bundled file to its exact `FontWeight` and `FontStyle`:
     ```kotlin
     val BrandSans = FontFamily(
         Font(R.font.plus_jakarta_sans_regular, FontWeight.Normal),
         Font(R.font.plus_jakarta_sans_medium, FontWeight.Medium),
         Font(R.font.plus_jakarta_sans_semibold, FontWeight.SemiBold),
         Font(R.font.plus_jakarta_sans_bold, FontWeight.Bold),
     )
     ```
   - Never rely on synthetic bolding if a real weight `.ttf` exists; include every weight used in your design.
3. **Construct the Material 3 `Typography` Scale**
   - Configure `displayLarge`, `headlineMedium`, `titleLarge`, `titleMedium`, `bodyLarge`, `bodyMedium`, and `labelLarge/Small` with balanced `fontSize`, `lineHeight` (~1.3x–1.45x body, ~1.15x–1.25x display), and `letterSpacing`.
   - Pass the `Typography` instance into `MaterialTheme(colorScheme = ..., typography = NexoTypography, shapes = ...)`.
4. **Handle Special Text Cases**
   - Use `fontFeatureSettings = "tnum"` (tabular figures) for live timers, percentages, RAM/FPS telemetry, and dimensions so numbers do not jitter during updates.
   - Apply `maxLines` + `TextOverflow.Ellipsis` on constrained cards/chips while keeping multi-line wrapping enabled for body descriptions.

## Guardrails
- Always specify font sizes and line heights in `sp` (never `dp`), respecting the user's system font scale settings.
- Avoid mixing more than 2 font families across the app (1 primary UI sans + optional 1 expressive display/script accent).
- Never hardcode `fontFamily` inline across screens when `MaterialTheme.typography.*` styles can express the hierarchy.

## Verification Checklist
- [ ] All `.ttf` files reside in `res/font/` with lowercase `snake_case` names.
- [ ] Every `FontWeight` referenced in UI is backed by a real font file or clean fallback.
- [ ] All `Text` components consume `MaterialTheme.typography.*` styles.
- [ ] UI remains readable and unclipped at 1.3x–1.5x system font scale.
