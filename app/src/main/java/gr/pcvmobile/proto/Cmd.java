package gr.pcvmobile.proto;

/**
 * Commands used by this app. Every one of them was observed in a capture of the
 * official software talking to the owner's PCV (firmware 0.1.8.5), with the exact
 * request/reply layout documented here. Nothing else is ever sent.
 */
public final class Cmd {
    private Cmd() {}

    /** Read FRAM. Request: addr u32, count u16 (addr without the 0x80000000 bit). Reply: status u8 (0=ok), data[count]. */
    public static final int READ_FRAM = 0x0003;
    /** Write FRAM. Request: addr u32, count u16, data[count]. Reply: 4 bytes, all zero on success. */
    public static final int WRITE_FRAM = 0x0004;
    /** Channel status. Request: channel ids (u8 each). Reply: status u8 (1=ok), values packed in request order. */
    public static final int CHANNEL_STATUS = 0x0005;
    /** Read flash. Same layout as READ_FRAM. */
    public static final int READ_FLASH = 0x0006;
    /** Boot/system info. Empty request. Reply: status u8, 8 x u32. */
    public static final int BOOT_INFO = 0x00EA;
    /** Firmware version. Empty request. Reply: version bytes (b3.b2.b1.b0), compatibility u32. */
    public static final int FIRMWARE_INFO = 0x00EB;
    /**
     * Sent by the official software after every FRAM write, in this order:
     * COMMIT_1 (0x5001) then COMMIT_2 (0x5000). Both empty; reply 4 zero bytes.
     */
    public static final int COMMIT_1 = 0x5001;
    public static final int COMMIT_2 = 0x5000;
    /** Unsolicited CAN pass-through traffic from the device. Ignored. */
    public static final int CAN_PASSTHROUGH = 0x2102;

    /** Logical FRAM addresses carry this bit in the device's pointer tables. */
    public static final long FRAM_BIT = 0x80000000L;
}
