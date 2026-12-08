package de.neitzel.weirdx.helper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pilot resources shared by the wire dispatcher and the stage under the virtual desktop monitor.
 */
final class DisplayState {
    /** Server-owned root window, distinct from None and PointerRoot. */
    static final int ROOT = 0x100;

    /** Maximum combined number of client GCs and pixmaps per display. */
    static final int RESOURCE_LIMIT = 128;

    /** Budget for 24-bit pixmaps stored as 32-bit pixels. */
    static final int PIXEL_BYTES = 4 * 1024 * 1024;

    /** Per-property cap. Each live property counts toward the display-wide entry limit. */
    static final int PROPERTY_BYTES = 4096;

    /** Entry cap allowing several GTK or Qt windows and their retained popup metadata. */
    private static final int ROOTLESS_PROPERTY_LIMIT = 192;

    /** Control and formatting characters that cannot become local window chrome. */
    private static final java.util.regex.Pattern TITLE_CONTROLS =
            java.util.regex.Pattern.compile("[\\p{Cc}\\p{Cf}]");

    /** Owns the shared window tree, renderer and event queues. */
    final VirtualDesktop desktop;

    /** Authorization database and trust for connections on this display. */
    final XSecurity security = new XSecurity(this);

    /** Constructs a display without native presentation for wire tests. */
    DisplayState() {
        this(false);
    }

    /** Constructs a display whose first mapped window may request native presentation. */
    DisplayState(boolean visible) {
        this(visible, false);
    }

    /** Constructs a display with a fixed presentation mode for its lifetime. */
    DisplayState(boolean visible, boolean rootless) {
        this(visible, rootless, KeyboardConfiguration.LEGACY);
    }

    /**
     * Creates a display with its own immutable keyboard configuration.
     * @param visible enables local stage presentation
     * @param rootless uses separate stages for managed windows
     * @param keyboard initial map and session-local replacement rules
     */
    DisplayState(boolean visible, boolean rootless, KeyboardConfiguration keyboard) {
        desktop = new VirtualDesktop(this, visible, rootless, keyboard);
        propertyLimit = rootless ? ROOTLESS_PROPERTY_LIMIT : 68;
    }

    /** A zero-sized entry represents a GC. The other entries own software raster storage. */
    record Drawable(int width, int height, int depth, java.awt.image.BufferedImage image) {}

    /** Bounded property with its atom type, element format and canonical big-endian payload. */
    private record Property(int type, int format, byte[] data) {}

    /** Client, window and last-change time of one display-local selection. */
    private record Selection(int slot, int window, int time) {}

    /** Selections, retaining their timestamps after relinquishment or destruction. */
    private final Map<Integer, Selection> selections = new HashMap<>();

    /** Window properties indexed by the window ID and property atom. */
    private final Map<Long, Property> properties = new LinkedHashMap<>();

    /** Maximum simultaneous entries, with the same per-entry byte cap in each mode. */
    private final int propertyLimit;

    /** Display-wide XID namespace, including the owning client prefix. */
    final Map<Integer, Drawable> resources = new HashMap<>();

    /** Bytes reserved by all live pixmaps. */
    private int pixelBytes;

    /** Current focus, initially PointerRoot. */
    int focus = 1;

    /** X11 focus reversion policy returned by GetInputFocus. */
    private byte revert;

    /** Last accepted focus-change timestamp, zero until the first request. */
    private int focusTime;

    /** Drops resources and selections of a closed client, preserving root properties. */
    void release(int slot) {
        retireResources(slot);
        security.disconnected(slot);
    }

    /** Retires resources at revoke time, retaining the revoked identity until the pipe closes. */
    void retireResources(int slot) {
        resources
                .entrySet()
                .removeIf(
                        entry -> {
                            if (entry.getKey() >>> 21 != slot) return false;
                            pixelBytes -= 4 * entry.getValue().width * entry.getValue().height;
                            return true;
                        });
        desktop.release(slot);
        properties.keySet().removeIf(key -> ((int) (key >>> 32)) >>> 21 == slot);
        selections.replaceAll(
                (atom, value) -> value.slot == slot ? new Selection(0, 0, value.time) : value);
    }

    /**
     * Dispatches at most one bounded wire request and returns its reply, error or empty
     * acknowledgement.
     */
    byte[] reply(int slot, ByteBuffer q, int sequence) throws IOException {
        if (q.capacity() < 4 || Short.toUnsignedInt(q.getShort(2)) * 4 != q.capacity())
            throw new IOException("Incomplete X request");
        int opcode = Byte.toUnsignedInt(q.get(0));
        var b = ByteBuffer.allocate(32).order(q.order());
        b.put(0, (byte) 1).putShort(2, (short) sequence);
        try {
            if (opcode == XSecurity.OPCODE) return security.request(slot, q, b);
            if (security.restricted(slot)) {
                if (opcode >= 128) throw new ProtocolError(1, 0);
                RestrictedRequests.validate(this, opcode, q);
                if (opcode == 44) return VirtualDesktop.extend(b, 40).array();
            }
            switch (opcode) {
                case 36, 37 -> {
                    size(q, 4);
                    return VirtualDesktop.EMPTY;
                }
                case 14 -> {
                    return desktop.geometry(q, b);
                }
                case 18 -> {
                    return changeProperty(q);
                }
                case 19 -> {
                    size(q, 12);
                    deleteProperty(desktop.window(q.getInt(4)), desktop.atom(q, 8));
                    return VirtualDesktop.EMPTY;
                }
                case 20 -> {
                    return getProperty(slot, q, b);
                }
                case 21 -> {
                    if (security.restricted(slot) && q.getInt(4) == ROOT) {
                        size(q, 8);
                        return b.array();
                    }
                    return listProperties(q, b);
                }
                case 114 -> {
                    return rotateProperties(q);
                }
                case 22 -> {
                    return setSelection(slot, q);
                }
                case 23 -> {
                    size(q, 8);
                    Selection owner = selections.get(desktop.atom(q, 4));
                    b.putInt(8, owner == null ? 0 : owner.window);
                }
                case 24 -> {
                    return convertSelection(slot, q);
                }
                case 42 -> {
                    return setFocus(q);
                }
                case 43 -> {
                    size(q, 4);
                    b.put(1, revert).putInt(8, focus);
                }
                case 53, 55 -> {
                    return create(slot, q, opcode);
                }
                case 54, 60 -> {
                    return free(q, opcode);
                }
                case 72, 73 -> {
                    return image(q, b, opcode);
                }
                case 98 -> {
                    check(q.capacity() >= 8, 16, 0);
                    int count = Short.toUnsignedInt(q.getShort(4));
                    size(q, 8 + ((count + 3) & ~3));
                    if (!security.restricted(slot)
                            && XSecurity.NAME.equals(VirtualDesktop.string(q, 8, count))) {
                        b.put(8, (byte) 1)
                                .put(9, (byte) XSecurity.OPCODE)
                                .put(10, (byte) XSecurity.EVENT)
                                .put(11, (byte) XSecurity.ERROR);
                    }
                }
                case 99 -> {
                    size(q, 4);
                    if (!security.restricted(slot)) {
                        byte[] name =
                                XSecurity.NAME.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                        var list = VirtualDesktop.extend(b, 33 + name.length);
                        return list.put(1, (byte) 1)
                                .put(32, (byte) name.length)
                                .put(33, name)
                                .array();
                    }
                }
                case 127 -> {
                    return new byte[0];
                }
                default -> {
                    return desktop.request(slot, opcode, q, b);
                }
            }
        } catch (IndexOutOfBoundsException malformed) {
            Arrays.fill(b.array(), (byte) 0);
            b.put(1, (byte) 16).putShort(2, (short) sequence).put(10, (byte) opcode);
        } catch (ProtocolError e) {
            b.clear();
            Arrays.fill(b.array(), (byte) 0);
            b.put(1, (byte) e.code)
                    .putShort(2, (short) sequence)
                    .putInt(4, e.value)
                    .put(10, (byte) opcode);
        }
        if (opcode == XSecurity.OPCODE) b.putShort(8, (short) Byte.toUnsignedInt(q.get(1)));
        return b.array();
    }

    /** Applies a bounded replacement, prepend or append, then notifies the window's observers. */
    private byte[] changeProperty(ByteBuffer q) throws ProtocolError {
        check(q.capacity() >= 24, 16, 0);
        var window = desktop.window(q.getInt(4));
        int atom = desktop.atom(q, 8);
        int type = desktop.atom(q, 12);
        int elements = q.getInt(20);
        int format = Byte.toUnsignedInt(q.get(16)), mode = Byte.toUnsignedInt(q.get(1));
        check(format == 8 || format == 16 || format == 32, 2, format);
        check(mode <= 2, 2, mode);
        int unit = format / 8;
        long wireBytes = Integer.toUnsignedLong(elements) * unit;
        check(wireBytes <= PROPERTY_BYTES, 11, 0);
        int bytes = (int) wireBytes;
        size(q, 24 + ((bytes + 3) & ~3));
        long key = propertyKey(window.id, atom);
        Property previous = properties.get(key);
        check(previous != null || properties.size() < propertyLimit, 11, 0);
        if (previous != null && mode != 0) {
            check(previous.format == format && previous.type == type, 8, 0);
            check(previous.data.length + bytes <= PROPERTY_BYTES, 11, 0);
        }
        byte[] data = Arrays.copyOfRange(q.array(), 24, 24 + bytes);
        swapProperty(data, format, q.order());
        if (previous != null && mode != 0) {
            byte[] leading = mode == 1 ? data : previous.data;
            byte[] trailing = mode == 1 ? previous.data : data;
            data = Arrays.copyOf(leading, leading.length + trailing.length);
            System.arraycopy(trailing, 0, data, leading.length, trailing.length);
        }
        properties.put(key, new Property(type, format, data));
        propertyChanged(window, atom, 0);
        return VirtualDesktop.EMPTY;
    }

    /** Returns a length-limited slice of a window property. */
    private byte[] getProperty(int slot, ByteBuffer q, ByteBuffer b) throws ProtocolError {
        size(q, 24);
        var window = desktop.window(q.getInt(4));
        int atom = desktop.atom(q, 8);
        long key = propertyKey(window.id, atom);
        var property =
                security.restricted(slot) && window == desktop.root ? null : properties.get(key);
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
        int count =
                (int)
                        Math.min(
                                property.data.length - start,
                                4L * Integer.toUnsignedLong(q.getInt(20)));
        int remaining = property.data.length - (int) start - count;
        b.putInt(12, remaining).putInt(16, count / (property.format / 8));
        if (q.get(1) == 1 && remaining == 0) deleteProperty(window, atom);
        byte[] slice = Arrays.copyOfRange(property.data, (int) start, (int) start + count);
        swapProperty(slice, property.format, q.order());
        return withData(b, slice, 0, count);
    }

    /** Lists the atoms of all live properties on this window. */
    private byte[] listProperties(ByteBuffer q, ByteBuffer b) throws ProtocolError {
        size(q, 8);
        int window = desktop.window(q.getInt(4)).id;
        int[] atoms =
                properties.keySet().stream()
                        .filter(key -> (int) (key >>> 32) == window)
                        .mapToInt(Long::intValue)
                        .toArray();
        var reply = VirtualDesktop.extend(b, 32 + 4 * atoms.length);
        reply.putShort(8, (short) atoms.length).position(32);
        for (int atom : atoms) reply.putInt(atom);
        return reply.array();
    }

    /** Rotates property values atomically, generating events in the requested order. */
    private byte[] rotateProperties(ByteBuffer q) throws ProtocolError {
        check(q.capacity() >= 12, 16, 0);
        int count = VirtualDesktop.u16(q, 8);
        size(q, 12 + count * 4);
        var window = desktop.window(q.getInt(4));
        check(count <= 68, 8, 0);
        var keys = new HashSet<Long>();
        long[] ring = new long[count];
        Property[] before = new Property[count];
        for (int i = 0; i < count; i++) {
            ring[i] = propertyKey(window.id, desktop.atom(q, 12 + i * 4));
            before[i] = properties.get(ring[i]);
            check(before[i] != null && keys.add(ring[i]), 8, 0);
        }
        if (count == 0) return VirtualDesktop.EMPTY;
        int delta = Math.floorMod(q.getShort(10), count);
        if (delta == 0) return VirtualDesktop.EMPTY;
        for (int i = 0; i < count; i++) {
            properties.put(ring[i], before[Math.floorMod(i - delta, count)]);
            propertyChanged(window, (int) ring[i], 0);
        }
        return VirtualDesktop.EMPTY;
    }

    /** Combines the unsigned window and atom IDs into one map key. */
    private static long propertyKey(int window, int atom) {
        return ((long) window << 32) | Integer.toUnsignedLong(atom);
    }

    /** Removes a live property and emits its delete notification. */
    private void deleteProperty(VirtualDesktop.Window window, int atom) {
        if (properties.remove(propertyKey(window.id, atom)) != null)
            propertyChanged(window, atom, 1);
    }

    /** Notifies clients selecting PropertyChange on the affected window. */
    private void propertyChanged(VirtualDesktop.Window window, int atom, int state) {
        int now = desktop.time();
        desktop.event(
                window,
                1 << 22,
                28,
                e -> e.putInt(4, window.id).putInt(8, atom).putInt(12, now).put(16, (byte) state));
    }

    /** Tests whether a format-32 ATOM property contains the specified value. */
    boolean hasAtom(int window, int propertyAtom, int value) {
        var property = properties.get(propertyKey(window, propertyAtom));
        if (property == null || property.type != 4 || property.format != 32) return false;
        var data = ByteBuffer.wrap(property.data);
        while (data.hasRemaining()) if (data.getInt() == value) return true;
        return false;
    }

    /** Reports whether an ICCCM property is present on a particular window. */
    boolean hasProperty(int window, int propertyAtom) {
        return propertyAtom > 0 && properties.containsKey(propertyKey(window, propertyAtom));
    }

    /** Reads a typed toplevel title from the UTF-8 EWMH hint or the ICCCM STRING. */
    String windowTitle(int window) {
        int utf8 = desktop.atomId("UTF8_STRING");
        var preferred = properties.get(propertyKey(window, desktop.atomId("_NET_WM_NAME")));
        String title = "";
        if (utf8 != 0 && preferred != null && preferred.type == utf8 && preferred.format == 8)
            title = new String(preferred.data, java.nio.charset.StandardCharsets.UTF_8);
        if (title.isBlank()) {
            var property = properties.get(propertyKey(window, desktop.atomId("WM_NAME")));
            if (property != null && property.type == 31 && property.format == 8)
                title = new String(property.data, java.nio.charset.StandardCharsets.ISO_8859_1);
        }
        return TITLE_CONTROLS.matcher(title).replaceAll("").strip();
    }

    /** Returns the ICCCM owner XID when the transient property is a single WINDOW. */
    int transientFor(int window) {
        var property = properties.get(propertyKey(window, desktop.atomId("WM_TRANSIENT_FOR")));
        return property != null
                        && property.type == 33
                        && property.format == 32
                        && property.data.length == 4
                ? ByteBuffer.wrap(property.data).getInt()
                : 0;
    }

    /** Drops the property storage of a destroyed window. */
    void dropProperties(int window) {
        properties.keySet().removeIf(k -> (int) (k >>> 32) == window);
    }

    /** Reverses the bytes in each multi-byte element for little-endian clients. */
    private static void swapProperty(byte[] bytes, int format, java.nio.ByteOrder order) {
        if (order != java.nio.ByteOrder.LITTLE_ENDIAN) return;
        int unit = format / 8;
        for (int i = 0; i < bytes.length; i += unit) {
            for (int j = 0; j < unit / 2; j++) {
                byte tmp = bytes[i + j];
                bytes[i + j] = bytes[i + unit - 1 - j];
                bytes[i + unit - 1 - j] = tmp;
            }
        }
    }

    /** Updates the selection owner when the timestamp falls inside the permitted interval. */
    private byte[] setSelection(int slot, ByteBuffer q) throws ProtocolError {
        size(q, 16);
        int owner = q.getInt(4);
        int atom = desktop.atom(q, 8);
        if (owner != 0) desktop.window(owner);
        int now = desktop.time();
        int time = q.getInt(12) == 0 ? now : q.getInt(12);
        var previous = selections.get(atom);
        if (security.restricted(slot) && previous != null && previous.slot != 0)
            check(security.restricted(previous.slot), 10, 0);
        if (time - now > 0 || (previous != null && time - previous.time < 0))
            return VirtualDesktop.EMPTY;
        int nextSlot = owner == 0 ? 0 : slot;
        if (previous != null && previous.slot != 0 && previous.slot != nextSlot)
            desktop.send(
                    previous.slot,
                    29,
                    0,
                    e -> e.putInt(4, time).putInt(8, previous.window).putInt(12, atom));
        selections.put(atom, new Selection(nextSlot, owner, time));
        return VirtualDesktop.EMPTY;
    }

    /** Notifies the owning client or reports an absent selection to the requestor. */
    private byte[] convertSelection(int slot, ByteBuffer q) throws ProtocolError {
        size(q, 24);
        int requestor = desktop.window(q.getInt(4)).id, atom = desktop.atom(q, 8);
        int target = desktop.atom(q, 12), property = q.getInt(16) == 0 ? 0 : desktop.atom(q, 16);
        int time = q.getInt(20);
        var owner = selections.get(atom);
        if (owner == null
                || owner.slot == 0
                || (security.restricted(slot)
                        && (!security.restricted(owner.slot)
                                || !security.restricted(owner.window >>> 21)))) {
            desktop.send(
                    slot,
                    31,
                    0,
                    e ->
                            e.putInt(4, time)
                                    .putInt(8, requestor)
                                    .putInt(12, atom)
                                    .putInt(16, target));
        } else {
            desktop.send(
                    owner.slot,
                    30,
                    0,
                    e ->
                            e.putInt(4, time)
                                    .putInt(8, owner.window)
                                    .putInt(12, requestor)
                                    .putInt(16, atom)
                                    .putInt(20, target)
                                    .putInt(24, property));
        }
        return VirtualDesktop.EMPTY;
    }

    /** Relinquishes selections whose owner window is being destroyed. */
    void selectionWindowDestroyed(int window) {
        selections.replaceAll(
                (atom, value) -> value.window == window ? new Selection(0, 0, value.time) : value);
    }

    /** Updates virtual focus in the allowed timestamp interval. */
    private byte[] setFocus(ByteBuffer q) throws ProtocolError {
        size(q, 12);
        int target = q.getInt(4), policy = Byte.toUnsignedInt(q.get(1));
        var window = target == 0 || target == 1 ? null : desktop.window(target);
        check(policy <= 2, 2, policy);
        check(window == null || window.viewable(), 8, 0);
        int now = desktop.time(), time = q.getInt(8) == 0 ? now : q.getInt(8);
        if (time - now > 0 || (focusTime != 0 && time - focusTime < 0)) return VirtualDesktop.EMPTY;
        focusTime = time;
        revert = (byte) policy;
        changeFocus(target);
        return VirtualDesktop.EMPTY;
    }

    /** Gives the clicked client focus when the native stage supplies window management. */
    void focusFromNativeWindow(int target) {
        focusTime = desktop.time();
        revert = (byte) (target == 0 ? 0 : 2);
        changeFocus(target);
    }

    /** Applies the reversion policy when the current focus window stops being viewable. */
    void revertFocus() {
        var old = desktop.windows.get(focus);
        if (old == null || old.viewable()) return;
        int target = revert;
        if (revert == 2) {
            var parent = old.parent;
            while (parent != null && !parent.viewable()) parent = parent.parent;
            target = parent == null ? 0 : parent.id;
            revert = 0;
        }
        changeFocus(target);
    }

    /** Sends the focus transition to listeners on the immediate endpoints. */
    private void changeFocus(int target) {
        if (target == focus) return;
        var old = desktop.windows.get(focus);
        var next = desktop.windows.get(target);
        focus = target;
        if (old != null) notifyFocus(old, next, 10);
        if (next != null) notifyFocus(next, old, 9);
    }

    /** Emits a focus endpoint event with its ancestor relationship. */
    private void notifyFocus(VirtualDesktop.Window window, VirtualDesktop.Window other, int type) {
        int detail =
                other == null
                        ? 3
                        : VirtualDesktop.descendsFrom(other, window)
                                ? 2
                                : VirtualDesktop.descendsFrom(window, other) ? 0 : 3;
        for (int slot = 1; slot < window.masks.length; slot++)
            if ((window.masks[slot] & (1 << 21)) != 0)
                desktop.send(slot, type, detail, e -> e.putInt(4, window.id));
    }

    /** Admits a GC or pixmap within the client XID range and display budgets. */
    private byte[] create(int slot, ByteBuffer q, int opcode) throws ProtocolError {
        check(q.capacity() >= 16, 16, 0);
        int id = q.getInt(4);
        check(desktop.available(slot, id), 14, id);
        int drawable = q.getInt(8);
        desktop.surface(drawable);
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
            desktop.createGC(id, q, mask, desktop.depth(drawable));
        }
        resources.put(
                id,
                new Drawable(
                        width, height, q.get(1), width == 0 ? null : Raster.image(width, height)));
        pixelBytes += bytes;
        return new byte[0];
    }

    /** Releases a GC or pixmap and its storage budget. */
    private byte[] free(ByteBuffer q, int opcode) throws ProtocolError {
        size(q, 8);
        int id = q.getInt(4);
        var resource = resources.get(id);
        check(
                resource != null && (resource.width > 0) == (opcode == 54),
                opcode == 54 ? 4 : 13,
                id);
        resources.remove(id);
        desktop.gcs.remove(id);
        pixelBytes -= 4 * resource.width * resource.height;
        return new byte[0];
    }

    /** Transfers a bounded rectangular packed or planar image. */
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
