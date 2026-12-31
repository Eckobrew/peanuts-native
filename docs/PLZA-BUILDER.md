# Pokémon Legends: Z-A — Standalone APK + OBB Builder

Local `plza-builder` branch of `igawa6/peanuts-native` producing a standalone **APK + OBB** pair for **Pokémon Legends: Z-A (`0100F43008C44000`, update 2.0.2 / `v393216`)**:

- **APK:** `artifacts/pokemon-legends-za-android.apk` (~15–25 MB, package `dev.nxnative.android.plza`)
  - Lumiose Z-A holographic blueprint theme (`Themes.LUMIOSE`) applied across Home, OBB installer, Custom GPU Driver picker, Graphics Settings, Controls, Dialogs, Bottom Screen, and In-Game Quick Menu.
  - Custom adaptive and legacy Z-A launcher icons (`app/src/plza/res`).
  - No embedded Python on-device packer (`-PnxPackEngine=fake`), keeping the APK small and fast.
  - Built-in **ZIP64 OBB installer** (`ObbFormat` + `ObbInstaller`): automatically detects `Android/obb/dev.nxnative.android.plza/main.<versionCode>.dev.nxnative.android.plza.obb` (**zero `MANAGE_EXTERNAL_STORAGE` required**) or lets you pick any `.obb` from `Downloads/` via Android's file picker.
  - Verified SHA-256 extraction into `Android/data/dev.nxnative.android.plza/files/plza/`, plus a one-tap **Free OBB Storage** button afterwards. Updating the APK later preserves installed game data and saves.
- **OBB:** `artifacts/main.<versionCode>.dev.nxnative.android.plza.obb` (ZIP64 `ZIP_STORED`)
  - Contains `plza-obb.json` (first entry, format 1, per-file SHA-256 manifest), `game.nup`, `pack/**`, optional `icon.png`, and optional `firmware/fonts/**` + `firmware/miimodel/**`.

## Prerequisites (bring your own files)

All builds run on `dev-builder` (`ssh dev-builder`). Never commit game dumps, `.nup`, `.obb`, `.apk`, keys, or firmware.

- Your own dump of Pokémon Legends: Z-A (`0100F43008C44000`, base + update 2.0.2 / `v393216`, optional DLC)
- Your own `prod.keys`
- Optional: your own extracted Switch firmware `fonts/` and `miimodel/` folders (can also be imported later in Settings › Console › Firmware)

## Commands (run on `dev-builder`)

```bash
cd /mnt/build-cache/projects/peanuts-native

# 1. Check all SDK/NDK/Rust/Python/.NET/unoodle/table dependencies
bash scripts/build-plza.sh doctor

# 2. Bootstrap missing host tools / tables (idempotent)
bash scripts/build-plza.sh setup

# 3. Build & verify the standalone Z-A APK (~15–25 MB)
bash scripts/build-plza.sh apk

# 4. Pack your own dump into a verified ZIP64 OBB (and optionally push over ADB)
bash scripts/build-plza.sh obb \
  "/path/to/Pokemon Legends Z-A [0100F43008C44000].nsp" \
  "/path/to/Pokemon Legends Z-A [Update 2.0.2].nsp" \
  --keys /path/to/prod.keys \
  --push

# 5. Or install APK + push OBB (+ optional custom Turnip driver zip) later
bash scripts/build-plza.sh push --driver /path/to/Turnip-driver.zip

# 6. Verify any OBB archive standalone
bash scripts/build-plza.sh verify-obb artifacts/main.<versionCode>.dev.nxnative.android.plza.obb
```

### Using an existing Peanuts `.nup`

If you already built a `.nup` with Peanuts Native (it holds your base + update + optional DLC inside one file), you do **not** need `prod.keys` or the original `.nsp` files:

1. **Existing `.nup` only (builds matching shaders/pack for this APK and wraps the `.obb`):**
   ```bash
   bash scripts/build-plza.sh obb "/path/to/Pokemon Legends Z-A.nup" --push
   ```
   (Work files go to `../plza-work` outside the git checkout, as `scripts/pack_android.py` requires; override with `--work-dir`.)

2. **Existing `.nup` + matching `android-pack/` (instant OBB wrap):**
   If your `android-pack/` was built for this APK's shader chain (`v-cbe3ef255d8a`), skip rebuilding and wrap directly:
   ```bash
   bash scripts/build-plza.sh obb \
     --from-built-nup "/path/to/za.nup" \
     --from-built-pack "/path/to/android-pack" \
     --push
   ```
   (`--allow-any-shader-chain` overrides the shader-chain check if you intentionally want to bundle an older pack.)

3. **No OBB (external folder mode):**
   Leave your existing `.nup` + `android-pack` in `/sdcard/Peanut Roms/` (or a subfolder like `/sdcard/Peanut Roms/Pokemon Legends Z-A/` or `/sdcard/Pokemon Legends Z-A/`), grant **All files access**, and tap **Use external folder (optional)** inside the app.

### Manual Copy (without ADB)

1. Install `artifacts/pokemon-legends-za-android.apk`.
2. Copy `artifacts/main.<versionCode>.dev.nxnative.android.plza.obb` to:
   `/sdcard/Android/obb/dev.nxnative.android.plza/` (or anywhere in `Downloads/` and tap **Pick .obb File** inside the app).
3. Open **Pokémon Legends: Z-A** and tap **Install Game Data**. Once verified, tap **Free OBB Storage** if you want to remove the duplicate `.obb` installer file.

## First-Run Shader Build & Overlay Controller

- **Skippable & resumable first-run shader building:** The standalone APK bundles Z-A's compiled `assets/profiles/0100F43008C44000.pairs` (26,051 shader pairs) and `.seed` prewarm list directly (since `-PnxPackEngine=fake` omits `tools.zip`). On first launch for a given GPU driver, the Lumiose Z-A shader screen builds shader parts with **Skip** (start playing immediately and resume later) and **Pause & Close** (save progress and resume next launch). Progress checkpoints automatically every 30 seconds and on exit.
  - Note: devices with under ~10 GB RAM run the prewarm seed list automatically; set `DM_VK_PSO_PREP=2` to force full 26k shader-pair preparation.
- **Automatic Lumiose Z-A overlay touch controller:** When no external USB/Bluetooth controller is detected, the virtual Pro Controller overlay appears automatically styled with the Lumiose Z-A emerald/slate/gold palette. Connecting an external gamepad (at launch or mid-game) hides it immediately; disconnecting brings it back. (You can override Show to **Auto / On / Off** in **Controls & Touch**.)

## Custom GPU Driver & Graphics Settings

Both are accessible directly from the Lumiose Z-A Home Hub even before installing the OBB:

- **Custom GPU Driver:** Pick any Turnip/Mesa Vulkan `.zip` (with `meta.json`) from storage or download directly from the curated repositories inside the app.
- **Graphics Settings:** Resolution, aspect ratio, frame rate cap (30/40/45/60/90/120 fps), DRS, upscaler (SGSR 1 / FSR 1 / Bilinear / Nearest / Native), frame generation (ZeroFG / LSFG), CRT filter, thermal cap, and Advanced Vulkan switches.

> Note: Pokémon Legends: Z-A uses Game Freak's Trinity engine with Oodle Mermaid shader packs. `setup` automatically builds `third_party/ooz` into `.build/ooz/unoodle` so `scripts/peanuts_build.py` decodes them on PC.
