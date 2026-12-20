package de.neitzel.weirdx.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Exercises the standalone CLI and its local X11 stream without a display server. */
@Timeout(20)
class StandaloneSocketTest {
    /** Authorization data used exclusively by the disposable test processes. */
    private static final byte[] COOKIE = HexFormat.of().parseHex("00112233445566778899aabbccddeeff");

    /** X11 authorization protocol name shared by the test client and Xauthority file. */
    private static final byte[] AUTH_NAME = "MIT-MAGIC-COOKIE-1".getBytes(StandardCharsets.US_ASCII);

    /** Holds one temporary socket and its Xauthority file per test. */
    @TempDir Path temp;

    /** The startup cookie authenticates, while a different cookie receives a setup failure. */
    @Test
    void acceptsMatchingCookieAndRejectsAnother() throws Exception {
        try (var server = start(); var wrong = server.connect()) {
            assertEquals(0, wrong.setup(new byte[16]).get(0));
            assertEquals(-1, wrong.input.read());
            try (var client = server.connect()) {
                client.authenticate();
                client.focusRoundTrip();
            }
        }
    }

    /** A restricted startup cookie permits a normal session with restricted extension discovery. */
    @Test
    void restrictedStartupCookieHidesSecurityManagement() throws Exception {
        try (var server = start(); var client = server.connect()) {
            client.authenticate();
            assertEquals(1, client.securityExtensionPresent());
        }
        try (var server = start("--untrusted"); var client = server.connect()) {
            client.authenticate();
            assertEquals(0, client.securityExtensionPresent());
            client.focusRoundTrip();
        }
    }

    /** After a client disconnects its resource ID base becomes available to a new client. */
    @Test
    void disconnectReleasesClientSlot() throws Exception {
        try (var server = start()) {
            int releasedBase;
            try (var first = server.connect()) {
                releasedBase = first.authenticate().getInt(12);
                first.focusRoundTrip();
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            do {
                try (var next = server.connect()) {
                    if (next.authenticate().getInt(12) == releasedBase) {
                        next.focusRoundTrip();
                        return;
                    }
                }
                Thread.sleep(25);
            } while (System.nanoTime() < deadline);
            throw new AssertionError("The disconnected client's resource ID base was never reused");
        }
    }

    /** A started request has a deadline and other clients can continue using the display. */
    @Test
    void partialRequestExpiresWithoutClosingPeer() throws Exception {
        try (var server = start(); var incomplete = server.connect()) {
            incomplete.authenticate();
            try (var peer = server.connect()) {
                peer.authenticate();
                var header = request(43, 4).array();
                long started = System.nanoTime();
                incomplete.output.write(header, 0, 1);
                peer.focusRoundTrip();
                assertEquals(-1, incomplete.input.read());
                assertTrue(System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(3),
                        "The server closed the client before its request deadline");
                peer.focusRoundTrip();
            }
        }
    }

    /** Parent EOF ends the process, closes active sessions and unlinks the socket. */
    @Test
    void stdinEofStopsServerAndRemovesSocket() throws Exception {
        try (var server = start(); var client = server.connect()) {
            client.authenticate();
            server.stop();
            assertEquals(-1, client.input.read());
            assertFalse(Files.exists(server.socket()));
        }
    }

    /** Property events from a second client and focus replies share an ordered stream. */
    @Test
    void repliesAndEventsStayFramedAndOrdered() throws Exception {
        try (var server = start(); var reader = server.connect()) {
            ByteBuffer setup = reader.authenticate();
            int vendorSize = (Short.toUnsignedInt(setup.getShort(24)) + 3) & ~3;
            int root = setup.getInt(40 + vendorSize + 8 * Byte.toUnsignedInt(setup.get(29)));
            reader.send(request(2, 16).putInt(4, root).putInt(8, 1 << 11).putInt(12, 1 << 22));
            reader.focusRoundTrip();
            try (var writer = server.connect()) {
                writer.authenticate();
                writer.send(propertyChange(root, 39));
                checkPropertyEvent(reader.message(), root, 39);

                int count = 24;
                for (int i = 0; i < count; i++) {
                    reader.send(request(43, 4));
                    writer.send(propertyChange(root, 37 + 2 * (i % 2)));
                }
                int replies = 0;
                int events = 0;
                int lastSequence = 2;
                for (int i = 0; i < count * 2; i++) {
                    ByteBuffer message = reader.message();
                    int sequence = Short.toUnsignedInt(message.getShort(2));
                    assertTrue(lastSequence <= sequence && sequence <= count + 2, "Unexpected sequence " + sequence);
                    lastSequence = sequence;
                    if (message.get(0) == 1) {
                        assertEquals(0, message.getInt(4), "GetInputFocus has no additional reply data");
                        assertEquals(2 + ++replies, sequence);
                    } else {
                        checkPropertyEvent(message, root, 37 + 2 * (events % 2));
                        events++;
                    }
                }
                assertEquals(count, replies);
                assertEquals(count, events);
            }
        }
    }

    /** Assembles a big-endian X11 request header with its length in four-byte units. */
    private static ByteBuffer request(int opcode, int size) {
        return ByteBuffer.allocate(size).put(0, (byte) opcode).putShort(2, (short) (size / 4));
    }

    /** Replaces a single CARDINAL value on the test display. */
    private static ByteBuffer propertyChange(int window, int atom) {
        return request(18, 28).putInt(4, window).putInt(8, atom).putInt(12, 6)
                .put(16, (byte) 32).putInt(20, 1).putInt(24, 42);
    }

    /** Checks the type, destination and atom of a PropertyNotify frame. */
    private static void checkPropertyEvent(ByteBuffer event, int window, int atom) {
        assertEquals(28, event.get(0));
        assertEquals(window, event.getInt(4));
        assertEquals(atom, event.getInt(8));
        assertEquals(0, event.get(16), "PropertyNewValue");
    }

    /** Writes a local Xauthority entry and starts the actual CLI with stdin monitoring. */
    private Server start(String... options) throws IOException {
        Path authority = temp.resolve("auth");
        try (var data = new DataOutputStream(Files.newOutputStream(authority))) {
            entry(data, "", "", AUTH_NAME, COOKIE);
        }
        return launch(authority, options);
    }

    /**
     * Starts the CLI with the fixture authority.
     * @param authority test-only file
     * @param options additional launcher options
     * @return bounded child process
     * @throws IOException if launching fails
     */
    private Server launch(Path authority, String... options) throws IOException {
        Path socket = temp.resolve("X");
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                Main.class.getName(), "--socket", socket.toString(), "--authority", authority.toString(),
                "--headless", "--exit-on-stdin-eof"));
        command.addAll(List.of(options));
        var process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        return new Server(socket, process);
    }

    /** Owns one CLI child and exposes its readiness, client connections and shutdown. */
    private record Server(Path socket, Process process) implements AutoCloseable {
        /** Waits for the local socket to be bound before opening a client stream. */
        Client connect() throws IOException, InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            var address = UnixDomainSocketAddress.of(socket);
            while (process.isAlive() && System.nanoTime() < deadline) {
                if (Files.exists(socket)) {
                    try {
                        return new Client(SocketChannel.open(address));
                    } catch (ConnectException notListeningYet) {
                        // The socket pathname can appear before the listener accepts connections.
                    }
                }
                Thread.sleep(20);
            }
            throw new IOException("Standalone server did not accept connections on " + socket);
        }

        /** Closes the parent pipe and waits for a successful, bounded shutdown. */
        void stop() throws IOException, InterruptedException {
            process.getOutputStream().close();
            assertTrue(process.waitFor(5, TimeUnit.SECONDS), "Standalone server did not exit after stdin EOF");
            assertEquals(0, process.exitValue());
        }

        /** Reaps the child even if a test assertion fails. */
        @Override public void close() throws IOException, InterruptedException {
            try {
                stop();
            } finally {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    process.waitFor(3, TimeUnit.SECONDS);
                }
            }
        }
    }

    /** Reads and writes just the X11 messages needed for the socket contract. */
    private static final class Client implements AutoCloseable {
        /** Connected Unix-domain stream owned by this client. */
        private final SocketChannel socket;
        /** Input reads exactly the requested number of bytes from the stream. */
        private final DataInputStream input;
        /** Output writes complete requests or a deliberate prefix. */
        private final DataOutputStream output;

        /** Wraps the connected socket for blocking X11 I/O. */
        Client(SocketChannel socket) {
            this.socket = socket;
            input = new DataInputStream(Channels.newInputStream(socket));
            output = new DataOutputStream(Channels.newOutputStream(socket));
        }

        /** Sends a complete setup and reads the length-prefixed response. */
        ByteBuffer setup(byte[] cookie) throws IOException {
            var request = ByteBuffer.allocate(48).put(0, (byte) 'B').putShort(2, (short) 11)
                    .putShort(6, (short) AUTH_NAME.length).putShort(8, (short) cookie.length);
            request.put(12, AUTH_NAME).put(32, cookie);
            send(request);
            byte[] header = new byte[8];
            input.readFully(header);
            int bodySize = 4 * Short.toUnsignedInt(ByteBuffer.wrap(header).getShort(6));
            var response = ByteBuffer.allocate(header.length + bodySize).put(header);
            input.readFully(response.array(), header.length, bodySize);
            return response;
        }

        /** Performs setup with the launcher credential and checks success. */
        ByteBuffer authenticate() throws IOException {
            ByteBuffer response = setup(COOKIE);
            assertEquals(1, response.get(0));
            return response;
        }

        /** Checks the result of the standard SECURITY extension query. */
        int securityExtensionPresent() throws IOException {
            byte[] name = "SECURITY".getBytes(StandardCharsets.US_ASCII);
            send(request(98, 16).putShort(4, (short) name.length).put(8, name));
            ByteBuffer reply = message();
            assertEquals(1, reply.get(0));
            return reply.get(8);
        }

        /** Checks that the server handles a complete GetInputFocus request. */
        void focusRoundTrip() throws IOException {
            send(request(43, 4));
            ByteBuffer reply = message();
            assertEquals(1, reply.get(0));
            assertEquals(0, reply.getInt(4));
        }

        /** Writes a complete packet assembled by a test. */
        void send(ByteBuffer request) throws IOException {
            output.write(request.array());
        }

        /** Reads the fixed-size replies and PropertyNotify events used here. */
        ByteBuffer message() throws IOException {
            byte[] message = new byte[32];
            input.readFully(message);
            return ByteBuffer.wrap(message);
        }

        /** Disconnects the client from the local display. */
        @Override public void close() throws IOException {
            socket.close();
        }
    }

    /**
     * Checks both orders of the same records, with a different connection for each setup.
     * @throws Exception on test file, process or protocol errors
     */
    @Test
    void selectsFirstValidCookieRegardlessOfAddressAndDisplay() throws Exception {
        byte[] other = COOKIE.clone();
        other[0] ^= 1;
        Path authority = temp.resolve("ordered-auth");
        try {
            for (boolean distantFirst : List.of(true, false)) {
                try (var out = new DataOutputStream(Files.newOutputStream(authority))) {
                    entry(out, "localhost", "0", "UNRELATED".getBytes(StandardCharsets.US_ASCII), new byte[16]);
                    entry(out, "localhost", "0", AUTH_NAME, new byte[15]);
                    for (boolean distant : List.of(distantFirst, !distantFirst)) {
                        entry(out, distant ? "elsewhere.invalid" : "localhost", distant ? "92" : "0",
                                AUTH_NAME, distant ? COOKIE : other);
                    }
                }
                try (var server = launch(authority)) {
                    try (var first = server.connect()) {
                        assertEquals(distantFirst ? 1 : 0, first.setup(COOKIE).get(0));
                        if (distantFirst) first.focusRoundTrip();
                        else assertEquals(-1, first.input.read());
                    }
                    try (var second = server.connect()) {
                        assertEquals(distantFirst ? 0 : 1, second.setup(other).get(0));
                        if (distantFirst) assertEquals(-1, second.input.read());
                        else second.focusRoundTrip();
                    }
                }
                assertFalse(Files.exists(temp.resolve("X")));
            }
        } finally {
            Files.deleteIfExists(authority);
        }
    }

    /**
     * Writes one synthetic FamilyLocal record.
     * @param out private fixture stream
     * @param address address field
     * @param display display field
     * @param name protocol name
     * @param value opaque fixture data
     * @throws IOException on write failure
     */
    private static void entry(DataOutputStream out, String address, String display, byte[] name, byte[] value)
            throws IOException {
        out.writeShort(256);
        for (byte[] part : List.of(address.getBytes(StandardCharsets.US_ASCII),
                display.getBytes(StandardCharsets.US_ASCII), name, value)) {
            out.writeShort(part.length);
            out.write(part);
        }
    }
}
