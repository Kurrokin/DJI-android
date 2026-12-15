# DJI‑android

**Mirror an Android phone's screen into DJI Goggles 3 over a USB‑C cable — no PC — with
head tracking, audio routing and a 360°/simulator mode.**

Target device: **Samsung Galaxy S8+ on Android 9** (minSdk 28). Builds a standard debug
APK in CI.

> ⚠️ **Read this first — honest status.** This app is the **sender** side only. Stock
> DJI Goggles 3 **cannot display arbitrary external video**: the only known way to put a
> picture on the lenses is a small receiver app (**Eyepiece**) running on the goggles
> after a **temporary root**. You install that **once** (see
> [docs/GOGGLES_SETUP.md](docs/GOGGLES_SETUP.md)); after that the phone alone does
> everything — no PC at flight time. Nothing in this repo writes to your goggles.
>
> The core protocol layers here are byte‑for‑byte validated against the public captures,
> but **the end‑to‑end link has not been verified on real hardware from a phone.** Treat
> it as a working, well‑structured starting point, not a finished product. See
> [docs/STATUS.md](docs/STATUS.md) for exactly what is proven vs. experimental.

## Why it works this way

This project stands on the public reverse‑engineering by the
[Shramko Goggles Link](https://github.com/AndriiShramko/shramko-goggles-link) project and
others (see [THIRD_PARTY.md](THIRD_PARTY.md)). The mechanism they found:

1. A short **DUML** command over USB flips the goggles into **ADB mode** (temporary root).
2. A receiver app (**Eyepiece**, from the natartos project) on the goggles draws incoming
   **H.264** onto an overlay.
3. The sender pushes **exactly 1080p** video to TCP `42420` (forwarded over USB by ADB)
   and reads **head pose** (~100 Hz) back on the same socket.

The Shramko tool is the sender on a **PC**. This app is the sender on the **phone**: it
does the DUML enable itself, runs an embedded **ADB host over USB‑OTG**, opens the
`tcp:42420` stream, and streams — so once Eyepiece is installed, the phone needs no PC.

## Features (and honest state)

| Feature | What the app does | State |
|---|---|---|
| **1080p output** | Fixed 1920×1080 (the panel has no scaler) | ✅ implemented |
| **100 fps** (default) | Encoder target 100 fps, low‑latency config | ⚠️ see *hardware ceiling* |
| **60 fps option** | Toggle in the UI | ✅ implemented |
| **HDR toggle** | Switches to HEVC Main10 / HLG | ⚠️ experimental — the H.264 receiver may reject HEVC |
| **Head tracking from the goggles** | Reads EP_POSE and steers 360/sim + opentrack | ✅ parser validated; needs Eyepiece to send pose |
| **AirPods head tracking** | AAP / RemoteHID over L2CAP 0x1001 | ⚠️ needs Android 10+ (not the S8+); experimental |
| **Audio output choice** | Headphones ↔ phone speaker | ✅ implemented (speaker‑force is best‑effort < API 31) |
| **DJI controller for the sim** | Reads sticks from the goggles' DUML stream | ⚠️ experimental (cmd_set unconfirmed); phone gamepad works |
| **No PC** | DUML enable + embedded ADB host on the phone | ✅ implemented, ⚠️ untested on hardware |

### Hardware ceiling on the Galaxy S8+ / Android 9
- The S8+ H.264 encoder almost certainly **cannot sustain 1080p @ 100 fps**. The app asks
  the encoder what it supports and **clamps**, telling you the real rate. 1080p60 is the
  realistic target on this SoC.
- **AirPods head tracking needs Android 10+** (`BluetoothDevice.createL2capChannel` is
  API 29). On Android 9 it is unavailable and the app falls back to the phone's motion
  sensor, which it states in the UI.

## Build

No local Android SDK is needed — GitHub Actions builds the APK:

- Push to `main` (or run the **Android CI** workflow) → download the **`dji-android-debug-apk`**
  artifact.

Locally (with Android Studio or the SDK installed):

```powershell
gradle assembleDebug
```

The APK lands at `app/build/outputs/apk/debug/app-debug.apk`.

## Install & use

1. Install the APK on the S8+ (`adb install` or copy it over).
2. Install the **Eyepiece receiver on the goggles once** — [docs/GOGGLES_SETUP.md](docs/GOGGLES_SETUP.md).
3. Connect the goggles to the phone's USB‑C port (OTG; the phone must be the USB host).
4. Open the app → **Detect goggles** → grant USB permission.
5. Pick your options (mode, fps, HDR, head source, audio, link), then **Start**.

## License

**AGPL‑3.0‑or‑later** — chosen to be compatible with the Eyepiece receiver it
interoperates with. See [LICENSE](LICENSE), [NOTICE](NOTICE) and
[THIRD_PARTY.md](THIRD_PARTY.md).

Not affiliated with or endorsed by DJI. Rooting the goggles is at your own risk and may
affect your warranty. Do not fly a real aircraft using this tool.
