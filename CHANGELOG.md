# Changelog

## 1.0.0 — 2026-12-07
Rewrite from scratch based on a USB capture of the official software.
- Fixed framing: length field is 4 + payload (earlier versions used 6 + payload).
- Live data with per-device channel sizes, CSV logging.
- Map read from the PCV, `.pvm` open/save (byte-exact round trip), table editor, accept/reset trims.
- Map write to the PCV (changed cells only, backup first, engine-off check, read-back verify).
- FRAM backup, device info, USB trace log.
- Plain Gradle project; the patch-chain workflow is gone.
