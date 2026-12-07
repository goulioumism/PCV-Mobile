package gr.pcvmobile;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.json.JSONArray;
import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyMapTest {
    @Test public void deviceInformationRequestMatchesLegacyCapture() {
        byte[] expected = new byte[64];
        byte[] header = {1, 2, 3, 4, (byte)0xea, 0, 4, 0};
        System.arraycopy(header, 0, expected, 0, header.length);
        assertArrayEquals(expected, FeatureRead.deviceInfoRequest(0x04030201));
    }

    private static ByteBuffer littleEndian(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static byte[] exampleMap() {
        byte[] file = new byte[330];
        ByteBuffer b = littleEndian(file);
        b.putInt(0, 2).putInt(8, 24).putInt(16, 74);
        b.position(24);
        b.putInt(1).putInt(32);
        b.putInt(0xd03f40c1).putInt(48).putInt(58).putInt(68);
        b.position(48);
        b.put((byte) 3).put((byte) 0xc5).putShort((short) 0);
        b.putShort((short) 0).putShort((short) 20).putShort((short) 100);
        b.put((byte) 2).put((byte) 0x1c).putShort((short) 0);
        b.putShort((short) 1000).putShort((short) 2000);
        return file;
    }

    @Test public void capturesTaggedAndUntaggedDirectoriesFromFram() throws Exception {
        byte[] file = exampleMap();
        for (int tag : new int[]{0, Integer.MIN_VALUE}) {
            byte[] fram = Arrays.copyOf(file, 0x8000);
            littleEndian(fram).putInt(0x6010, 1).putInt(0x6014, tag | 0x6100);
            System.arraycopy(file, 32, fram, 0x6100, 16);
            MapSnapshot reader = new MapSnapshot((address, count) -> {
                if (address == 0x5100) {
                    assertEquals(24, count);
                    return littleEndian(new byte[count]).putInt(24).putInt(tag | 0x6010).array();
                }
                assertTrue("Expected a FRAM read", address < 0);
                int offset = address & Integer.MAX_VALUE;
                return Arrays.copyOfRange(fram, offset, offset + count);
            });
            JSONArray tables = reader.capture(0x5100).getJSONArray("tables");
            assertEquals(1, tables.length());
            assertArrayEquals(file, PvmDirectory.applyCapturedTables(file, tables));
        }
    }

    @Test public void rangeEditsPreserveUnselectedBytes() {
        byte[] file = exampleMap();
        byte[] expected = file.clone();
        PvmDirectory.pasteCells(file, 0, 1, "-1 2\n3 -4");
        expected[69] = 99;
        expected[70] = 102;
        expected[72] = 103;
        expected[73] = 96;
        assertArrayEquals(expected, file);
        assertEquals("-1\t2\n3\t-4", PvmDirectory.copyCells(file, 0, 1, 5));
        assertThrows(IllegalArgumentException.class, () -> PvmDirectory.pasteCells(file, 0, 1, "1 2\n3 NaN"));
        assertArrayEquals(expected, file);
    }
}
