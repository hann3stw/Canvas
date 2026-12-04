# Canvas

Procreate-style drawing app for Android (optimized for Samsung Galaxy Tab S8 + S Pen).

## Install the latest build

1. On the tablet, open the repository's **Releases** page and download `Canvas-debug.apk` from the release **latest**
   (alternatively: *Actions* → latest run → artifact `Canvas-debug-…`, a ZIP containing the APK).
2. Open the APK and allow installing from this source if Android asks.
3. Every build is signed with the same debug key (`keystore/debug.keystore`), so new builds install
   over the old one without losing data.

## Build

`./gradlew assembleDebug` (JDK 17+, Android SDK 36). CI: `.github/workflows/build.yml`.

## Status

- [x] Phase 1 – canvas, low-latency drawing with pressure, navigation, undo, S Pen button gestures, settings (EN/DE)
- [x] Phase 2 – brush engine (shape + grain textures), 10 built-in brushes, brush editor with image import, favorites
- [x] Procreate brush import – `.brushset` / `.brush` via the library button or "Open with Canvas"; imported as brush sets with
      shape/grain, dynamics, pressure curves, taper, color jitter and wet mix (Procreate's bundled textures are approximated)
- [x] Realistic materials – paper choice (smooth, drawing, watercolor, canvas) with paper tooth for dry media,
      wet edges / granulation / pigment variation / transparent glazing for wet media, tilt shading, smudge tool
- [x] Pigment grain – pixel-fine graphite / charcoal grain, colored pencil; opaque gouache and oil paint with a paint
      reservoir that picks up, drags and mixes the color underneath
- [x] Phase 3 – layers: add, delete, duplicate, reorder by drag, merge down, opacity, blend modes, alpha lock,
      clipping masks, visibility, rename, thumbnails, background color; layer changes are undoable
- [x] Phase 4 – color picker (done: classic square + hue, HSB / RGB / hex values, palettes, my colors; fill: bucket with tolerance / expand / reference, color drop), selection (done: lasso, rectangle, ellipse, magic wand, paint; add / subtract, invert, feather, copy / cut to layer, fill, delete, move outline), transform (done: free with proportional scaling and rotation, distort, warp, flip, 90°, two-finger move / scale / rotate)
- [x] Phase 5 – reference images: floating window with tabs (gallery, camera, live view of the drawing), zoom / move with fingers, pick colors with the pen, grayscale, mirror; template placed on the canvas (opacity, move / scale / rotate); import as layer
- [x] Phase 6 – gallery (folders / stacks by drag and drop, sorting, multi-select, rename, duplicate, delete), new canvas (screen size, presets, custom size, white / transparent / color / picture background), autosave, export to PNG, JPG, PSD (layers), PDF and .canvas (save to device or share), .canvas import
- [x] Phase 7 – timelapse (recorded per drawing after every stroke, undo or layer change at up to 1080p; in-app player with seek; MP4 with full length or max. 60 / 30 / 15 s and optional 3 s final picture, saved to Movies/Canvas or shared; recording switch per drawing)
