package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.core.DisplayProtocol.*;

import de.neitzel.weirdx.core.Setup;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/**
 * Private pipe dispatcher and JavaFX presentation entry point. Each process owns a single display.
 */
public final class DisplayHelper {
    /** Runs only as a child process. */
    private DisplayHelper() {}

    /** Serves the private process pipes until the parent closes stdin. */
    public static void main(String[] args) throws IOException {
        try {
            serve(
                    new DataInputStream(new BufferedInputStream(System.in)),
                    new DataOutputStream(new BufferedOutputStream(System.out)),
                    true);
        } finally {
            FxScreen.shutdown();
        }
    }

    /** Dispatches authenticated clients one complete, bounded frame at a time. */
    static void serve(DataInputStream in, DataOutputStream out) throws IOException {
        serve(in, out, false);
    }

    /** Serializes bounded requests and native input with the shared display model. */
    private static void serve(DataInputStream in, DataOutputStream out, boolean visible)
            throws IOException {
        int version = in.readInt();
        if (version != VERSION && version != ROOTLESS_VERSION)
            throw new IOException("Unsupported private display protocol");
        byte[] cookie = new byte[16];
        var display = new DisplayState(visible, version == ROOTLESS_VERSION);
        try {
            in.readFully(cookie);
            var clients = new Client[CLIENTS + 1];
            var grabs =
                    new ServerGrab(
                            (slot, request) -> {
                                var client = clients[slot];
                                if (client == null) throw new IOException("Unknown client");
                                display.security.requireLive(slot);
                                display.desktop.beginRequest(slot, ++client.sequence);
                                byte[] reply =
                                        display.reply(
                                                slot,
                                                ByteBuffer.wrap(request).order(client.order),
                                                client.sequence);
                                return display.desktop.eventsAndReply(slot, reply);
                            },
                            slot -> !display.security.restricted(slot));
            byte[] vendor = ("WeirdX-" + UUID.randomUUID()).getBytes(StandardCharsets.US_ASCII);
            out.writeInt(version);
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
                    synchronized (display.desktop) {
                        display.security.expire();
                        grabs.advance();
                        response =
                                switch (type) {
                                    case OPEN -> {
                                        if (length != Setup.SIZE || clients[slot] != null)
                                            throw new IOException("Invalid client open");
                                        display.security.admit(slot, frame, cookie);
                                        var client = new Client(Setup.order(frame[0]));
                                        clients[slot] = client;
                                        display.desktop.open(slot, client.order);
                                        yield screen(
                                                client.order, vendor, slot, display.desktop.root);
                                    }
                                    case REQUEST -> {
                                        var client = clients[slot];
                                        if (client == null) throw new IOException("Unknown client");
                                        display.security.requireLive(slot);
                                        yield grabs.request(slot, frame);
                                    }
                                    case EVENTS -> {
                                        if (length != 0 || clients[slot] == null)
                                            throw new IOException("Invalid event poll");
                                        display.security.requireLive(slot);
                                        byte[] delayed = grabs.poll(slot);
                                        yield delayed.length == 0
                                                ? display.desktop.eventsAndReply(
                                                        slot, VirtualDesktop.EMPTY)
                                                : delayed;
                                    }
                                    case CLOSE -> {
                                        if (length != 0) throw new IOException("Invalid close");
                                        grabs.closed(slot);
                                        display.release(slot);
                                        clients[slot] = null;
                                        yield new byte[0];
                                    }
                                    default -> throw new IOException("Unknown frame type");
                                };
                    }
                } catch (IOException rejected) {
                    if (type != OPEN) {
                        synchronized (display.desktop) {
                            grabs.closed(slot);
                            display.release(slot);
                            clients[slot] = null;
                        }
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
            display.security.clear();
        }
    }

    /** Byte order and monotonically advancing X request sequence for one connection. */
    private static final class Client {
        final ByteOrder order;
        int sequence;

        Client(ByteOrder order) {
            this.order = order;
        }
    }

    /**
     * Encodes the X11 setup success, one TrueColor visual and a 24-bit root.
     *
     * @param order requested byte order
     * @param vendor anonymous per-process identifier visible through Xlib
     * @return complete padded setup success
     */
    private static byte[] screen(
            ByteOrder order, byte[] vendor, int slot, VirtualDesktop.Window root) {
        int vendorSize = (vendor.length + 3) & ~3;
        var b = ByteBuffer.allocate(8 + 32 + vendorSize + 16 + 40 + 8 + 24 + 8).order(order);
        b.put((byte) 1)
                .put((byte) 0)
                .putShort((short) 11)
                .putShort((short) 0)
                .putShort((short) ((b.capacity() - 8) / 4));
        b.putInt(1).putInt(slot << 21).putInt(0x1fffff).putInt(0);
        b.putShort((short) vendor.length).putShort((short) REQUEST_UNITS);
        b.put(new byte[] {1, 2, 0, 0, 32, 32, 8, (byte) 255, 0, 0, 0, 0});
        b.put(vendor).position(40 + vendorSize);
        b.put(new byte[] {1, 1, 32, 0, 0, 0, 0, 0, 24, 32, 32, 0, 0, 0, 0, 0});
        b.putInt(DisplayState.ROOT)
                .putInt(TrueColor.DEFAULT_MAP)
                .putInt(0xffffff)
                .putInt(0)
                .putInt(0);
        b.putShort((short) root.width())
                .putShort((short) root.height())
                .putShort((short) (root.width() * 254 / 960))
                .putShort((short) (root.height() * 254 / 960));
        b.putShort((short) 1)
                .putShort((short) 1)
                .putInt(TrueColor.VISUAL)
                .put(new byte[] {0, 0, 24, 2});
        b.put((byte) 24).put((byte) 0).putShort((short) 1).putInt(0);
        b.putInt(TrueColor.VISUAL)
                .put((byte) 4)
                .put((byte) 8)
                .putShort((short) 256)
                .putInt(0xff0000)
                .putInt(0xff00)
                .putInt(0xff)
                .putInt(0);
        b.put(new byte[] {1, 0, 0, 0, 0, 0, 0, 0});
        return b.array();
    }
}
