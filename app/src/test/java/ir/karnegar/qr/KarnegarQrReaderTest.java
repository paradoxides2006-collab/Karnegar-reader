package ir.karnegar.qr;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class KarnegarQrReaderTest {

    private byte[] readResourceBytes(String name) throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(name)) {
            assertNotNull("Missing test resource: " + name, in);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private List<String> readResourceLines(String name) throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(name)) {
            assertNotNull("Missing test resource: " + name, in);
            BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            List<String> lines = new ArrayList<>();
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    lines.add(line);
                }
            }
            return lines;
        }
    }

    @Test
    public void testAllKarnegarProtocols() throws Exception {
        byte[] expected = readResourceBytes("example.json");
        List<String> frames = readResourceLines("frames.txt");
        KarnegarQrReader r = new KarnegarQrReader();

        Collections.reverse(frames);
        for (String f : frames) {
            assertTrue(r.accept(f));
            assertFalse(r.accept(f));
        }
        assertTrue(r.complete());
        assertEquals(0, r.missing().length);
        assertArrayEquals(expected, r.finish());

        // Verify SHA-256 mismatch detection
        r.reset();
        String zeroHash = String.join("", Collections.nCopies(64, "0"));
        for (String f : frames) {
            r.accept(f.replaceFirst("KGD1:[0-9a-f]{64}", "KGD1:" + zeroHash));
        }
        try {
            r.finish();
            fail("Expected IOException for SHA-256 mismatch");
        } catch (IOException expectedEx) {
            // expected
        }

        // Verify all 4 KGB2 backup variants (Brotli/GZIP x Encrypted/Plain)
        for (String tag : new String[]{"KGB2BE", "KGB2BP", "KGB2GE", "KGB2GP"}) {
            r.reset();
            List<String> parts = readResourceLines(tag + ".txt");
            Collections.reverse(parts);
            for (String part : parts) {
                assertTrue(r.accept(part));
                assertFalse(r.accept(part));
            }
            assertTrue(r.backup());
            assertTrue(r.complete());
            assertEquals(tag.endsWith("E"), r.encrypted());

            if (r.encrypted()) {
                try {
                    r.finish("wrong".toCharArray());
                    fail("Expected IOException for wrong password on " + tag);
                } catch (IOException expectedEx) {
                    // expected; reader should stay usable without reset
                }
            }
            assertArrayEquals(expected, r.finish("Karnegar-1234".toCharArray()));
        }
    }
}
