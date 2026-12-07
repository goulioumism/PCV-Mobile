# PCV USB protocol — as observed (2026-12-07)

Sources:
- **Capture**: USBPcap of the official software talking to the owner's PC5, firmware 0.1.8.5
  (`1.pcapng`, 51 s: connect, map read, configuration writes). This is the primary evidence.
- **Map file**: the owner's `after.pvm` saved by the official software.
- **Host library**: `DJ.Devices.PC5.dll` carved from `Power Core.exe` (static IL reading only),
  used only for channel names/types/precision.

## Transport
USB HID, VID 10B6 PID 0502, interface class 3, interrupt IN 0x81 / OUT 0x01, 64-byte reports, no report id.

```
first report : route u32 | command u16 | length u16 | payload (≤56 bytes)
continuation : route u32 | payload (≤60 bytes)
length = 4 + payload length
```
`route` is a random per-request tag; the reply carries the same route and command.
The device constantly sends unsolicited command 0x2102 (CAN pass-through) on other routes; ignore them.

> The v0.1–v0.5 apps assumed `length = 6 + payload`. That is why they misread the
> firmware reply as 6 bytes and why their channel requests never matched.

## Commands (all seen in the capture)
| cmd | request | reply |
|---|---|---|
| 0x03 read FRAM | addr u32, count u16 (≤256 per request) | status u8 (0 = ok) + data |
| 0x06 read flash | same | same |
| 0x04 write FRAM | addr u32, count u16, data | 4 zero bytes |
| 0x5001 then 0x5000 | empty; sent after **every** 0x04 | 4 zero bytes |
| 0x05 channel status | channel ids, 1 byte each | status u8 (1 = ok) + values in request order |
| 0xEA boot info | empty | status u8 + 8 × u32 |
| 0xEB firmware | empty | version bytes b3.b2.b1.b0 (`05 08 01 00` = 0.1.8.5) + u32 |

All writes the official software made in the capture fit in one report (≤ 50 data bytes); the app does the same.

## Memory map (owner's PCV)
- flash 0x5000 — default address table: `14 00 00 00 | 80006000 table list | 00010000 | 80006800 FRAM address table | 00008000 | 00007000 RO flash table`
- FRAM 0x6000 — table list: `count=7, entries @ 0x80006008`, entry = `id u32, x-axis ptr, y-axis ptr, data ptr`
- FRAM 0x6078 — TPS axis (10 points), 0x6090 — RPM axis (51 points, 500–13000). Axis record = count u8, channel u8, 2 bytes, 96 × u16 (196 bytes).
- FRAM 0x0000 — fuel data, shared by all four cylinder tables (ids D0..D3), 510 bytes, rows = RPM, columns = TPS, value = byte − 100 (%)
- FRAM 0x01FE — target AFR (id 7C), byte / 10, 0 = no target
- FRAM 0x03FC — AutoTune correction (id 7A), signed byte %
- FRAM 0x05FA — AutoTune trim (id 7E), signed byte %
- FRAM 0x7800 — notes, 256 bytes
- flash 0x6110 — serial (ASCII), flash 0x20004 — map part number (ASCII)

## .pvm (version 2)
Header `2, typeWord(0x98), 0x30, 256, notesOffset`, 28 bytes of device identity/config at 0x14,
then the table list exactly as in FRAM but with pointers = `0x80000000 | file offset`, then axis
records, data blocks and notes. Verified: every table, axis and data byte of `after.pvm` equals
the FRAM contents read in the capture.

## Live channels
Ids/precision from the host library (e.g. 1C RPM, C5 TPS ÷10, E0 AFR ÷100, 7C target ÷10,
7E trim ÷100, 8E AutoTune flags, 8F system flags). Value sizes are measured per device by
requesting each channel alone: channel 2A is 1 byte on firmware 0.1.8.5, while the library says 2.

## Not known yet
- Meaning of the configuration blocks the capture wrote (FRAM 0x690E, 0x6870, 0x6844, 0x6879),
  so AutoTune / accel-pump settings are not editable in the app.
- Bit layout of the AutoTune and system flag words (shown as hex).
- What 0x5001/0x5000 do internally; the app only reproduces the observed sequence.
