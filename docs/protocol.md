# PCV USB protocol — as observed (2026-12-07)

Sources:
- **Capture**: USBPcap of the official software talking to the owner's PC5, firmware 0.1.8.5
  (`1.pcapng`, 51 s: connect, map read, configuration writes). This is the primary evidence.
- **Map file**: the owner's `after.pvm` saved by the official software.
- **Host library**: `DJ.Devices.PC5.dll` and `DJ.Devices.dll` unpacked from `Power Core.exe`
  (static IL reading): the PC5 USB driver, channel tables and configuration layouts.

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

## Commands
Sources: the capture, and the official PC5 driver code (`DJ.Devices.PC5.dll`,
`BaseMainUsbDriver` / `BaseUsbDriver`, unpacked from `Power Core.exe` and read as IL, 2026-12-08).

| cmd | request | reply | driver name |
|---|---|---|---|
| 0x03 read FRAM | addr u32, count u16 (≤256 per request) | status u8 (0 = ok) + data | ReadFram |
| 0x06 read flash | same | same | ReadFlash |
| 0x04 write FRAM | addr u32 (no 0x80000000 bit), count u16 (≤475), data | 4 bytes, first = 0 for ACK; 1250 ms, 3 tries | WriteFramMemory |
| 0x5000 | empty | u32 0 = ok | UpdateDevice (PCV reloads its configuration) |
| 0x5001 | empty | u32 0 = ok | ClearErrors |
| 0x5002 | empty | 1 byte, 0 = ok | EnterEditMode |
| 0x5003 | empty | 1 byte, 0 = ok | ExitEditMode |
| 0x05 channel status | channel ids, 1 byte each | **values only**, each the size of its type, in request order; 500 ms | GetChannelStatus |
| 0xEA boot info | empty | status u8 + 8 × u32 | |
| 0xEB firmware | empty | version bytes b3.b2.b1.b0 (`05 08 01 00` = 0.1.8.5) + u32 | ReadFirmwareInfo |

### Write sequences used by the official software
- **Map tables** (`MapWriter.Write`): 0x5002, then 0x04 for each changed block, then 0x5003. No 0x5000/0x5001. The app reads the written bytes back before 0x5003, as the official restore path does (WriteMemory, ReadDataFile, ExitEditMode). After 0x5003 the PCV stores the map and answers nothing for a while (three 0x03 reads timed out on the owner's PCV), and `MapWriter.Write` sends nothing more, so the app stops there too. The PCV may not answer 0x5003 itself either (map stored, no reply): the app sends it once, waits 3 s, and treats no reply after a verified write as success.
- **Configuration** (`BaseProvider.WriteDataFile`): 0x04 for each changed block, then 0x5001, then 0x5000.
  This is the sequence in the capture (it wrote only configuration blocks).

Up to v1.1 the app sent 0x5001 + 0x5000 after every 50-byte map chunk and never entered edit mode; map writes timed out.
The app keeps each 0x04 within one report (≤ 50 data bytes), as in the capture.

### Channel status
`GetChannelStatus` rejects a reply whose length differs from the sum of the type sizes
(U8/S8 1, U16/S16 2, U32/S32 4). There is no status byte. The capture agrees: `1B 1D` returned
`01 00 00` (MapPosition = 1, Speed = 0), and the 11-channel poll returned 25 bytes.
Up to v1.1 the app read the first value byte as a status flag, so almost every channel was dropped.
The driver groups channels so that one reply stays within 128 bytes.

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
Ids/type/precision from the host library (e.g. 1C RPM U16, C5 TPS U16 ÷10, E0 AFR U16 ÷100,
7C target U8 ÷10, 7E trim S16 ÷100, 8E AutoTune flags U32, 8F system flags U32).

## Configuration blocks (from the driver's Configs classes; matches the capture)
- FRAM address table (0x6800, 68 bytes): size u32, then u32 addresses; +4 = Feature Address Table.
- Feature Address Table (0x6844 on the owner's PCV, 44 bytes): size u32 | feature flags u32 |
  MapSwitch, QuickShifter, RevLimiter, RevXtend, StartFuel, AccelPump, **AutoTune (+32)**, LaunchControl,
  SpeedLimiter addresses (u32). Feature flag bits: 0 MapSwitch, 1 RevLimit, 2 QuickShift, 3 RevXtend,
  4 AccelPump, 5 StartFuel, **6 AutoTune**, 7 O2 cold override, 8 LaunchControl, 9 SpeedLimiter,
  10 direct pressure compensation. The owner's PCV: flags 0x70 (AccelPump, StartFuel, AutoTune on).
- AutoTune (0x690E, 46 bytes): size u32 | flags u32 (0 require run time, 1 require temperature,
  2 require hardware switch, 3 TPS filter, 4 sensor check, 5 interpolation) | closed-loop rate u8 |
  min closed-loop rate u8 | engine run time u32 ms | engine temperature s16 ÷10 | max enrichment s8 % |
  max enleanment stored as −% | max/min target AFR ÷10 | max/min sample AFR ÷10 | TPS filter (6) |
  enrichment aggressiveness (4) | enleanment aggressiveness (4) | sensor check (6) | hardware switch (4).
  The capture changed run time 601 s → 600 s.

- Other feature blocks (serializers in DJ.Devices.PC5.Configs; each starts with its size u32):
  - MapSwitch (0x6870, 9): input u8 | trigger state u8 | filter ms u16 | map position u8. Capture: `09 00 00 00 00 01 fa 00 02`.
  - QuickShift (0x6879, 35): input u8 | trigger edge u8 | mode u8 (0 single time, 1 gear dependent) |
    minimum rpm u16 | shift interval ms u16 | kill times 1-2…5-6 u32 µs | output channel 1–4 kill u8.
    Capture: 3000 rpm, 250 ms, 85/75/70/65/65 ms, all four channels.
  - RevLimiter (0x689C, 18): rpm u16 | 4 × channel enable u8 | 4 × rpm offset u16. Not edited.
  - RevXtend (0x68AE, 45): needs a feature key. Not edited.
  - StartFuel (0x68DB, 41): mode u8 (0 run time, 1 engine temperature) | time u32 ms | adjustment s8 % |
    translations used u8 | 10 × (temperature u16 ÷10, adjustment s8 %). Not in the capture.
  - AccelPump (0x6904, 10): mode u8 (0 simple) | trigger s16 ÷10 % throttle change | duration u16 revs |
    adjustment s8 %. Not in the capture.
  - The official pages (AccelPump/QuickShift/StartFuel/MapSwitchUserConfig) map the Switch to the input byte
    (0 = switch input 1), Switch style to the trigger edge byte (0 normally closed, 1 normally open), and
    Single time mode to the 1-2 kill time. Quick shifter kill mode sets the output channel bytes from the
    PCV's channel types; the app leaves those bytes alone.

The app edits only: the AutoTune feature bit, AutoTune flags bits 0–1, run time, engine temperature,
max enrichment and max enleanment (the fields on the official AutoTune page); and the fields in
`FeatureConfig.Kind` with feature bits 0, 2, 4 and 5 (the official Accel Pump, Quick Shifter,
Start-Up Fuel and Map Switch pages).

## Not known yet
- Bit layout of the live AutoTune and system flag channels (shown as hex).
