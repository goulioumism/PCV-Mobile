# Changelog

## 1.8.4 — 2026-12-21
- Tune from rides: new setting **Leave out stuck AFR readings** (on by default). An AFR value that stays exactly the same for over 0.5 s while the engine runs is stale (a live sensor changes every sample) and is no longer used for trims or for measuring the AFR delay. In the owner's SV1000 logs both sensors sometimes froze together for up to a minute while rpm kept changing; about 6,000 of 16,000 samples were frozen. The results list them as "AFR reading stuck".

## 1.8.3 — 2026-12-19
- New app icon: bold slanted black "PCV" with a red lightning bolt through the V, on white (an original design). Themed icons use the same shapes.

## 1.8.2 — 2026-12-19
- Fixed: Send to PCV wrote and verified the map but then showed an error. After the write the app tells the PCV to leave edit mode; the PCV starts storing the map and often doesn't answer that, so the app waited, sent it again and reported a timeout. Now it is sent once, the app waits up to 3 seconds, and no answer after a verified write counts as success (the Log tab notes it). A reply other than OK is still an error.

## 1.8.1 — 2026-12-19
- Recordings are named PCV_LOG__DD_MM_YYYY_HHMM.csv: the day, month and year, then the 24-hour start time from the phone's clock (for example PCV_LOG__19_12_2026_2011.csv for 20:11; a colon can't be used in file names). Parts after a cable drop-out end in _part2, _part3…; a second recording started in the same minute gets _2. Tune from rides lists rides newest first.

## 1.8.0 — 2026-12-19
- New look: light panels with red accents and a charcoal header. Tables use light cells with dark or white numbers picked for contrast; changed cells get an amber outline.
- New Home tab with big tiles: Live data, Record a ride, Read map from PCV, Open map file, Map editor, Tune from rides, Device info, AutoTune, Features, Backups, Log. It also shows the connection and which map is loaded.
- Landscape: the tabs move to a rail on the left, the throttle card sits next to the two gauges, and live channels and Home tiles go four per row.
- Map editor: new "Drag select" chip. When it is on, dragging a finger across the table selects a block straight away (no long-press). Scroll the page from the row and column labels, or turn it off.
- Ignition tables show signed degrees: a stored 255 is now −1°, 254 is −2°, and so on (it was shown as the raw byte). Editing keeps values in −128…127.

## 1.7.0 — 2026-12-19
- New: **Tune from rides** on the Map tab. Load the map that was in the PCV for the rides (Read PCV, or Open the .pvm), tick one or more rides (the app's recordings, or CSV files added from the phone), and it works out a fuel trim for each cell from the AFR against the map's Target AFR table. On a bike with a fuel table and an AFR sensor per cylinder, cylinder 1 is trimmed from AFR 1 and cylinder 2 from AFR 2.
- Same maths and settings as the PC Tuner and the datalog viewer: sample filter (Strict / Normal / Loose), min samples per cell, max trim, skip warm-up (10 minutes of running, added up across stops of up to 20 minutes), and AFR delay, measured from the throttle snaps in the rides (longer at low rpm) or fixed. The settings are remembered.
- The trims are shown per table before anything changes. "Apply to map" changes only fuel cells, in the map in the app (Undo puts them back; changed cells show amber). Nothing is written to the PCV until you use Send to PCV, which works as before: engine off, backup first, read-back check.
- Not tested on the bike yet.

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
