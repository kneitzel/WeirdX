package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.helper.DisplayState.*;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One bounded X window tree, its event queues, and its presentation of the virtual screen. */
final class VirtualDesktop {
    /** Empty acknowledgement for a request without an X reply. */
    static final byte[] EMPTY = new byte[0];

    /** Maximum number of live windows including the root. */
    static final int MAX_WINDOWS = 128;

    /** Pixel budget shared by the root and all child windows. */
    static final int WINDOW_PIXELS = 3 * 1024 * 1024;

    /** Resource namespace and protocol state for this display. */
    final DisplayState state;

    /** Live window IDs in this display. */
    final Map<Integer, Window> windows = new LinkedHashMap<>();

    /** Drawing attributes indexed by GC ID. */
    final Map<Integer, Raster.GC> gcs = new HashMap<>();

    /** Allocated font and cursor IDs, sharing the client resource namespace. */
    final Set<Integer> fonts = new HashSet<>(), cursors = new HashSet<>();

    /** Atom names indexed by their display-local wire IDs. */
    final ArrayList<String> atoms = new ArrayList<>(Arrays.asList(CoreTables.ATOMS));

    /** Per-channel bounded event queues. */
    final Map<Integer, EventStream> streams = new HashMap<>();

    /** Server-owned screen window. */
    final Window root;

    /** Whether mapping a window may start JavaFX. */
    final boolean visible;

    /** Virtual root coordinates, X state mask and last pointer window. */
    int pointerX, pointerY, modifiers, lastWindow = ROOT;

    /** Destination of each held key or button. Negative keys denote mouse buttons. */
    private final Map<Integer, Integer> pressed = new LinkedHashMap<>();

    /** Union of screen-space damage since the last snapshot. */
    Rectangle dirty;

    /** Whether the single presentation thread has been started. */
    boolean started;

    /**
     * Window geometry, pixel backing and per-client input selection independent of the scene graph.
     */
    static final class Window {
        /** Resource ID and allocating client slot. */
        final int id, owner;

        /** Enclosing window, or null for the root. */
        final Window parent;

        /** Children in bottom-to-top stacking order. */
        final ArrayList<Window> children = new ArrayList<>();

        /** Selected X event mask indexed by client slot. */
        final int[] masks = new int[de.neitzel.weirdx.core.DisplayProtocol.CLIENTS + 1];

        /** Placement relative to the parent, border width and RGB paint values. */
        int x, y, border, background, borderColor;

        /** Mapping state independent of ancestor visibility. */
        boolean mapped;

        /** X bit gravity. Zero discards old pixels on resize. */
        int bitGravity;

        /** Private drawable contents inside the border. */
        BufferedImage pixels;

        /** Allocates a window backing after admission by the display budget. */
        Window(int id, int owner, Window parent, int w, int h) {
            this.id = id;
            this.owner = owner;
            this.parent = parent;
            pixels = Raster.image(w, h);
        }

        /** Returns the current drawable width in X pixels. */
        int width() {
            return pixels.getWidth();
        }

        /** Returns the current drawable height in X pixels. */
        int height() {
            return pixels.getHeight();
        }

        /** Returns the inner left edge in root coordinates. */
        int ax() {
            return parent == null ? 0 : parent.ax() + x + border;
        }

        /** Returns the inner top edge in root coordinates. */
        int ay() {
            return parent == null ? 0 : parent.ay() + y + border;
        }

        /** Checks whether every window on the path to the root is mapped. */
        boolean viewable() {
            return mapped && (parent == null || parent.viewable());
        }
    }

    /** Wire-order events pending delivery to one authenticated client. */
    private static final class EventStream {
        /** Client-selected wire byte order. */
        final ByteOrder order;

        /** Complete 32-byte event records in delivery order. */
        final ArrayDeque<byte[]> events = new ArrayDeque<>();

        /** Revokes the channel on overflow or a close without WM protocol support. */
        boolean overflow;

        /** Creates an empty event queue in the negotiated byte order. */
        EventStream(ByteOrder order) {
            this.order = order;
        }
    }

    /** Constructs the shared root and its offscreen pixel backing. */
    VirtualDesktop(DisplayState state, boolean visible) {
        this.state = state;
        this.visible = visible;
        root = new Window(ROOT, 0, null, 640, 480);
        root.mapped = true;
        root.background = 0x65707a;
        fill(root, 0, 0, 640, 480);
        windows.put(ROOT, root);
    }

    /** Attaches a fresh input queue to an authenticated slot. */
    void open(int slot, ByteOrder order) {
        streams.put(slot, new EventStream(order));
    }

    /** Drains this slot using its latest processed sequence or rejects a retired queue. */
    byte[] events(int slot, int sequence) throws IOException {
        var stream = streams.get(slot);
        if (stream == null || stream.overflow) throw new IOException("Client event stream closed");
        if (stream.events.isEmpty()) return EMPTY;
        var result = ByteBuffer.allocate(32 * stream.events.size()).order(stream.order);
        while (!stream.events.isEmpty()) {
            int pos = result.position();
            result.put(stream.events.remove()).putShort(pos + 2, (short) sequence);
        }
        return result.array();
    }

    /** Encodes the type-specific fields of a core event. */
    private interface Fields {
        /** Writes event data at absolute offsets in client byte order. */
        void write(ByteBuffer event);
    }

    /** Appends an event, revoking only this queue if its limit has been reached. */
    private void send(int slot, int type, int detail, Fields fields) {
        var stream = streams.get(slot);
        if (stream == null || stream.overflow) return;
        if (stream.events.size() >= 256) {
            stream.overflow = true;
            return;
        }
        var e = ByteBuffer.allocate(32).order(stream.order);
        e.put(0, (byte) type).put(1, (byte) detail);
        fields.write(e);
        stream.events.add(e.array());
    }

    /** Delivers a window notification to each interested client. */
    private void event(Window w, int mask, int type, Fields fields) {
        for (int s = 1; s < w.masks.length; s++)
            if ((w.masks[s] & mask) != 0) send(s, type, 0, fields);
    }

    /** Destroys resources owned by the slot and drops its event selections. */
    void release(int slot) {
        streams.remove(slot);
        for (var w : new ArrayList<>(windows.values())) {
            if (w.owner == slot && windows.containsKey(w.id)) destroy(w);
            w.masks[slot] = 0;
        }
        gcs.keySet().removeIf(id -> id >>> 21 == slot);
        fonts.removeIf(id -> id >>> 21 == slot);
        cursors.removeIf(id -> id >>> 21 == slot);
    }

    /** Verifies ownership of a prospective XID and uniqueness across resource types. */
    boolean available(int slot, int id) {
        return id >>> 21 == slot
                && !windows.containsKey(id)
                && !state.resources.containsKey(id)
                && !fonts.contains(id)
                && !cursors.contains(id);
    }

    /** Resolves an atom from the request or raises BadAtom. */
    int atom(ByteBuffer q, int at) throws ProtocolError {
        int id = q.getInt(at);
        check(id > 0 && id < atoms.size(), 5, id);
        return id;
    }

    /** Resolves a live window ID or raises BadWindow. */
    Window window(int id) throws ProtocolError {
        var w = windows.get(id);
        check(w != null, 3, id);
        return w;
    }

    /** Returns a drawable backing or raises BadDrawable. */
    BufferedImage surface(int id) throws ProtocolError {
        var w = windows.get(id);
        if (w != null) return w.pixels;
        var d = state.resources.get(id);
        check(d != null && d.image() != null, 9, id);
        return d.image();
    }

    /** Installs drawing attributes after validating the GC value list. */
    void createGC(int id, ByteBuffer q, int mask) throws ProtocolError {
        var gc = new Raster.GC();
        gc.change(q, mask, 16);
        gcs.put(id, gc);
    }

    /** Resolves a graphics context or raises BadGC. */
    Raster.GC gc(int id) throws ProtocolError {
        var g = gcs.get(id);
        check(g != null, 13, id);
        return g;
    }

    /** Checks total window pixel storage before allocation or replacement. */
    private void budget(int w, int h, Window replace) throws ProtocolError {
        check(w > 0 && h > 0, 2, 0);
        long total = (long) w * h;
        for (var item : windows.values())
            if (item != replace) total += (long) item.width() * item.height();
        check(total <= WINDOW_PIXELS, 11, 0);
    }

    /** Paints a rectangular area with the window background. */
    private static void fill(Window w, int x, int y, int width, int height) {
        var g = w.pixels.createGraphics();
        try {
            g.setColor(new Color(w.background));
            g.fillRect(x, y, width, height);
        } finally {
            g.dispose();
        }
    }

    /** Accumulates the visible portion of a dirty region. */
    void damage(Rectangle r) {
        r = r.intersection(new Rectangle(0, 0, root.width(), root.height()));
        if (!r.isEmpty()) dirty = dirty == null ? r : dirty.union(r);
    }

    /** Invalidates the window's screen-space bounds, including its border. */
    void changed(Window w) {
        if (w != null && w.viewable())
            damage(
                    new Rectangle(
                            w.ax() - w.border,
                            w.ay() - w.border,
                            w.width() + 2 * w.border,
                            w.height() + 2 * w.border));
    }

    /** Queues exposure for the visible subtree. */
    private void expose(Window w) {
        if (!w.viewable()) return;
        event(
                w,
                1 << 15,
                12,
                e ->
                        e.putInt(4, w.id)
                                .putShort(12, (short) w.width())
                                .putShort(14, (short) w.height()));
        for (var child : w.children) expose(child);
    }

    /** Updates mapping and lazily starts presentation on first use. */
    private void map(Window w, boolean mapped) {
        if (w == root || w.mapped == mapped) return;
        changed(w);
        w.mapped = mapped;
        changed(w);
        event(w, 1 << 17, mapped ? 19 : 18, e -> e.putInt(4, w.id).putInt(8, w.id));
        if (mapped) {
            expose(w);
            if (visible && !started && w.viewable()) {
                started = true;
                changed(root);
                FxScreen.show(this);
            }
        }
    }

    /** Retires the subtree and invalidates its former pixels. */
    private void destroy(Window w) {
        if (w == root) return;
        changed(w);
        for (var child : new ArrayList<>(w.children)) destroy(child);
        if (state.focus == w.id) state.focus = 1;
        state.dropProperties(w.id);
        w.parent.children.remove(w);
        windows.remove(w.id);
    }

    /** Reads the selected window attributes from a padded wire request. */
    private void attrs(int slot, Window w, ByteBuffer q, int pos, int mask) throws ProtocolError {
        size(q, pos + 4 * Integer.bitCount(mask));
        check((mask & ~0x7fff) == 0, 2, mask);
        for (int bit = 0; bit < 15; bit++)
            if ((mask & (1 << bit)) != 0) {
                int v = q.getInt(pos);
                pos += 4;
                switch (bit) {
                    case 1 -> w.background = v;
                    case 3 -> w.borderColor = v;
                    case 4 -> {
                        check(v >= 0 && v <= 10, 2, v);
                        w.bitGravity = v;
                    }
                    case 11 -> w.masks[slot] = v;
                    default -> {}
                }
            }
    }

    /** Applies bit gravity to resized backing storage and reports the resulting geometry. */
    private void resize(Window w, int width, int height) throws ProtocolError {
        budget(width, height, w);
        changed(w);
        if (width != w.width() || height != w.height()) {
            var old = w.pixels;
            w.pixels = Raster.image(width, height);
            fill(w, 0, 0, width, height);
            if (w.bitGravity != 0) {
                int dx = width - old.getWidth(), dy = height - old.getHeight();
                int column = w.bitGravity==10 ? 0 : (w.bitGravity-1)%3;
                int row = w.bitGravity==10 ? 0 : (w.bitGravity-1)/3;
                var g = w.pixels.createGraphics();
                try { g.drawImage(old,dx*column/2,dy*row/2,null); } finally { g.dispose(); }
            }
        }
        changed(w);
        event(
                w,
                1 << 17,
                22,
                e ->
                        e.putInt(4, w.id)
                                .putInt(8, w.id)
                                .putShort(16, (short) w.x)
                                .putShort(18, (short) w.y)
                                .putShort(20, (short) width)
                                .putShort(22, (short) height)
                                .putShort(24, (short) w.border));
        expose(w);
    }

    /** Applies native scene dimensions and adjusts the single top-level pilot window. */
    synchronized void resizeScreen(int width, int height) {
        if (width < 32
                || height < 32
                || width > 1920
                || height > 1080
                || (width == root.width() && height == root.height())) return;
        int dx = width - root.width(), dy = height - root.height();
        try {
            resize(root, width, height);
            var tops = root.children.stream().filter(w -> w.mapped).toList();
            if (tops.size() == 1) {
                var w = tops.get(0);
                resize(w, Math.max(1, w.width() + dx), Math.max(1, w.height() + dy));
            }
        } catch (ProtocolError limit) {
            /* Keep the last admitted geometry. */
        }
    }

    /** Encodes GetGeometry for a window or pixmap. */
    byte[] geometry(ByteBuffer q, ByteBuffer b) throws ProtocolError {
        size(q, 8);
        int id = q.getInt(4);
        var image = surface(id);
        var w = windows.get(id);
        b.put(1, (byte) (w == null ? state.resources.get(id).depth() : 24))
                .putInt(8, ROOT)
                .putShort(16, (short) image.getWidth())
                .putShort(18, (short) image.getHeight());
        if (w != null)
            b.putShort(12, (short) w.x).putShort(14, (short) w.y).putShort(20, (short) w.border);
        return b.array();
    }

    /** Dispatches a bounded window, raster or input request and encodes the X response. */
    byte[] request(int slot, int op, ByteBuffer q, ByteBuffer b) throws ProtocolError {
        int id = q.capacity() >= 8 ? q.getInt(4) : 0;
        switch (op) {
            case 1 -> {
                check(q.capacity() >= 32, 16, 0);
                check(available(slot, id), 14, id);
                var parent = window(q.getInt(8));
                int w = u16(q, 16), h = u16(q, 18);
                budget(w, h, null);
                check(windows.size() < MAX_WINDOWS, 11, 0);
                var win = new Window(id, slot, parent, w, h);
                win.x = q.getShort(12);
                win.y = q.getShort(14);
                win.border = u16(q, 20);
                win.background = parent.background;
                attrs(slot, win, q, 32, q.getInt(28));
                fill(win, 0, 0, w, h);
                parent.children.add(win);
                windows.put(id, win);
            }
            case 2 -> attrs(slot, window(id), q, 12, q.getInt(8));
            case 3 -> {
                size(q, 8);
                var w = window(id);
                var r = extend(b, 44);
                r.putInt(8, 3)
                        .putShort(12, (short) 1)
                        .putInt(16, -1)
                        .put(25, (byte) 1)
                        .put(26, (byte) (w.viewable() ? 2 : w.mapped ? 1 : 0))
                        .putInt(28, 2)
                        .putInt(32, Arrays.stream(w.masks).reduce(0, (a, v) -> a | v))
                        .putInt(36, w.masks[slot]);
                return r.array();
            }
            case 4 -> {
                size(q, 8);
                destroy(window(id));
            }
            case 8, 10 -> {
                size(q, 8);
                map(window(id), op == 8);
            }
            case 9, 11 -> {
                size(q, 8);
                for (var child : window(id).children) map(child, op == 9);
            }
            case 12 -> {
                var w = window(id);
                int mask = u16(q, 8);
                size(q, 12 + 4 * Integer.bitCount(mask));
                int width = w.width(),
                        height = w.height(),
                        p = 12,
                        x = w.x,
                        y = w.y,
                        border = w.border;
                check((mask & ~127) == 0, 2, mask);
                for (int bit = 0; bit < 7; bit++)
                    if ((mask & (1 << bit)) != 0) {
                        int v = q.getInt(p);
                        p += 4;
                        switch (bit) {
                            case 0 -> x = (short) v;
                            case 1 -> y = (short) v;
                            case 2 -> width = v & 65535;
                            case 3 -> height = v & 65535;
                            case 4 -> border = v & 65535;
                            default -> {}
                        }
                    }
                if (w == root) return EMPTY;
                budget(width, height, w);
                changed(w);
                w.x = x;
                w.y = y;
                w.border = border;
                resize(w, width, height);
            }
            case 15 -> {
                var w = window(id);
                var r = extend(b, 32 + 4 * w.children.size());
                r.putInt(8, ROOT)
                        .putInt(12, w.parent == null ? 0 : w.parent.id)
                        .putShort(16, (short) w.children.size());
                r.position(32);
                for (var child : w.children) r.putInt(child.id);
                return r.array();
            }
            case 16 -> {
                String name = string(q, 8, u16(q, 4));
                check(name.length() <= 255, 11, 0);
                int atom = atoms.indexOf(name);
                if (atom < 0 && q.get(1) == 0) {
                    check(atoms.size() < 512, 11, 0);
                    atom = atoms.size();
                    atoms.add(name);
                }
                return b.putInt(8, Math.max(0, atom)).array();
            }
            case 17 -> {
                var name = atoms.get(atom(q, 4)).getBytes(StandardCharsets.ISO_8859_1);
                b.putShort(8, (short) name.length);
                return withData(b, name, 0, name.length);
            }
            case 19 -> {
                window(id);
                state.deleteProperty(id, atom(q, 8));
            }
            case 38 -> {
                var w = window(id);
                var child = childAt(w, pointerX, pointerY);
                return b.put(1, (byte) 1)
                        .putInt(8, ROOT)
                        .putInt(12, child == null ? 0 : child.id)
                        .putShort(16, (short) pointerX)
                        .putShort(18, (short) pointerY)
                        .putShort(20, (short) (pointerX - w.ax()))
                        .putShort(22, (short) (pointerY - w.ay()))
                        .putShort(24, (short) modifiers)
                        .array();
            }
            case 40 -> {
                var src = window(id);
                var dst = window(q.getInt(8));
                int x = src.ax() + q.getShort(12), y = src.ay() + q.getShort(14);
                var child = childAt(dst, x, y);
                return b.put(1, (byte) 1)
                        .putInt(8, child == null ? 0 : child.id)
                        .putShort(12, (short) (x - dst.ax()))
                        .putShort(14, (short) (y - dst.ay()))
                        .array();
            }
            case 41 -> {
                size(q, 24);
                int dx = q.getShort(20), dy = q.getShort(22);
                if (id != 0) {
                    var src = window(id);
                    int x = pointerX - src.ax() - q.getShort(12),
                            y = pointerY - src.ay() - q.getShort(14);
                    if (!src.viewable()
                            || x < 0
                            || y < 0
                            || x >= (u16(q, 16) == 0 ? src.width() - q.getShort(12) : u16(q, 16))
                            || y >= (u16(q, 18) == 0 ? src.height() - q.getShort(14) : u16(q, 18)))
                        return EMPTY;
                }
                int dest = q.getInt(8);
                pointer(
                        dest == 0 ? pointerX + dx : window(dest).ax() + dx,
                        dest == 0 ? pointerY + dy : window(dest).ay() + dy,
                        6,
                        0);
            }
            case 45, 94 -> {
                check(available(slot, id), 14, id);
                check(fonts.size() + cursors.size() < 128, 11, 0);
                if (op == 45) {
                    string(q, 12, u16(q, 8));
                    fonts.add(id);
                } else {
                    size(q, 32);
                    cursors.add(id);
                }
            }
            case 46, 95 -> {
                size(q, 8);
                check((op == 46 ? fonts : cursors).remove(id), op == 46 ? 7 : 6, id);
            }
            case 96 -> {
                size(q, 20);
                check(cursors.contains(id), 6, id);
            }
            case 47 -> {
                check(fonts.contains(id) || gcs.containsKey(id), 7, id);
                return fontInfo(b, null);
            }
            case 48 -> {
                int n = (q.capacity() - 8) / 2 - (q.get(1) != 0 ? 1 : 0);
                return b.putShort(8, (short) 11)
                        .putShort(10, (short) 3)
                        .putShort(12, (short) 11)
                        .putShort(14, (short) 3)
                        .putInt(16, n * 7)
                        .putInt(24, n * 7)
                        .array();
            }
            case 49, 50 -> {
                String pattern = string(q, 8, u16(q, 6)).toLowerCase(Locale.ROOT);
                boolean match =
                        u16(q, 4) > 0
                                && (pattern.equals("fixed")
                                        || pattern.equals("*")
                                        || (!pattern.contains("jis")
                                                && (pattern.contains("iso8859-1")
                                                        || pattern.endsWith("iso8859-*"))));
                String fixed = "-misc-fixed-medium-r-normal--14-140-75-75-c-70-iso8859-1";
                if (op == 49) {
                    if (!match) return b.array();
                    byte[] name = fixed.getBytes(StandardCharsets.US_ASCII);
                    byte[] list = new byte[1 + name.length];
                    list[0] = (byte) name.length;
                    System.arraycopy(name, 0, list, 1, name.length);
                    b.putShort(8, (short) 1);
                    return withData(b, list, 0, list.length);
                }
                byte[] end = extend(b, 60).array();
                if (!match) return end;
                byte[] info = fontInfo(b, fixed);
                byte[] both = Arrays.copyOf(info, info.length + end.length);
                System.arraycopy(end, 0, both, info.length, end.length);
                return both;
            }
            case 56 -> gc(id).change(q, q.getInt(8), 12);
            case 59 -> {
                var gc = gc(id);
                check(
                        q.capacity() >= 12 && (q.capacity() - 12) % 8 == 0 && q.capacity() <= 8204,
                        16,
                        0);
                var path = new java.awt.geom.Path2D.Double();
                for (int p = 12; p < q.capacity(); p += 8)
                    path.append(
                            new Rectangle(
                                    q.getShort(p), q.getShort(p + 2), u16(q, p + 4), u16(q, p + 6)),
                            false);
                gc.clip = path;
                gc.clipX = q.getShort(8);
                gc.clipY = q.getShort(10);
            }
            case 61 -> {
                size(q, 16);
                var w = window(id);
                int x = q.getShort(8), y = q.getShort(10);
                fill(
                        w,
                        x,
                        y,
                        u16(q, 12) == 0 ? w.width() - x : u16(q, 12),
                        u16(q, 14) == 0 ? w.height() - y : u16(q, 14));
                changed(w);
                if (q.get(1) != 0) expose(w);
            }
            case 62 -> {
                size(q, 28);
                var src = surface(id);
                int dst = q.getInt(8);
                var g = gc(q.getInt(12)).graphics(surface(dst));
                int sx = q.getShort(16),
                        sy = q.getShort(18),
                        x = q.getShort(20),
                        y = q.getShort(22),
                        w = u16(q, 24),
                        h = u16(q, 26);
                try {
                    g.drawImage(src, x, y, x + w, y + h, sx, sy, sx + w, sy + h, null);
                } finally {
                    g.dispose();
                }
                changed(windows.get(dst));
            }
            case 64, 65, 66, 67, 68, 69, 70, 71, 74, 75, 76, 77 -> {
                Raster.draw(q, op, surface(id), gc(q.getInt(8)));
                changed(windows.get(id));
            }
            case 84 -> {
                size(q, 16);
                int red = u16(q, 8), green = u16(q, 10), blue = u16(q, 12);
                return b.putShort(8, (short) red)
                        .putShort(10, (short) green)
                        .putShort(12, (short) blue)
                        .putInt(16, (red >>> 8) << 16 | (green >>> 8) << 8 | (blue >>> 8))
                        .array();
            }
            case 91 -> {
                int n = (q.capacity() - 8) / 4;
                check(n >= 0 && n <= 4096, 16, 0);
                var r = extend(b, 32 + 8 * n);
                r.putShort(8, (short) n);
                for (int i = 0; i < n; i++) {
                    int rgb = q.getInt(8 + 4 * i);
                    for (int j = 0; j < 3; j++)
                        r.putShort(
                                32 + 8 * i + 2 * j, (short) (((rgb >>> (16 - 8 * j)) & 255) * 257));
                }
                return r.array();
            }
            case 101 -> {
                int start = Byte.toUnsignedInt(q.get(4)), n = Byte.toUnsignedInt(q.get(5));
                check(start >= 8 && start + n <= 256, 2, start);
                var r = extend(b, 32 + 8 * n);
                r.put(1, (byte) 2);
                for (int i = 0; i < 2 * n; i++) {
                    int k = (start - 9) * 2 + i;
                    if (k >= 0 && k < CoreTables.US_KEYSYMS.length)
                        r.putInt(32 + 4 * i, CoreTables.US_KEYSYMS[k]);
                }
                return r.array();
            }
            case 119 -> {
                var r = extend(b, 48);
                r.put(1, (byte) 2);
                r.position(32);
                r.put(new byte[] {50, 62, 66, 0, 37, 105, 64, 108, 77, 0, 0, 0, 0, 0, 0, 0});
                return r.array();
            }
            case 28, 29 -> {
                /* Passive grabs have no global effect in the pilot. */
            }
            default -> throw new ProtocolError(1, 0);
        }
        return EMPTY;
    }

    /** Decodes a length-delimited X STRING within the current request. */
    static String string(ByteBuffer q, int start, int length) throws ProtocolError {
        check(start + length <= q.capacity(), 16, 0);
        return new String(q.array(), start, length, StandardCharsets.ISO_8859_1);
    }

    /** Returns an unsigned 16-bit field in the client's byte order. */
    static int u16(ByteBuffer q, int pos) {
        return Short.toUnsignedInt(q.getShort(pos));
    }

    /** Copies a reply header and encodes the padded size of its additional data. */
    static ByteBuffer extend(ByteBuffer b, int size) {
        size = (size + 3) & ~3;
        return ByteBuffer.wrap(Arrays.copyOf(b.array(), size))
                .order(b.order())
                .putInt(4, (size - 32) / 4);
    }

    /** Encodes fixed metrics, optionally followed by the font listing name. */
    private static byte[] fontInfo(ByteBuffer b, String name) {
        int length = name == null ? 0 : name.length();
        var r = extend(b, 60 + length);
        for (int p : new int[] {8, 24})
            r.putShort(p + 2, (short) 7)
                    .putShort(p + 4, (short) 7)
                    .putShort(p + 6, (short) 11)
                    .putShort(p + 8, (short) 3);
        r.putShort(42, (short) 255)
                .putShort(44, (short) 63)
                .put(51, (byte) 1)
                .putShort(52, (short) 11)
                .putShort(54, (short) 3);
        if (name != null) {
            r.put(1, (byte) length);
            r.position(60);
            r.put(name.getBytes(StandardCharsets.US_ASCII));
        }
        return r.array();
    }

    /** Transfers bounded bitmap or true-color scanlines between an X client and a drawable. */
    byte[] imageTransfer(ByteBuffer q, ByteBuffer b, boolean put, int id) throws ProtocolError {
        BufferedImage im = surface(id);
        int w = u16(q, 12), h = u16(q, 14);
        int x = q.getShort(put ? 16 : 8), y = q.getShort(put ? 18 : 10);
        int format = Byte.toUnsignedInt(q.get(1));
        int depth = windows.containsKey(id) ? 24 : state.resources.get(id).depth();
        int sourceDepth = put ? Byte.toUnsignedInt(q.get(21)) : depth;
        boolean bitmap = sourceDepth == 1;
        int pad = put ? Byte.toUnsignedInt(q.get(20)) : 0;
        check(format == 2 || (put && (format == 0 || (format == 1 && bitmap))), 2, format);
        check(format == 0 ? bitmap : sourceDepth == depth, 8, id);
        check(pad < 32 && (format != 2 || pad == 0), 2, pad);
        int stride = bitmap ? ((w + pad + 31) / 32) * 4 : 4 * w;
        long bytes = (long) stride * h;
        check(bytes <= 65536 - (put ? 24 : 32), 11, 0);
        check((long) w * h <= 131072, 11, 0);
        size(q, put ? 24 + (int) bytes : 20);
        var gc = put ? gc(q.getInt(8)) : null;
        if (!put)
            check(x >= 0 && y >= 0 && x + w <= im.getWidth() && y + h <= im.getHeight(), 8, id);
        byte[] data = put ? q.array() : new byte[(int) bytes];
        var pixels = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        for (int row = 0; row < h; row++)
            for (int col = 0; col < w; col++) {
                if (put) {
                    if (x + col < 0
                            || y + row < 0
                            || x + col >= im.getWidth()
                            || y + row >= im.getHeight()) continue;
                    if (gc.clip != null
                            && !gc.clip.contains(
                                    x + col - gc.clipX + 0.5, y + row - gc.clipY + 0.5)) continue;
                    int color;
                    if (bitmap) {
                        int bit =
                                (data[24 + row * stride + (col + pad) / 8] >>> ((col + pad) & 7))
                                        & 1;
                        color = format == 0 ? (bit == 1 ? gc.foreground : gc.background) : bit;
                    } else color = pixels.getInt(24 + row * stride + col * 4);
                    if (gc.function == 6) color ^= im.getRGB(x + col, y + row);
                    im.setRGB(x + col, y + row, depth == 1 ? color & 1 : color);
                } else {
                    int color = im.getRGB(x + col, y + row) & q.getInt(16) & 0xffffff;
                    if (bitmap) data[row * stride + col / 8] |= (byte) ((color & 1) << (col & 7));
                    else pixels.putInt(row * stride + col * 4, color);
                }
            }
        if (put) {
            changed(windows.get(id));
            return EMPTY;
        }
        b.put(1, (byte) depth).putInt(8, windows.containsKey(id) ? 3 : 0);
        return withData(b, data, 0, data.length);
    }

    /** Returns the topmost mapped immediate child containing the root coordinates. */
    private Window childAt(Window parent, int x, int y) {
        for (Window w : parent.children.reversed()) {
            int left = w.ax() - w.border, top = w.ay() - w.border;
            if (w.mapped
                    && x >= left
                    && y >= top
                    && x < left + w.width() + 2 * w.border
                    && y < top + w.height() + 2 * w.border) return w;
        }
        return null;
    }

    /** Returns the innermost mapped window beneath the virtual pointer. */
    private Window underPointer() {
        Window current = root, child;
        while ((child = childAt(current, pointerX, pointerY)) != null) current = child;
        return current;
    }

    /** Delivers a core input event with coordinates relative to the selecting window. */
    private void input(Window target, int mask, int type, int detail, boolean propagate) {
        Window child = null;
        for (Window w = target; w != null; child = w, w = w.parent) {
            boolean sent = false;
            for (int slot = 1; slot < w.masks.length; slot++) {
                if ((w.masks[slot] & mask) == 0) continue;
                int id = w.id, sub = child == null ? 0 : child.id;
                int x = pointerX - w.ax(), y = pointerY - w.ay();
                send(
                        slot,
                        type,
                        detail,
                        e -> {
                            e.putInt(4, (int) System.currentTimeMillis())
                                    .putInt(8, ROOT)
                                    .putInt(12, id)
                                    .putInt(16, sub)
                                    .putShort(20, (short) pointerX)
                                    .putShort(22, (short) pointerY)
                                    .putShort(24, (short) x)
                                    .putShort(26, (short) y)
                                    .putShort(28, (short) modifiers);
                            if (type == 7 || type == 8) e.put(31, (byte) 3);
                            else e.put(30, (byte) 1);
                        });
                sent = true;
            }
            if (sent || !propagate) break;
        }
    }

    /** Routes virtual pointer motion or a button transition and updates the state mask. */
    synchronized void pointer(int x, int y, int type, int button) {
        pointerX = Math.clamp(x, 0, root.width() - 1);
        pointerY = Math.clamp(y, 0, root.height() - 1);
        Window target = underPointer();
        if (target.id != lastWindow) {
            input(windows.get(lastWindow), 32, 8, 3, false);
            input(target, 16, 7, 3, false);
            lastWindow = target.id;
        }
        int bit = button > 0 ? 1 << (7 + button) : 0;
        if (type == 6) {
            int motion = 64 | ((modifiers & 0x1f00) != 0 ? 8192 : 0) | (modifiers & 0x1f00);
            input(target, motion, 6, 0, true);
        } else if (type == 4) {
            pressed.put(-button, target.id);
            input(target, 4, 4, button, true);
            modifiers |= bit;
        } else {
            Integer id = pressed.remove(-button);
            if (id != null) input(windows.get(id), 8, 5, button, true);
            modifiers &= ~bit;
        }
    }

    /** Routes an X keycode to the focused window and pairs releases with their presses. */
    synchronized void key(int code, boolean down) {
        if (code == 0) return;
        Window target = state.focus == 1 ? underPointer() : windows.get(state.focus);
        if (target == root && state.focus == 1) {
            for (Window w : root.children.reversed())
                if (w.viewable()) {
                    target = w;
                    break;
                }
        }
        if (down && target != null) pressed.put(code, target.id);
        else if (!down) {
            Integer id = pressed.remove(code);
            target = id == null ? null : windows.get(id);
        }
        int bit =
                switch (code) {
                    case 50, 62 -> 1;
                    case 37, 105 -> 4;
                    case 64, 108 -> 8;
                    default -> 0;
                };
        input(target, down ? 1 : 2, down ? 2 : 3, code, true);
        modifiers = down ? modifiers | bit : modifiers & ~bit;
    }

    /** Releases held input in reverse acquisition order when native focus is lost. */
    synchronized void releaseInput() {
        for (int code : new ArrayList<>(pressed.keySet()).reversed()) {
            if (code < 0) pointer(pointerX, pointerY, 5, -code);
            else key(code, false);
        }
        modifiers = 0;
    }

    /** Requests WM_DELETE_WINDOW on each mapped top level or retires its unsupported client. */
    synchronized void closeScreen() {
        releaseInput();
        int protocols = atoms.indexOf("WM_PROTOCOLS"), delete = atoms.indexOf("WM_DELETE_WINDOW");
        for (Window w : root.children)
            if (w.mapped) {
                if (delete > 0 && state.hasAtom(w.id, protocols, delete)) {
                    send(
                            w.owner,
                            33,
                            32,
                            e ->
                                    e.putInt(4, w.id)
                                            .putInt(8, protocols)
                                            .putInt(12, delete)
                                            .putInt(16, (int) System.currentTimeMillis()));
                } else if (streams.containsKey(w.owner)) streams.get(w.owner).overflow = true;
            }
    }

    /**
     * One composited region. Width and height describe the logical screen, mapped controls stage
     * visibility, region locates the packed ARGB pixels.
     */
    record Frame(int width, int height, boolean mapped, Rectangle region, int[] pixels) {}

    /** Consumes accumulated damage on the compositor thread or returns null when unchanged. */
    synchronized Frame snapshot() {
        if (dirty == null) return null;
        Rectangle r = dirty.intersection(new Rectangle(0, 0, root.width(), root.height()));
        dirty = null;
        if (r.isEmpty()) return null;
        BufferedImage image = Raster.image(r.width, r.height);
        Graphics2D g = image.createGraphics();
        try {
            g.translate(-r.x, -r.y);
            compose(root, g);
        } finally {
            g.dispose();
        }
        return new Frame(
                root.width(),
                root.height(),
                root.children.stream().anyMatch(w -> w.mapped),
                r,
                image.getRGB(0, 0, r.width, r.height, null, 0, r.width));
    }

    /** Paints a subtree in stacking order, clipped to each ancestor's drawable. */
    private void compose(Window w, Graphics2D parent) {
        Graphics2D g = (Graphics2D) parent.create();
        try {
            g.translate(w.x, w.y);
            if (w.border > 0) {
                g.setColor(new Color(w.borderColor));
                g.fillRect(0, 0, w.width() + 2 * w.border, w.height() + 2 * w.border);
                g.translate(w.border, w.border);
            }
            g.clipRect(0, 0, w.width(), w.height());
            g.drawImage(w.pixels, 0, 0, null);
            for (Window child : w.children) if (child.mapped) compose(child, g);
        } finally {
            g.dispose();
        }
    }
}
