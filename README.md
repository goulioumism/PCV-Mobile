# PCV Mobile 0.5 diagnostic

Independent Android USB-OTG diagnostics for Dynojet Power Commander V. The app reads firmware information and requests live channel status. Firmware identification was observed on 1.8.5 in earlier versions. Live telemetry on 1.8.5 still requires a successful hardware trace. See [protocol notes](docs/protocol.md) and [handover](PROJECT_HANDOVER.md).

Build with JDK 17, Gradle 8.9, Android SDK 35 and build-tools 35.0.0. Open the repository root in Android Studio or run `gradle --no-daemon :app:assembleDebug`. The workflow runs both Java test suites and verifies the debug APK signature.
