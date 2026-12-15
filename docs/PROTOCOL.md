# Protocols

Three wire protocols are implemented, all from public documentation. Each is isolated in
its own pure module with no Android dependencies so it can be unit‑tested on the JVM.

## 1. DUML (control channel) — `duml/Duml.kt`

The goggles expose a vendor bulk interface over USB:

- VID `0x2CA3`, PID `0x0020`, interface MI_04 (class/subclass/protocol `ff/43/01`)
- bulk OUT `0x04`, bulk IN `0x85`

Frame (little‑endian):

```
0x55 | len | (ver/flags) | crc8(header) | sender dst seq_lo seq_hi ack cmd_set cmd_id payload | crc16_lo crc16_hi
```

- `len` = whole frame length; header byte 2 is `((len>>8)&3) | 4`.
- **CRC‑8**: reflected poly `0x8C`, init `0x77`, over the 3 header bytes.
- **CRC‑16**: reflected poly `0x8408`, init `0x3692`, over header+body.

Validated against the known **enable‑ADB** packet:

```
55 0e 04 66 | 2a 1b 11 27 40 07 64 01 | 34 9d
             HOST WMS seq   ack CS CID 01
```

`sender=0x2A (HOST)`, `dst=0x1B (WMS)`, `cmd_set=0x07`, `cmd_id=0x64`, `payload=01`.
`Duml.selfCheck()` and `DumlTest` assert this byte‑for‑byte.

The **identity** request (`dst 0x3C`, `cmd_set 0x00`, `cmd_id 0xFF`) is the only packet sent
to a device not yet known to be Goggles 3; its reply contains an `E3T ZV90x` model string
(`zv900` = Goggles 2, `zv901` = Integra, `zv902` = Goggles 3).

## 2. Eyepiece (video + head pose) — `eyepiece/EyepieceProtocol.kt`

One TCP connection to `127.0.0.1:42420` on the goggles, reached over USB by an ADB
`tcp:42420` stream. 8‑byte little‑endian header + payload:

```
'E' 'P' type flags u32_len
```

| type | dir | payload |
|---|---|---|
| `0x04` STREAM | → | `u16 w, u16 h, u8 codec, u8 fps, u16 rsv` (sent first) |
| `0x01` VIDEO | → | `u64 pts_us, u8 codec, u8[3]` + Annex‑B AU; `flags` bit0 = keyframe |
| `0x02` PING | → | `u64 t_pc_us` |
| `0x03` CTRL | → | `u8 op` (1 recenter, 2 quit, 3 head‑track on/off) |
| `0x81` POSE | ← | `u64 t_dev_us, f32 yaw, f32 pitch, f32 roll, u8 active, u8 source, u16 rsv` |
| `0x88` NEEDKEY | ← | (empty) receiver lost the reference chain → send an IDR |

codec: `0` = H.264, `1` = HEVC. `EyepieceProtocolTest` round‑trips STREAM/VIDEO/POSE and
the resync path.

### Encoder requirements (from the upstream lessons)
Exactly 1080p, even frame clock, **one reference frame**, one slice/frame, Annex‑B,
keyframe every second. `ScreenEncoder` sets `KEY_I_FRAME_INTERVAL=1`, `KEY_MAX_B_FRAMES=0`,
CBR, and `KEY_LATENCY=1` where supported. MediaCodec has no portable "max 1 ref frame"
key; this is the main unknown versus the PC NVENC path and must be checked on hardware.

## 3. ADB host over USB — `adb/`

Standard ADB: 24‑byte little‑endian message header (`command, arg0, arg1, len, data_sum,
command^0xFFFFFFFF`) + payload; `CNXN`/`AUTH`/`OPEN`/`OKAY`/`WRTE`/`CLSE`.

Auth: adbd sends a 20‑byte token; the host signs it (PKCS#1 v1.5 over a SHA‑1 DigestInfo,
`RSA/ECB/NoPadding` over the fixed pad) and sends its public key in Android's mincrypt
format (`len, n0inv, n[64], rr[64], e`) so the goggles can show "Allow USB debugging?".
A stream opened to the device service `tcp:42420` **is** the port‑forward to Eyepiece.

## 4. AirPods AAP / RemoteHID — `headtrack/airpods/`

L2CAP PSM `0x1001`, receive MTU ≥ 2582. AACP frame `04 00 04 00 | 17 00 | descriptor
u32(=0x800) | len u16 | body`. Body: version, generation, 0, side; then sub‑packets whose
u32 header encodes `deviceID(0‑6)`, `length(7‑16)`, `kind(17‑19)`, `timestamp(20)`.
Kind 2 = InputReport; the motion report carries an orientation decoded to yaw/pitch/roll.
`createL2capChannel` is API 29, so this path is unavailable on the Android‑9 S8+.
