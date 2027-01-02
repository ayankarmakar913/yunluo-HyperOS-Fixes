# HD A2DP Sink Codec Add-on (`io.github.yunluo.aptxsinkexp`)

Bundled LSPosed module (`AptxSinkExp.apk`, native hook library `libaptx_sink.so`) adding software A2DP Sink decoding for **LHDC V5**, **LDAC**, **aptX HD**, and **aptX Classic** on **Redmi Pad (`yunluo`, HyperOS 4 / Android 17)**.

> **Target build:** HyperOS 4 `/apex/com.android.bt/lib64/libbluetooth_jni.so` Build ID `7cf4aa83cc2d47958325c59d449dd360`.

## Codec Priority Order

| Priority | Codec | Verified Rate (5 GHz Wi-Fi) | Decoder Source |
|---:|---|---|---|
| `8003` | **LHDC V5** | `1001 kbps` (`48/96/192 kHz / 24-bit`, lossless s32 PCM) | [`WillyBilly06/LHDC-V5-Decoder`](https://github.com/WillyBilly06/LHDC-V5-Decoder) (Apache-2.0) |
| `5001` | **LDAC** | `990 kbps` (`48/96 kHz / 32-bit` HQ, stock latency) | `libldacdec` (included with `LICENSE`) |
| `4001` | **aptX HD** | `576 kbps` (`48 kHz / 24-bit`) | `libopenaptx` (GPLv3, `COPYING` included) |
| `3501` | **Opus** | `511.1 kbps` (`48 kHz / 16-bit`, `10 ms` with `a2dp-opus-9rt v1.0.3+`) | Stock Android `libopus` |
| `3001` | **aptX Classic** | `384 kbps` (`48 kHz / 16-bit`) | `libopenaptx` (GPLv3, `COPYING` included) |
| `2001` | **AAC** | stock | Stock Android |
| `1001` | **SBC** | stock | Stock Android |

## Activation

1. Flash `A2DP-Sink-RedmiPad-yunluo-HyperOS4-v2.3.0.zip` and reboot (`service.sh` auto-installs `io.github.yunluo.aptxsinkexp`).
2. Open **LSPosed / Vector Manager -> Modules -> AptxSinkExp**, toggle **ON**, and select **`com.android.bluetooth`** (`Bluetooth`).
3. Toggle Bluetooth off/on (or reboot).

## Directory Layout

- `jni/aptx_sink_hook.cpp` — Inline ARM64 hook installing all codec caps, `AVDT_DiscoverRsp` LHDC filter bypasses, priority order, and decoder interfaces (`13/13` `AvdtScb` fit).
- `apk/` — LSPosed Java entry (`AptxSinkExpHook.java`), `AndroidManifest.xml`, and `assets/xposed_init`.
- `lhdc_v5_dec/` — `WillyBilly06/LHDC-V5-Decoder` decoder source.
- `libldacdec/` — `libldacdec` decoder source + `LICENSE`.
- `libopenaptx/` — `libopenaptx` decoder source + `COPYING`.
