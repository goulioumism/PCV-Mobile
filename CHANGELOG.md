# Changelog

## 1.6.2 — 2026-12-09
- Diagnostic: when Connect finds no PCV, the Log tab lists every USB device the phone sees (ids, name, interfaces), and every USB attach/detach is logged. This is to find out why the PCV is not found when it already has power from the key.

## 1.6.1 — 2026-12-09
- Connecting is quicker, which should help when connecting with the engine running. The app now starts live data first and reads the firmware/serial info afterwards, instead of waiting for those reads (which can time out while the engine runs) before showing anything. It also remembers which live channels the PCV answered last time and tries those in one request, instead of asking for every channel one by one.
- The Log tab shows how long connecting took ("Live channels ready after … ms").

## 1.6.0 — 2026-12-09
- Recording survives a loose cable. Each recording is saved to Downloads/PCV Mobile on its own when you press Stop, and also when the PCV drops out (unplugged, or it stops answering for about 2 seconds). The app then keeps looking for the PCV and, when it is back, carries on recording into a new part file (pcv-<time>-part2.csv, …). Press Stop (waiting for PCV) to end it.
- Rows are written to the phone every second, so if the app is killed only the last second is lost; anything left unsaved is copied to Downloads the next time the app starts.
- Export CSV no longer fails on recordings over 4 MB.

## 1.5.0 — 2026-12-08
- New: "Features" on the Device tab. It reads the accel pump, quick shifter, start-up fuel and map switch settings the PCV has, and lets you turn each one on or off and change the values the official software's pages offer:
  - accel pump: trigger, duration, fuel;
  - quick shifter: switch, switch style, mode, minimum RPM, shift interval, kill times;
  - start-up fuel: mode, run time, add fuel, temperature points;
  - map switch: switch.
- Writes work like AutoTune settings: the engine must be off, a backup is saved first, only the changed bytes are written, then clear errors and update device, then the settings are read back and verified. A block of an unexpected size is refused. If the PCV changed since it was read, the write is refused.
- Not tested on the bike yet.
- Rev limiter and Rev X-tend are not editable: the official software has no user page for the first, and the second needs a feature key.

## 1.4.0 — 2026-12-08
- Updates install over the previous version. Every build is now signed with one permanent key, supplied to CI as a repository secret and never stored in Git; before, each CI build had its own throwaway debug key. Uninstall once more to move from 1.3.x to 1.4.0; after that, updates install directly.
- App icon: a gauge with a teal dial, red zone and amber needle on the app's dark panel. It is an adaptive icon with a monochrome layer for themed icons.

## 1.3.2 — 2026-12-08
- Fixed "Write map failed: Timeout waiting for reply to command 0003". The write itself worked; the check after it failed. The app read the map back after leaving edit mode (0x5003), when the PCV is busy storing it and doesn't answer. It now reads back and compares while still in edit mode, as the official software does, then leaves edit mode and sends nothing more. Live data is no longer restarted right after a write.

## 1.3.1 — 2026-12-08
- Removed **Trims from log…** again. Working out trims from a log now lives in the datalog viewer, which reads the Target AFR table from the .pvm. No protocol changes.

## 1.3.0 — 2026-12-08
- Added **Trims from log…** on the Map tab (removed again in 1.3.1).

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
