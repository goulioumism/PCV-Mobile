# AGENTS.md — PCV Mobile

Android USB-OTG control center for the owner's Yamaha FZ8 Power Commander V (firmware 0.1.8.5).
Java, package `gr.pcvmobile`, minSdk 26, compileSdk 35, JDK 17, AGP 8.7.3, Gradle 8.9. No AndroidX.

## Layout
- `proto/` framing (`HidFrame`) and command ids (`Cmd`)
- `usb/UsbHidLink` Android USB host link (reader thread)
- `pcv/` request client, live channels, sampler
- `map/` map model, `.pvm` reader/writer, device read/write, offline operations
- `ui/` single activity + table editor view
- `tools/` Python scripts that decode a USBPcap capture (`mem.py`) and check a `.pvm` against it (`pvmcheck.py`)

## Rules
- Evidence first: every command the app sends must be used the same way by the official software,
  either seen in a capture or read in its PC5 driver code (the actual send path, not just an enum).
  See `docs/protocol.md`.
- Map writes: FRAM table data only, inside windows registered by `DeviceMapIO.plan`, single-report
  chunks (≤50 bytes), wrapped in 0x5002 … 0x5003 (edit mode) like `MapWriter.Write`. Read back inside edit mode; send nothing after 0x5003.
- Settings writes: only the AutoTune fields in `AutoTuneConfig` (feature bit 6, flags bits 0–1, run time,
  temperature, max enrichment/enleanment) and the fields listed in `FeatureConfig.Kind` (accel pump, quick
  shifter, start-up fuel, map switch: the official *UserConfig pages, plus their feature bits 0/2/4/5),
  changed bytes only, then 0x5001 and 0x5000 like `WriteDataFile`. Blocks with an unexpected size are refused;
  `FeatureConfig` re-reads before writing and refuses if the device changed. Rev limiter and Rev X-tend are not
  written (no official user page / needs a feature key).
- Every write: engine off (0 rpm read from the PCV), backup first, read-back verify.
  Never write the table directory, axes, other configuration, or flash; never touch the bootloader.
- Keep proprietary binaries, firmware images and private captures out of Git.
- Run `gradle :app:testDebugUnitTest` before shipping; tests include captured report bytes and a simulated PCV.
- Don't claim hardware support that hasn't been tested on the bike.
