# PCV Mobile 0.9

Independent Android USB-OTG diagnostics for Dynojet Power Commander V. The app reads firmware information and requests live channel status. Firmware identification was observed on 1.8.5 in earlier versions. Version 0.6 uses the legacy Control Center length convention for channel reads on the observed 1.8.5 firmware signature. The owner verified live telemetry on 1.8.5 with Android 0.6. Version 0.8 adds continuous foreground CSV recording until Stop or disconnection and an offline PVM v2 directory viewer for table IDs and RPM/TPS axes. File export uses the Android document picker. Live display continues until stopped, disconnected or an I/O failure occurs. CSV recording is optional. See [protocol notes](docs/protocol.md) and [handover](PROJECT_HANDOVER.md).

Build with JDK 17, Gradle 8.9, Android SDK 35 and build-tools 35.0.0. Open the repository root in Android Studio or run `gradle --no-daemon :app:assembleDebug`. The workflow runs both Java test suites and verifies the debug APK signature.

Select live channels for display and CSV from the seven channels used by the verified 0.6 full read. Open a PVM and select a second file to compare changed cell counts for matching table IDs, identical RPM/TPS axes and tightly packed single-byte grids.
