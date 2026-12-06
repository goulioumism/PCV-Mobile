# PCV communication findings (2026-12-06)

Static analysis of the user-supplied Dynojet Power Core archive. Independent documentation; no vendor binaries included. Actual hardware confirmation so far: unnumbered 64-byte HID reports on 10B6:0502, interrupt OUT 01 and IN 81, command EB response. No map write is implemented.

## Provenance
- Embedded DJ.Devices.PC5.dll SHA-256: 9fb738b015652b1b75d9073c3806f839d2a107618d59d4757581ecf1fb47417f
- Embedded DJ.Devices.dll SHA-256: 73c94fcc8477a230f65382637d4dd0c286898f71cd2107532f89d8dfac84a517
- Decoded DFU 1.14.2 SHA-256: daa64803afabb8c601b2b4330261c78175db4b5b71bb518802cdcf17534e81
- The installed firmware version may differ; do not assume memory layout from the DFU.

## Transport
DJ.Devices UsbV3::StartReceivingMessage RVA C6A8, ContinueReceivingMessage C790, GetReports C820, UsbV3Message::get_Length CB6D:
- Raw unnumbered Android HID first report: LE route uint32, LE command uint16, LE length uint16 (6 + payload length), up to 56 payload bytes.
- Continuation: route uint32 and up to 60 payload bytes. Match route; unrelated route resets the vendor's pending assembly.
- Vendor maximum length field is 4096.
- Windows HID includes leading report ID 0, not transmitted as part of this raw Android packet.

## Read operations
MainUsbCommand enum: ReadFram 03, GetChannelStatus 05, ReadFlash 06, GetStreamCfg 0E, Stream0 10, Stream1 11, GetFirmwareInfo EB. CAN pass 2102 and 2103 are not the direct PCV stream messages. CanPass::Communication_MessageReceived DB04 accepts 2102/2103 and dispatches to ParseCANFrames DB4C.

GetChannelStatus (BaseMainUsbDriver RVA CBEC): payload is requested channel IDs, one byte each. Reply is consecutive values in requested order, no per-value ID. Check exact expected length. Types/precision from DeviceChannelStatus::GetChannelType 2C23C, GetChannelPrecision 2C650, GetChannelValueSize 2C20E. RPM 1C U16; TPS C5 U16 / 10; AFR E0 U16 / 100; target 7C U8 / 10; long-term trim 7E S16 / 100; flags 8E U32; TPS ROC C6 S16 / 100. ProcessChannels 2ACFC maps status flags to individual logical channels. Actual values and sensor availability not verified on the user's PCV.

Firmware request EB has empty payload. Vendor USB reply callback RVA 3664C requires 8 payload bytes, uses bytes 3,2,1,0 as four version components and LE int32 at offset 4 for compatibility. Actual PCV supplied a six-byte payload (05 08 01 00 00 00); version interpretation remains provisional.

## Map read path (not integrated into APK)
BaseUsbDriver::ReadDeviceMemory D648 builds 6-byte request payload: LE uint32 address + LE uint16 count; chooses 03 FRAM or 06 Flash. ReadDeviceMemory callback RVA 36A48 expects count+1 reply bytes, first byte status zero, then requested memory contents. The vendor chunks at up to 496 bytes (with special case 497 -> 495). ReadFram D54C translates logical addresses by subtracting 0x80000000. ReadFlash D5D0 uses logical address unchanged. These are findings from the supplied software, not validated commands on the physical PCV.

DataFileReader::ReadAndDeserialize 19470 obtains manufacturing data, default address table and system boot info, then reads RO/RW flash address tables and referenced blocks. DefaultAddressTable::DeserializeBinary 13688 reads size at 0, table list address at 4, exempt table list at 8, FRAM address table at 12, RW flash address table at 16, RO flash address table at 20, with backwards-compatibility logic. Read map directory from the connected device rather than copying addresses from a different firmware.

MapReader::GetDeviceMap 97D8 resolves configurations, table headers, X/Y axis addresses, dimension, class, channel, position and data addresses; it uses PVMTable.GetChannelInfo for data types/scaling. The complete PVM table binary layout and physical configuration directory still need validation before exporting or editing maps.

## AutoTune configuration (offline layout findings)
AutoTune::DeserializeBinary E8D0 reads config flags at offset 4 (U32), closed-loop rate at 8 (U8), minimum rate at 9 (U8), engine runtime at 10 (U32 / 1000), engine temperature at 14 (S16 / 10), max enrichment at 16 (S8), max enleanment at 17 (negated signed byte), max/min target AFR at 18/19 (U8 / 10), max/min sample AFR at 20/21 (U8 / 10), TPS filter nested block at 22, enrich aggression 28, enlean aggression 32, sensor check and hardware switch nested blocks. Verify block size and nested field scaling before interpreting the user's configuration. AutoTuneFlags::get_TPSFilter EC79 uses config flag index 3. This is separate from runtime flags channel 8E.

## Safety and verification
0.4 implements only firmware query and channel-status queries. No memory writes, boot mode, firmware flashing, edit mode, or arbitrary command sending. Synthetic tests validate framing/scaling and length rejection, not real-device compatibility or sensor accuracy. Test stationary with engine off first. Do not rely on unvalidated AFR values for tuning. Use a known-good map and independent dyno validation for fuel/ignition changes.
