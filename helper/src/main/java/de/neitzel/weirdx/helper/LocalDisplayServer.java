package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.core.DisplayProtocol.CLIENTS;
import static de.neitzel.weirdx.core.DisplayProtocol.FRAME_BYTES;
import static de.neitzel.weirdx.core.DisplayProtocol.SETUPS;
import static de.neitzel.weirdx.core.DisplayProtocol.TIMEOUT_SECONDS;

import de.neitzel.weirdx.core.Setup;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Serves standard X11 streams on one local filesystem socket. */
public final class LocalDisplayServer {
    /** A connection takes a slot until both of its I/O threads finish. */
    private final SocketChannel[] clients = new SocketChannel[CLIENTS + 1];

    /** Limits peers still establishing their X11 credentials. */
    private final Semaphore setups = new Semaphore(SETUPS);

    /** Enforces deadlines on incomplete requests and blocked output. */
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("X11 deadlines").factory());

    /** Shared server state, owned by this process. */
    private final DisplaySession display;

    /** The startup authorization, replaced on each process start. */
    private final byte[] cookie;

    /** Whether the startup authorization grants restricted X11 permissions. */
    private final boolean restricted;

    /**
     * Creates the server and its display with no network listener.
     * @param cookie local startup authorization
     * @param restricted grants restricted permissions to the startup authorization
     * @param visible enables local stage presentation
     * @param rootless uses separate stages for managed windows
     * @param keyboard immutable settings of this display's keyboard adapter
     */
    private LocalDisplayServer(byte[] cookie, boolean restricted, boolean visible, boolean rootless,
            KeyboardConfiguration keyboard) {
        this.cookie = cookie;
        this.restricted = restricted;
        display = new DisplaySession(visible, rootless, keyboard);
        deadlines.setRemoveOnCancelPolicy(true);
    }

    /**
     * Exposes a single display on the specified Unix-domain socket until stopped.
     *
     * @param socket new filesystem socket path in a directory controlled by the caller
     * @param cookie 16-byte startup authorization
     * @param restricted grants restricted permissions to the startup authorization
     * @param visible enables JavaFX presentation
     * @param rootless presents independent top-level windows
     * @param watchParent exits when the process input stream closes
     * @throws IOException if the server cannot bind or accept connections
     */
    public static void serve(Path socket, byte[] cookie, boolean restricted, boolean visible,
            boolean rootless, boolean watchParent) throws IOException {
        serve(socket, cookie, restricted, visible, rootless, watchParent, null);
    }

    /**
     * Exposes a display after reading the optional version-one keyboard file.
     *
     * @param socket new filesystem socket path in a directory controlled by the caller
     * @param cookie 16-byte startup authorization
     * @param restricted grants restricted permissions to the startup authorization
     * @param visible enables JavaFX presentation
     * @param rootless presents independent top-level windows
     * @param watchParent exits when the process input stream closes
     * @param keyboardConfiguration optional version-one configuration path
     * @throws IOException if configuration cannot be read or the listener cannot bind
     */
    public static void serve(Path socket, byte[] cookie, boolean restricted, boolean visible,
            boolean rootless, boolean watchParent, Path keyboardConfiguration) throws IOException {
        var keyboard = KeyboardConfiguration.read(keyboardConfiguration);
        if (cookie.length != 16) throw new IllegalArgumentException("Expected a 16-byte X11 cookie");
        var server = new LocalDisplayServer(cookie, restricted, visible, rootless, keyboard);
        try (var listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            listener.bind(UnixDomainSocketAddress.of(socket));
            // Install only after a successful bind so we never remove an existing server's path.
            var shutdown = Thread.ofPlatform().unstarted(() -> {
                closeQuietly(listener);
                try { Files.deleteIfExists(socket); } catch (IOException ignored) { }
            });
            Runtime.getRuntime().addShutdownHook(shutdown);
            try {
                if (watchParent) Thread.ofVirtual().name("X11 parent monitor").start(() -> {
                    try { while (System.in.read() != -1) { } }
                    catch (IOException ignored) { }
                    finally { closeQuietly(listener); }
                });
                server.accept(listener);
            } finally {
                closeQuietly(listener);
                try { Runtime.getRuntime().removeShutdownHook(shutdown); }
                catch (IllegalStateException shuttingDown) { /* The hook is already running. */ }
                Files.deleteIfExists(socket);
            }
        } finally {
            server.deadlines.shutdownNow();
            server.display.clear();
            if (visible) FxScreen.shutdown();
        }
    }

    /** Owns the client workers and closes their connections before waiting for them. */
    private void accept(ServerSocketChannel listener) throws IOException {
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                while (listener.isOpen()) {
                    var channel = listener.accept();
                    int slot = acquire(channel);
                    if (slot == 0) channel.close();
                    else workers.execute(() -> client(slot, channel));
                }
            } catch (ClosedChannelException stopped) {
                // The lifetime monitor closed the listener.
            } finally {
                synchronized (this) {
                    for (int slot = 1; slot < clients.length; slot++) {
                        if (clients[slot] != null) closeQuietly(clients[slot]);
                    }
                }
            }
        }
    }

    /** Registers the connection before handing it to a worker. */
    private synchronized int acquire(SocketChannel channel) {
        for (int slot = 1; slot < clients.length; slot++) {
            if (clients[slot] == null) {
                clients[slot] = channel;
                return slot;
            }
        }
        return 0;
    }

    /** Authenticates a client, then handles its requests and spontaneous events. */
    private void client(int slot, SocketChannel channel) {
        Thread events = null;
        boolean opened = false;
        try (channel) {
            var in = new DataInputStream(Channels.newInputStream(channel));
            ByteOrder order;
            if (!setups.tryAcquire()) return;
            try {
                var timeout = deadline(channel);
                byte[] setup;
                try { setup = Setup.read(in); }
                finally { timeout.cancel(false); }
                try {
                    order = Setup.order(setup[0]);
                    byte[] response;
                    try {
                        response = display.open(slot, setup, cookie, restricted);
                        opened = true;
                    } catch (IOException rejected) {
                        write(channel, rejection(order));
                        return;
                    }
                    write(channel, response);
                } finally {
                    Arrays.fill(setup, (byte) 0);
                }
            } finally {
                setups.release();
            }
            Object delivery = new Object();
            events = Thread.ofVirtual().name("X11 events").start(() -> sendEvents(slot, channel, delivery));
            int opcode;
            while ((opcode = in.read()) != -1) {
                byte[] request = readRequest(in, channel, order, opcode);
                synchronized (delivery) {
                    write(channel, display.request(slot, request));
                }
            }
        } catch (IOException disconnected) {
            // A malformed frame, stalled peer or closed socket ends this client.
        } finally {
            if (events != null) {
                events.interrupt();
                waitForEvents(events);
            }
            if (opened) display.close(slot);
            synchronized (this) { clients[slot] = null; }
        }
    }

    /** Waits for the events thread without recycling a live slot. */
    private static void waitForEvents(Thread events) {
        boolean interrupted = false;
        while (events.isAlive()) {
            try { events.join(); }
            catch (InterruptedException stopped) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    /** Writes native input events in order with request replies. */
    private void sendEvents(int slot, SocketChannel channel, Object delivery) {
        try {
            while (channel.isOpen()) {
                Thread.sleep(25);
                synchronized (delivery) {
                    if (channel.isOpen()) write(channel, display.events(slot));
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException disconnected) {
            closeQuietly(channel);
        }
    }

    /** Reads one standard request and applies a timeout only after the client begins sending. */
    private byte[] readRequest(DataInputStream in, SocketChannel channel, ByteOrder order, int opcode)
            throws IOException {
        var timeout = deadline(channel);
        try {
            byte[] header = {(byte) opcode, 0, 0, 0};
            in.readFully(header, 1, 3);
            int size = 4 * Short.toUnsignedInt(ByteBuffer.wrap(header).order(order).getShort(2));
            if (size < header.length || size > FRAME_BYTES) throw new IOException("Invalid X11 request size");
            byte[] request = Arrays.copyOf(header, size);
            in.readFully(request, header.length, size - header.length);
            return request;
        } finally {
            timeout.cancel(false);
        }
    }

    /** Builds a standard setup failure in the client's byte order. */
    private static byte[] rejection(ByteOrder order) {
        byte[] reason = "Authorization rejected".getBytes(StandardCharsets.US_ASCII);
        int words = (reason.length + 3) / 4;
        return ByteBuffer.allocate(8 + 4 * words).order(order)
                .put((byte) 0).put((byte) reason.length).putShort((short) 11).putShort((short) 0)
                .putShort((short) words).put(reason).array();
    }

    /** Writes bytes without taking the stream adapter's blocking read lock. */
    private void write(SocketChannel channel, byte[] data) throws IOException {
        if (data.length == 0) return;
        var timeout = deadline(channel);
        try {
            var buffer = ByteBuffer.wrap(data);
            while (buffer.hasRemaining()) channel.write(buffer);
        } finally {
            timeout.cancel(false);
        }
    }

    /** Interrupts timed-out operations by closing only the participating socket. */
    private ScheduledFuture<?> deadline(SocketChannel channel) {
        return deadlines.schedule(() -> closeQuietly(channel), TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /** Releases a channel during cancellation or shutdown. */
    private static void closeQuietly(java.nio.channels.Channel channel) {
        try { channel.close(); } catch (IOException ignored) { }
    }
}
