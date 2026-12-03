package de.neitzel.weirdx.core;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/** Bounded X11 11.0 setup for one private MIT-MAGIC-COOKIE-1 connection. */
public final class Setup {
    /** Name of the only accepted authorization protocol. */
    private static final byte[] METHOD = "MIT-MAGIC-COOKIE-1".getBytes(StandardCharsets.US_ASCII);
    /** Wire size with fixed padded method and 128-bit cookie. */
    public static final int SIZE = 48;

    /** Static protocol operations only. */
    private Setup() {}

    /** Validates a stream before allocating display resources and rebuilds the authenticated setup.
     * @param in untrusted X11 stream
     * @param expected cookie for this admission boundary
     * @param replacement independently generated cookie for the next boundary
     * @return canonical setup in the original byte order
     * @throws IOException on invalid or incomplete setup
     */
    public static byte[] authorize(DataInputStream in, byte[] expected, byte[] replacement) throws IOException {
        byte[] header = new byte[12];
        in.readFully(header);
        ByteBuffer fields = ByteBuffer.wrap(header).order(order(header[0]));
        if (fields.getShort(2) != 11 || fields.getShort(4) != 0
                || fields.getShort(6) != METHOD.length || fields.getShort(8) != 16
                || expected.length != 16 || replacement.length != 16) {
            throw new IOException("X11 setup rejected");
        }
        byte[] method = new byte[20];
        in.readFully(method);
        byte[] cookie = new byte[16];
        try {
            in.readFully(cookie);
            if (!Arrays.equals(method, 0, METHOD.length, METHOD, 0, METHOD.length)
                    || !MessageDigest.isEqual(cookie, expected)) {
                throw new IOException("X11 setup rejected");
            }
            // X11 marks these bytes unused; normalize them at the trust boundary.
            header[1] = header[10] = header[11] = 0;
            Arrays.fill(method, METHOD.length, method.length, (byte) 0);
            return ByteBuffer.allocate(SIZE).put(header).put(method).put(replacement).array();
        } finally {
            Arrays.fill(cookie, (byte) 0);
        }
    }

    /** Validates the helper-side cookie without retaining a translated setup. */
    public static void verify(DataInputStream in, byte[] cookie) throws IOException {
        Arrays.fill(authorize(in, cookie, cookie), (byte) 0);
    }

    /** @param marker first byte of a setup
     * @return requested byte order
     * @throws IOException on unknown marker
     */
    public static ByteOrder order(byte marker) throws IOException {
        return switch (marker) {
            case 'B' -> ByteOrder.BIG_ENDIAN;
            case 'l' -> ByteOrder.LITTLE_ENDIAN;
            default -> throw new IOException("Invalid X11 byte order");
        };
    }
}
