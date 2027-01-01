# Yunluo HyperOS 4 Fixes

All-in-one **single Magisk / KernelSU / APatch module** with a **single bundled LSPosed/Vector APK** (`io.github.yunluo.hyperosfixes`) for **Redmi Pad (`yunluo`) running HyperOS 4 CN ROM (Android 17)**.

Download and flash just **one zip** to get everything below.

## What's Included

1. **11-bit Backlight Fix** (`CcmMiuiFrameworkResOverlay`, `YunluoDisplayConfigOverlay`, `display_id_4627039422300187648.xml`)
   - Fixes 8-bit/11-bit sawtooth backlight oscillation and 4095/2047 wraparound.
2. **Google Circle to Search** (`ContextualSearchFrameworkOverlay`, `ContextualSearchMiuiShortcutOverlay`, `com.google.android.feature.CONTEXTUAL_SEARCH.xml`, `miui_shortcut_config.json`)
   - Enables system-level Circle to Search, gesture pill long-press, and 3-button Home key shortcut.
   - `service.sh` initializes CTS settings once and exempts Google App from HyperOS Greezer/PowerKeeper/AutoStart (`10008`).
3. **Google Quick Share (CN ROM fix, no global spoofing)**
   - Overrides `/product/etc/permissions/cn.google.services.xml` to remove only `cn.google.services` (keeping `com.google.android.feature.services_updater` and HyperOS `ro.miui.region=CN` untouched).
   - `service.sh` enables the GMS Nearby Sharing / Quick Share components (including `SharingTileService`).
4. **HyperOS to AOSP Package Installer**
   - Systemlessly hides `com.miui.packageinstaller` (`/product/priv-app/MIUIPackageInstallerVariants` and any other `MIUIPackageInstaller*` directories) so HyperOS uses the built-in Android Package Installer (`com.android.packageinstaller`).
5. **Vector XResources Fix**
   - Non-destructive `post-fs-data.sh` bind-mount patcher preserving `Resources.mCallbacks` in Vector's `framework/vector.dex`.
6. **A2DP Sink / Source / Dual Mode Switcher** (`a2dp_common.sh`, `a2dp_action.sh`, `bin/A2dpSinkHelper.dex`)
   - Fresh install defaults to **Output** (`source`, Always discoverable OFF). Upgrades preserve existing `/data/adb/a2dp_sink_yunluo.*` markers.
   - Controls available in **Settings → Bluetooth → Additional settings** (`A2DP` category: `Bluetooth modes` dropdown + `Always discoverable` toggle), or via CLI: `/data/adb/a2dp-sink-yunluo [toggle|on|off|concurrent|set-mode|searchable|restart|status|diag]`.
7. **Single Unified LSPosed / Vector APK** (`apk/YunluoHyperOSFixes.apk`, package `io.github.yunluo.hyperosfixes` v1.2.0)
   - Scope: **`com.android.systemui`**, **`com.android.settings`** (auto-configured via `/data/adb/lspd/cli` when available).
   - Combines with zero hook overlap:
     - **Bluetooth Big Tile** (`com.android.systemui`)
     - **Snapshot Blur v3.1.0** (`com.android.systemui`, pure backend auto-switching tied to Display → Advanced textures with zero SystemUI restart)
     - **A2DP Settings Hook v1.0.2** (`com.android.settings`)
   - Automatically removes superseded standalone APKs (`io.github.yunluo.btbigtile`, `io.github.yunluo.snapshotblur`, `com.ayankarmakar913.a2dpsettingshook`) after verifying the unified APK is installed.

## Building & GitHub Actions

- **Local (on-device Termux):**
  ```bash
  bash build.sh
  ```
- **GitHub Actions:**
  - Push a `v*` tag or run **Build and Release** manually from the Actions tab.
  - Falls back to `prebuilt/` APKs & DEX when HyperOS framework APKs aren't provided via secrets.
