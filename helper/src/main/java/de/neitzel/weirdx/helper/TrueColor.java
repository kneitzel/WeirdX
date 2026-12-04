package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.helper.DisplayState.*;
import static de.neitzel.weirdx.helper.VirtualDesktop.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Immutable RGB cells with bounded virtual colormap identities on the single TrueColor visual. */
final class TrueColor {
    /** Server-owned default colormap and visual IDs advertised at setup. */
    static final int DEFAULT_MAP = 2, VISUAL = 3;

    /** Maximum simultaneous colormaps including the default map. */
    private static final int MAP_LIMIT = 32;

    /** Color database derived from the bundled upstream WeirdX tables. */
    private static final Map<String, Integer> NAMES = readNames();

    /** Display-local colormap XIDs. */
    private final Set<Integer> maps = new HashSet<>(Set.of(DEFAULT_MAP));

    /** One installed colormap on the virtual screen. */
    private int installed = DEFAULT_MAP;

    /** Returns whether the drawable namespace already contains this colormap. */
    boolean contains(int id) {
        return maps.contains(id);
    }

    /** Reports whether the window's associated map is installed on the screen. */
    boolean isInstalled(int id) {
        return installed == id;
    }

    /** Validates a colormap ID before use. */
    void validate(int id) throws ProtocolError {
        check(contains(id), 12, id);
    }

    /** Frees all colormaps issued to the closing client slot. */
    void release(int slot, VirtualDesktop desktop) {
        for (int id : Set.copyOf(maps)) if (id >>> 21 == slot) free(id, desktop);
    }

    /** Handles colormap lifecycle, read-only color cells and name lookup. */
    byte[] request(int slot, int opcode, ByteBuffer q, ByteBuffer b, VirtualDesktop desktop)
            throws ProtocolError {
        int id = q.getInt(4);
        if (opcode == 78) {
            size(q, 16);
            check(desktop.available(slot, id), 14, id);
            desktop.window(q.getInt(8));
            check(q.getInt(12) == VISUAL, 8, 0);
            int allocation = Byte.toUnsignedInt(q.get(1));
            check(allocation <= 1, 2, allocation);
            check(allocation == 0, 8, 0);
            add(id);
            return EMPTY;
        }
        if (opcode == 80) {
            size(q, 12);
            check(desktop.available(slot, id), 14, id);
            validate(q.getInt(8));
            add(id);
            return EMPTY;
        }
        if (opcode == 83) {
            size(q, 8);
            desktop.window(id);
            return extend(b, 36).putShort(8, (short) 1).putInt(32, installed).array();
        }
        validate(id);
        switch (opcode) {
            case 79 -> {
                size(q, 8);
                free(id, desktop);
            }
            case 81 -> {
                size(q, 8);
                install(id, desktop);
            }
            case 82 -> {
                size(q, 8);
                if (installed == id) install(DEFAULT_MAP, desktop);
            }
            case 84 -> {
                size(q, 16);
                int rgb = (u16(q, 8) >>> 8) << 16 | (u16(q, 10) >>> 8) << 8 | (u16(q, 12) >>> 8);
                components(b, 8, rgb);
                return b.putInt(16, rgb).array();
            }
            case 85, 92 -> {
                check(q.capacity() >= 12, 16, 0);
                int length = u16(q, 8);
                size(q, 12 + ((length + 3) & ~3));
                var rgb = NAMES.get(normalize(string(q, 12, length)));
                check(rgb != null, 15, 0);
                int offset = opcode == 85 ? 12 : 8;
                if (opcode == 85) b.putInt(8, rgb);
                components(b, offset, rgb);
                components(b, offset + 6, rgb);
                return b.array();
            }
            case 86, 87 -> {
                size(q, opcode == 86 ? 12 : 16);
                int contiguous = Byte.toUnsignedInt(q.get(1));
                check(contiguous <= 1, 2, contiguous);
                throw new ProtocolError(11, 0);
            }
            case 88 ->
                    check(
                            q.capacity() >= 12,
                            16,
                            0); // TrueColor cells have no writable allocation.
            case 89 -> {
                check((q.capacity() - 8) % 12 == 0, 16, 0);
                if (q.capacity() > 8) throw new ProtocolError(10, 0);
            }
            case 90 -> {
                check(q.capacity() >= 16, 16, 0);
                size(q, 16 + ((u16(q, 12) + 3) & ~3));
                throw new ProtocolError(10, 0);
            }
            case 91 -> {
                int count = (q.capacity() - 8) / 4;
                check(count <= 4096, 11, 0);
                var reply = extend(b, 32 + 8 * count).putShort(8, (short) count);
                for (int i = 0; i < count; i++) components(reply, 32 + 8 * i, q.getInt(8 + 4 * i));
                return reply.array();
            }
            default -> throw new ProtocolError(1, 0);
        }
        return EMPTY;
    }

    /** Allocates an immutable colormap resource within the display limit. */
    private void add(int id) throws ProtocolError {
        check(maps.size() < MAP_LIMIT, 11, 0);
        maps.add(id);
    }

    /** Installs one colormap and notifies windows using the old or the new map. */
    private void install(int id, VirtualDesktop desktop) {
        if (id == installed) return;
        int previous = installed;
        installed = id;
        for (var window : desktop.windows.values()) {
            if (window.colormap == previous || window.colormap == id)
                notify(window, false, desktop);
        }
    }

    /** Frees a colormap and detaches it from every window where it was selected. */
    private void free(int id, VirtualDesktop desktop) {
        if (id == DEFAULT_MAP) return;
        if (installed == id) install(DEFAULT_MAP, desktop);
        maps.remove(id);
        for (var window : desktop.windows.values()) {
            if (window.colormap != id) continue;
            window.colormap = 0;
            notify(window, true, desktop);
        }
    }

    /** Emits ColormapNotify after a map or installation-state transition. */
    void notify(VirtualDesktop.Window window, boolean changed, VirtualDesktop desktop) {
        desktop.event(
                window,
                1 << 23,
                32,
                e ->
                        e.putInt(4, window.id)
                                .putInt(8, window.colormap)
                                .put(12, (byte) (changed ? 1 : 0))
                                .put(13, (byte) (window.colormap == installed ? 1 : 0)));
    }

    /** Expands TrueColor channels to the X11 CARD16 color representation. */
    private static void components(ByteBuffer reply, int start, int rgb) {
        for (int i = 0; i < 3; i++)
            reply.putShort(start + 2 * i, (short) (((rgb >>> (16 - 8 * i)) & 255) * 257));
    }

    /** Loads the bundled, display-independent X11 color names once per process. */
    private static Map<String, Integer> readNames() {
        var table = new HashMap<String, Integer>();
        try (var input =
                new BufferedReader(
                        new InputStreamReader(
                                TrueColor.class.getResourceAsStream("rgb.txt"),
                                StandardCharsets.US_ASCII))) {
            String line;
            while ((line = input.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] parts = line.split("\\s+", 4);
                int rgb =
                        Integer.parseInt(parts[0]) << 16
                                | Integer.parseInt(parts[1]) << 8
                                | Integer.parseInt(parts[2]);
                table.put(normalize(parts[3]), rgb);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return Map.copyOf(table);
    }

    /** Normalizes database spelling with the upstream case and space convention. */
    private static String normalize(String value) {
        return value.replace(" ", "").toLowerCase(Locale.ROOT);
    }
}
