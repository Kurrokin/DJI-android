# Reading the DJI controller for a phone simulator

Goal: fly a simulator **running on the phone** with the **DJI controller** that is paired
to the goggles (so the remote is used with the on‑phone sim).

## Two paths

### A. Through the goggles' DUML stream — experimental
The DJI RC / FPV Remote connects to the goggles, not the phone. Its live stick telemetry
therefore has to be read out of the goggles' DUML stream. **The cmd_set/cmd_id that carries
live stick data on the Goggles 3 is not publicly documented.**

`controller/GogglesControllerReader` watches the vendor DUML IN endpoint and, for a
*candidate* command (default `cmd_set 0x04 / cmd_id 0x02`), decodes four 16‑bit
little‑endian channels centred near 1024 (the DJI stick range). **This is unverified** —
the candidate command and the channel layout must be confirmed with a USB capture on real
hardware, then set in that class. Until then this path may produce nothing or wrong axes.

How to confirm: capture the goggles' DUML IN traffic while moving the sticks, find the
frame whose payload tracks the sticks, and set `candidateCmdSet` / `candidateCmdId` and the
channel offsets accordingly.

### B. A gamepad on the phone — works today
`controller/GamepadMapper` maps any standard gamepad (USB or Bluetooth) connected to the
phone to stick axes via Android input events. Most phone simulators read a gamepad directly
from the OS, so this is the reliable route. The head pose is also streamed to opentrack UDP
(`127.0.0.1:4242`) for sims that support it.

## Status
- B: implemented and usable.
- A: implemented as an experimental decoder, **not confirmed on hardware.**
