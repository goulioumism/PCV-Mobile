# PCV Mobile

Android USB-OTG companion for a Dynojet Power Commander V (built for a Yamaha FZ8, firmware 0.1.8.5).
It is an independent client based on observed USB traffic, not affiliated with Dynojet.

## Features
- **Live**: RPM, TPS, AFR, target AFR, AutoTune trim/correction, flags and more at 10 Hz; CSV recording, saved to Downloads/PCV Mobile automatically, and resumed in a new part file if the cable drops out.
- **Map**: read the map from the PCV; open/save `.pvm` files (byte-compatible with the official software);
  heat-map editor with block selection, +/-1, +/-5, set, +/-%, smoothing, undo; live operating-point cursor;
  cells that differ from the PCV are shown in red; notes.
- **AutoTune**: accept trims (adds the trim table into fuel and clears it), reset trims.
- **Tune from rides** (Map tab): pick recorded rides, work out per-cell fuel trims against the map's target AFR (each cylinder from its own AFR sensor), preview them, and apply them to the map in the app; then Save or Send to PCV. Settings: sample filter, min samples, max trim, skip warm-up, AFR delay (measured from throttle snaps, or fixed).
- **Features** (Device tab): accel pump, quick shifter, start-up fuel and map switch settings, on/off and values.
- **Send to PCV**: writes only the changed table cells, after an automatic backup of the current PCV map,
  with the engine off, then reads everything back to verify.
- **Device**: firmware, serial, map part number, live-channel probe, full 32 KB FRAM backup.

## Safety
- Writes need the engine stopped (RPM 0) and an explicit confirmation. Only table values are written;
  maps whose table ids or axes differ from the PCV are refused.
- Every write is backed up first (`Android/data/gr.pcvmobile/files/backups`).
- Don't use the phone while riding. Check AFR with an independent wideband reading before trusting a tune.

## Build
JDK 17, Android SDK 35, Gradle 8.9:

```
gradle :app:testDebugUnitTest :app:assembleDebug
```
CI: `.github/workflows/build-pcv.yml` runs the tests and uploads the APK.

Protocol notes: [docs/protocol.md](docs/protocol.md).
