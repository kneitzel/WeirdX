package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.core.DisplayProtocol.CLIENTS;
import static de.neitzel.weirdx.core.DisplayProtocol.REQUEST_UNITS;

import de.neitzel.weirdx.core.Setup;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Serializes display requests and native input independently of the client transport. */
final class DisplaySession {
    /** Display resources, authorization and presentation. */
    private final DisplayState display;

    /** Each admitted client owns its slot until transport cleanup completes. */
    private final Client[] clients = new Client[CLIENTS + 1];

    /** Bounded scheduling for clients temporarily blocked by a server grab. */
    private final ServerGrab grabs;

    /** Per-display identifier visible to X11 clients. */
    private final byte[] vendor = ("WeirdX-" + UUID.randomUUID()).getBytes(StandardCharsets.US_ASCII);

    /** Creates one virtual display. */
    DisplaySession(boolean visible, boolean rootless) {
        this(visible, rootless, KeyboardConfiguration.LEGACY);
    }

    /**
     * Creates one virtual display with its keyboard policy.
     * @param visible enables local stage presentation
     * @param rootless uses separate stages for managed windows
     * @param keyboard keyboard policy for the lifetime of the display
     */
    DisplaySession(boolean visible, boolean rootless, KeyboardConfiguration keyboard) {
        display = new DisplayState(visible, rootless, keyboard);
        grabs = new ServerGrab(this::execute, slot -> !display.security.restricted(slot));
    }

    /** Authenticates one connection and builds its X11 setup reply. */
    byte[] open(int slot, byte[] setup, byte[] cookie, boolean restricted) throws IOException {
        synchronized (display.desktop) {
            advance();
            if (setup.length != Setup.SIZE || clients[slot] != null)
                throw new IOException("Invalid client open");
            display.security.admit(slot, setup, cookie, restricted);
            var client = new Client(Setup.order(setup[0]));
            clients[slot] = client;
            display.desktop.open(slot, client.order);
            return screen(client.order, vendor, slot, display.desktop.root);
        }
    }

    /** Advances pending state and dispatches a complete request in wire order. */
    byte[] request(int slot, byte[] request) throws IOException {
        synchronized (display.desktop) {
            advance();
            display.security.requireLive(slot);
            return grabs.request(slot, request);
        }
    }

    /** Drains pending replies and native events with the same ordering as request processing. */
    byte[] events(int slot) throws IOException {
        synchronized (display.desktop) {
            advance();
            if (clients[slot] == null) throw new IOException("Unknown client");
            display.security.requireLive(slot);
            byte[] delayed = grabs.poll(slot);
            return delayed.length == 0 ? display.desktop.eventsAndReply(slot, VirtualDesktop.EMPTY) : delayed;
        }
    }

    /** Retires the client and releases its authorization and display resources. */
    void close(int slot) {
        synchronized (display.desktop) {
            grabs.closed(slot);
            display.release(slot);
            clients[slot] = null;
        }
    }

    /** Clears any unused authorizations when the display terminates. */
    void clear() {
        synchronized (display.desktop) {
            display.security.clear();
        }
    }

    /** Applies bounded timers and deferred requests while holding the display monitor. */
    private void advance() {
        display.security.expire();
        grabs.advance();
    }

    /** Dispatches a live client request and collects its ordered wire output. */
    private byte[] execute(int slot, byte[] request) throws IOException {
        var client = clients[slot];
        if (client == null) throw new IOException("Unknown client");
        display.security.requireLive(slot);
        display.desktop.beginRequest(slot, ++client.sequence);
        byte[] reply = display.reply(slot, ByteBuffer.wrap(request).order(client.order), client.sequence);
        return display.desktop.eventsAndReply(slot, reply);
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
