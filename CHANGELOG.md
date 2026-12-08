# Changelog

## 1.3.0 — 2026-12-08
- New: **Trims from log…** on the Map tab. It works out fuel trims from a log recorded with AutoTune off, using the loaded map's Target AFR table. It uses only good samples: warm engine (600 s run time), AutoTune not correcting, valid AFR (10.5–18.0), at least 1000 rpm, no engine braking, and throttle and rpm steady from 300 ms before the sample until the AFR reading (100 ms sensor delay). It also skips samples where the Target AFR table has no target. A cell needs at least 10 samples, and trims are limited to ±20. The trims go into the AutoTune trim table for review; then use "Accept trims" and "Send to PCV" as before.

## 1.2.0 — 2026-12-08
Protocol fixes from the official PC5 driver code (unpacked from Power Core and read), checked against the capture.
- Fixed live data ("no live channels"): the channel reply has no status byte. Each value has its type's size, and requests are grouped to stay within 128 bytes.
- Fixed map writes timing out: maps are now sent like the official software, inside map edit mode (0x5002 … 0x5003). Previously the app sent "clear errors" and "update device" after every chunk.
- New: AutoTune settings on the Device tab. You can turn AutoTune on or off and set max enrichment, max enleanment, and the run-time and temperature conditions. Writes only the changed bytes, then clear errors + update device, then reads back and verifies. A backup of the old bytes is saved first.
- Writes are refused unless the PCV reports 0 rpm.

## 1.1.0 — 2026-12-07
New look; no protocol changes.
- Fixed: the header sat under the status bar on Android 15 (edge-to-edge). The app now pads itself clear of the status bar, navigation bar and display cutout on every Android version.
- Dark theme with a header status indicator and bottom navigation.
- Live: RPM and AFR dial gauges (AFR shows the target marker), throttle bar, channel tiles.
- Map: table chips instead of a drop-down, dark heat-map grid (blue = less fuel, orange = more), changed cells in amber.
- Device: key/value info card. Log: monospace card. Progress dialog with spinner.

## 1.0.0 — 2026-12-07
Rewrite from scratch based on a USB capture of the official software.
- Fixed framing: length field is 4 + payload (earlier versions used 6 + payload).
- Live data with per-device channel sizes, CSV logging.
- Map read from the PCV, `.pvm` open/save (byte-exact round trip), table editor, accept/reset trims.
- Map write to the PCV (changed cells only, backup first, engine-off check, read-back verify).
- FRAM backup, device info, USB trace log.
- Plain Gradle project; the patch-chain workflow is gone.
