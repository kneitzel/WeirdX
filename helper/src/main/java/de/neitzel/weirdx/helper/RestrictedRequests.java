package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.helper.DisplayState.ROOT;
import static de.neitzel.weirdx.helper.DisplayState.check;
import static de.neitzel.weirdx.helper.VirtualDesktop.u16;

import java.nio.ByteBuffer;

/** Fail-closed core request policy for a generated untrusted authorization. */
final class RestrictedRequests {
    /** Stateless checks at the dispatch boundary. */
    private RestrictedRequests() {}

    /**
     * Validates every referenced resource and blocks operations that affect global input or access.
     */
    static void validate(DisplayState display, int opcode, ByteBuffer q)
            throws DisplayState.ProtocolError {
        int id = q.capacity() >= 8 ? q.getInt(4) : 0;
        var security = display.security;
        switch (opcode) {
            // Metadata and resource-independent operations.
            case 14, 15, 16, 17, 40, 43, 44, 49, 50, 52, 98, 99, 101, 117, 119, 127 -> {}
            case 1 -> {
                if (q.getInt(8) != ROOT) resource(security, q.getInt(8), 3);
                attributes(security, q, 28);
            }
            case 2 -> {
                resource(security, id, 3);
                attributes(security, q, 8);
            }
            case 3, 20, 21 -> {
                if (id != ROOT) resource(security, id, 3);
            }
            case 4, 5, 6, 8, 9, 10, 11, 12, 13 -> {
                resource(security, id, 3);
                check(noTrustedChildren(security, display.desktop.windows.get(id)), 10, 0);
                if (opcode == 12 && (u16(q, 8) & 32) != 0) {
                    int earlier = Integer.bitCount(u16(q, 8) & 31);
                    resource(security, q.getInt(12 + 4 * earlier), 3);
                }
            }
            case 7 -> {
                resource(security, id, 3);
                int parent = q.getInt(8);
                if (parent != ROOT) resource(security, parent, 3);
                check(noTrustedChildren(security, display.desktop.windows.get(id)), 10, 0);
            }
            case 18, 19, 24, 61, 114 -> resource(security, id, 3);
            case 22 -> {
                if (id != 0) resource(security, id, 3);
            }
            case 23, 45 -> {}
            case 25 -> {
                resource(security, id, 3);
                check(q.get(1) == 0, 10, 0);
            }
            case 42 -> {
                if (id > 1 || id < 0) resource(security, id, 3);
                check(
                        display.focus == 0
                                || display.focus == 1
                                || display.focus == ROOT
                                || isRestricted(security, display.focus),
                        10,
                        0);
            }
            case 46, 47, 48 -> resource(security, id, 7);
            case 53, 55 -> {
                int drawable = q.getInt(8);
                if (drawable != ROOT) resource(security, drawable, 9);
                if (opcode == 55) gcAttributes(security, q, 12);
            }
            case 54 -> resource(security, id, 4);
            case 56, 57, 59, 60 -> {
                resource(security, id, 13);
                if (opcode == 56) gcAttributes(security, q, 8);
                if (opcode == 57) resource(security, q.getInt(8), 13);
            }
            case 62, 63 -> {
                resource(security, id, 9);
                resource(security, q.getInt(8), 9);
                resource(security, q.getInt(12), 13);
            }
            case 64, 65, 66, 67, 68, 69, 70, 71, 72, 74, 75, 76, 77 -> {
                resource(security, id, 9);
                resource(security, q.getInt(8), 13);
            }
            case 73 -> resource(security, id, 9);
            case 78 -> {
                int window = q.getInt(8);
                if (window != ROOT) resource(security, window, 3);
            }
            case 79, 84, 85, 86, 87, 88, 89, 90, 91, 92 -> colormap(security, id);
            case 80 -> colormap(security, q.getInt(8));
            case 83, 97 -> {
                if (id != ROOT) resource(security, id, opcode == 83 ? 3 : 9);
            }
            case 93, 94 -> {
                int error = opcode == 93 ? 4 : 7;
                resource(security, q.getInt(8), error);
                if (q.getInt(12) != 0) resource(security, q.getInt(12), error);
            }
            case 95, 96 -> resource(security, id, 6);
            default -> throw new DisplayState.ProtocolError(10, 0);
        }
    }

    /** Rejects a protected GC pixmap or font reference before processing its value list. */
    private static void gcAttributes(XSecurity security, ByteBuffer q, int maskAt)
            throws DisplayState.ProtocolError {
        int mask = q.getInt(maskAt);
        for (int bit : new int[] {10, 11, 14, 19}) {
            if ((mask & (1 << bit)) == 0) continue;
            int id = value(q, maskAt, mask, bit);
            if (bit != 19 || id != 0) resource(security, id, bit == 14 ? 7 : 4);
        }
    }

    /** Checks window attributes that can refer to another client's resources. */
    private static void attributes(XSecurity security, ByteBuffer q, int maskAt)
            throws DisplayState.ProtocolError {
        int mask = q.getInt(maskAt);
        for (int bit : new int[] {0, 2, 13, 14}) {
            if ((mask & (1 << bit)) == 0) continue;
            int id = value(q, maskAt, mask, bit);
            if (bit == 13 && id != 0) colormap(security, id);
            if (bit == 14 && id != 0) resource(security, id, 6);
            if ((bit == 0 || bit == 2) && id > 1) resource(security, id, 4);
        }
    }

    /** Locates a value in an X11 masked value list. */
    private static int value(ByteBuffer q, int maskAt, int mask, int bit) {
        return q.getInt(maskAt + 4 + 4 * Integer.bitCount(mask & ((1 << bit) - 1)));
    }

    /** The setup default map is immutable and shared. */
    private static void colormap(XSecurity security, int id) throws DisplayState.ProtocolError {
        if (id != TrueColor.DEFAULT_MAP) resource(security, id, 12);
    }

    /** Untrusted clients see protected XIDs as invalid resources of the requested type. */
    private static void resource(XSecurity security, int id, int error)
            throws DisplayState.ProtocolError {
        check(isRestricted(security, id), error, id);
    }

    /** Checks whether the resource's client allocation range belongs to an untrusted connection. */
    private static boolean isRestricted(XSecurity security, int id) {
        int slot = id >>> 21;
        return slot > 0
                && slot <= de.neitzel.weirdx.core.DisplayProtocol.CLIENTS
                && security.restricted(slot);
    }

    /**
     * Protects a trusted descendant even if it was explicitly reparented into an untrusted window.
     */
    private static boolean noTrustedChildren(XSecurity security, VirtualDesktop.Window window) {
        if (window == null) return true;
        for (var child : window.children) {
            if (!security.restricted(child.owner) || !noTrustedChildren(security, child))
                return false;
        }
        return true;
    }
}
