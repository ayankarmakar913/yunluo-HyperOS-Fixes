# Yunluo Bluetooth Big Tile (LSPosed Module)

Standalone LSPosed module (`io.github.yunluo.btbigtile`) for HyperOS 4 (`yunluo`, Android 17) that:

1. Replaces the **Mobile Data** (`cell`) big tile in Control Center with the **Bluetooth** (`bt`) big tile (`QSController.supportMobileTilesStyle()` -> `false`, plus `getCardStyleTileSpecs()` and `getCompactCardStyleTileSpecs()`).
2. Excludes **Bluetooth** (`bt`), **Flashlight** (`flashlight`), and **Airplane mode** (`airplane`) from normal small QS tiles (`QSController` exclude lists + `QSListController.distributeTiles`).
3. Excludes **Bluetooth**, **Flashlight**, and **Airplane mode** from the **Add / Edit tiles** menu (`TileQueryHelper.createStockTileInfo` + `QSListController.distributeTileInfo`).

Works alongside `io.github.yunluo.snapshotblur` with zero hook overlap.

## Build & Install

```sh
sh build_apk.sh
su -c 'pm install -r -d dist/YunluoBtBigTile-v1.0.1.apk'
```

Enable **Yunluo Bluetooth Big Tile** in **LSPosed Manager** with scope **`com.android.systemui`**, then restart `com.android.systemui` (or reboot).
