# Status — what is proven vs. experimental

Facts only. Updated 2026‑12‑16.

## Proven (unit‑tested on the JVM, no hardware needed)
- **DUML framing + CRC‑8/CRC‑16** reproduce the reference enable packet
  `55 0e 04 66 2a 1b 11 27 40 07 64 01 34 9d` exactly (`DumlTest`, `Duml.selfCheck`).
- **DUML identity packet** and multi‑frame parsing (`DumlTest`).
- **Eyepiece** STREAM/VIDEO headers, keyframe flag, POSE round‑trip and reader resync
  (`EyepieceProtocolTest`).

## Implemented, not yet verified on real goggles
- USB‑host (OTG) discovery of the goggles (VID `0x2CA3`/PID `0x0020`) and DUML send/receive.
- Embedded **ADB host** over USB: CNXN/AUTH (RSA token sign + mincrypt public key)/OPEN/
  WRTE/OKAY/CLSE, and a `tcp:42420` stream as the port‑forward.
- **ScreenEncoder**: MediaProjection → MediaCodec H.264/HEVC, 1080p, 60/100 fps clamp,
  keyframe/s, low‑latency, Annex‑B with cached SPS/PPS.
- **EyepieceSender**: STREAM then VIDEO, POSE return, NEEDKEY → forced IDR, ping/recenter/quit.
- **360 / sim renderer**: GLES equirectangular sphere steered by head pose into the encoder
  surface; MediaPlayer source.
- **Head sources**: goggles POSE, phone IMU (TYPE_GAME_ROTATION_VECTOR), opentrack UDP out.
- **Audio routing**: headphones vs phone speaker (speaker‑force best‑effort < API 31).

## Experimental / known‑limited
- **100 fps on the S8+**: the Snapdragon/Exynos 8895 H.264 encoder is very unlikely to hold
  1080p100. The app clamps to the encoder's advertised max and reports it; 1080p60 is the
  realistic target.
- **HDR**: switches to HEVC Main10/HLG. The verified Eyepiece receiver is H.264/SDR and may
  reject HEVC. Needs a receiver that accepts HEVC.
- **AirPods head tracking**: `createL2capChannel` is API 29 → unavailable on Android 9. Even
  on API 29+ the L2CAP 0x1001 FCR bug often needs root. Motion report layout is a best‑effort
  decode. Falls back to the phone IMU.
- **DJI controller from the goggles**: candidate DUML command only; unconfirmed. See
  [CONTROLLER.md](CONTROLLER.md).
- **The whole phone→goggles video path**: depends on the Eyepiece receiver being installed
  (see [GOGGLES_SETUP.md](GOGGLES_SETUP.md)) and on the OTG role split behaving as it does
  on a PC. Not yet confirmed from a phone.

## Open questions to resolve on hardware
1. Does the S8+ become USB host and the goggles present the DUML + ADB interfaces (as to a PC)?
2. What fps does the S8+ encoder actually sustain at 1080p H.264?
3. The correct DUML command/layout for live RC stick data on Goggles 3.
4. Whether any Eyepiece build accepts HEVC for the HDR path.
