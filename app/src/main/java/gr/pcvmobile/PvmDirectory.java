package gr.pcvmobile;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/** Offline reader for the observed v2 table directory and 16-bit axes. */
public final class PvmDirectory {
    private final ByteBuffer data;

    private PvmDirectory(byte[] bytes) {
        data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private void requireRange(int offset, int size) {
        if (offset < 0 || size < 0 || offset > data.limit() - size)
            throw new IllegalArgumentException("Μη έγκυρο όριο στον κατάλογο PVM.");
    }

    private int fileOffset(int field) {
        return data.getInt(field) & 0x7fffffff;
    }

    private String axis(int offset) {
        requireRange(offset, 4);
        int count = data.get(offset) & 255;
        int channel = data.get(offset + 1) & 255;
        if (count == 0) throw new IllegalArgumentException("Κενός άξονας PVM.");
        if (channel != 0x1c && channel != 0xc5)
            return String.format(Locale.ROOT, "ID %02X · %d σημεία", channel, count);
        requireRange(offset + 4, count * 2);
        StringBuilder values = new StringBuilder(channel == 0x1c ? "RPM " : "TPS (%) ");
        for (int i = 0; i < count; i++) {
            if (i > 0) values.append(", ");
            int raw = Short.toUnsignedInt(data.getShort(offset + 4 + 2 * i));
            if (channel == 0x1c) values.append(raw);
            else values.append(raw / 10.0);
        }
        return values.toString();
    }

    public static String describe(byte[] bytes) {
        return new PvmDirectory(bytes).describe();
    }

    private String describe() {
        requireRange(0, 20);
        if (data.getInt(0) != 2) throw new IllegalArgumentException("Μη υποστηριζόμενη έκδοση PVM.");
        int directory = data.getInt(8);
        requireRange(directory, 8);
        int count = data.getInt(directory);
        if (count < 1 || count > 256) throw new IllegalArgumentException("Μη υποστηριζόμενος κατάλογος PVM.");
        int entries = data.getInt(directory + 4);
        requireRange(entries, 16 * count);
        StringBuilder out = new StringBuilder("Πίνακες PVM: ").append(count);
        for (int i = 0; i < count; i++) {
            int entry = entries + i * 16;
            int channel = data.get(entry + 3) & 255;
            requireRange(fileOffset(entry + 12), 1);
            out.append(String.format(Locale.ROOT,"\n\nΠίνακας %d · ID %02X\n", i + 1, channel));
            out.append(axis(fileOffset(entry + 4))).append('\n');
            out.append(axis(fileOffset(entry + 8)));
        }
        return out.toString();
    }
}
