# Yunluo HyperOS 4 Fixes

All-in-one Magisk / KernelSU / APatch module for **Redmi Pad (`yunluo`) running HyperOS 4 CN ROM**.

> Kept separate: `yunluo-hyperos4-snapshot-blur` and `a2dp-sink-yunluo`.

## What's Included

1. **11-bit Backlight Fix** (`CcmMiuiFrameworkResOverlay`, `YunluoDisplayConfigOverlay`, `display_id_4627039422300187648.xml`)
   - Fixes 8-bit/11-bit sawtooth backlight oscillation and 4095/2047 wraparound.
2. **Google Circle to Search** (`ContextualSearchFrameworkOverlay`, `ContextualSearchMiuiShortcutOverlay`, `com.google.android.feature.CONTEXTUAL_SEARCH.xml`, `miui_shortcut_config.json`)
   - Enables system-level Circle to Search, gesture pill long-press, and 3-button Home key shortcut.
   - `service.sh` initializes CTS settings once and exempts Google App from HyperOS Greezer/PowerKeeper/AutoStart (10008).
3. **Google Quick Share (CN ROM fix, no global spoofing)**
   - Overrides `/product/etc/permissions/cn.google.services.xml` to remove only `cn.google.services` (keeping `com.google.android.feature.services_updater` and HyperOS `ro.miui.region=CN` untouched).
   - `service.sh` enables the GMS Nearby Sharing / Quick Share components (including `SharingTileService`).
4. **Vector XResources Fix**
   - Non-destructive `post-fs-data.sh` bind-mount patcher preserving `Resources.mCallbacks` in Vector's `framework/vector.dex`.
5. **Bluetooth Big Tile (bundled LSPosed APK)**
   - Bundles `YunluoBtBigTile.apk` (`io.github.yunluo.btbigtile`) and auto-installs it via `pm install -r -d`.
   - Enable it in **LSPosed Manager** with scope **`com.android.systemui`**.
6. **HyperOS to AOSP Package Installer** (`hyperos-aosp-packageinstaller` v1.0.0)
   - Systemlessly hides `com.miui.packageinstaller` (`/product/priv-app/MIUIPackageInstallerVariants` and any other `MIUIPackageInstaller*` directories) so HyperOS automatically uses the ROM's built-in Android Package Installer (`com.android.packageinstaller`).
   - Safety guard verifies a stock Android/Google PackageInstaller APK exists before hiding MIUI's installer, and `service.sh` ensures `com.android.packageinstaller` is enabled across users and removes any leftover `/data/app` MIUI installer update.

## Hybrid Mount VFS

`customize.sh` automatically configures `yunluo_hyperos_fixes` to **VFS mode** when Hybrid Mount is present and supported, preventing Play Store / GMS / WebView crashes with YukiZygisk.

## Building & GitHub Actions

- **Local (on-device Termux):**
  ```bash
  bash build.sh
  ```
- **GitHub Actions (automated, no AI tokens needed):**
  - Push a `v*` tag (e.g. `git tag v1.0.0 && git push origin v1.0.0`) or run **Build and Release** manually from the Actions tab.
  - Vector XResources Fix DEX payloads are always compiled from source in CI.
  - For full CI compilation of the 4 RRO APKs and `YunluoBtBigTile.apk`, optionally add repository secrets `FRAMEWORK_RES_URL` and `FRAMEWORK_EXT_RES_URL` pointing to your device's `framework-res.apk` and `framework-ext-res.apk`. Otherwise, CI automatically uses the APKs in `prebuilt/`.
