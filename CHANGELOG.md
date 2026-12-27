# Changelog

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
