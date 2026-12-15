# One‑time goggles setup (the Eyepiece receiver)

Stock DJI Goggles 3 cannot show external video. You install a small receiver once; after
that the phone app handles everything with no PC.

**Nothing in this repo touches your goggles.** These steps use the upstream tooling.
Rooting is temporary (it clears when the goggles power off) but is **at your own risk** and
may affect your warranty. Never let anything write to the goggles' `/system`.

## Recommended: root + install Eyepiece with the PC tool, once

1. On a Windows PC, install and run
   [Shramko Goggles Link](https://github.com/AndriiShramko/shramko-goggles-link).
2. Connect the Goggles 3 by USB‑C and let the tool enable ADB and install its `overlay`
   and `eyepiece` mods to `/vendor/natartos/` (it never writes to `/system`).
3. Confirm you get a picture from the PC. That proves Eyepiece is installed and listening
   on the goggles' `tcp:42420`.

From then on you can use **this phone app** instead of the PC:

- Connect the goggles to the phone (OTG, phone = USB host).
- In the app, set **Link = Phone ADB over USB**. Turn **"Let the app enable ADB"** ON only
  if the goggles powered off since the last root (it re‑sends the DUML enable).
- Accept **"Allow USB debugging?"** on the goggles the first time the phone connects.
- **Start.**

## Building Eyepiece from source

If you prefer not to use the PC tool, build the `overlay` and `eyepiece` mods from the
upstream source (`goggles-mods/`, aarch64, Android NDK r26+) and install them over ADB
yourself. See the upstream README. This repo intentionally does not bundle those binaries.

## Alternative link: external `adb forward`

For testing the sender without the embedded ADB host, set **Link = External adb forward**
and run on any machine that can reach the goggles over ADB:

```
adb forward tcp:42420 tcp:42420
```

The app then connects to `127.0.0.1:42420`.
