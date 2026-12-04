package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.core.DisplayProtocol.*;

import java.io.*;
import java.util.Arrays;

/** Private pipe dispatcher and JavaFX presentation entry point. */
public final class DisplayHelper {
    /** Runs only as a child process. */
    private DisplayHelper() {}

    /** Serves the private process pipes until the parent closes stdin. */
    public static void main(String[] args) throws IOException {
        try {
            serve(new DataInputStream(new BufferedInputStream(System.in)),
                    new DataOutputStream(new BufferedOutputStream(System.out)), true);
        } finally {
            FxScreen.shutdown();
        }
    }

    /** Dispatches authenticated clients one complete, bounded frame at a time. */
    static void serve(DataInputStream in, DataOutputStream out) throws IOException {
        serve(in, out, false);
    }

    /** Maps the existing pipe operations to X11 client sessions. */
    private static void serve(DataInputStream in, DataOutputStream out, boolean visible) throws IOException {
        int version = in.readInt();
        if (version != VERSION && version != ROOTLESS_VERSION)
            throw new IOException("Unsupported private display protocol");
        byte[] cookie = new byte[16];
        var display = new DisplaySession(visible, version == ROOTLESS_VERSION);
        try {
            in.readFully(cookie);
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
                    response = switch (type) {
                        case OPEN -> display.open(slot, frame, cookie, false);
                        case REQUEST -> display.request(slot, frame);
                        case EVENTS -> {
                            if (length != 0) throw new IOException("Invalid event poll");
                            yield display.events(slot);
                        }
                        case CLOSE -> {
                            if (length != 0) throw new IOException("Invalid close");
                            display.close(slot);
                            yield VirtualDesktop.EMPTY;
                        }
                        default -> throw new IOException("Unknown frame type");
                    };
                } catch (IOException rejected) {
                    if (type != OPEN) display.close(slot);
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
            display.clear();
        }
    }
}
