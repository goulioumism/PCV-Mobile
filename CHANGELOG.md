# PCV Mobile changelog

Develop and release from `main`. Record user-visible changes under the relevant version.

## 0.18
- Corrected the device-information request length using a USB capture from firmware 1.8.5. Both captured Get Map sessions matched all seven PVM tables.
- Added reproducible map capture and editing regression tests to the Android build.

## 0.17
- Get Map discovers the default table address using the legacy device information request and reads the directory, axes and cell data from FRAM. Replayed against three PVM samples. Physical firmware 1.8.5 verification is pending.

## 0.16
- Added offline RPM/TPS grid previews, cell and range editing, clipboard operations, interpolation, single-step undo and comparison with captured device tables.

## 0.15
- Added reading and editing map notes in supported PVM files.

## 0.14
- Translated controls and diagnostics into English and redesigned the Control Center screens.

## 0.13
- Added offline cell editing, shared table identification and saving a PVM copy.

## 0.12
- Displayed AutoTune and Accel Pump settings and improved map read error details.

## 0.11
- Added experimental USB table capture and JSON export.

## 0.10
- Grouped Live Data, Features and Tables in the Control Center.

## 0.9
- Added continuous live telemetry.

## 0.8
- Added offline PVM comparison.

## 0.7
- Added logging and offline map inspection.

## 0.6
- Added legacy PCV live channel framing.

## 0.5
- USB diagnostics baseline.
