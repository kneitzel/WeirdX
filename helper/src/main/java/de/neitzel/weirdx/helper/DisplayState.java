package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.core.DisplayProtocol.FRAME_BYTES;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Pilot resources shared by the wire dispatcher and the stage under the virtual desktop monitor. */
final class DisplayState {
    /** Server-owned root window, distinct from None and PointerRoot. */
    static final int ROOT = 0x100;
    /** Maximum combined number of client GCs and pixmaps per display. */
    static final int RESOURCE_LIMIT = 128;
    /** Budget for 24-bit pixmaps stored as 32-bit pixels. */
    static final int PIXEL_BYTES = 4 * 1024 * 1024;
    /** Per-property cap. Each live property counts toward the display-wide entry limit. */
    static final int PROPERTY_BYTES = 4096;

    /** Owns the shared window tree, renderer and event queues. */
    final VirtualDesktop desktop;
    /** Constructs a display without native presentation for wire tests. */
    DisplayState() { this(false); }
    /** Constructs a display whose first mapped window may request native presentation. */
    DisplayState(boolean visible) { desktop = new VirtualDesktop(this, visible); }

    /** A zero-sized entry represents a GC. The other entries own software raster storage. */
    record Drawable(int width, int height, int depth, java.awt.image.BufferedImage image) {}
    /** Bounded property with its atom type, element format and canonical big-endian payload. */
    private record Property(int type, int format, byte[] data) {}
    /** Slot of the client that set the root window as selection owner. */
    private final Map<Integer,Integer> selections = new HashMap<>();
    /** Window properties indexed by the window ID and property atom. */
    private final Map<Long,Property> properties = new HashMap<>();
    /** Display-wide XID namespace, including the owning client prefix. */
    final Map<Integer,Drawable> resources = new HashMap<>();
    /** Bytes reserved by all live pixmaps. */
    private int pixelBytes;
    /** Current focus, initially PointerRoot. */
    int focus = 1;
    /** X11 focus reversion policy returned by GetInputFocus. */
    private byte revert;

    /** Drops resources and selections of a closed client, preserving root properties. */
    void release(int slot) {
        resources.entrySet().removeIf(entry -> {
            if (entry.getKey() >>> 21 != slot) return false;
            pixelBytes -= 4 * entry.getValue().width * entry.getValue().height;
            return true;
        });
        desktop.release(slot);
        properties.keySet().removeIf(key -> ((int)(key >>> 32)) >>> 21 == slot);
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
                case 14 -> { return desktop.geometry(q, b); }
                case 18 -> { return changeProperty(q); }
                case 20 -> { return getProperty(q, b); }
                case 22 -> { return setSelection(slot, q); }
                case 23 -> {
                    size(q, 8);
                    b.putInt(8, selections.containsKey(desktop.atom(q, 4)) ? ROOT : 0);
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
                default -> { return desktop.request(slot, opcode, q, b); }
            }
        } catch (IndexOutOfBoundsException malformed) {
            Arrays.fill(b.array(), (byte)0);
            b.put(1,(byte)16).putShort(2,(short)sequence).put(10,(byte)opcode);
        } catch (ProtocolError e) {
            b.clear();
            Arrays.fill(b.array(), (byte) 0);
            b.put(1, (byte) e.code).putShort(2, (short) sequence).putInt(4, e.value).put(10, (byte) opcode);
        }
        return b.array();
    }

    /** Replaces one bounded window property. */
    private byte[] changeProperty(ByteBuffer q) throws ProtocolError {
        check(q.capacity() >= 24, 16, 0);
        desktop.window(q.getInt(4));
        int atom = desktop.atom(q, 8);
        int type = desktop.atom(q, 12);
        int bytes = q.getInt(20);
        int format = q.get(16);
        check(q.get(1) == 0 && (format == 8 || format == 16 || format == 32), 17, 0);
        check(bytes >= 0 && bytes <= PROPERTY_BYTES / (format / 8), 11, 0);
        bytes *= format / 8;
        check(bytes >= 0 && bytes <= PROPERTY_BYTES, 11, 0);
        check(q.capacity() == 24 + ((bytes + 3) & ~3), 16, 0);
        long key = propertyKey(q, atom);
        check(properties.containsKey(key) || properties.size() < 68, 11, 0);
        byte[] data = Arrays.copyOfRange(q.array(), 24, 24 + bytes);
        swapProperty(data, format, q.order());
        properties.put(key, new Property(type, format, data));
        return new byte[0];
    }

    /** Returns a length-limited slice of a window property. */
    private byte[] getProperty(ByteBuffer q, ByteBuffer b) throws ProtocolError {
        size(q, 24);
        desktop.window(q.getInt(4));
        int atom = desktop.atom(q, 8);
        long key = propertyKey(q, atom);
        var property = properties.get(key);
        check(q.get(1) == 0 || q.get(1) == 1, 2, q.get(1));
        if (q.getInt(12) != 0) desktop.atom(q, 12);
        if (property == null) return b.array();
        b.put(1, (byte) property.format).putInt(8, property.type);
        if (q.getInt(12) != 0 && q.getInt(12) != property.type) {
            b.putInt(12, property.data.length);
            return b.array();
        }
        long start = 4L * Integer.toUnsignedLong(q.getInt(16));
        check(start <= property.data.length, 2, q.getInt(16));
        int count = (int) Math.min(property.data.length - start, 4L * Integer.toUnsignedLong(q.getInt(20)));
        int remaining = property.data.length - (int) start - count;
        b.putInt(12, remaining).putInt(16, count / (property.format / 8));
        if (q.get(1) == 1 && remaining == 0) properties.remove(key);
        byte[] slice = Arrays.copyOfRange(property.data, (int) start, (int)start + count);
        swapProperty(slice, property.format, q.order());
        return withData(b, slice, 0, count);
    }

    /** Combines the unsigned window and atom IDs into one map key. */
    private static long propertyKey(ByteBuffer q, int atom) {
        return ((long) q.getInt(4) << 32) | Integer.toUnsignedLong(atom);
    }
    /** Removes a single property from the named window. */
    void deleteProperty(int window, int atom) {
        properties.remove(((long)window << 32) | Integer.toUnsignedLong(atom));
    }

    /** Tests whether a format-32 ATOM property contains the specified value. */
    boolean hasAtom(int window, int propertyAtom, int value) {
        var property = properties.get(((long)window << 32) | Integer.toUnsignedLong(propertyAtom));
        if (property == null || property.type != 4 || property.format != 32) return false;
        var data = ByteBuffer.wrap(property.data);
        while (data.hasRemaining()) if (data.getInt() == value) return true;
        return false;
    }

    /** Drops the property storage of a destroyed window. */
    void dropProperties(int window) { properties.keySet().removeIf(k -> (int)(k >>> 32) == window); }

    /** Reverses the bytes in each multi-byte element for little-endian clients. */
    private static void swapProperty(byte[] bytes, int format, java.nio.ByteOrder order) {
        if (order != java.nio.ByteOrder.LITTLE_ENDIAN) return;
        int unit = format / 8;
        for (int i = 0; i < bytes.length; i += unit) {
            for (int j = 0; j < unit / 2; j++) {
                byte tmp = bytes[i+j]; bytes[i+j] = bytes[i+unit-1-j]; bytes[i+unit-1-j] = tmp;
            }
        }
    }

    /** Associates a selection with its owning client and root window. */
    private byte[] setSelection(int slot, ByteBuffer q) throws ProtocolError {
        size(q, 16);
        int owner = q.getInt(4);
        int atom = desktop.atom(q, 8);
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
        check(desktop.windows.containsKey(target) || target == 0 || target == 1, 3, target);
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
        check(desktop.available(slot, id), 14, id);
        int drawable = q.getInt(8);
        check(desktop.windows.containsKey(drawable) || isPixmap(drawable), 9, drawable);
        check(resources.size() < RESOURCE_LIMIT, 11, 0);
        int width = 0, height = 0, bytes = 0;
        if (opcode == 53) {
            size(q, 16);
            check((q.get(1) == 24 || q.get(1) == 1), 2, q.get(1));
            width = Short.toUnsignedInt(q.getShort(12));
            height = Short.toUnsignedInt(q.getShort(14));
            check(width > 0 && height > 0, 2, 0);
            long needed = 4L * width * height;
            check(needed <= PIXEL_BYTES - pixelBytes, 11, 0);
            bytes = (int) needed;
        } else {
            int mask = q.getInt(12);
            size(q, 16 + 4 * Integer.bitCount(mask));
            desktop.createGC(id, q, mask);
        }
        resources.put(id, new Drawable(width, height, q.get(1), width == 0 ? null : Raster.image(width, height)));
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
        desktop.gcs.remove(id);
        pixelBytes -= 4 * resource.width * resource.height;
        return new byte[0];
    }

    /** Transfers a bounded rectangular ZPixmap image in the advertised LSB-first pixel format. */
    private byte[] image(ByteBuffer q, ByteBuffer b, int opcode) throws ProtocolError {
        check(q.capacity() >= 20, 16, 0);
        int id = q.getInt(4);
        return desktop.imageTransfer(q, b, opcode == 72, id);
    }

    /** Returns the bounded padded payload following a 32-byte reply header. */
    static byte[] withData(ByteBuffer header, byte[] data, int start, int count) {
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

    /** Checks an opcode-specific wire size before accessing its fields. */
    static void size(ByteBuffer q, int expected) throws ProtocolError {
        check(q.capacity() == expected, 16, 0);
    }

    /** Encodes ordinary client errors as X11 errors rather than aborting the display. */
    static void check(boolean valid, int code, int value) throws ProtocolError {
        if (!valid) throw new ProtocolError(code, value);
    }

    /** Ordinary X11 protocol failure delivered only to the requesting client. */
    static final class ProtocolError extends Exception {
        final int code, value;
        ProtocolError(int code, int value) {
            super(null, null, false, false);
            this.code = code;
            this.value = value;
        }
    }
}
