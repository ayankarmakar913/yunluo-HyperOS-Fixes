# Changelog

## v1.5.0

- Integrated **HD A2DP Sink Codec Add-on** (`LHDC V5 1000 kbps`, `LDAC 990 kbps`, `aptX HD 576 kbps`, `aptX Classic 384 kbps` software Sink decoding) into the unified LSPosed APK (`io.github.yunluo.hyperosfixes` `1.5.0`, `versionCode=150`):
  - Bundled bionic-only `lib/arm64-v8a/libaptx_sink.so` (`liblog.so`, `libdl.so`, `libm.so`, `libc.so`, `BIND_NOW`, Build ID guarded for `7cf4aa83cc2d47958325c59d449dd360`) with `android:extractNativeLibs="true"`.
  - Preserved third-party decoder sources and licenses (`LHDC-V5-Decoder` Apache-2.0, `libldacdec` `LICENSE`, `libopenaptx` GPLv3 `COPYING`) under `components/unified-lsposed/hd_codecs/`.
  - Extended **SBC Sink `max_bitpool` from `53` (`0x35`) to `76` (`0x4c`)** for SBC-XQ compatibility (Dual Channel 44.1/48 kHz <= 871/948 kbps, Joint Stereo up to 452/492 kbps; leaves Source untouched at `53`).
  - Priority order: `LHDC V5 (8003) > LDAC (5001) > aptX HD (4001) > Opus (3501) > aptX Classic (3001) > AAC (2001) > SBC (1001)`.
  - Automatically removes superseded standalone `io.github.yunluo.aptxsinkexp` via `a2dp-core ensure-hook-apk` and `uninstall.sh`.
- Includes `v1.4.1` **Dual-mode Java XOR gate** (`DualXorGateHook`) and `bluetooth.profile.bap.unicast.client.enabled=false` fix in `a2dp-core.c`.
- Includes `v1.4.0` **multi-source A2DP Sink focus switching** (`A2dpSinkMultiSourceHook`, up to 5 connected sources).

## v1.3.0

- Upgraded A2DP Sink/Source/Dual backend to **native-hybrid `a2dp-core` (ARM64 C binary)** for 2.92–3.52s mode switching:
  - Replaced `module/a2dp_common.sh` (1,450 lines of shell) with `components/a2dp-sink/native/a2dp-core.c` and bundled `bin/a2dp-core`.
  - Updated `A2dpHelperMain.java` / `A2dpSinkHelper.dex` with wake FIFO (`/data/local/tmp/a2dp_sink_yunluo.wake`) integration.
  - Updated `build.sh`, `a2dp_action.sh`, `action.sh`, `customize.sh`, `post-fs-data.sh`, `service.sh`, and `uninstall.sh` for native-hybrid orchestration.

## v1.2.0

- **Single Magisk/KSU/APatch module + single unified LSPosed APK (`io.github.yunluo.hyperosfixes` v1.2.0, `versionCode=120`):**
  - Combined **Bluetooth Big Tile** (`com.android.systemui`), **Yunluo Snapshot Blur v3.1.0** (`com.android.systemui`, `mode=auto_adv_textures`), and **A2DP Settings Hook v1.0.2** (`com.android.settings`) into one bundled APK (`apk/YunluoHyperOSFixes.apk`).
  - Automatically enables and sets scope (`com.android.systemui/0`, `com.android.settings/0`) via `/data/adb/lspd/cli` when present, and removes superseded standalone APKs (`io.github.yunluo.btbigtile`, `io.github.yunluo.snapshotblur`, `com.ayankarmakar913.a2dpsettingshook`) after verifying the unified APK is installed.
- Merged **A2DP Sink/Source/Dual Switcher** (`a2dp_sink_yunluo` HyperOS 4 v2.3.0):
  - Isolated helpers in `a2dp_common.sh` and CLI handler in `a2dp_action.sh` with `/data/adb/a2dp-sink-yunluo` wrapper pointing to `yunluo_hyperos_fixes/a2dp_action.sh`.
  - Preserves fresh-install default `Output` (`source`, Always discoverable OFF) and keeps existing `/data/adb/a2dp_sink_yunluo.*` markers on upgrades.
  - Runs `libbluetooth_jni.so` bind-mount patching and `A2dpHelperMain` daemon in an isolated background subshell in `service.sh` so nothing blocks or fights with other fixes.
  - Full cleanup in `uninstall.sh` (daemon, `A2dpSinkFocus` overlay, JNI unmounts/files, props, `Settings.Global` IPC keys, and wrapper).
- Merged **Yunluo Snapshot Blur v3.1.0** migration & cleanup:
  - Removes stale v2.x `debug.sysui.screenshot_blur*` / `debug.yunluo.snapshot_blur*` props, `Settings.Secure` `yunluo_qs_live_blur`, `/data/adb/yunluo-snapshot-blur`, and `/data/adb/yunluo_snapshot_blur/`.
  - Auto-switches between static snapshot blur (Advanced textures OFF) and untouched live blur (Advanced textures ON) with zero SystemUI restart.
- Updated `action.sh` to show combined status for all components and delegate A2DP control subcommands (`on|off|sink|source|concurrent|set-mode|searchable|autopair|restart|diag|toggle`) to `a2dp_action.sh`.

## v1.1.0

- Merged **HyperOS to AOSP Package Installer** (`hyperos-aosp-packageinstaller` v1.0.0):
  - Systemlessly hides `com.miui.packageinstaller` via `.replace` under `/system/product/priv-app/MIUIPackageInstallerVariants` (with dynamic detection + stock installer safety guard in `customize.sh`).
  - `service.sh` enables `com.android.packageinstaller` across users, clears old MIUI preferred-activity records, and removes leftover `/data/app` updates of `com.miui.packageinstaller`.
  - Added AOSP Package Installer status check to `action.sh`.

## v1.0.0

- Initial unified release merging:
  - **11-bit Backlight Fix** (`yunluo-hyperos4-brightness-fix` v1.0.4)
  - **Google Circle to Search** (`yunluo-hyperos4-cts` v1.0.3)
  - **Google Quick Share** (removes `cn.google.services` feature via `/product/etc/permissions/cn.google.services.xml` and enables GMS Nearby Sharing components in `service.sh` without spoofing HyperOS region props)
  - **Vector XResources Fix** (`vector-xresources-fix` v1.0.0)
  - **Bluetooth Big Tile LSPosed APK** (`yunluo-hyperos4-bt-bigtile` v1.0.1, bundled & auto-installed)
- Added automated GitHub Actions build & release workflow (`build-release.yml`) and `update.json` sync workflow (`update-json.yml`).
