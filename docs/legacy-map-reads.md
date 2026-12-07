# Legacy map memory reads

Static findings from PC5ControlCenter.exe version 1.0.6.4, SHA-256 dcc6af70a498779331458d104b499c10993eeb688d4b1d83060fac6e601f97bb. RVAs use image base 0x400000.

The 0x03 FRAM path at RVA 0xBB28A encodes a six-byte payload consisting of a little-endian 32-bit address and a 16-bit count. At 0xBB2DC it tests the first response byte for success (zero) and copies the requested data starting one byte later. The 0x06 flash read at RVA 0xBB474 caps each chunk at 256 bytes. RVAs 0xBB484 through 0xBB4B5 form the same payload. RVA 0xBB4D9 checks the status before copying. The legacy 256-byte flash chunk limit differs from the Power Core implementation documented in protocol.md.

The transfer format alone does not identify which addresses contain the active map or configuration on 1.8.5. A read-only Get Map session on the target can establish the directory discovery sequence and supply a reference PVM from the same session for an end-to-end comparison.

## Windows Control Center 1.0.6.4 and Android 0.17

The Windows Get Map handler (VA 0x429D54) reaches the map reader through 0x429868 and 0x4B0B54. TPC5USB obtains device information with command 0xEA (0x4BB190). On success, the 32-byte information block contains the default table address at byte 20. The legacy code checks the range 0x5000–0x6000 and reads 24 bytes from flash (0x4BBA18).

The reader masks the directory and header-array pointers and checks their offsets against 0x6000–0x67FF (0x4B16F4 and 0x4B1744). For the standalone USB device, table reads use FRAM command 0x03 (0x4B1594 and 0x4BB234). An untagged pointer in this path still refers to FRAM. Android retains its 44-byte USB read chunks. The automated test uses synthetic memory and does not establish hardware compatibility.
