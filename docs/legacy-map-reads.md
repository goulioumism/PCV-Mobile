# Legacy map memory reads

Static findings from PC5ControlCenter.exe version 1.0.6.4, SHA-256 dcc6af70a498779331458d104b499c10993eeb688d4b1d83060fac6e601f97bb. RVAs use image base 0x400000.

The 0x03 FRAM path at RVA 0xBB28A encodes a six-byte payload consisting of a little-endian 32-bit address and a 16-bit count. At 0xBB2DC it tests the first response byte for success (zero) and copies the requested data starting one byte later. The 0x06 flash read at RVA 0xBB474 caps each chunk at 256 bytes. RVAs 0xBB484 through 0xBB4B5 form the same payload. RVA 0xBB4D9 checks the status before copying. The legacy 256-byte flash chunk limit differs from the Power Core implementation documented in protocol.md.

The transfer format alone does not identify which addresses contain the active map or configuration on 1.8.5. A read-only Get Map session on the target can establish the directory discovery sequence and supply a reference PVM from the same session for an end-to-end comparison.
