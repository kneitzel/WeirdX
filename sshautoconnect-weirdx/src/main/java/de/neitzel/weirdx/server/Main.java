package de.neitzel.weirdx.server;

import de.neitzel.weirdx.helper.LocalDisplayServer;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Starts one X11 server on a caller-selected local Unix-domain socket. */
public final class Main {
    /** Xauthority authentication mechanism supported by this server. */
    private static final byte[] MAGIC_COOKIE = "MIT-MAGIC-COOKIE-1".getBytes(StandardCharsets.US_ASCII);

    /** Command usage shared by informational and failure output. */
    private static final String USAGE = "SSHAutoConnect-WeirdX --socket PATH --authority FILE"
            + " [--untrusted] [--rootless] [--headless] [--exit-on-stdin-eof] [--keyboard-config-v1 FILE]";

    /** Executable entry point only. */
    private Main() { }

    /**
     * Reads startup options and runs the display until the process or its owner closes it.
     * @param args socket, Xauthority file and optional keyboard and display policies
     * @throws IOException if the authority file or socket is unavailable
     */
    public static void main(String[] args) throws IOException {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.println(USAGE);
            return;
        }
        Path socket = null;
        Path authority = null;
        Path keyboard = null;
        boolean restricted = false;
        boolean rootless = false;
        boolean visible = true;
        boolean watchParent = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--socket" -> socket = path(args, ++i);
                case "--authority" -> authority = path(args, ++i);
                case "--keyboard-config-v1" -> keyboard = path(args, ++i);
                case "--untrusted" -> restricted = true;
                case "--rootless" -> rootless = true;
                case "--headless" -> visible = false;
                case "--exit-on-stdin-eof" -> watchParent = true;
                default -> throw new IllegalArgumentException(USAGE);
            }
        }
        if (socket == null || authority == null) throw new IllegalArgumentException(USAGE);
        if (!visible) System.setProperty("java.awt.headless", "true");
        byte[] cookie = readCookie(authority);
        try {
            LocalDisplayServer.serve(socket, cookie, restricted, visible, rootless, watchParent, keyboard);
        } finally {
            Arrays.fill(cookie, (byte) 0);
        }
        // Desktop libraries can retain non-daemon toolkit threads after the listener stops.
        System.exit(0);
    }

    /** Resolves a required path argument. */
    private static Path path(String[] args, int index) {
        if (index >= args.length || args[index].startsWith("--")) throw new IllegalArgumentException(USAGE);
        return Path.of(args[index]).toAbsolutePath();
    }

    /** Reads the first MIT-MAGIC-COOKIE-1 entry from a per-display Xauthority file. */
    private static byte[] readCookie(Path file) throws IOException {
        try (var in = new DataInputStream(Files.newInputStream(file))) {
            while (in.read() != -1) {
                in.readUnsignedByte(); // Remaining byte of the address family.
                in.skipNBytes(in.readUnsignedShort()); // Address.
                in.skipNBytes(in.readUnsignedShort()); // Display number.
                int size = in.readUnsignedShort();
                byte[] name = in.readNBytes(size);
                if (name.length != size) throw new EOFException();
                int dataSize = in.readUnsignedShort();
                if (dataSize == 16 && Arrays.equals(name, MAGIC_COOKIE)) {
                    var data = new byte[16];
                    in.readFully(data);
                    return data;
                }
                in.skipNBytes(dataSize);
            }
        }
        throw new IOException("Xauthority contains no MIT-MAGIC-COOKIE-1 entry");
    }
}
