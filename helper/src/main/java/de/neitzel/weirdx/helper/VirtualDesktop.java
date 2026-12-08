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

    /** Per-client queue limit, with equivalent space reserved in a combined IPC response. */
    private static final int EVENT_LIMIT = 256;

    /** Masks for structure notifications on a window and its parent. */
    private static final int STRUCTURE = 1 << 17, SUBSTRUCTURE = 1 << 19, REDIRECT = 1 << 20;

    /** Largest single reply that always fits next to the bounded event queue. */
    static final int REPLY_BYTES =
            de.neitzel.weirdx.core.DisplayProtocol.FRAME_BYTES - EVENT_LIMIT * 32;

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

    /** Allocated font IDs, sharing the client resource namespace. */
    final Set<Integer> fonts = new HashSet<>();

    /** Addressable cursors. Windows can retain cursors after the resource ID is closed. */
    private final Map<Integer, VirtualCursor> cursors = new HashMap<>();

    /** Atom names indexed by their display-local wire IDs. */
    final ArrayList<String> atoms = new ArrayList<>(Arrays.asList(CoreTables.ATOMS));

    /** Per-channel bounded event queues. */
    final Map<Integer, EventStream> streams = new HashMap<>();

    /** Foreign windows to preserve when their window manager disconnects. */
    private final Map<Integer, Set<Window>> saveSets = new HashMap<>();

    /** Server-owned screen window. */
    final Window root;

    /** Whether mapping a window may start JavaFX. */
    final boolean visible;

    /** Whether the native desktop manages the individual mapped X toplevels. */
    private final boolean rootless;

    /** Native focus owner and the stage anchoring local pointer hit testing. */
    private Window nativeFocus, pointerStage;

    /** Asynchronous X grabs scoped to the owning native window and its popups. */
    private Grab pointerGrab, keyboardGrab;

    /** Timestamps retained across releases for the two X input devices. */
    private int pointerGrabTime, keyboardGrabTime;

    /** Whether the pointer most recently left a native surface for the local desktop. */
    private boolean pointerOutside;

    /** Virtual root coordinates, X state mask and last pointer window. */
    int pointerX, pointerY, modifiers, lastWindow = ROOT;

    /** Colormap resources and static color capabilities of the default visual. */
    private final TrueColor colors = new TrueColor();

    /** Name of the core fixed-width font. */
    private static final String FIXED_FONT =
            "-misc-fixed-medium-r-normal--14-140-75-75-c-70-iso8859-1";

    /** Built-in names, including the ISO-8859 face requested by Xt widgets. */
    private static final java.util.List<String> FONT_NAMES =
            java.util.List.of(
                    "fixed",
                    FIXED_FONT,
                    "-misc-fixed-bold-r-normal--13-120-75-75-c-70-iso8859-1",
                    "cursor");

    /** Mappings owned by this virtual display. */
    private final VirtualInput devices;

    /** Native keyboard policy selected before presentation starts. */
    final KeyboardConfiguration keyboard;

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
        Window parent;

        /** Children in bottom-to-top stacking order. */
        final ArrayList<Window> children = new ArrayList<>();

        /** Selected X event mask indexed by client slot. */
        final int[] masks = new int[de.neitzel.weirdx.core.DisplayProtocol.CLIENTS + 1];

        /** Placement relative to the parent, border width and RGB paint values. */
        int x, y, border, background, borderColor;

        /** Mapping state independent of ancestor visibility. */
        boolean mapped;

        /** Window class and window-manager override attribute. */
        boolean inputOnly, overrideRedirect;

        /** Managed window chosen for the current root-level popup mapping. */
        Window popupOwner;

        /** Event masks stopped at this window during propagation. */
        int doNotPropagate;

        /** X bit gravity. Zero discards old pixels on resize. */
        int bitGravity;

        /** Installed or selectable colormap associated with this window. */
        int colormap = TrueColor.DEFAULT_MAP;

        /** Window cursor, with null meaning inheritance from the parent. */
        VirtualCursor cursor;

        /** Private drawable contents inside the border. */
        BufferedImage pixels;

        /** Whether the independently composed native surface needs another image. */
        boolean surfaceDirty = true;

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

        /** Last request processed for this recipient. */
        int sequence;

        /** Creates an empty event queue in the negotiated byte order. */
        EventStream(ByteOrder order) {
            this.order = order;
        }
    }

    /**
     * Constructs the shared root and its offscreen pixel backing.
     * @param state display resources and authorization scope
     * @param visible enables local stage presentation
     * @param rootless uses separate stages for managed windows
     * @param keyboard initial map and session-local replacement rules
     */
    VirtualDesktop(DisplayState state, boolean visible, boolean rootless, KeyboardConfiguration keyboard) {
        this.keyboard = keyboard;
        devices = new VirtualInput(keyboard);
        this.state = state;
        this.visible = visible;
        this.rootless = rootless;
        if (rootless) {
            pointerOutside = true;
            lastWindow = 0;
        }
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

    /** Records a processed request before it can generate notifications. */
    void beginRequest(int slot, int sequence) {
        streams.get(slot).sequence = sequence;
    }

    /** Delivers the ordered queue before the request reply, or rejects a retired stream. */
    byte[] eventsAndReply(int slot, byte[] reply) throws IOException {
        var stream = streams.get(slot);
        if (stream == null || stream.overflow) throw new IOException("Client event stream closed");
        if (stream.events.isEmpty()) return reply;
        var result = ByteBuffer.allocate(32 * stream.events.size() + reply.length);
        while (!stream.events.isEmpty()) result.put(stream.events.remove());
        return result.put(reply).array();
    }

    /** Encodes the type-specific fields of a core event. */
    interface Fields {
        /** Writes event data at absolute offsets in client byte order. */
        void write(ByteBuffer event);
    }

    /** Appends an event, revoking only this queue if its limit has been reached. */
    void send(int slot, int type, int detail, Fields fields) {
        var stream = streams.get(slot);
        if (stream == null || stream.overflow) return;
        if (stream.events.size() >= EVENT_LIMIT) {
            stream.overflow = true;
            return;
        }
        var e = ByteBuffer.allocate(32).order(stream.order);
        e.put(0, (byte) type).put(1, (byte) detail).putShort(2, (short) stream.sequence);
        fields.write(e);
        stream.events.add(e.array());
    }

    /** Delivers a window notification to each interested client. */
    void event(Window w, int mask, int type, Fields fields) {
        for (int s = 1; s < w.masks.length; s++)
            if ((w.masks[s] & mask) != 0) send(s, type, 0, fields);
    }

    /** Destroys resources owned by the slot and drops its event selections. */
    void release(int slot) {
        streams.remove(slot);
        for (Window w : windows.values()) w.masks[slot] = 0;
        if (state.security.restricted(slot)) protectTrustedDescendants(slot);
        restoreSaveSet(slot);
        for (Window w : new ArrayList<>(windows.values()))
            if (w.owner == slot && windows.containsKey(w.id)) destroy(w);
        gcs.keySet().removeIf(id -> id >>> 21 == slot);
        fonts.removeIf(id -> id >>> 21 == slot);
        cursors.keySet().removeIf(id -> id >>> 21 == slot);
        colors.release(slot, this);
    }

    /** Keeps deliberately reparented trusted windows alive when an untrusted ancestor retires. */
    private void protectTrustedDescendants(int slot) {
        for (Window w : new ArrayList<>(windows.values())) {
            if (w == root || state.security.restricted(w.owner)) continue;
            Window ancestor = w.parent;
            while (ancestor != null && ancestor.owner != slot) ancestor = ancestor.parent;
            if (ancestor != null)
                moveToParent(w, root, w.ax() - w.border, w.ay() - w.border, w.owner);
        }
    }

    /** Restores saved windows whose ancestors are being retired and maps them if necessary. */
    private void restoreSaveSet(int slot) {
        var saved = saveSets.remove(slot);
        if (saved == null) return;
        for (Window w : saved) {
            Window survivor = w.parent;
            for (Window ancestor = w.parent; ancestor != null; ancestor = ancestor.parent)
                if (ancestor.owner == slot) survivor = ancestor.parent;
            if (survivor != w.parent)
                moveToParent(
                        w,
                        survivor,
                        w.ax() - w.border - survivor.ax(),
                        w.ay() - w.border - survivor.ay(),
                        slot);
            if (!w.mapped) map(w, true, slot);
        }
    }

    /** Updates the caller's set of windows to preserve on disconnect. */
    private void changeSaveSet(int slot, ByteBuffer q) throws ProtocolError {
        size(q, 8);
        var w = window(q.getInt(4));
        int mode = Byte.toUnsignedInt(q.get(1));
        check(mode <= 1, 2, mode);
        check(w.owner != slot && w != root, 8, 0);
        var saved = saveSets.computeIfAbsent(slot, key -> new LinkedHashSet<>());
        if (mode == 0) saved.add(w);
        else saved.remove(w);
    }

    /** Verifies ownership of a prospective XID and uniqueness across resource types. */
    boolean available(int slot, int id) {
        return id >>> 21 == slot
                && !windows.containsKey(id)
                && !state.resources.containsKey(id)
                && !fonts.contains(id)
                && !cursors.containsKey(id)
                && !colors.contains(id);
    }

    /** Resolves an atom from the request or raises BadAtom. */
    int atom(ByteBuffer q, int at) throws ProtocolError {
        int id = q.getInt(at);
        check(id > 0 && id < atoms.size(), 5, id);
        return id;
    }

    /** Looks up a window-manager hint without interning a new atom. */
    int atomId(String name) {
        return Math.max(0, atoms.indexOf(name));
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
        if (w != null) {
            check(!w.inputOnly, 9, id);
            return w.pixels;
        }
        var d = state.resources.get(id);
        check(d != null && d.image() != null, 9, id);
        return d.image();
    }

    /** Installs drawing attributes after validating the GC value list. */
    void createGC(int id, ByteBuffer q, int mask, int depth) throws ProtocolError {
        var gc = new Raster.GC(depth);
        gc.change(q, mask, 16);
        gcs.put(id, gc);
    }

    /** Resolves a graphics context or raises BadGC. */
    Raster.GC gc(int id) throws ProtocolError {
        var g = gcs.get(id);
        check(g != null, 13, id);
        return g;
    }

    /** Returns the pixel depth of a validated drawable. */
    int depth(int drawable) {
        return windows.containsKey(drawable) ? 24 : state.resources.get(drawable).depth();
    }

    /** Resolves a GC compatible with the specified drawable. */
    private Raster.GC drawingContext(int id, int drawable) throws ProtocolError {
        var g = gc(id);
        check(g.depth == depth(drawable), 8, 0);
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
        if (rootless) {
            Window top = toplevel(w);
            if (top != null) top.surfaceDirty = true;
            return;
        }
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
        if (!w.viewable() || w.inputOnly) return;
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
    private void map(Window w, boolean mapped, int requester) {
        if (w == root || w.mapped == mapped) return;
        if (mapped
                && !w.overrideRedirect
                && redirect(
                        w.parent,
                        requester,
                        REDIRECT,
                        20,
                        0,
                        e -> e.putInt(4, w.parent.id).putInt(8, w.id))) return;
        changed(w);
        w.mapped = mapped;
        changed(w);
        structure(
                w,
                mapped ? 19 : 18,
                (e, recipient) ->
                        e.putInt(4, recipient)
                                .putInt(8, w.id)
                                .put(12, (byte) (mapped && w.overrideRedirect ? 1 : 0)));
        if (!mapped) {
            if (pointerStage == w) rootlessPointerExited(w);
            w.popupOwner = null;
            if (pointerGrab != null && !pointerGrab.valid()) pointerGrab = null;
            if (keyboardGrab != null && !keyboardGrab.valid()) keyboardGrab = null;
            state.revertFocus();
            return;
        }
        if (rootless && w.parent == root && w.overrideRedirect && !w.inputOnly)
            w.popupOwner = findPopupOwner(w);
        expose(w);
        if (visible && !started && !w.inputOnly && w.viewable()) {
            started = true;
            changed(root);
            FxScreen.show(this, rootless);
        }
    }

    /** Sends a window-manager request to the other client holding the redirect mask. */
    private boolean redirect(
            Window w, int requester, int mask, int type, int detail, Fields fields) {
        for (int slot = 1; slot < w.masks.length; slot++) {
            if (slot != requester && (w.masks[slot] & mask) != 0) {
                send(slot, type, detail, fields);
                return true;
            }
        }
        return false;
    }

    /** Encodes a tree notification for either the affected window or its parent. */
    private interface StructureFields {
        /** Writes fields including the selected event window. */
        void write(ByteBuffer event, int recipient);
    }

    /** Reports a structural transition to interested clients on both levels. */
    private void structure(Window w, int type, StructureFields fields) {
        event(w, STRUCTURE, type, e -> fields.write(e, w.id));
        if (w.parent != null)
            event(w.parent, SUBSTRUCTURE, type, e -> fields.write(e, w.parent.id));
    }

    /** Retires the subtree and invalidates its former pixels. */
    private void destroy(Window w) {
        if (w == root) return;
        map(w, false, w.owner);
        for (var child : new ArrayList<>(w.children)) destroy(child);
        structure(w, 17, (e, recipient) -> e.putInt(4, recipient).putInt(8, w.id));
        state.dropProperties(w.id);
        state.selectionWindowDestroyed(w.id);
        for (var saved : saveSets.values()) saved.remove(w);
        w.parent.children.remove(w);
        windows.remove(w.id);
    }

    /** Moves an existing window between parents without changing its resource ownership. */
    private void reparent(int slot, ByteBuffer q) throws ProtocolError {
        size(q, 16);
        Window w = window(q.getInt(4)), parent = window(q.getInt(8));
        check(w != root && !descendsFrom(parent, w) && (!parent.inputOnly || w.inputOnly), 8, 0);
        moveToParent(w, parent, q.getShort(12), q.getShort(14), slot);
    }

    /** Moves a window after parent validation, retaining its backing and XID. */
    private void moveToParent(Window w, Window parent, int x, int y, int slot) {
        Window old = w.parent;
        boolean mapped = w.mapped;
        map(w, false, slot);
        old.children.remove(w);
        parent.children.add(w);
        w.parent = parent;
        w.x = x;
        w.y = y;
        StructureFields fields =
                (e, recipient) ->
                        e.putInt(4, recipient)
                                .putInt(8, w.id)
                                .putInt(12, parent.id)
                                .putShort(16, (short) w.x)
                                .putShort(18, (short) w.y)
                                .put(20, (byte) (w.overrideRedirect ? 1 : 0));
        structure(w, 21, fields);
        if (old != parent) event(old, SUBSTRUCTURE, 21, e -> fields.write(e, old.id));
        if (mapped) map(w, true, slot);
    }

    /** Reads the selected window attributes from a padded wire request. */
    private void attrs(int slot, Window w, ByteBuffer q, int pos, int mask) throws ProtocolError {
        size(q, pos + 4 * Integer.bitCount(mask));
        check((mask & ~0x7fff) == 0, 2, mask);
        check(!w.inputOnly || (mask & ~0x5a20) == 0, 8, 0);
        // Validate the selected fields before changing a live window.
        for (int bit = 0, offset = pos; bit < 15; bit++) {
            if ((mask & (1 << bit)) == 0) continue;
            int value = q.getInt(offset);
            offset += 4;
            if (bit == 4) check(value >= 0 && value <= 10, 2, value);
            if (bit == 9) check(value == 0 || value == 1, 2, value);
            if (bit == 14 && value != 0) check(cursors.containsKey(value), 6, value);
            if (bit == 13) {
                if (value != 0) colors.validate(value);
                else check(w.parent != null && w.parent.colormap != 0, 8, 0);
            }
            if (bit == 11) {
                check((value & ~0x1ffffff) == 0, 2, value);
                check(!rootless || w != root || (value & REDIRECT) == 0, 10, 0);
                int exclusive = value & ((1 << 2) | (1 << 18) | REDIRECT);
                for (int other = 1; other < w.masks.length; other++)
                    check(other == slot || (w.masks[other] & exclusive) == 0, 10, 0);
            }
        }
        for (int bit = 0; bit < 15; bit++)
            if ((mask & (1 << bit)) != 0) {
                int v = q.getInt(pos);
                pos += 4;
                switch (bit) {
                    case 1 -> w.background = v;
                    case 3 -> w.borderColor = v;
                    case 4 -> w.bitGravity = v;
                    case 9 -> {
                        boolean override = v != 0;
                        if (w.overrideRedirect != override) {
                            w.overrideRedirect = override;
                            if (rootless && w.parent == root && w.mapped && !w.inputOnly) {
                                w.popupOwner = override ? findPopupOwner(w) : null;
                                changed(w);
                            }
                        }
                    }
                    case 11 -> w.masks[slot] = v;
                    case 12 -> w.doNotPropagate = v;
                    case 13 -> {
                        int map = v == 0 ? w.parent.colormap : v;
                        if (map != w.colormap) {
                            w.colormap = map;
                            colors.notify(w, true, this);
                        }
                    }
                    case 14 -> w.cursor = cursors.get(v);
                    default -> {}
                }
            }
    }

    /** Applies bit gravity to resized backing storage and reports the resulting geometry. */
    private void resize(Window w, int width, int height) throws ProtocolError {
        budget(width, height, w);
        changed(w);
        boolean sizeChanged = width != w.width() || height != w.height();
        if (sizeChanged) {
            var old = w.pixels;
            w.pixels = Raster.image(width, height);
            fill(w, 0, 0, width, height);
            if (w.bitGravity != 0) {
                int dx = width - old.getWidth(), dy = height - old.getHeight();
                int column = w.bitGravity == 10 ? 0 : (w.bitGravity - 1) % 3;
                int row = w.bitGravity == 10 ? 0 : (w.bitGravity - 1) / 3;
                var g = w.pixels.createGraphics();
                try {
                    g.drawImage(old, dx * column / 2, dy * row / 2, null);
                } finally {
                    g.dispose();
                }
            }
        }
        changed(w);
        int next = w.parent == null ? 0 : w.parent.children.indexOf(w) + 1;
        int above =
                w.parent != null && next < w.parent.children.size()
                        ? w.parent.children.get(next).id
                        : 0;
        structure(
                w,
                22,
                (e, recipient) ->
                        e.putInt(4, recipient)
                                .putInt(8, w.id)
                                .putInt(12, above)
                                .putShort(16, (short) w.x)
                                .putShort(18, (short) w.y)
                                .putShort(20, (short) width)
                                .putShort(22, (short) height)
                                .putShort(24, (short) w.border)
                                .put(26, (byte) (w.overrideRedirect ? 1 : 0)));
        if (sizeChanged) expose(w);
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

    /** Validates ConfigureWindow, then applies geometry and stacking or redirects it to the WM. */
    private void configure(int slot, ByteBuffer q) throws ProtocolError {
        check(q.capacity() >= 12, 16, 0);
        Window w = window(q.getInt(4));
        int mask = u16(q, 8);
        size(q, 12 + 4 * Integer.bitCount(mask));
        check((mask & ~127) == 0, 2, mask);
        int[] values = {w.x, w.y, w.width(), w.height(), w.border, 0, 0};
        for (int bit = 0, p = 12; bit < values.length; bit++)
            if ((mask & (1 << bit)) != 0) {
                values[bit] = q.getInt(p);
                p += 4;
            }
        if (w == root) return;
        int x = (short) values[0], y = (short) values[1];
        int width = values[2] & 0xffff, height = values[3] & 0xffff, border = values[4] & 0xffff;
        int mode = values[6];
        check(width != 0 && height != 0, 2, 0);
        check(mode >= 0 && mode <= 4, 2, mode);
        check(!w.inputOnly || border == 0, 8, 0);
        Window sibling = (mask & 32) == 0 ? null : window(values[5]);
        check(
                sibling == null || ((mask & 64) != 0 && sibling != w && sibling.parent == w.parent),
                8,
                0);
        if (!w.overrideRedirect
                && redirect(
                        w.parent,
                        slot,
                        REDIRECT,
                        23,
                        mode,
                        e ->
                                e.putInt(4, w.parent.id)
                                        .putInt(8, w.id)
                                        .putInt(12, values[5])
                                        .putShort(16, (short) x)
                                        .putShort(18, (short) y)
                                        .putShort(20, (short) width)
                                        .putShort(22, (short) height)
                                        .putShort(24, (short) border)
                                        .putShort(26, (short) mask))) return;
        boolean resized = width != w.width() || height != w.height();
        boolean resizeBlocked =
                resized
                        && redirect(
                                w,
                                slot,
                                1 << 18,
                                25,
                                0,
                                e ->
                                        e.putInt(4, w.id)
                                                .putShort(8, (short) width)
                                                .putShort(10, (short) height));
        int nextWidth = resizeBlocked ? w.width() : width,
                nextHeight = resizeBlocked ? w.height() : height;
        budget(nextWidth, nextHeight, w);
        changed(w);
        boolean restacked =
                (mask & 64) != 0
                        && restack(
                                w,
                                sibling,
                                mode,
                                new Rectangle(
                                        x, y, nextWidth + 2 * border, nextHeight + 2 * border));
        if (!restacked
                && w.x == x
                && w.y == y
                && w.border == border
                && w.width() == nextWidth
                && w.height() == nextHeight) return;
        w.x = x;
        w.y = y;
        w.border = border;
        resize(w, nextWidth, nextHeight);
    }

    /** Reorders a window using X11 stacking modes and overlap in the requested geometry. */
    private boolean restack(Window w, Window sibling, int mode, Rectangle geometry) {
        var stack = w.parent.children;
        int index = stack.indexOf(w);
        int target;
        if (mode <= 1) {
            target =
                    sibling == null
                            ? (mode == 0 ? stack.size() : 0)
                            : stack.indexOf(sibling) + (mode == 0 ? 1 : 0);
        } else {
            boolean covered = false, covers = false;
            if (!w.mapped || w.inputOnly) return false;
            for (int i = 0; i < stack.size(); i++) {
                Window other = stack.get(i);
                if (i == index
                        || (sibling != null && other != sibling)
                        || !overlaps(other, geometry)) continue;
                if (i > index) covered = true;
                else covers = true;
            }
            if ((mode == 2 || mode == 4) && covered) target = stack.size();
            else if ((mode == 3 || mode == 4) && covers) target = 0;
            else return false;
        }
        if (target > index) target--;
        if (target == index) return false;
        stack.remove(index);
        stack.add(target, w);
        return true;
    }

    /** Tests whether the mapped InputOutput window overlaps the proposed sibling rectangle. */
    private static boolean overlaps(Window w, Rectangle region) {
        return w.mapped
                && !w.inputOnly
                && region.intersects(w.x, w.y, w.width() + 2 * w.border, w.height() + 2 * w.border);
    }

    /** Raises the lowest occluded or lowers the highest occluding window. */
    private void circulate(int slot, ByteBuffer q) throws ProtocolError {
        size(q, 8);
        Window parent = window(q.getInt(4));
        int direction = Byte.toUnsignedInt(q.get(1));
        check(direction <= 1, 2, direction);
        var stack = parent.children;
        var ordered = direction == 0 ? stack : stack.reversed();
        for (int i = 0; i < ordered.size(); i++) {
            Window w = ordered.get(i);
            if (!w.mapped || w.inputOnly) continue;
            var bounds =
                    new Rectangle(w.x, w.y, w.width() + 2 * w.border, w.height() + 2 * w.border);
            boolean obscured =
                    ordered.subList(i + 1, ordered.size()).stream()
                            .anyMatch(other -> overlaps(other, bounds));
            if (!obscured) continue;
            if (redirect(
                    parent,
                    slot,
                    REDIRECT,
                    27,
                    0,
                    e -> e.putInt(4, parent.id).putInt(8, w.id).put(16, (byte) direction))) return;
            changed(w);
            restack(w, null, direction, bounds);
            structure(
                    w,
                    26,
                    (e, recipient) ->
                            e.putInt(4, recipient).putInt(8, w.id).put(16, (byte) direction));
            return;
        }
    }

    /** Server clock used by events and timestamp-sensitive core operations. */
    int time() {
        return (int) (System.nanoTime() / 1_000_000L);
    }

    /** Encodes GetGeometry for a window or pixmap. */
    byte[] geometry(ByteBuffer q, ByteBuffer b) throws ProtocolError {
        size(q, 8);
        int id = q.getInt(4);
        var w = windows.get(id);
        var image = w == null ? surface(id) : w.pixels;
        b.put(1, (byte) (w == null ? state.resources.get(id).depth() : w.inputOnly ? 0 : 24))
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
                int clazz = u16(q, 22), depth = Byte.toUnsignedInt(q.get(1)), visual = q.getInt(24);
                check(clazz <= 2, 2, clazz);
                boolean inputOnly = clazz == 2 || (clazz == 0 && parent.inputOnly);
                int border = u16(q, 20);
                check(
                        inputOnly
                                ? depth == 0 && border == 0
                                : !parent.inputOnly && (depth == 0 || depth == 24),
                        8,
                        0);
                check(visual == 0 || visual == TrueColor.VISUAL, 8, visual);
                var win = new Window(id, slot, parent, w, h);
                win.inputOnly = inputOnly;
                win.colormap = inputOnly ? 0 : parent.colormap;
                win.x = q.getShort(12);
                win.y = q.getShort(14);
                win.border = border;
                win.background = parent.background;
                attrs(slot, win, q, 32, q.getInt(28));
                if (!inputOnly) fill(win, 0, 0, w, h);
                parent.children.add(win);
                windows.put(id, win);
                event(
                        parent,
                        SUBSTRUCTURE,
                        16,
                        e ->
                                e.putInt(4, parent.id)
                                        .putInt(8, id)
                                        .putShort(12, (short) win.x)
                                        .putShort(14, (short) win.y)
                                        .putShort(16, (short) w)
                                        .putShort(18, (short) h)
                                        .putShort(20, (short) border)
                                        .put(22, (byte) (win.overrideRedirect ? 1 : 0)));
            }
            case 2 -> attrs(slot, window(id), q, 12, q.getInt(8));
            case 3 -> {
                size(q, 8);
                var w = window(id);
                var r = extend(b, 44);
                r.putInt(8, TrueColor.VISUAL)
                        .putShort(12, (short) (w.inputOnly ? 2 : 1))
                        .put(14, (byte) w.bitGravity)
                        .putInt(16, -1)
                        .put(25, (byte) (colors.isInstalled(w.colormap) ? 1 : 0))
                        .put(26, (byte) (w.viewable() ? 2 : w.mapped ? 1 : 0))
                        .put(27, (byte) (w.overrideRedirect ? 1 : 0))
                        .putInt(28, w.colormap)
                        .putInt(32, Arrays.stream(w.masks).reduce(0, (a, v) -> a | v))
                        .putInt(36, w.masks[slot])
                        .putShort(40, (short) w.doNotPropagate);
                return r.array();
            }
            case 4 -> {
                size(q, 8);
                destroy(window(id));
            }
            case 5 -> {
                size(q, 8);
                for (var child : new ArrayList<>(window(id).children)) destroy(child);
            }
            case 6 -> changeSaveSet(slot, q);
            case 7 -> reparent(slot, q);
            case 8, 10 -> {
                size(q, 8);
                map(window(id), op == 8, slot);
            }
            case 9, 11 -> {
                size(q, 8);
                for (var child : window(id).children) map(child, op == 9, slot);
            }
            case 12 -> configure(slot, q);
            case 13 -> circulate(slot, q);
            case 15 -> {
                size(q, 8);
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
                size(q, 8);
                var name = atoms.get(atom(q, 4)).getBytes(StandardCharsets.ISO_8859_1);
                b.putShort(8, (short) name.length);
                return withData(b, name, 0, name.length);
            }
            case 25 -> sendEvent(q);
            case 26, 31 -> {
                return grab(slot, op == 26, q, b);
            }
            case 27, 32 -> ungrab(slot, op == 27, q);
            case 30 -> changePointerGrab(slot, q);
            case 38 -> {
                size(q, 8);
                var w = window(id);
                var child = rootless ? pointerChild(w) : childAt(w, pointerX, pointerY);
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
                size(q, 16);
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
            case 45 -> {
                check(available(slot, id), 14, id);
                check(fonts.size() + cursors.size() < 128, 11, 0);
                int length = u16(q, 8);
                size(q, 12 + ((length + 3) & ~3));
                String name = string(q, 12, length).toLowerCase(Locale.ROOT);
                check(FONT_NAMES.stream().anyMatch(font -> fontMatches(name, font)), 15, 0);
                fonts.add(id);
            }
            case 46 -> {
                size(q, 8);
                check(fonts.remove(id), 7, id);
            }
            case 93, 94 -> {
                size(q, 32);
                check(available(slot, id), 14, id);
                check(fonts.size() + cursors.size() < 128, 11, 0);
                if (op == 93) {
                    var source = cursorPixmap(q.getInt(8));
                    var mask = q.getInt(12) == 0 ? null : cursorPixmap(q.getInt(12));
                    cursors.put(id, VirtualCursor.bitmap(source, mask, q));
                } else {
                    cursors.put(id, VirtualCursor.GLYPH_FALLBACK);
                }
            }
            case 95 -> {
                size(q, 8);
                check(cursors.remove(id) != null, 6, id);
            }
            case 96 -> {
                size(q, 20);
                var cursor = cursors.get(id);
                check(cursor != null, 6, id);
                cursor.recolor(q, 8);
            }
            case 97 -> {
                size(q, 12);
                int kind = Byte.toUnsignedInt(q.get(1));
                check(kind <= 2, 2, kind);
                var target = windows.get(id);
                if (target == null) surface(id);
                else check(kind == 0 || !target.inputOnly, 8, 0);
                int width = u16(q, 8), height = u16(q, 10);
                if (kind == 0) {
                    width = Math.min(width, VirtualCursor.MAX_SIZE);
                    height = Math.min(height, VirtualCursor.MAX_SIZE);
                }
                return b.putShort(8, (short) width).putShort(10, (short) height).array();
            }
            case 47 -> {
                size(q, 8);
                check(fonts.contains(id) || gcs.containsKey(id), 7, id);
                return fontInfo(b, null);
            }
            case 48 -> {
                check(q.capacity() >= 8, 16, 0);
                check(fonts.contains(id) || gcs.containsKey(id), 7, id);
                int odd = Byte.toUnsignedInt(q.get(1));
                check(odd <= 1, 2, odd);
                int n = (q.capacity() - 8) / 2 - odd;
                check(n >= 0, 16, 0);
                return b.putShort(8, (short) 11)
                        .putShort(10, (short) 3)
                        .putShort(12, (short) 11)
                        .putShort(14, (short) 3)
                        .putInt(16, n * 7)
                        .putInt(24, n * 7)
                        .array();
            }
            case 49, 50 -> {
                int length = u16(q, 6);
                size(q, 8 + ((length + 3) & ~3));
                String pattern = string(q, 8, length).toLowerCase(Locale.ROOT);
                var matching =
                        FONT_NAMES.stream()
                                .filter(font -> fontMatches(pattern, font))
                                .limit(u16(q, 4))
                                .toList();
                if (op == 49) {
                    int bytes = matching.stream().mapToInt(name -> 1 + name.length()).sum();
                    var list = extend(b, 32 + bytes);
                    list.putShort(8, (short) matching.size()).position(32);
                    for (String name : matching) {
                        list.put((byte) name.length())
                                .put(name.getBytes(StandardCharsets.US_ASCII));
                    }
                    return list.array();
                }
                var replies = new java.io.ByteArrayOutputStream();
                for (String name : matching) replies.writeBytes(fontInfo(b, name));
                replies.writeBytes(extend(b, 60).array());
                return replies.toByteArray();
            }
            case 52 -> {
                size(q, 4);
                return b.array();
            }
            case 56 -> gc(id).change(q, q.getInt(8), 12);
            case 57 -> {
                size(q, 16);
                gc(q.getInt(8)).copyFrom(gc(id), q.getInt(12));
            }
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
                check(!w.inputOnly, 8, 0);
                int x = q.getShort(8), y = q.getShort(10);
                fill(
                        w,
                        x,
                        y,
                        u16(q, 12) == 0 ? w.width() - x : u16(q, 12),
                        u16(q, 14) == 0 ? w.height() - y : u16(q, 14));
                changed(w);
                if (q.get(1) != 0 && w.viewable()) {
                    int width = u16(q, 12) == 0 ? w.width() - x : u16(q, 12);
                    int height = u16(q, 14) == 0 ? w.height() - y : u16(q, 14);
                    var part =
                            new Rectangle(x, y, width, height)
                                    .intersection(new Rectangle(0, 0, w.width(), w.height()));
                    if (!part.isEmpty())
                        event(
                                w,
                                1 << 15,
                                12,
                                e ->
                                        e.putInt(4, w.id)
                                                .putShort(8, (short) part.x)
                                                .putShort(10, (short) part.y)
                                                .putShort(12, (short) part.width)
                                                .putShort(14, (short) part.height));
                }
            }
            case 62, 63 -> copyDrawable(slot, op, q);
            case 64, 65, 66, 67, 68, 69, 70, 71, 74, 75, 76, 77 -> {
                Raster.draw(q, op, surface(id), drawingContext(q.getInt(8), id));
                changed(windows.get(id));
            }
            case 78, 79, 80, 81, 82, 83, 84, 85, 86, 87, 88, 89, 90, 91, 92 -> {
                return colors.request(slot, op, q, b, this);
            }
            case 44 -> {
                return devices.queryKeymap(q, b, pressed.keySet());
            }
            case 100 -> devices.changeKeyboard(q, this);
            case 101 -> {
                return devices.keyboard(q, b);
            }
            case 116, 117 -> {
                return devices.pointerMapping(q, b, button -> pressed.containsKey(-button), this);
            }
            case 118, 119 -> {
                return devices.modifierMapping(q, b, pressed.keySet(), this);
            }
            case 28, 29 -> {
                /* Passive grabs have no global effect in the pilot. */
            }
            default -> throw new ProtocolError(1, 0);
        }
        return EMPTY;
    }

    /** Publishes MappingNotify to every live core client. */
    void mappingChanged(int request, int start, int count) {
        for (int slot : streams.keySet())
            send(
                    slot,
                    34,
                    0,
                    e -> e.put(4, (byte) request).put(5, (byte) start).put(6, (byte) count));
    }

    /** Routes a synthetic event exclusively to clients of this virtual display. */
    private void sendEvent(ByteBuffer q) throws ProtocolError {
        size(q, 44);
        int propagate = Byte.toUnsignedInt(q.get(1));
        check(propagate <= 1, 2, propagate);
        int mask = q.getInt(8);
        check((mask & ~0x1ffffff) == 0, 2, mask);
        var source = q.slice(12, 32).order(q.order());
        int type = Byte.toUnsignedInt(source.get(0)), detail = Byte.toUnsignedInt(source.get(1));
        check(type >= 2 && type <= 34, 2, type);
        check(type != 33 || detail == 8 || detail == 16 || detail == 32, 2, detail);
        int destination = q.getInt(4);
        Window target;
        Window stop = null;
        if (destination == 0) target = underPointer();
        else if (destination == 1) {
            if (state.focus == 0) return;
            stop = state.focus == 1 ? root : window(state.focus);
            target = underPointer();
            if (!descendsFrom(target, stop)) target = stop;
        } else target = window(destination);
        Fields translate = e -> CoreEvents.translate(source, e);
        if (mask == 0) {
            send(target.owner, type | 128, detail, translate);
            return;
        }
        for (Window w = target; w != null; w = w.parent) {
            boolean sent = false;
            for (int slot = 1; slot < w.masks.length; slot++) {
                if ((w.masks[slot] & mask) == 0) continue;
                send(slot, type | 128, detail, translate);
                sent = true;
            }
            if (sent || propagate == 0 || w == stop) break;
            mask &= ~w.doNotPropagate;
            if (mask == 0) break;
        }
    }

    /** Tests whether a window is the specified ancestor or lies below it. */
    static boolean descendsFrom(Window child, Window ancestor) {
        for (Window w = child; w != null; w = w.parent) if (w == ancestor) return true;
        return false;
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

    /** Matches X font wildcards against a bounded built-in font name. */
    private static boolean fontMatches(String pattern, String name) {
        int p = 0, n = 0, star = -1, retry = 0;
        while (n < name.length()) {
            if (p < pattern.length()
                    && (pattern.charAt(p) == '?' || pattern.charAt(p) == name.charAt(n))) {
                p++;
                n++;
            } else if (p < pattern.length() && pattern.charAt(p) == '*') {
                star = p++;
                retry = n;
            } else if (star >= 0) {
                p = star + 1;
                n = ++retry;
            } else return false;
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') p++;
        return p == pattern.length();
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

    /** Copies RGB pixels or a selected bit plane, with overlap and drawable clipping. */
    private void copyDrawable(int slot, int opcode, ByteBuffer q) throws ProtocolError {
        boolean plane = opcode == 63;
        size(q, plane ? 32 : 28);
        int srcId = q.getInt(4), dstId = q.getInt(8);
        var source = surface(srcId);
        var destination = surface(dstId);
        var gc = drawingContext(q.getInt(12), dstId);
        int sourceDepth = depth(srcId), bit = plane ? q.getInt(28) : 0;
        if (plane)
            check(Integer.bitCount(bit) == 1 && (bit & ((1 << sourceDepth) - 1)) != 0, 2, bit);
        else check(sourceDepth == gc.depth, 8, 0);
        int sx = q.getShort(16), sy = q.getShort(18), dx = q.getShort(20), dy = q.getShort(22);
        int width = u16(q, 24), height = u16(q, 26);
        var wanted =
                new Rectangle(dx, dy, width, height)
                        .intersection(
                                new Rectangle(
                                        0, 0, destination.getWidth(), destination.getHeight()));
        var available = new Rectangle(dx - sx, dy - sy, source.getWidth(), source.getHeight());
        var copied = wanted.intersection(available);
        if (!copied.isEmpty()) {
            int[] pixels =
                    source.getRGB(
                            copied.x + sx - dx,
                            copied.y + sy - dy,
                            copied.width,
                            copied.height,
                            null,
                            0,
                            copied.width);
            for (int y = 0; y < copied.height; y++)
                for (int x = 0; x < copied.width; x++) {
                    int px = copied.x + x, py = copied.y + y;
                    if (!gc.includes(px, py)) continue;
                    int value = pixels[y * copied.width + x];
                    if (plane) value = (value & bit) == 0 ? gc.background : gc.foreground;
                    destination.setRGB(px, py, gc.pixel(value, destination.getRGB(px, py)));
                }
            changed(windows.get(dstId));
        }
        if (!gc.graphicsExposures) return;
        var missing = new java.awt.geom.Area(wanted);
        missing.subtract(new java.awt.geom.Area(available));
        if (gc.clip != null) {
            var clip =
                    java.awt.geom.AffineTransform.getTranslateInstance(gc.clipX, gc.clipY)
                            .createTransformedShape(gc.clip);
            missing.intersect(new java.awt.geom.Area(clip));
        }
        if (missing.isEmpty()) {
            send(slot, 14, 0, e -> e.putInt(4, dstId).put(10, (byte) opcode));
        } else {
            // The pilot returns the bounding rectangle of the missing visible region.
            var bounds = missing.getBounds();
            send(
                    slot,
                    13,
                    0,
                    e ->
                            e.putInt(4, dstId)
                                    .putShort(8, (short) bounds.x)
                                    .putShort(10, (short) bounds.y)
                                    .putShort(12, (short) bounds.width)
                                    .putShort(14, (short) bounds.height)
                                    .put(20, (byte) opcode));
        }
    }

    /** Transfers bounded bitmap, planar or packed images using the advertised image byte order. */
    byte[] imageTransfer(ByteBuffer q, ByteBuffer b, boolean put, int id) throws ProtocolError {
        check(q.capacity() >= (put ? 24 : 20), 16, 0);
        BufferedImage im = surface(id);
        int width = u16(q, 12), height = u16(q, 14), depth = depth(id);
        int x = q.getShort(put ? 16 : 8), y = q.getShort(put ? 18 : 10);
        int format = Byte.toUnsignedInt(q.get(1));
        check(format == 1 || format == 2 || (put && format == 0), 2, format);
        int sourceDepth = put ? Byte.toUnsignedInt(q.get(21)) : depth;
        int pad = put ? Byte.toUnsignedInt(q.get(20)) : 0;
        check(format == 0 ? sourceDepth == 1 : sourceDepth == depth, 8, 0);
        check(pad < 32 && (format != 2 || pad == 0), 2, pad);
        int planes = (1 << depth) - 1;
        int selected = put ? planes : q.getInt(16) & planes;
        boolean bitmap = format != 2 || depth == 1;
        int stride = bitmap ? ((width + pad + 31) / 32) * 4 : 4 * width;
        long bytesPerPlane = (long) stride * height;
        long bytes = bytesPerPlane * (format == 1 ? Integer.bitCount(selected) : 1);
        check(
                bytes
                        <= (put
                                ? de.neitzel.weirdx.core.DisplayProtocol.FRAME_BYTES - 24
                                : REPLY_BYTES - 32),
                11,
                0);
        check((long) width * height <= 131072, 11, 0);
        size(q, put ? 24 + (int) bytes : 20);
        var gc = put ? drawingContext(q.getInt(8), id) : null;
        if (!put) {
            var window = windows.get(id);
            check(
                    (window == null || window.viewable())
                            && x >= 0
                            && y >= 0
                            && x + width <= im.getWidth()
                            && y + height <= im.getHeight(),
                    8,
                    0);
        }
        byte[] data = put ? q.array() : new byte[(int) bytes];
        var pixels = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int planeBytes = format == 1 && selected != 0 ? (int) bytesPerPlane : 0;
        for (int row = 0; row < height; row++)
            for (int col = 0; col < width; col++) {
                int targetX = x + col, targetY = y + row;
                if (put
                        && (targetX < 0
                                || targetY < 0
                                || targetX >= im.getWidth()
                                || targetY >= im.getHeight()
                                || !gc.includes(targetX, targetY))) continue;
                int bit = 1 << ((col + pad) & 7);
                int offset = row * stride + (bitmap ? (col + pad) / 8 : col * 4);
                if (put) {
                    int color;
                    if (format == 1) {
                        color = 0;
                        for (int i = depth - 1, pos = 24 + offset; i >= 0; i--, pos += planeBytes)
                            if ((data[pos] & bit) != 0) color |= 1 << i;
                    } else if (bitmap) {
                        boolean set = (data[24 + offset] & bit) != 0;
                        color = format == 0 ? (set ? gc.foreground : gc.background) : (set ? 1 : 0);
                    } else color = pixels.getInt(24 + offset);
                    im.setRGB(targetX, targetY, gc.pixel(color, im.getRGB(targetX, targetY)));
                } else {
                    int color = im.getRGB(targetX, targetY) & selected;
                    if (format == 1) {
                        for (int i = depth - 1, pos = offset; i >= 0; i--) {
                            if ((selected & (1 << i)) == 0) continue;
                            if ((color & (1 << i)) != 0) data[pos] |= (byte) bit;
                            pos += planeBytes;
                        }
                    } else if (bitmap) {
                        if ((color & 1) != 0) data[offset] |= (byte) bit;
                    } else pixels.putInt(offset, color);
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
        if (pointerOutside) return root;
        Window current = nativeOwner(pointerStage) != null ? pointerStage : root, child;
        while ((child = childAt(current, pointerX, pointerY)) != null) current = child;
        return current;
    }

    /** Resolves the child on the actual pointer path for independent native surfaces. */
    private Window pointerChild(Window ancestor) {
        Window child = underPointer();
        if (child == ancestor) return null;
        while (child.parent != null && child.parent != ancestor) child = child.parent;
        return child.parent == ancestor ? child : null;
    }

    /** Looks up a cursor bitmap pixmap and distinguishes resource and depth errors. */
    private BufferedImage cursorPixmap(int id) throws ProtocolError {
        var bitmap = state.resources.get(id);
        check(bitmap != null && bitmap.image() != null, 4, id);
        check(bitmap.depth() == 1, 8, 0);
        return bitmap.image();
    }

    /** Resolves the virtual pointer's cursor without reading or moving the host pointer. */
    synchronized VirtualCursor.Image cursorImage() {
        if (pointerGrab != null
                && pointerGrab.cursor() != null
                && pointerGrab.anchor() == nativeOwner(pointerStage))
            return pointerGrab.cursor().image();
        for (Window w = underPointer(); w != null; w = w.parent) {
            if (w.cursor != null) return w.cursor.image();
        }
        return null;
    }

    /** Delivers a core input event with coordinates relative to the selecting window. */
    private void input(Window target, int mask, int type, int detail, boolean propagate) {
        input(target, mask, type, detail, propagate, 0);
    }

    /** Reports ordinary delivery, optionally only to the client that owns a grab. */
    private boolean input(Window target, int mask, int type, int detail, boolean propagate, int only) {
        boolean protectedInput = target != null && !state.security.restricted(target.owner);
        Window child = null;
        for (Window w = target; w != null; child = w, w = w.parent) {
            boolean selected = false, delivered = false;
            for (int slot = 1; slot < w.masks.length; slot++) {
                if ((w.masks[slot] & mask) == 0) continue;
                if (protectedInput && state.security.restricted(slot)) continue;
                selected = true;
                if (only != 0 && only != slot) continue;
                sendInput(slot, w, child, type, detail);
                delivered = true;
            }
            if (selected || !propagate) return delivered;
            mask &= ~w.doNotPropagate;
            if (mask == 0) break;
        }
        return false;
    }

    /** Encodes a core input event relative to the recipient window. */
    private void sendInput(int slot, Window window, Window child, int type, int detail) {
        send(
                slot,
                type,
                detail,
                e -> {
                    e.putInt(4, time())
                            .putInt(8, ROOT)
                            .putInt(12, window.id)
                            .putInt(16, child == null ? 0 : child.id)
                            .putShort(20, (short) pointerX)
                            .putShort(22, (short) pointerY)
                            .putShort(24, (short) (pointerX - window.ax()))
                            .putShort(26, (short) (pointerY - window.ay()))
                            .putShort(28, (short) modifiers);
                    if (type == 7 || type == 8) e.put(31, (byte) 3);
                    else e.put(30, (byte) 1);
                });
    }

    /** Applies the virtual button map to input from the local FX scene. */
    synchronized void nativePointer(int x, int y, int type, int physicalButton) {
        int button = devices.button(physicalButton);
        if (type == 4 && physicalButton == 1) focusClickedWindow(x, y);
        if (button != 0 || type == 6) pointer(x, y, type, button);
    }

    /** Gives ordinary top levels focus on a physical click when no X window manager owns it. */
    private void focusClickedWindow(int x, int y) {
        for (int mask : root.masks) if ((mask & REDIRECT) != 0) return;
        Window top = childAt(root, x, y);
        if (top != null && !top.overrideRedirect && !top.inputOnly)
            state.focusFromNativeWindow(top.id);
    }

    /** Converts a scroll gesture to a virtual button click. */
    synchronized void scroll(int x, int y, boolean up) {
        nativePointer(x, y, 4, up ? 4 : 5);
        nativePointer(x, y, 5, up ? 4 : 5);
    }

    /** Routes virtual pointer motion or a button transition and updates the state mask. */
    synchronized void pointer(int x, int y, int type, int button) {
        pointerStage = null;
        pointerOutside = false;
        pointerX = Math.clamp(x, 0, root.width() - 1);
        pointerY = Math.clamp(y, 0, root.height() - 1);
        routePointer(type, button);
    }

    /** Sends local input from one native stage into its own X window tree. */
    synchronized void rootlessPointer(Window stage, int x, int y, int type, int physicalButton) {
        if (nativeOwner(stage) == null) return;
        int button = devices.button(physicalButton);
        if (button == 0 && type != 6) return;
        pointerStage = stage;
        pointerOutside = false;
        pointerX =
                Math.clamp(
                        stage.ax() + Math.clamp(x, 0, stage.width() - 1),
                        Short.MIN_VALUE,
                        Short.MAX_VALUE);
        pointerY =
                Math.clamp(
                        stage.ay() + Math.clamp(y, 0, stage.height() - 1),
                        Short.MIN_VALUE,
                        Short.MAX_VALUE);
        routePointer(type, button);
    }

    /** Ends hover on a native surface when the pointer leaves for the host desktop. */
    synchronized void rootlessPointerExited(Window stage) {
        if (pointerStage != stage) return;
        input(windows.get(lastWindow), 32, 8, 3, false);
        pointerStage = null;
        pointerOutside = true;
        lastWindow = 0;
    }

    /** Dispatches input from the current pointer position and stage. */
    private void routePointer(int type, int button) {
        Window target = underPointer();
        if (target.id != lastWindow) {
            input(windows.get(lastWindow), 32, 8, 3, false);
            input(target, 16, 7, 3, false);
            lastWindow = target.id;
        }
        int bit = button >= 1 && button <= 5 ? 1 << (7 + button) : 0;
        if (type == 6) {
            int motion = 64 | ((modifiers & 0x1f00) != 0 ? 8192 : 0) | (modifiers & 0x1f00);
            pointerInput(target, motion, 6, 0);
        } else if (type == 4) {
            pressed.put(-button, target.id);
            pointerInput(target, 4, 4, button);
            modifiers |= bit;
        } else {
            Integer id = pressed.remove(-button);
            if (id != null) {
                boolean grabbed = pointerGrab != null && pointerGrab.anchor() == nativeOwner(pointerStage);
                pointerInput(grabbed ? target : windows.get(id), 8, 5, button);
            }
            modifiers &= ~bit;
        }
    }

    /** Routes a pointer transition through the grab only on its native owner. */
    private void pointerInput(Window target, int mask, int type, int detail) {
        if (!grabInput(pointerGrab, nativeOwner(pointerStage), target, mask, type, detail))
            input(target, mask, type, detail, true);
    }

    /**
     * Resolves committed text under the same lock as client keymap changes and input dispatch.
     * @param text committed local characters
     * @param target press and release dispatch scoped to the current native stage
     * @return whether all characters can be represented and dispatched
     */
    synchronized boolean type(String text, FxKeyboard.KeyTarget target) {
        var strokes = new ArrayList<VirtualInput.Stroke>();
        for (int character : text.codePoints().toArray()) {
            var stroke = devices.character(character, pressed.keySet());
            if (stroke == null) return false;
            strokes.add(stroke);
        }
        for (var stroke : strokes) {
            for (int modifier : stroke.modifiers()) target.key(modifier, true);
            target.key(stroke.key(), true);
            target.key(stroke.key(), false);
            for (int modifier : stroke.modifiers().reversed()) target.key(modifier, false);
        }
        return true;
    }

    /** Routes an X keycode to the focused window and pairs releases with their presses. */
    synchronized void key(int code, boolean down) {
        Window target = state.focus == 1 ? underPointer() : windows.get(state.focus);
        if (target == root && state.focus == 1) {
            for (Window w : root.children.reversed())
                if (w.viewable()) {
                    target = w;
                    break;
                }
        }
        dispatchKey(code, down, target);
    }

    /** Restricts host key events to the stage that has native focus. */
    synchronized void rootlessKey(Window stage, int code, boolean down) {
        if (nativeFocus != stage || !managed(stage)) return;
        Window target =
                state.focus == 1
                        ? (nativeOwner(pointerStage) == stage ? underPointer() : stage)
                        : windows.get(state.focus);
        if (nativeOwner(toplevel(target)) != stage) target = null;
        dispatchKey(code, down, target);
    }

    /** Routes a key to its selected X window and keeps releases paired with presses. */
    private void dispatchKey(int code, boolean down, Window target) {
        if (code == 0) return;
        if (down && target != null) pressed.put(code, target.id);
        else if (!down) {
            Integer id = pressed.remove(code);
            target = id == null ? null : windows.get(id);
        }
        int mask = down ? 1 : 2, type = down ? 2 : 3;
        if (!grabInput(keyboardGrab, nativeFocus, target, mask, type, code))
            input(target, mask, type, code, true);
        modifiers = (modifiers & 0x1f00) | devices.modifiers(pressed.keySet());
    }

    /** Releases held input in reverse acquisition order when native focus is lost. */
    synchronized void releaseInput() {
        for (int code : new ArrayList<>(pressed.keySet()).reversed()) {
            if (code < 0) routePointer(5, -code);
            else key(code, false);
        }
        modifiers = 0;
    }

    /** Requests WM_DELETE_WINDOW on each mapped top level or retires its unsupported client. */
    synchronized void closeScreen() {
        releaseInput();
        int wmState = atoms.indexOf("WM_STATE");
        var managed = new ArrayList<Window>();
        for (Window w : root.children) collectManaged(w, wmState, managed);
        for (Window w : managed.isEmpty() ? root.children : managed)
            if (w.mapped && !requestDelete(w) && streams.containsKey(w.owner))
                streams.get(w.owner).overflow = true;
    }

    /** Finds the root child containing a window, or null for the root itself. */
    private Window toplevel(Window window) {
        if (window == null || window == root) return null;
        while (window.parent != root && window.parent != null) window = window.parent;
        return window.parent == root ? window : null;
    }

    /** Checks whether this exact, still-live window has an independent native stage. */
    private boolean managed(Window window) {
        return rootless
                && window != null
                && window.parent == root
                && windows.get(window.id) == window
                && window.mapped
                && !window.inputOnly
                && !window.overrideRedirect;
    }

    /** Resolves a presented surface to its managed native owner. */
    private Window nativeOwner(Window window) {
        if (managed(window)) return window;
        if (window == null
                || window.parent != root
                || !window.overrideRedirect
                || !window.mapped
                || window.inputOnly
                || windows.get(window.id) != window)
            return null;
        return managed(window.popupOwner) ? window.popupOwner : null;
    }

    /** Associates an override-redirect popup only with a window of its own X connection. */
    private Window findPopupOwner(Window popup) {
        Window explicit = windows.get(state.transientFor(popup.id));
        if (managed(explicit) && explicit.owner == popup.owner) return explicit;
        Window pointer = nativeOwner(pointerStage);
        if (pointer != null && pointer.owner == popup.owner) return pointer;
        if (managed(nativeFocus) && nativeFocus.owner == popup.owner) return nativeFocus;
        for (Window candidate : root.children.reversed())
            if (managed(candidate) && candidate.owner == popup.owner) return candidate;
        return null;
    }

    /** Keeps deliberately off-screen grab-transfer windows out of the host desktop. */
    private static boolean outsidePopupArea(Window popup, Window owner) {
        return popup.ax() + popup.width() + popup.border <= Math.min(0, owner.ax())
                || popup.ay() + popup.height() + popup.border <= Math.min(0, owner.ay());
    }

    /** One asynchronous device grab and the native surface group from which input is allowed. */
    private record Grab(
            Window window, Window anchor, boolean ownerEvents, int mask, VirtualCursor cursor) {
        /** Grabs are cancelled when either endpoint becomes unviewable. */
        boolean valid() {
            return window.viewable() && anchor.viewable();
        }
    }

    /** Admits a grab only for the client's own active native window group. */
    private byte[] grab(int slot, boolean pointer, ByteBuffer q, ByteBuffer reply) throws ProtocolError {
        check(rootless, 1, 0);
        size(q, pointer ? 24 : 16);
        int ownerEvents = Byte.toUnsignedInt(q.get(1));
        Window window = window(q.getInt(4));
        int modes = pointer ? 10 : 12;
        int pointerMode = Byte.toUnsignedInt(q.get(modes));
        int keyboardMode = Byte.toUnsignedInt(q.get(modes + 1));
        check(ownerEvents <= 1, 2, ownerEvents);
        check(pointerMode == 1, 2, pointerMode);
        check(keyboardMode == 1, 2, keyboardMode);
        int mask = pointer ? u16(q, 8) : 3;
        var cursor = pointer ? grabCursor(q.getInt(16), slot) : null;
        if (pointer) {
            check((mask & ~0x7ffc) == 0, 2, mask);
            check(q.getInt(12) == 0, 2, q.getInt(12));
        }
        Window top = toplevel(window);
        Window anchor = nativeOwner(top);
        if (anchor == null
                && top != null
                && top.overrideRedirect
                && managed(nativeFocus)
                && nativeFocus.owner == slot)
            anchor = nativeFocus;
        Grab previous = pointer ? pointerGrab : keyboardGrab;
        int now = time(), timestamp = q.getInt(pointer ? 20 : 8);
        if (timestamp == 0) timestamp = now;
        int last = pointer ? pointerGrabTime : keyboardGrabTime;
        int status = 0;
        if (window.owner != slot
                || anchor == null
                || anchor.owner != slot
                || !window.viewable()
                || (nativeFocus != anchor && nativeOwner(pointerStage) != anchor)) status = 3;
        else if (previous != null && previous.window().owner != slot) status = 1;
        else if (!validGrabTime(timestamp, last, now)) status = 2;
        else {
            var next = new Grab(window, anchor, ownerEvents == 1, mask, cursor);
            if (pointer) {
                pointerGrab = next;
                pointerGrabTime = timestamp;
            } else {
                keyboardGrab = next;
                keyboardGrabTime = timestamp;
            }
        }
        return reply.put(1, (byte) status).array();
    }

    /** Checks a signed difference on the wrapping X server clock. */
    private static boolean validGrabTime(int timestamp, int last, int now) {
        return timestamp - now <= 0 && (last == 0 || timestamp - last >= 0);
    }

    /** Resolves only a cursor allocated by the grab owner. */
    private VirtualCursor grabCursor(int id, int slot) throws ProtocolError {
        if (id == 0) return null;
        var cursor = cursors.get(id);
        check(id >>> 21 == slot && cursor != null, 6, id);
        return cursor;
    }

    /** Releases a grab only on request of its owner within the valid time interval. */
    private void ungrab(int slot, boolean pointer, ByteBuffer q) throws ProtocolError {
        check(rootless, 1, 0);
        size(q, 8);
        Grab grab = pointer ? pointerGrab : keyboardGrab;
        int now = time(), timestamp = q.getInt(4);
        if (grab == null
                || grab.window().owner != slot
                || !validGrabTime(timestamp == 0 ? now : timestamp,
                        pointer ? pointerGrabTime : keyboardGrabTime, now)) return;
        if (pointer) pointerGrab = null;
        else keyboardGrab = null;
    }

    /** Updates an active pointer grab's mask and cursor without changing its native scope. */
    private void changePointerGrab(int slot, ByteBuffer q) throws ProtocolError {
        check(rootless, 1, 0);
        size(q, 16);
        var cursor = grabCursor(q.getInt(4), slot);
        int mask = u16(q, 12), now = time(), timestamp = q.getInt(8);
        check((mask & ~0x7ffc) == 0, 2, mask);
        if (pointerGrab != null
                && pointerGrab.window().owner == slot
                && validGrabTime(timestamp == 0 ? now : timestamp, pointerGrabTime, now))
            pointerGrab =
                    new Grab(pointerGrab.window(), pointerGrab.anchor(),
                            pointerGrab.ownerEvents(), mask, cursor);
    }

    /** Delivers grabbed input exclusively within the originating native surface group. */
    private boolean grabInput(Grab grab, Window anchor, Window target, int mask, int type, int detail) {
        if (grab == null || grab.anchor() != anchor || !grab.valid()) return false;
        int slot = grab.window().owner;
        if (target != null && state.security.restricted(slot)
                && !state.security.restricted(target.owner)) return false;
        if (grab.ownerEvents() && input(target, mask, type, detail, true, slot)) return true;
        if ((grab.mask() & mask) != 0)
            sendInput(slot, grab.window(), pointerChild(grab.window()), type, detail);
        return true;
    }

    /**
     * Reconciles native focus without letting remote X focus redirect host input to another stage.
     */
    synchronized void rootlessFocus(Window window, boolean focused) {
        if (focused && managed(window)) {
            if (nativeFocus != window) {
                releaseInput();
                nativeFocus = window;
                if (toplevel(windows.get(state.focus)) != window)
                    state.focusFromNativeWindow(window.id);
            }
        } else if (nativeFocus == window) {
            releaseInput();
            if (pointerGrab != null && pointerGrab.anchor() == window) pointerGrab = null;
            if (keyboardGrab != null && keyboardGrab.anchor() == window) keyboardGrab = null;
            nativeFocus = null;
            state.focusFromNativeWindow(0);
        }
    }

    /** Resizes a single native surface and publishes ConfigureNotify and exposure to X clients. */
    synchronized boolean resizeRootless(Window window, int width, int height) {
        if (!managed(window) || width < 1 || height < 1 || width > 1920 || height > 1080)
            return false;
        if (width == window.width() && height == window.height()) return true;
        try {
            resize(window, width, height);
            return true;
        } catch (ProtocolError limit) {
            return false;
        }
    }

    /** Closes only the requested toplevel, even if its client also owns other windows. */
    synchronized void closeRootless(Window window) {
        if (!managed(window)) return;
        if (!requestDelete(window)) destroy(window);
    }

    /** Returns the transient owner only for acyclic, same-trust native relationships. */
    private Window transientOwner(Window window) {
        Window owner = null, current = window;
        var chain = new HashSet<Window>();
        chain.add(window);
        while (true) {
            Window next = windows.get(state.transientFor(current.id));
            if (!managed(next)
                    || state.security.restricted(window.owner)
                            != state.security.restricted(next.owner)) return owner;
            if (!chain.add(next)) return null;
            if (owner == null) owner = next;
            current = next;
        }
    }

    /** One native surface snapshot, with image data present only when its drawable changed. */
    record Surface(
            Window window,
            Window owner,
            String title,
            int x,
            int y,
            int width,
            int height,
            boolean modal,
            boolean popup,
            Frame frame,
            VirtualCursor.Image cursor) {
        /** Keeps presentation metadata without retaining an uploaded pixel array. */
        Surface withoutFrame() {
            return frame == null
                    ? this
                    : new Surface(window, owner, title, x, y, width, height, modal, popup, null, cursor);
        }
    }

    /** Composes each visible toplevel independently without clipping it to the virtual root. */
    synchronized java.util.List<Surface> snapshotRootless() {
        var surfaces = new ArrayList<Surface>();
        for (Window w : root.children) {
            Window anchor = nativeOwner(w);
            if (anchor == null || (anchor != w && outsidePopupArea(w, anchor))) {
                w.surfaceDirty = true;
                continue;
            }
            boolean popup = anchor != w;
            Frame frame = null;
            int width = w.width(), height = w.height();
            if (w.surfaceDirty) {
                w.surfaceDirty = false;
                var image = Raster.image(width, height);
                var graphics = image.createGraphics();
                try {
                    graphics.translate(-w.ax(), -w.ay());
                    compose(w, graphics);
                } finally {
                    graphics.dispose();
                }
                frame =
                        new Frame(
                                width,
                                height,
                                true,
                                new Rectangle(0, 0, width, height),
                                image.getRGB(0, 0, width, height, null, 0, width));
            }
            var cursor =
                    pointerStage == w
                            ? cursorImage()
                            : w.cursor != null
                                    ? w.cursor.image()
                                    : root.cursor == null ? null : root.cursor.image();
            Window owner = popup ? anchor : transientOwner(w);
            int modalAtom = atomId("_NET_WM_STATE_MODAL");
            boolean modal =
                    !popup && owner != null
                            && owner.owner == w.owner
                            && modalAtom != 0
                            && state.hasAtom(w.id, atomId("_NET_WM_STATE"), modalAtom);
            surfaces.add(
                    new Surface(
                            w,
                            owner,
                            state.windowTitle(w.id),
                            popup ? w.ax() - anchor.ax() : w.x,
                            popup ? w.ay() - anchor.ay() : w.y,
                            width,
                            height,
                            modal,
                            popup,
                            frame,
                            cursor));
        }
        return surfaces;
    }

    /** Sends the ICCCM close request to the exact client window. */
    private boolean requestDelete(Window w) {
        int protocols = atomId("WM_PROTOCOLS"), delete = atomId("WM_DELETE_WINDOW");
        if (delete == 0 || !state.hasAtom(w.id, protocols, delete)) return false;
        send(
                w.owner,
                33,
                32,
                e -> e.putInt(4, w.id).putInt(8, protocols).putInt(12, delete).putInt(16, time()));
        return true;
    }

    /** Finds the ICCCM client windows inside external window-manager decorations. */
    private void collectManaged(Window window, int wmState, java.util.List<Window> result) {
        if (!window.viewable()) return;
        if (state.hasProperty(window.id, wmState)) result.add(window);
        else for (Window child : window.children) collectManaged(child, wmState, result);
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
            for (Window child : w.children) if (child.mapped && !child.inputOnly) compose(child, g);
        } finally {
            g.dispose();
        }
    }
}
