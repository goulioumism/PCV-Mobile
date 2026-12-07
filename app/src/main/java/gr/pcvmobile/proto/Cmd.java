package gr.pcvmobile.proto;

/**
 * Commands used by this app. Each one is used the same way by the official
 * software: seen in a USB capture of it talking to the owner's PCV (firmware
 * 0.1.8.5) and/or read from its PC5 driver (DJ.Devices.PC5, BaseMainUsbDriver).
 * Nothing else is ever sent.
 */
public final class Cmd {
    private Cmd() {}

    /** Read FRAM. Request: addr u32, count u16 (addr without the 0x80000000 bit). Reply: status u8 (0=ok), data[count]. */
    public static final int READ_FRAM = 0x0003;
    /**
     * Write FRAM. Request: addr u32 (without the 0x80000000 bit), count u16, data[count].
     * Reply: 4 bytes; the first is 0 for ACK (the driver checks only that byte).
     */
    public static final int WRITE_FRAM = 0x0004;
    /**
     * Channel status. Request: channel ids (u8 each). Reply: the values only, packed in
     * request order, each with its type's size (U8/S8 = 1, U16/S16 = 2, U32/S32 = 4).
     * There is no status byte: the driver rejects any reply whose length differs from
     * the sum of the sizes.
     */
    public static final int CHANNEL_STATUS = 0x0005;
    /** Read flash. Same layout as READ_FRAM. */
    public static final int READ_FLASH = 0x0006;
    /** Boot/system info. Empty request. Reply: status u8, 8 x u32. */
    public static final int BOOT_INFO = 0x00EA;
    /** Firmware version. Empty request. Reply: version bytes (b3.b2.b1.b0), compatibility u32. */
    public static final int FIRMWARE_INFO = 0x00EB;
    /** Update device: the PCV reloads its configuration. Empty request. Reply: u32 0 = ok. */
    public static final int UPDATE_DEVICE = 0x5000;
    /** Clear errors. Empty request. Reply: u32 0 = ok. */
    public static final int CLEAR_ERRORS = 0x5001;
    /** Enter map edit mode, sent before writing map tables. Empty request. Reply: 1 byte, 0 = ok. */
    public static final int ENTER_EDIT_MODE = 0x5002;
    /** Exit map edit mode, sent after writing map tables. Empty request. Reply: 1 byte, 0 = ok. */
    public static final int EXIT_EDIT_MODE = 0x5003;
    /** Unsolicited CAN pass-through traffic from the device. Ignored. */
    public static final int CAN_PASSTHROUGH = 0x2102;

    /** Logical FRAM addresses carry this bit in the device's pointer tables. */
    public static final long FRAM_BIT = 0x80000000L;
}
