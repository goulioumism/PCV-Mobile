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
- Evidence first: every command the app sends must appear, with the same layout, in a capture of the
  official software. See `docs/protocol.md`. Do not add commands because they appear in an enum.
- Writes: FRAM table data only, single-report chunks (≤50 bytes), each followed by 0x5001 then 0x5000,
  inside windows registered by `DeviceMapIO.plan`, engine off, backup first, read-back verify.
  Never write the table directory, axes, configuration blocks or flash; never touch the bootloader.
- Keep proprietary binaries, firmware images and private captures out of Git.
- Run `gradle :app:testDebugUnitTest` before shipping; tests include captured report bytes and a simulated PCV.
- Don't claim hardware support that hasn't been tested on the bike.
