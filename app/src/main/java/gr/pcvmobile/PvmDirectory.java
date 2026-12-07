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
            throw new IllegalArgumentException("Invalid PVM directory range.");
    }

    private int fileOffset(int field) {
        return data.getInt(field) & 0x7fffffff;
    }

    private String axis(int offset) {
        requireRange(offset, 4);
        int count = data.get(offset) & 255;
        int channel = data.get(offset + 1) & 255;
        if (count == 0) throw new IllegalArgumentException("Empty PVM axis.");
        if (channel != 0x1c && channel != 0xc5)
            return String.format(Locale.ROOT, "ID %02X · %d points", channel, count);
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

    /** Compare raw cell bytes only for matching directory identities, axes and tight one-byte grids. */
    public static String compare(byte[] first, byte[] second) {
        PvmDirectory a=new PvmDirectory(first), b=new PvmDirectory(second);
        java.util.Map<Integer,Integer> left=a.index(), right=b.index();
        StringBuilder out=new StringBuilder("PVM comparison · original → second");
        java.util.Set<Integer> ids=new java.util.LinkedHashSet<>(left.keySet());
        ids.addAll(right.keySet());
        for(int id:ids){
            out.append(String.format(Locale.ROOT,"\n%08X · ",id));
            Integer x=left.get(id), y=right.get(id);
            if(x==null || y==null){out.append(x==null?"only in second map":"only in original map");continue;}
            int n=a.cellCount(x), m=b.cellCount(y);
            if(n<=0 || n!=m || !a.axis(a.fileOffset(x+4)).equals(b.axis(b.fileOffset(y+4)))
                    || !a.axis(a.fileOffset(x+8)).equals(b.axis(b.fileOffset(y+8)))){
                out.append("different axes or unsupported layout");continue;
            }
            int changed=0, ax=a.fileOffset(x+12), by=b.fileOffset(y+12);
            for(int i=0;i<n;i++)if(a.data.get(ax+i)!=b.data.get(by+i))changed++;
            out.append(changed).append(" / ").append(n).append(" cells differ");
        }
        return out.toString();
    }

    private java.util.Map<Integer,Integer> index(){
        describe(); // Validate the directory and referenced axes before indexing.
        int directory=data.getInt(8), count=data.getInt(directory), entries=data.getInt(directory+4);
        java.util.Map<Integer,Integer> result=new java.util.LinkedHashMap<>();
        for(int i=0;i<count;i++){
            int entry=entries+i*16;
            if(result.put(data.getInt(entry),entry)!=null)
                throw new IllegalArgumentException("Ambiguous PVM table identity.");
        }
        return result;
    }

    private int cellCount(int entry){
        int x=fileOffset(entry+4), y=fileOffset(entry+8), at=fileOffset(entry+12);
        if((data.get(x+1)&255)!=0xc5 || (data.get(y+1)&255)!=0x1c)return 0;
        int n=(data.get(x)&255)*(data.get(y)&255);
        int directory=data.getInt(8), entries=data.getInt(directory+4), end=data.getInt(16);
        if(end>data.limit())return 0;
        for(int i=0;i<data.getInt(directory);i++){
            int row=entries+i*16;
            for(int field=4;field<=12;field+=4){
                int offset=fileOffset(row+field);
                if(offset>at && offset<end)end=offset;
            }
        }
        return end-at==n?n:0;
    }

    private boolean matchesAxis(int offset, org.json.JSONObject axis) throws org.json.JSONException {
        org.json.JSONArray points=axis.getJSONArray("rawValues");
        if ((data.get(offset+1)&255)!=axis.getInt("channel") || (data.get(offset)&255)!=points.length()) return false;
        requireRange(offset+4,2*points.length());
        for(int i=0;i<points.length();i++)
            if(Short.toUnsignedInt(data.getShort(offset+4+2*i))!=points.getInt(i))return false;
        return true;
    }

    static byte[] applyCapturedTables(byte[] template, org.json.JSONArray captured) throws org.json.JSONException {
        PvmDirectory map=new PvmDirectory(template);
        java.util.Map<Integer,Integer> entries=map.index();
        if(entries.size()!=captured.length())throw new IllegalArgumentException("Table counts differ.");
        byte[] result=template.clone();
        java.util.BitSet written=new java.util.BitSet(template.length);
        for(int i=0;i<captured.length();i++){
            org.json.JSONObject table=captured.getJSONObject(i);
            long header=table.getLong("header");
            Integer entry=entries.remove((int)header);
            if(header<0 || header>0xffffffffL || entry==null)
                throw new IllegalArgumentException("Table identities differ.");
            int count=map.cellCount(entry);
            org.json.JSONArray cells=table.getJSONArray("rawCells");
            if(count<=0 || cells.length()!=count || !map.matchesAxis(map.fileOffset(entry+4),table.getJSONObject("x"))
                    || !map.matchesAxis(map.fileOffset(entry+8),table.getJSONObject("y")))
                throw new IllegalArgumentException("Table layout or axis values differ.");
            int start=map.fileOffset(entry+12);
            map.requireRange(start,count);
            for(int j=0;j<count;j++){
                int raw=cells.getInt(j), at=start+j;
                if(raw<0 || raw>255 || written.get(at) && result[at]!=(byte)raw)
                    throw new IllegalArgumentException("Incompatible shared cell data.");
                result[at]=(byte)raw;
                written.set(at);
            }
        }
        return result;
    }

    static String[] editableTables(byte[] bytes) {
        PvmDirectory map = new PvmDirectory(bytes);
        java.util.Map<Integer,String> labels = new java.util.LinkedHashMap<>();
        for (int entry : map.index().values()) {
            if (map.cellCount(entry) <= 0) continue;
            int address = map.fileOffset(entry + 12);
            String channel = String.format(Locale.ROOT, "%02X", map.data.get(entry + 3));
            String label = labels.get(address);
            labels.put(address, label == null ? channel : label + ", " + channel);
        }
        return labels.values().toArray(new String[0]);
    }

    static ByteBuffer cells(byte[] bytes, int selected) {
        PvmDirectory map = new PvmDirectory(bytes);
        java.util.Set<Integer> seen = new java.util.LinkedHashSet<>();
        for (int entry : map.index().values()) {
            int length = map.cellCount(entry);
            int address = map.fileOffset(entry + 12);
            if (length > 0 && seen.add(address) && seen.size() == selected + 1) {
                map.requireRange(address, length);
                return ByteBuffer.wrap(bytes, address, length).slice();
            }
        }
        throw new IllegalArgumentException("Unknown table");
    }

    static String[] cellCoordinates(byte[] file, int selected) {
        PvmDirectory map = new PvmDirectory(file);
        ByteBuffer values = cells(file, selected);
        for (int entry : map.index().values()) {
            if (map.fileOffset(entry + 12) != values.arrayOffset()) continue;
            int x = map.fileOffset(entry + 4), y = map.fileOffset(entry + 8);
            int width = map.data.get(x) & 255;
            String[] labels = new String[values.capacity()];
            for (int i = 0; i < labels.length; i++) {
                int rpm = Short.toUnsignedInt(map.data.getShort(y + 4 + 2 * (i / width)));
                int tps = Short.toUnsignedInt(map.data.getShort(x + 4 + 2 * (i % width)));
                labels[i] = String.format(Locale.ROOT, "%d RPM · %.1f%% TPS", rpm, tps / 10.0);
            }
            return labels;
        }
        throw new IllegalArgumentException("Unknown grid");
    }

    static String displayCell(int channel, int raw) {
        if (channel == 0x7c || channel == 0x7d)
            return java.math.BigDecimal.valueOf(raw, 1).toPlainString();
        return Integer.toString(channel >= 0xd0 && channel <= 0xd3 ? raw - 100 : raw);
    }

    static int encodeCell(int channel, String input) {
        java.math.BigDecimal value = new java.math.BigDecimal(input.trim());
        if (channel == 0x7c || channel == 0x7d) value = value.movePointRight(1);
        if (channel >= 0xd0 && channel <= 0xd3) value = value.add(java.math.BigDecimal.valueOf(100));
        if (value.signum() < 0 || value.compareTo(java.math.BigDecimal.valueOf(255)) > 0)
            throw new IllegalArgumentException("Value outside the stored range.");
        return value.intValueExact();
    }

    static int interpolate(byte[] file, int selected, int first, int last, boolean alongTps) {
        PvmDirectory map = new PvmDirectory(file);
        ByteBuffer values = cells(file, selected);
        if (first < 0 || last < 0 || first >= values.capacity() || last >= values.capacity())
            throw new IllegalArgumentException("Invalid cell selection.");
        for (int entry : map.index().values()) {
            if (map.fileOffset(entry + 12) != values.arrayOffset()) continue;
            int x = map.fileOffset(entry + 4), y = map.fileOffset(entry + 8);
            int width = map.data.get(x) & 255;
            int left = Math.min(first % width,last % width), right = Math.max(first % width,last % width);
            int top = Math.min(first / width,last / width), bottom = Math.max(first / width,last / width);
            int start = alongTps ? left : top, end = alongTps ? right : bottom;
            if (end - start < 2) throw new IllegalArgumentException("Select at least three points along the interpolation axis.");
            int axis = alongTps ? x : y;
            int[] positions = new int[end - start + 1];
            for (int i = 0; i < positions.length; i++) {
                positions[i] = Short.toUnsignedInt(map.data.getShort(axis + 4 + 2 * (start + i)));
                if (i > 0 && positions[i] <= positions[i-1])
                    throw new IllegalArgumentException("Axis values must increase.");
            }
            int stride = alongTps ? 1 : width;
            int changed = 0;
            for (int line = alongTps ? top : left; line <= (alongTps ? bottom : right); line++) {
                int base = alongTps ? line * width + left : top * width + line;
                int low = values.get(base) & 255, high = values.get(base + (end-start)*stride) & 255;
                for (int i = 1; i < end-start; i++) {
                    double fraction = (double)(positions[i] - positions[0]) / (positions[end-start] - positions[0]);
                    byte next = (byte)Math.round(low + fraction * (high-low));
                    int at = base+i*stride;
                    if (values.get(at) != next) { values.put(at,next); changed++; }
                }
            }
            return changed;
        }
        throw new IllegalArgumentException("Unknown grid");
    }

    static String copyCells(byte[] file, int selected, int first, int last) {
        PvmDirectory map = new PvmDirectory(file);
        ByteBuffer values = cells(file, selected);
        for (int entry : map.index().values()) {
            if (map.fileOffset(entry + 12) != values.arrayOffset()) continue;
            if (first < 0 || last < 0 || first >= values.capacity() || last >= values.capacity())
                throw new IllegalArgumentException("Invalid cell selection.");
            int width = map.data.get(map.fileOffset(entry + 4)) & 255;
            int left = Math.min(first % width, last % width), right = Math.max(first % width, last % width);
            int top = Math.min(first / width, last / width), bottom = Math.max(first / width, last / width);
            int channel = map.data.get(entry + 3) & 255;
            StringBuilder output = new StringBuilder();
            for (int row = top; row <= bottom; row++) {
                if (row > top) output.append('\n');
                for (int col = left; col <= right; col++) {
                    if (col > left) output.append('\t');
                    output.append(displayCell(channel, values.get(row * width + col) & 255));
                }
            }
            return output.toString();
        }
        throw new IllegalArgumentException("Unknown grid");
    }

    static int pasteCells(byte[] file, int selected, int firstCell, String text) {
        PvmDirectory map = new PvmDirectory(file);
        ByteBuffer values = cells(file, selected);
        for (int entry : map.index().values()) {
            if (map.fileOffset(entry + 12) != values.arrayOffset()) continue;
            int width = map.data.get(map.fileOffset(entry + 4)) & 255;
            int height = values.capacity() / width;
            if (firstCell < 0 || firstCell >= values.capacity())
                throw new IllegalArgumentException("Select a cell inside the table.");
            String[] lines = text.trim().split("\\r\\n|\\r|\\n", -1);
            int column = firstCell % width;
            if (lines.length > height - firstCell / width)
                throw new IllegalArgumentException("Selection extends beyond the last RPM row.");
            byte[][] replacement = new byte[lines.length][];
            int channel = map.data.get(entry + 3) & 255;
            for (int row = 0; row < lines.length; row++) {
                String[] fields = lines[row].trim().split("[ \\t]+");
                if (fields.length > width - column || row > 0 && fields.length != replacement[0].length)
                    throw new IllegalArgumentException("Use a rectangle within the TPS columns.");
                replacement[row] = new byte[fields.length];
                for (int i = 0; i < fields.length; i++)
                    replacement[row][i] = (byte)encodeCell(channel, fields[i]);
            }
            for (int row = 0; row < lines.length; row++)
                System.arraycopy(replacement[row], 0, file, values.arrayOffset() + firstCell + row * width, replacement[row].length);
            return lines.length * replacement[0].length;
        }
        throw new IllegalArgumentException("Unknown grid");
    }

    static String comparisonGrid(byte[] file, int selected) {
        PvmDirectory map = new PvmDirectory(file);
        ByteBuffer values = cells(file, selected);
        for (int entry : map.index().values()) {
            if (map.fileOffset(entry + 12) != values.arrayOffset()) continue;
            int x = map.fileOffset(entry + 4), y = map.fileOffset(entry + 8);
            int width = map.data.get(x) & 255, height = map.data.get(y) & 255;
            int channel = map.data.get(entry + 3) & 255;
            StringBuilder output = new StringBuilder("RPM / TPS");
            for (int column = 0; column < width; column++)
                output.append(String.format(Locale.ROOT, "%7.1f", Short.toUnsignedInt(map.data.getShort(x + 4 + 2 * column)) / 10.0));
            for (int row = 0; row < height; row++) {
                output.append(String.format(Locale.ROOT, "\n%9d", Short.toUnsignedInt(map.data.getShort(y + 4 + 2 * row))));
                for (int column = 0; column < width; column++) {
                    int raw = values.get(row * width + column) & 255;
                    output.append(String.format(Locale.ROOT, "%7s", displayCell(channel, raw)));
                }
            }
            return output.toString();
        }
        throw new IllegalArgumentException("Unknown grid");
    }

    private static int notesOffset(byte[] bytes) {
        if (bytes.length < 20) return -1;
        ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int start = header.getInt(16);
        if (header.getInt(0) != 2 || start < 20 || bytes.length - start != 256) return -1;
        for (int i = start; i < bytes.length; i++) if (bytes[i] == 0) return start;
        return -1;
    }

    static String notes(byte[] bytes) {
        int start = notesOffset(bytes);
        if (start < 0) return null;
        int end = start;
        while (bytes[end] != 0) end++;
        return new String(bytes, start, end-start, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    static void setNotes(byte[] bytes, String text) {
        int start = notesOffset(bytes);
        if (start < 0) throw new IllegalArgumentException("Unsupported notes layout.");
        String normalized = text.replace("\r\n","\n").replace("\n","\r\n");
        java.nio.charset.Charset charset = java.nio.charset.StandardCharsets.ISO_8859_1;
        if (!charset.newEncoder().canEncode(normalized) || normalized.indexOf(0) >= 0)
            throw new IllegalArgumentException("Use Latin-1 text without null characters.");
        byte[] replacement = normalized.getBytes(charset);
        if (replacement.length > 255) throw new IllegalArgumentException("Map notes exceed 255 bytes.");
        System.arraycopy(replacement, 0, bytes, start, replacement.length);
        bytes[start + replacement.length] = 0;
    }

    private String describe() {
        requireRange(0, 20);
        if (data.getInt(0) != 2) throw new IllegalArgumentException("Unsupported PVM version.");
        int directory = data.getInt(8);
        requireRange(directory, 8);
        int count = data.getInt(directory);
        if (count < 1 || count > 256) throw new IllegalArgumentException("Unsupported PVM directory.");
        int entries = data.getInt(directory + 4);
        requireRange(entries, 16 * count);
        StringBuilder out = new StringBuilder("PVM tables: ").append(count);
        for (int i = 0; i < count; i++) {
            int entry = entries + i * 16;
            int channel = data.get(entry + 3) & 255;
            requireRange(fileOffset(entry + 12), 1);
            String label = channel>=0xd0 && channel<=0xd3 ? "Fuel "+(channel-0xcf) :
                    channel==0x7c||channel==0x7d ? "Target AFR "+(channel-0x7b) :
                    channel==0x7e||channel==0x7f ? "Trim "+(channel-0x7d) : "Table";
            boolean tpsRpm=(data.get(fileOffset(entry+4)+1)&255)==0xc5 && (data.get(fileOffset(entry+8)+1)&255)==0x1c;
            out.append("\n\n").append(tpsRpm?"TPS × RPM · ":"").append(label);
            out.append(String.format(Locale.ROOT,"\nTable %d · ID %02X\n", i + 1, channel));
            out.append(axis(fileOffset(entry + 4))).append('\n');
            out.append(axis(fileOffset(entry + 8)));
        }
        return out.toString();
    }
}

