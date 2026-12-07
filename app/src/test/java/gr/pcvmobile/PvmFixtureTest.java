package gr.pcvmobile;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import gr.pcvmobile.map.PcvMap;
import gr.pcvmobile.map.PvmFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;

/**
 * Optional check against a real .pvm saved by the official software. Private maps
 * are not committed; point PCV_PVM_FIXTURE at one to run it locally.
 */
public class PvmFixtureTest {
    @Test
    public void realFileRoundTripsByteForByte() throws Exception {
        String p = System.getenv("PCV_PVM_FIXTURE");
        assumeTrue(p != null && !p.isEmpty());
        Path path = Paths.get(p);
        assumeTrue(Files.exists(path));
        byte[] f = Files.readAllBytes(path);
        PcvMap m = PvmFile.read(f);
        assertArrayEquals(f, PvmFile.write(m));
        PcvMap.Table fuel = m.tables.get(0);
        assertEquals(PcvMap.Kind.FUEL, fuel.kind());
        System.out.println("Fixture: " + m.tables.size() + " tables, notes: " + m.notesText().replace("\n", " | "));
    }
}
