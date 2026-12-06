# PCV Mobile 0.6 diagnostic

Independent Android USB-OTG diagnostics for Dynojet Power Commander V. The app reads firmware information and requests live channel status. Firmware identification was observed on 1.8.5 in earlier versions. Version 0.6 uses the legacy Control Center length convention for channel reads on the observed 1.8.5 firmware signature. Android telemetry still requires hardware verification. See [protocol notes](docs/protocol.md) and [handover](PROJECT_HANDOVER.md).

Build with JDK 17, Gradle 8.9, Android SDK 35 and build-tools 35.0.0. Open the repository root in Android Studio or run `gradle --no-daemon :app:assembleDebug`. The workflow runs both Java test suites and verifies the debug APK signature.
