package de.neitzel.weirdx.helper;

import de.neitzel.weirdx.core.Setup;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/** Pipe-only, headless Xlib roundtrip fixture. One process owns one display identity. */
public final class DisplayHelper {
    /** Runs only as a child process. */
    private DisplayHelper() {}

    /** Reads a bootstrap cookie then bounded frames from inherited stdin, replies on stdout.
     * Zero-length input ends the current X client. EOF terminates the display.
     * @param args unused
     * @throws IOException on truncated or invalid private IPC
     */
    public static void main(String[] args) throws IOException {
        var in = new DataInputStream(new BufferedInputStream(System.in));
        var out = new DataOutputStream(new BufferedOutputStream(System.out));
        byte[] cookie = in.readNBytes(16);
        if (cookie.length != 16) return;
        byte[] vendor = ("WeirdX-" + UUID.randomUUID()).getBytes(StandardCharsets.US_ASCII);
        ByteOrder order = null;
        int sequence = 0;
        try {
            while (true) {
                int length;
                try { length = in.readInt(); } catch (EOFException end) { return; }
                if (length == 0) {
                    order = null;
                    sequence = 0;
                    continue;
                }
                if (length < 4 || length > 65535 * 4 || (order == null && length != Setup.SIZE))
                    throw new IOException("Invalid IPC frame");
                byte[] frame = new byte[length];
                in.readFully(frame);
                byte[] result;
                if (order == null) {
                    try {
                        Setup.authorize(new DataInputStream(new ByteArrayInputStream(frame)), cookie, cookie);
                        order = Setup.order(frame[0]);
                        result = screen(order, vendor);
                    } finally {
                        Arrays.fill(frame, (byte) 0);
                    }
                } else {
                    result = reply(ByteBuffer.wrap(frame).order(order), ++sequence);
                }
                out.writeInt(result.length);
                out.write(result);
                out.flush();
            }
        } finally {
            Arrays.fill(cookie, (byte) 0);
        }
    }

    /** Encodes the X11 setup success, one TrueColor visual and a 24-bit root.
     * @param order requested byte order
     * @param vendor anonymous per-process identifier visible through Xlib
     * @return complete padded setup success
     */
    private static byte[] screen(ByteOrder order, byte[] vendor) {
        int vendorSize = (vendor.length + 3) & ~3;
        var b = ByteBuffer.allocate(8 + 32 + vendorSize + 8 + 40 + 8 + 24).order(order);
        b.put((byte) 1).put((byte) 0).putShort((short) 11).putShort((short) 0)
                .putShort((short) ((b.capacity()-8)/4));
        b.putInt(1).putInt(0x200000).putInt(0x1fffff).putInt(0);
        b.putShort((short) vendor.length).putShort((short) 65535);
        b.put(new byte[]{1,1,0,0,32,32,8,(byte)255,0,0,0,0});
        b.put(vendor).position(40 + vendorSize);
        b.put(new byte[]{24,32,32,0,0,0,0,0});
        b.putInt(1).putInt(2).putInt(0xffffff).putInt(0).putInt(0);
        b.putShort((short) 640).putShort((short) 480).putShort((short) 170).putShort((short) 127);
        b.putShort((short) 1).putShort((short) 1).putInt(3).put(new byte[]{0,0,24,1});
        b.put((byte) 24).put((byte) 0).putShort((short) 1).putInt(0);
        b.putInt(3).put((byte) 4).put((byte) 8).putShort((short) 256)
                .putInt(0xff0000).putInt(0xff00).putInt(0xff).putInt(0);
        return b.array();
    }

    /** Responds to Xlib's initial capability queries and GetInputFocus roundtrip.
     * @param request complete bounded wire request
     * @param sequence sequence number within this client connection
     * @return wire response, or an empty array for requests without replies
     * @throws IOException if the request length disagrees with framing
     */
    private static byte[] reply(ByteBuffer request, int sequence) throws IOException {
        int opcode = Byte.toUnsignedInt(request.get(0));
        if (Short.toUnsignedInt(request.getShort(2)) * 4 != request.capacity())
            throw new IOException("Invalid X request frame");
        var b = ByteBuffer.allocate(32).order(request.order());
        b.put(0, (byte) 1).putShort(2, (short) sequence);
        switch (opcode) {
            case 43 -> b.putInt(8, 1); // GetInputFocus: root
            case 98, 20 -> { } // No extensions or root properties in this fixture.
            case 55, 60, 127 -> { return new byte[0]; } // Xlib default GC lifecycle and NoOp
            default -> b.put(0, (byte) 0).put(1, (byte) 1).put(10, (byte) opcode);
        }
        return b.array();
    }
}
