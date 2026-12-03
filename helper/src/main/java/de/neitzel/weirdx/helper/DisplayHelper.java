package de.neitzel.weirdx.helper;

import de.neitzel.weirdx.core.Setup;
import static de.neitzel.weirdx.core.DisplayProtocol.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/** Pipe-only, headless Xlib roundtrip fixture. One process owns one display identity. */
public final class DisplayHelper {
    /** Runs only as a child process. */
    private DisplayHelper() {}

    /** Serves the private process pipes until the parent closes stdin. */
    public static void main(String[] args) throws IOException {
        serve(new DataInputStream(new BufferedInputStream(System.in)),
                new DataOutputStream(new BufferedOutputStream(System.out)));
    }

    /** Dispatches authenticated clients one complete, bounded frame at a time. */
    static void serve(DataInputStream in, DataOutputStream out) throws IOException {
        if (in.readInt() != VERSION) throw new IOException("Unsupported private display protocol");
        byte[] cookie = new byte[16];
        try {
            in.readFully(cookie);
            var display = new DisplayState();
            var clients = new Client[CLIENTS + 1];
            byte[] vendor = ("WeirdX-" + UUID.randomUUID()).getBytes(StandardCharsets.US_ASCII);
            out.writeInt(VERSION);
            out.flush();
            int type;
            while ((type = in.read()) != -1) {
                int slot = in.readUnsignedByte();
                int length = in.readInt();
                if (slot < 1 || slot > CLIENTS || length < 0 || length > FRAME_BYTES)
                    throw new IOException("Invalid private display framing");
                byte[] frame = new byte[length];
                in.readFully(frame);
                byte[] response;
                try {
                    response = switch (type) {
                        case OPEN -> {
                            if (length != Setup.SIZE || clients[slot] != null)
                                throw new IOException("Invalid client open");
                            Setup.verify(new DataInputStream(new ByteArrayInputStream(frame)), cookie);
                            var client = new Client(Setup.order(frame[0]));
                            clients[slot] = client;
                            yield screen(client.order, vendor, slot);
                        }
                        case REQUEST -> {
                            var client = clients[slot];
                            if (client == null) throw new IOException("Unknown client");
                            yield display.reply(slot, ByteBuffer.wrap(frame).order(client.order), ++client.sequence);
                        }
                        case CLOSE -> {
                            if (length != 0) throw new IOException("Invalid close");
                            display.release(slot);
                            clients[slot] = null;
                            yield new byte[0];
                        }
                        default -> throw new IOException("Unknown frame type");
                    };
                } catch (IOException rejected) {
                    if (type != OPEN) {
                        display.release(slot);
                        clients[slot] = null;
                    }
                    response = null;
                } finally {
                    if (type == OPEN) Arrays.fill(frame, (byte) 0);
                }
                out.writeInt(response == null ? REJECTED : response.length);
                if (response != null) out.write(response);
                out.flush();
            }
        } finally {
            Arrays.fill(cookie, (byte) 0);
        }
    }

    /** Byte order and monotonically advancing X request sequence for one connection. */
    private static final class Client {
        final ByteOrder order;
        int sequence;
        Client(ByteOrder order) { this.order = order; }
    }

    /** Encodes the X11 setup success, one TrueColor visual and a 24-bit root.
     * @param order requested byte order
     * @param vendor anonymous per-process identifier visible through Xlib
     * @return complete padded setup success
     */
    private static byte[] screen(ByteOrder order, byte[] vendor, int slot) {
        int vendorSize = (vendor.length + 3) & ~3;
        var b = ByteBuffer.allocate(8 + 32 + vendorSize + 8 + 40 + 8 + 24).order(order);
        b.put((byte) 1).put((byte) 0).putShort((short) 11).putShort((short) 0)
                .putShort((short) ((b.capacity()-8)/4));
        b.putInt(1).putInt(slot << 21).putInt(0x1fffff).putInt(0);
        b.putShort((short) vendor.length).putShort((short) REQUEST_UNITS);
        b.put(new byte[]{1,1,0,0,32,32,8,(byte)255,0,0,0,0});
        b.put(vendor).position(40 + vendorSize);
        b.put(new byte[]{24,32,32,0,0,0,0,0});
        b.putInt(DisplayState.ROOT).putInt(2).putInt(0xffffff).putInt(0).putInt(0);
        b.putShort((short) 640).putShort((short) 480).putShort((short) 170).putShort((short) 127);
        b.putShort((short) 1).putShort((short) 1).putInt(3).put(new byte[]{0,0,24,1});
        b.put((byte) 24).put((byte) 0).putShort((short) 1).putInt(0);
        b.putInt(3).put((byte) 4).put((byte) 8).putShort((short) 256)
                .putInt(0xff0000).putInt(0xff00).putInt(0xff).putInt(0);
        return b.array();
    }

}
