# PROJECT_HANDOVER.md — PCV Mobile
Updated 2026-12-06. Read together with AGENTS.md and docs/protocol.md.

## Goal and owner context
The user owns a Yamaha FZ8 with Power Commander V, Dynojet AutoTune/wideband, full exhaust, custom airbox, DNA filter and altered ECU ignition advance. The OEM lambda is reported removed, and the owner has discussed isolating AIS for tuning. Dyno result reported 102 rear-wheel hp. Their main goals are to diagnose unstable AutoTune trims and high fuel consumption, and eventually use a phone for PCV management. The PCV Accel Pump was enabled during earlier road tuning. It is not proven that it caused the trim instability; the PCV software exposes a TPS rate-of-change filter, but actual device settings and interaction are unknown.

Desired app: USB OTG connection; live RPM, TPS, AFR, target and trims; get/export maps; inspect fuel/AFR/trim tables, AutoTune/Accel Pump settings; ultimately controlled map editing/transfer and Accept/Reset Trims. Current app is intentionally diagnostic and read-only. Do not mistake desired features for implemented features.

The user specifically asked that development rely on the original protocol rather than repeated guessing and APK installation cycles. Use the actual host implementation and reproducible traces before asking for a new hardware test.

## Current repository and build
- Repository: https://github.com/goulioumism/PCV-Mobile (private, main).
- Latest verified build source commit: 3189f60ecb4752855a7a89436bd3daf4b7eb1262
- Successful GitHub Actions run #7, ID 47678855392: https://github.com/goulioumism/PCV-Mobile/actions/runs/47678855392
- v0.5 artifact ID 15999179822: https://github.com/goulioumism/PCV-Mobile/actions/runs/47678855392/artifacts/15999179822
- Artifact contains PCV-Mobile-v0.5-debug.apk and its SHA-256 file. ZIP digest sha256:3f3d84781906269a01c73dcbfc3732922b92604f7ffe044d89405a9f85b91365 (artifact ZIP digest, not APK digest).
- The successful build and synthetic tests are confirmed by the GitHub connector. Physical v0.5 test has NOT yet been supplied.
- Current files: engine/PcvReadEngine.java, engine/EngineTest.java, engine/PcvUsbTransport.java, docs/protocol.md, .github/workflows/build-pcv.yml.
- Workflow contains base64 original v0.1 project ZIP, SHA-256 e24bf361a60c4d3bbc4158404afd4a834134b48e8f3e18eec92873698b3705a3, then sequential Python patches and source copies. Do not build the original ZIP alone expecting v0.5.
- Build tools: Android SDK 35 / build-tools 35.0.0, JDK 17, Gradle 8.9, AGP 8.7.3. On CI, android-actions/setup-android@v3 explicitly requests 'platform-tools platforms;android-35 build-tools;35.0.0'. Prior CI failures were missing sdkmanager, then obsolete default package 'tools'; both fixed.
- Recommended first refactor: extract base64 ZIP in a temporary local directory; apply the exact Python blocks in workflow order; copy resulting source/build files into a normal Gradle project; compare against current build; replace patch-chain with direct source build, retaining tests. Keep existing successful history. Build with gradle --no-daemon :app:assembleDebug and verify with apksigner.

## Device observations (not synthetic)
Screenshots from owner dated 2026-12-06, filenames 2454.png, 2455.png, 2462.png, 2464.png, 2465.png, 2470.png.
- VID:PID 10B6:0502, normal mode, interface 0, USB HID class 3, interrupt IN 0x81 and OUT 0x01, max report 64 bytes.
- Other attached USB device 0BDA:8153 is unrelated to PCV. Do not treat its detach as PCV detach.
- HID descriptor 37 bytes: 06 A0 FF 09 01 A1 01 09 01 15 00 26 FF 00 75 08 95 40 81 02 09 02 75 08 95 40 91 02 09 03 75 08 95 02 B1 02 C0. Vendor usage page, 64-byte input/output reports, 2-byte feature report, no report ID declaration.
- v0.1: discovery succeeds, generic USB timeout reading firmware.
- v0.2: interrupt OUT returned 64 bytes and IN returned many 64-byte reports; control SET_REPORT returned -1. Do not retry the failed control transfer as default.
- Measured v0.2 firmware TX prefix: 26 4C 1F 2F EB 00 06 00 (remaining report padded). RX prefix: 26 4C 1F 2F EB 00 0C 00 05 08 01 00 00 00. Exact route and command match. Only six payload bytes; bytes beyond the indicated length are not part of reply. App initially rejected it because newer host callback expects eight payload bytes.
- v0.3 parser supports length 12 in addition to 14. It displays 1.8.5 (unverified) because interpretation was initially provisional.
- v0.4 user screenshot: firmware read success, live channels USB timeout. Actual RX prefix: 6F C3 F3 21 EB 00 0C 00 05 08 01 00 00 00. The uploaded old firmware archive subsequently confirmed the same version bytes in the header of 1.8.5. Version interpretation is now strongly corroborated; compatibility field is still unknown.
- Asynchronous reports contain 0x2101/0x2102 command fields. Static host analysis indicates 0x2102/0x2103 are CAN passthrough, not direct RPM/TPS/AFR reports. Do not decode guessed sensor positions from them.
- v0.5: concurrent queued IN and OUT via Android UsbRequest, explicit TX/RX completion diagnostics; first queries RPM/TPS, then full group for five seconds. Hardware result pending. No device write commands permitted.

## Protocol reference and outstanding issue
Read docs/protocol.md for detailed prior static analysis, offsets and provenance. Key findings:
- USBv3 raw Android report: little-endian route uint32, command uint16, length uint16 = 6 + payload length, first payload up to 56 bytes; continuation route + up to 60 bytes. Ignore padding and unrelated route. Windows HID's leading report-ID zero is not an Android wire byte for this unnumbered descriptor.
- 0xEB firmware info, 0x05 channel status. 0x03 FRAM read, 0x06 flash read, 0x0E stream configuration read, 0x10/0x11 streams are documented in newer host, NOT validated on this device. No map write commands implemented.
- Current engine builds 0x05 payload as requested one-byte channel IDs. Basic RPM 1C U16, TPS C5 U16/10; full includes AFR E0 U16/100, target 7C U8/10, trim 7E S16/100, flags 8E U32 and TPS ROC C6 S16/100. These are newer host-derived layouts, not physical measurements. Version-specific availability, flag interpretations and scaling must be verified.
- Timeout cause is NOT established. Could be transport/queue lifecycle, legacy command format or version gates, handshake/stream behavior, or unsupported channels. Inspect old host code and capture official session. Do not assume firmware upgrade fixes it.
- Audit PcvUsbTransport.exchange: buffer positions, completion identity, IN/OUT pending lifecycle, exceptions, cancellation, stale completions, request timeout, disconnect. Preserve strict route/command matching and exact payload validation. Current allowlist permits only 0xEB and 0x05. Do not broaden to unverified commands.
- Read-only map path in docs/protocol.md uses device directory/config discovery and version-aware memory reads. Do not infer the old device's addresses from newer firmware or issue arbitrary memory reads.

## Firmware and reverse engineering inventory
These files were supplied or produced in ChatGPT; they are NOT included in this repository. For local Codex, copy the originals and selected analysis outputs into a private local research directory. Do not assume chat attachments are visible in Codex Cloud. Preserve original bytes and record hashes. Do not flash decoded binaries.
- Dynojet Power Core.zip (~167 MiB), owner-provided Windows installation archive; embedded Power Core.exe and DJ.Devices.PC5.dll / DJ.Devices.dll. Prior analysis located USB driver and DFU functions. The old Power Commander V Control Center installation folder (not Power Core) is still requested and not yet provided.
- PC5_1.14.2.dfu (232772 bytes). PC5_1.14.2_decode_report.json and PC5_1.14.2_decrypted.bin (232628 bytes) record successful decode, exact re-encode match, ARM A32 LE candidate base 0x28000, end exclusive 0x60CB4. Verified decoded SHA-256 daa64803afabb8c601b2b4330261c78175db4b5b71bb518802cdcf17534e81. Exact CPU not established. Decoder report identifies DJ.Devices.DFU.DFUFileOperator::DFUDecryptData RVA 0x8A58 and reset RVA 0x8604. Inspect actual files to reproduce; report is not a replacement for code evidence.
- PC5_Moto_Old.zip contains 1.5.5, 1.6.10, 1.8.5, 1.9.2, 1.10.6 and a file named 1.13.1 whose header says 1.14.1. PC5_legacy_analysis.json records verified ZIP CRC, version headers, decoder attempts and hashes. The 1.14.1 payload decoded and roundtripped; output PC5_Moto_legacy_header_1.14.1_decoded.bin (228756 bytes), SHA-256 930552698684e633a19994d98caf1d05ffd7c8bd0bd6bb1a533a9593b4df942e.
- Actual target PC5 Moto V0.1.8.5.pvu size 223183 bytes, SHA-256 5d50e5c9f7215d39f950758ffe349930dd01a0d83df794c482c20749dc1f8526. Version bytes 05 08 01 00, container marker 3, candidate payload offset 81, length 222560, remaining bytes 542, entropy 7.9987. Not decoded by earlier known-table attempts across offsets 76–82 and 256 initial states per table. Do not equate container marker 3 with encryption type 3 without confirming structure. DFU encryption enum AES_128=3 is a lead, not proof of PVU encryption.
- RPMFilterSetOne (6).pvu (362 bytes) and RPMFilterSetOne_decoded.json: patch with internal ForceRPMFilterTo1.pvs, not full firmware. PC5 DLL describes RPM filter 0 off, 1 most aggressive, 15 least aggressive. Not an instruction to apply patch.
- PCV_Mobile_Source.zip is the original v0.1 Android project. Current app reconstructed by CI patches, as above.
- User-supplied saved PVM map still pending. AFR target screenshot exists in earlier chat; don't assume that map has been sent to or read back from PCV.

## AutoTune analysis status
Host metadata describes TPS-change filter: AutoTuneFlagsTpsFilter, AutoTuneMaxAccel, AutoTuneMaxDecel, AutoTuneTpsTime, AutoTuneControlRate, AutoTuneMinRate; enrich/enlean min/max integral step, threshold and slope. Descriptions indicate leaving closed loop when TPS change exceeds configured threshold and timed hold-off. This does not prove enabled state, settings, or that Accel Pump events are explicitly excluded in 1.8.5.
docs/protocol.md records partial config binary layout from newer host; config flags are distinct from runtime flags. Do not change hidden control parameters, AFR targets, or ignition on the basis of these findings.
Research question: does actual firmware suspend correction while Accel Pump is active, how long after TPS change, and how are samples/trims accumulated? Still unresolved.

## Recommended next task for Codex
1. Inspect repo and reproduce v0.5 from the exact workflow, then make project normally editable. Run synthetic tests and build. Keep read-only scope.
2. Inspect old PCV Control Center if supplied; otherwise request a USBPcap/Wireshark capture of a normal official connection, firmware query, and read-only live telemetry, ideally with PCV stationary/engine off. Record software/device version. Avoid collecting unrelated traffic. Do not send unknown requests to obtain a capture.
3. Compare host call sites/version checks and report bytes against real trace. Make replay fixtures, fix transport and channel schema based on evidence. Prefer one validated APK with log export, not many guesses.
4. Confirm with user whether 0.5 succeeded; only after read-only telemetry validation proceed to config and map directory. Obtain PVM example and compare against official application. No write operations at this stage.
5. Report evidence, test results and exact APK artifact. Do not promise complete functionality or claim hardware testing unless performed.

## Useful initial prompt
"Read AGENTS.md, PROJECT_HANDOVER.md and docs/protocol.md. Continue from v0.5. Reconstruct the normal Android project and reproduce the successful build, then resolve the firmware 1.8.5 live telemetry issue from actual host implementation/captures. Do not guess commands or enable device writes. Explain results in Greek and distinguish actual hardware evidence from static and synthetic verification."
