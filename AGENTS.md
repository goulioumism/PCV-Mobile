# AGENTS.md — PCV Mobile

## Mission and communication
Build an independent Android USB-OTG control center for the owner's Yamaha FZ8 Power Commander V (PCV), compatible with the **actual installed firmware 1.8.5**. The user wants to tune from a phone without a laptop. Respond to the user in Greek; use English for code, technical notes and commit messages where helpful. Read PROJECT_HANDOVER.md and docs/protocol.md before changing protocol code.

## Evidence-first workflow
- The original Dynojet software and firmware are research inputs, not distributable app dependencies. Keep them outside Git, preferably in a local ignored research directory. Do not publish proprietary binaries, decompiled source, cryptographic tables or private captures. Implement an independent client based on observed behavior and verified interfaces.
- Prior chat findings and docs/protocol.md are useful leads, not proof that every wire operation works on 1.8.5. Verify method bodies, call sites, version gates and packet layouts with the actual available inputs. Record source filename, version, method/RVA, byte-level evidence and verification status. Distinguish observed device behavior, static analysis, synthetic tests and hypotheses.
- Do not ask the owner to install a new APK for each guessed command. First compare old PCV Control Center with Power Core, capture the complete known-good connection/read sequence if possible, and write replay tests. If an input is missing, request that specific input or capture, not another speculative trial.
- Keep the installed PCV firmware unchanged. Do not use the 1.14.2 memory layout as if it were the 1.8.5 layout. Prefer version/capability detection and directory discovery, not guessed hard-coded addresses.
- Never send unknown commands, raw arbitrary USB packets, bootloader commands, flash writes, memory writes, edit-mode requests, or map changes during the read-only milestone. Do not rely on an unverified AFR reading for tuning. Do not add commands merely because they appear in an enum.
- Test first on a stationary motorcycle, ignition on and engine off. Later verify read-only live values against the official software and independent measurements in controlled conditions. Do not encourage manipulating a phone while riding.
- Future write support is a separate milestone: require validated format/version, known-good backup, readback comparison, explicit user confirmation, and a tested recovery path. Never make fuel/ignition changes automatically or on a moving motorcycle.

## Release workflow
Develop and release directly from main. Update CHANGELOG.md with each release. Publish the APK as the single release asset.

## Repository/build
- Private repository: goulioumism/PCV-Mobile, branch main.
- Current built version 0.5 diagnostic, Java, package gr.pcvmobile, Android min SDK 26, compile SDK 35, JDK 17, AGP 8.7.3, Gradle 8.9.
- Current build definition: .github/workflows/build-pcv.yml. It embeds the original v0.1 ZIP, extracts PCV_Mobile_Source, then applies Python patches v0.2–v0.5 and copies engine/*.java into the generated app. Inspect and replay those patches before editing. The original source ZIP alone is NOT v0.5.
- First engineering improvement: materialize the current v0.5 source into an ordinary, reviewable Gradle project, preserve behavior, add .gitignore and simplify CI. Verify tests and a successful build before new features. No proprietary inputs or firmware images in Git. Preserve previous working build history.
- Tests: ProtocolTest.java and engine/EngineTest.java; run both using javac/java (see workflow), then :app:assembleDebug. Verify APK using apksigner. Add fixture-driven tests before changing wire formats, and tests for timeouts, interleaved unsolicited CAN traffic, partial reports and detach/reconnect.
- Do not report a build as successful until the actual workflow or local build reports success. Do not report physical device support on the basis of synthetic tests alone. Provide an exact artifact link/commit and known limitations.
- Debug APK signing keys may vary between runners. Check before telling the owner to update in place. Do not commit any private signing key or credentials.

## Next milestones (in order)
1. Reconstruct v0.5 as normal source and reproduce build; inventory the available research files.
2. Resolve legacy 1.8.5 telemetry timeout with evidence from compatible host software/capture. Audit transport and packet routing, not only command values.
3. Validate read-only RPM/TPS/AFR and available AutoTune state; show connection status, timestamps, unavailable/stale data, and raw diagnostic export.
4. Implement read-only configuration and map directory/table decoding, validate against a saved PVM and official software. Export backups without altering PCV.
5. Develop offline map editing, interpolation/units, validation and comparison. Device write operations remain disabled until a separately verified and approved plan exists.

## Definition of done for any task
Document what changed, test outcomes, build/artifact, actual hardware evidence (if any), outstanding risks and the next concrete step. Do not invent compatibility, values, or results.
