package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.core.DisplayProtocol.FRAME_BYTES;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Headless pilot resources. Only the helper dispatch thread can mutate this display. */
final class DisplayState {
    /** Server-owned root window, distinct from None and PointerRoot. */
    static final int ROOT = 0x100;
    /** Maximum combined number of client GCs and pixmaps per display. */
    static final int RESOURCE_LIMIT = 128;
    /** Budget for 24-bit pixmaps stored as 32-bit pixels. */
    static final int PIXEL_BYTES = 4 * 1024 * 1024;
    /** Per-property cap. Only the 68 predefined atoms are available. */
    static final int PROPERTY_BYTES = 4096;

    /** A zero-sized entry represents a GC. The other entries own packed ZPixmap bytes. */
    private record Drawable(int width, int height, byte[] pixels) {}
    /** Persistent root property with a predefined type and format 8. */
    private record Property(int type, byte[] data) {}
    /** Slot of the client that set the root window as selection owner. */
    private final Map<Integer,Integer> selections = new HashMap<>();
    /** Root-owned properties indexed by predefined atom. */
    private final Map<Integer,Property> properties = new HashMap<>();
    /** Display-wide XID namespace, including the owning client prefix. */
    private final Map<Integer,Drawable> resources = new HashMap<>();
    /** Bytes reserved by all live pixmaps. */
    private int pixelBytes;
    /** Current focus, initially PointerRoot. */
    private int focus = 1;
    /** X11 focus reversion policy returned by GetInputFocus. */
    private byte revert;

    /** Drops resources and selections of a closed client, preserving root properties. */
    void release(int slot) {
        resources.entrySet().removeIf(entry -> {
            if (entry.getKey() >>> 21 != slot) return false;
            pixelBytes -= entry.getValue().pixels.length;
            return true;
        });
        selections.values().removeIf(owner -> owner == slot);
    }

    /** Dispatches at most one bounded wire request and returns its reply, error or empty acknowledgement. */
    byte[] reply(int slot, ByteBuffer q, int sequence) throws IOException {
        if (q.capacity() < 4 || Short.toUnsignedInt(q.getShort(2)) * 4 != q.capacity())
            throw new IOException("Incomplete X request");
        int opcode = Byte.toUnsignedInt(q.get(0));
        var b = ByteBuffer.allocate(32).order(q.order());
        b.put(0, (byte) 1).putShort(2, (short) sequence);
        try {
            switch (opcode) {
                case 14 -> { return geometry(q, b); }
                case 18 -> { return changeProperty(q); }
                case 20 -> { return getProperty(q, b); }
                case 22 -> { return setSelection(slot, q); }
                case 23 -> {
                    size(q, 8);
                    b.putInt(8, selections.containsKey(atom(q, 4)) ? ROOT : 0);
                }
                case 42 -> { return setFocus(q); }
                case 43 -> { size(q, 4); b.put(1, revert).putInt(8, focus); }
                case 53, 55 -> { return create(slot, q, opcode); }
                case 54, 60 -> { return free(q, opcode); }
                case 72, 73 -> { return image(q, b, opcode); }
                case 98 -> {
                    check(q.capacity() >= 8, 16, 0);
                    size(q, 8 + ((Short.toUnsignedInt(q.getShort(4)) + 3) & ~3));
                }
                case 127 -> { return new byte[0]; }
                default -> throw new ProtocolError(1, 0);
            }
        } catch (ProtocolError e) {
            b.clear();
            Arrays.fill(b.array(), (byte) 0);
            b.put(1, (byte) e.code).putShort(2, (short) sequence).putInt(4, e.value).put(10, (byte) opcode);
        }
        return b.array();
    }

    /** Looks up the root or a shared pixmap. */
    private byte[] geometry(ByteBuffer q, ByteBuffer b) throws ProtocolError {
        size(q, 8);
        int id = q.getInt(4);
        var pixmap = resources.get(id);
        check(id == ROOT || (pixmap != null && pixmap.width > 0), 9, id);
        b.put(1, (byte) 24).putInt(8, ROOT);
        b.putShort(16, (short) (id == ROOT ? 640 : pixmap.width));
        b.putShort(18, (short) (id == ROOT ? 480 : pixmap.height));
        return b.array();
    }

    /** Replaces one bounded root property. */
    private byte[] changeProperty(ByteBuffer q) throws ProtocolError {
        check(q.capacity() >= 24, 16, 0);
        root(q);
        int atom = atom(q, 8);
        int type = atom(q, 12);
        int bytes = q.getInt(20);
        check(q.get(1) == 0 && q.get(16) == 8, 17, 0);
        check(bytes >= 0 && bytes <= PROPERTY_BYTES, 11, 0);
        check(q.capacity() == 24 + ((bytes + 3) & ~3), 16, 0);
        properties.put(atom, new Property(type, Arrays.copyOfRange(q.array(), 24, 24 + bytes)));
        return new byte[0];
    }

    /** Returns a length-limited slice of a root property. */
    private byte[] getProperty(ByteBuffer q, ByteBuffer b) throws ProtocolError {
        size(q, 24);
        root(q);
        int atom = atom(q, 8);
        var property = properties.get(atom);
        check(q.get(1) == 0 || q.get(1) == 1, 2, q.get(1));
        if (q.getInt(12) != 0) atom(q, 12);
        if (property == null) return b.array();
        b.put(1, (byte) 8).putInt(8, property.type);
        if (q.getInt(12) != 0 && q.getInt(12) != property.type) {
            b.putInt(12, property.data.length);
            return b.array();
        }
        long start = 4L * Integer.toUnsignedLong(q.getInt(16));
        check(start <= property.data.length, 2, q.getInt(16));
        int count = (int) Math.min(property.data.length - start, 4L * Integer.toUnsignedLong(q.getInt(20)));
        int remaining = property.data.length - (int) start - count;
        b.putInt(12, remaining).putInt(16, count);
        if (q.get(1) == 1 && remaining == 0) properties.remove(atom);
        return withData(b, property.data, (int) start, count);
    }

    /** Associates a selection with its owning client and root window. */
    private byte[] setSelection(int slot, ByteBuffer q) throws ProtocolError {
        size(q, 16);
        int owner = q.getInt(4);
        int atom = atom(q, 8);
        check(owner == ROOT || owner == 0, 3, owner);
        check(q.getInt(12) == 0, 17, 0);
        if (owner == 0) selections.remove(atom);
        else selections.put(atom, slot);
        return new byte[0];
    }

    /** Updates this display’s input focus for CurrentTime. */
    private byte[] setFocus(ByteBuffer q) throws ProtocolError {
        size(q, 12);
        int target = q.getInt(4);
        check(target == ROOT || target == 0 || target == 1, 3, target);
        check(Byte.toUnsignedInt(q.get(1)) <= 2, 2, q.get(1));
        check(q.getInt(8) == 0, 17, 0);
        focus = target;
        revert = q.get(1);
        return new byte[0];
    }

    /** Admits a GC or pixmap within the client XID range and display budgets. */
    private byte[] create(int slot, ByteBuffer q, int opcode) throws ProtocolError {
        check(q.capacity() >= 16, 16, 0);
        int id = q.getInt(4);
        check(id >>> 21 == slot && !resources.containsKey(id), 14, id);
        int drawable = q.getInt(8);
        check(drawable == ROOT || isPixmap(drawable), 9, drawable);
        check(resources.size() < RESOURCE_LIMIT, 11, 0);
        int width = 0, height = 0, bytes = 0;
        if (opcode == 53) {
            size(q, 16);
            check(q.get(1) == 24, 2, q.get(1));
            width = Short.toUnsignedInt(q.getShort(12));
            height = Short.toUnsignedInt(q.getShort(14));
            check(width > 0 && height > 0, 2, 0);
            long needed = 4L * width * height;
            check(needed <= PIXEL_BYTES - pixelBytes, 11, 0);
            bytes = (int) needed;
        } else {
            int mask = q.getInt(12);
            size(q, 16 + 4 * Integer.bitCount(mask));
            // Foreground, background and graphics exposures do not affect a ZPixmap copy.
            check((mask & ~((1 << 2) | (1 << 3) | (1 << 16))) == 0, 17, 0);
        }
        resources.put(id, new Drawable(width, height, new byte[bytes]));
        pixelBytes += bytes;
        return new byte[0];
    }

    /** Releases a GC or pixmap and its storage budget. */
    private byte[] free(ByteBuffer q, int opcode) throws ProtocolError {
        size(q, 8);
        int id = q.getInt(4);
        var resource = resources.get(id);
        check(resource != null && (resource.width > 0) == (opcode == 54), opcode == 54 ? 4 : 13, id);
        resources.remove(id);
        pixelBytes -= resource.pixels.length;
        return new byte[0];
    }

    /** Transfers a bounded rectangular ZPixmap image in the advertised LSB-first pixel format. */
    private byte[] image(ByteBuffer q, ByteBuffer b, int opcode) throws ProtocolError {
        check(q.capacity() >= 20, 16, 0);
        int id = q.getInt(4);
        check(isPixmap(id), 9, id);
        var pixmap = resources.get(id);
        boolean put = opcode == 72;
        int width = Short.toUnsignedInt(q.getShort(12));
        int height = Short.toUnsignedInt(q.getShort(14));
        int x = q.getShort(put ? 16 : 8), y = q.getShort(put ? 18 : 10);
        check(x >= 0 && y >= 0 && x + width <= pixmap.width && y + height <= pixmap.height, 8, id);
        long bytes = 4L * width * height;
        check(bytes <= FRAME_BYTES - 32, 11, 0);
        check(q.get(1) == 2, 17, 0); // ZPixmap
        size(q, put ? 24 + (int) bytes : 20);
        if (put) {
            int gc = q.getInt(8);
            check(resources.containsKey(gc) && !isPixmap(gc), 13, gc);
            check(q.get(20) == 0 && q.get(21) == 24, 8, id);
        } else {
            check(q.getInt(16) == -1 || q.getInt(16) == 0xffffff, 17, 0);
        }
        byte[] data = put ? q.array() : new byte[(int) bytes];
        if (bytes > 0) {
            for (int row = 0; row < height; row++) {
                int offset = 4 * ((y + row) * pixmap.width + x);
                if (put) System.arraycopy(data, 24 + row * width * 4, pixmap.pixels, offset, width * 4);
                else System.arraycopy(pixmap.pixels, offset, data, row * width * 4, width * 4);
            }
        }
        if (put) return new byte[0];
        b.put(1, (byte) 24);
        return withData(b, data, 0, data.length);
    }

    /** Returns the bounded padded payload following a 32-byte reply header. */
    private static byte[] withData(ByteBuffer header, byte[] data, int start, int count) {
        int padded = (count + 3) & ~3;
        header.putInt(4, padded / 4);
        byte[] response = Arrays.copyOf(header.array(), 32 + padded);
        System.arraycopy(data, start, response, 32, count);
        return response;
    }

    /** Tests whether the XID names pixel storage in this display. */
    private boolean isPixmap(int id) {
        var entry = resources.get(id);
        return entry != null && entry.width > 0;
    }

    /** Validates the only supported property window. */
    private static void root(ByteBuffer q) throws ProtocolError {
        check(q.getInt(4) == ROOT, 3, q.getInt(4));
    }

    /** Returns a validated predefined atom at a request field offset. */
    private static int atom(ByteBuffer q, int offset) throws ProtocolError {
        int atom = q.getInt(offset);
        check(atom >= 1 && atom <= 68, 5, atom);
        return atom;
    }

    /** Checks an opcode-specific wire size before accessing its fields. */
    private static void size(ByteBuffer q, int expected) throws ProtocolError {
        check(q.capacity() == expected, 16, 0);
    }

    /** Encodes ordinary client errors as X11 errors rather than aborting the display. */
    private static void check(boolean valid, int code, int value) throws ProtocolError {
        if (!valid) throw new ProtocolError(code, value);
    }

    /** Ordinary X11 protocol failure delivered only to the requesting client. */
    private static final class ProtocolError extends Exception {
        final int code, value;
        ProtocolError(int code, int value) {
            super(null, null, false, false);
            this.code = code;
            this.value = value;
        }
    }
}
