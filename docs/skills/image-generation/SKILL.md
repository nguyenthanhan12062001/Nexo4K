---
name: image-generation
description: Workflow for planning, sizing, optimizing, and integrating static bundled visual assets (hero banners, backdrops, illustrations) in Jetpack Compose Android apps.
---

# Static Visual Asset Integration Workflow

## When to Use
- Adding bundled visual polish (welcome backdrops, onboarding illustrations, brand emblems) under `res/drawable/`.
- Deciding when to use custom Compose `Canvas` / vector icons vs bundled raster images.

## Step-by-Step Workflow
1. **Choose the Right Asset Format**
   - **Icons & simple geometric emblems:** Use Material Symbols (`Icons.Rounded.*`) or Android Vector Drawables (`res/drawable/ic_*.xml`).
   - **Empty states & subtle UI backdrops:** Prefer lightweight Jetpack Compose `Canvas` radial/gradient art + Material icons over heavy sample photos (keeps APK lean and avoids fake content).
   - **Rich artwork / hero illustrations:** Use bundled raster assets (`WebP` preferred, or `JPG`/`PNG`) in `res/drawable-nodpi/` to prevent unintended density upscaling.
2. **Enforce Naming & Sizing Standards**
   - Use lowercase `snake_case` filenames without spaces (`img_welcome_bg.webp`, `ic_brand_mark.xml`).
   - Cap resolution to actual mobile display needs (e.g., max `1080px`–`1440px` longest edge for hero banners) and compress lossy WebP (`q=80–88`) to keep APK size minimal.
3. **Render Safely in Jetpack Compose**
   - Load large bitmaps asynchronously with `Coil` (`AsyncImage`) or `painterResource` for compact drawables, always applying explicit `ContentScale` (`Crop` for backgrounds, `Fit` for illustrations).
   - Apply dark/light scrim overlays when rendering text over hero artwork so WCAG contrast (>= 4.5:1) holds in both themes.
   - Provide meaningful `contentDescription` for informative artwork, or `null` for purely decorative backdrops.

## Guardrails
- Do not bundle stock/sample user-content photos (fake portraits, fake gallery items) when the screen represents user data—design purposeful M3 Empty States instead.
- Never place huge uncompressed 4K PNGs directly in `res/drawable/` (causes OOM on older devices and inflates APK size).

## Verification Checklist
- [ ] Filenames follow `snake_case` (`img_*` / `ic_*`) with no duplicates across formats.
- [ ] Raster assets are sized appropriately and stored in `drawable-nodpi/` (or WebP-compressed).
- [ ] Text layered over images passes contrast checks in both Light and Dark themes.
- [ ] Decorative images use `contentDescription = null`.
