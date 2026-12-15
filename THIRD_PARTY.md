# Third‑party work this project builds on

This app is an **independent Kotlin implementation** of publicly documented wire formats.
No source code from the projects below is copied into this repository. They are credited
here because the protocol knowledge, and in one case the on‑goggles receiver you install
separately, come from their public research.

| Project | Author(s) | License | What this project uses |
|---|---|---|---|
| [shramko-goggles-link](https://github.com/AndriiShramko/shramko-goggles-link) | Andrii Shramko & contributors | AGPL‑3.0 | The architecture: DUML ADB‑enable, the Eyepiece transport on `tcp:42420`, the 1080p/low‑latency encoder requirements, head‑pose return. |
| [toolya](https://github.com/grom-labs/toolya) (grom‑labs) | grom‑labs | AGPL‑3.0 | DUML framing and the CRC‑8 / CRC‑16 polynomials and init values. |
| natartos / **Eyepiece** receiver | natartos / Shramko contributors | AGPL‑3.0 | The receiver app that runs **on the goggles**. This repo does **not** bundle it; you obtain and install it yourself. |
| [third-eye](https://github.com/wllm-rbnt/third-eye) | William Robinet | MIT | USB role facts (goggles‑as‑host AOA path) that informed the OTG notes. |
| [LibrePods](https://github.com/kavishdevar/librepods) | Kavish Devar & contributors | — | AAP / L2CAP PSM 0x1001 basics for AirPods. |
| [MousePods](https://github.com/starman-tech/Mousepods) | starman‑tech | Apache‑2.0 / CC‑BY‑4.0 (docs) | RemoteHID over AACP wire format (opcode 0x17, descriptor 0x800, sub‑packet header). |

The DUML CRC implementation in [`Duml.kt`](app/src/main/java/com/kurrokin/djiandroid/duml/Duml.kt)
is validated at build time against the known reference enable packet
`55 0e 04 66 2a 1b 11 27 40 07 64 01 34 9d`, so its correctness does not depend on any
copied table.

This project is licensed **AGPL‑3.0‑or‑later** to stay compatible with the AGPL receiver
it interoperates with.
