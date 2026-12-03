package de.neitzel.weirdx.core;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Exercises both client wire orders and rejects invalid setup before admission. */
class SetupTest {
    /** Tests translation, every truncation point, invalid fields, and a cookie from another display. */
    @ParameterizedTest @ValueSource(bytes = {'l', 'B'})
    void checksSetup(byte marker) throws IOException {
        byte[] expected = new byte[16];
        byte[] replacement = new byte[16];
        Arrays.fill(replacement, (byte) 73);
        byte[] wire = ByteBuffer.allocate(48).order(Setup.order(marker))
                .put(marker).put((byte) 0).putShort((short) 11).putShort((short) 0)
                .putShort((short) 18).putShort((short) 16).putShort((short) 0)
                .put("MIT-MAGIC-COOKIE-1".getBytes(StandardCharsets.US_ASCII))
                .putShort((short) 0).put(expected).array();
        assertArrayEquals(replacement, Arrays.copyOfRange(translate(wire, expected, replacement), 32, 48));
        wire[19 + 12] = (byte) 0xff; // Unused method padding is normalized across the boundary.
        assertEquals(0, translate(wire, expected, replacement)[31]);
        for (int n = 0; n < wire.length; n++) {
            byte[] partial = Arrays.copyOf(wire, n);
            assertThrows(IOException.class, () -> translate(partial, expected, replacement));
        }
        for (int offset : new int[]{0, 2, 4, 6, 8, 12, 32}) {
            byte[] invalid = wire.clone();
            invalid[offset] ^= 0x40;
            assertThrows(IOException.class, () -> translate(invalid, expected, replacement));
        }
        assertThrows(IOException.class, () -> translate(wire, replacement, expected));
    }

    /** Runs admission on an in-memory wire frame. */
    private byte[] translate(byte[] wire, byte[] expected, byte[] replacement) throws IOException {
        var fragments = new ByteArrayInputStream(wire) {
            @Override public synchronized int read(byte[] dst, int offset, int length) {
                return super.read(dst, offset, Math.min(1, length));
            }
        };
        return Setup.authorize(new DataInputStream(fragments), expected, replacement);
    }
}
