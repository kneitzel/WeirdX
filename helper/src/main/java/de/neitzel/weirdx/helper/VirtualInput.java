package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.helper.DisplayState.*;
import static de.neitzel.weirdx.helper.VirtualDesktop.*;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Set;
import java.util.function.IntPredicate;

/** Display-local keysyms and button/keyboard mappings with no host device modification. */
final class VirtualInput {
    /** First advertised core keycode. */
    private static final int FIRST_KEY = 8;

    /** Initial button report matches three JavaFX mouse buttons plus vertical scrolling. */
    private byte[] buttons = {1, 2, 3, 4, 5};

    /** Modifier groups in Shift, Lock, Control, Mod1 through Mod5 order. */
    private byte[] modifierKeys = {50, 62, 66, 0, 37, 105, 64, 108, 77, 0, 0, 0, 0, 0, 0, 0};

    /** Keysyms indexed by keycode; all populated rows share one width. */
    private int[][] symbols = new int[256][2];

    /** Installs the immutable fallback US keymap as the initial per-display mapping. */
    VirtualInput() {
        for (int i = 0; i < CoreTables.US_KEYSYMS.length; i++)
            symbols[9 + i / 2][i % 2] = CoreTables.US_KEYSYMS[i];
    }

    /** Resolves a physical button number to its client-visible mapping. */
    int button(int physical) {
        return physical == 0 ? 0 : Byte.toUnsignedInt(buttons[physical - 1]);
    }

    /** Computes the modifier mask from currently pressed virtual keycodes. */
    int modifiers(Set<Integer> pressed) {
        int mask = 0, width = modifierKeys.length / 8;
        for (int i = 0; i < modifierKeys.length; i++)
            if (pressed.contains(Byte.toUnsignedInt(modifierKeys[i]))) mask |= 1 << (i / width);
        return mask;
    }

    /** Encodes the key vector without the server's physical keyboard state. */
    byte[] queryKeymap(ByteBuffer q, ByteBuffer header, Set<Integer> pressed) throws ProtocolError {
        size(q, 4);
        var reply = extend(header, 40);
        for (int key : pressed)
            if (key >= FIRST_KEY) {
                int offset = 8 + key / 8;
                reply.put(offset, (byte) (reply.get(offset) | (1 << (key % 8))));
            }
        return reply.array();
    }

    /** Installs a bounded range of core keycodes, then broadcasts MappingNotify. */
    void changeKeyboard(ByteBuffer q, VirtualDesktop desktop) throws ProtocolError {
        int count = Byte.toUnsignedInt(q.get(1));
        int first = Byte.toUnsignedInt(q.get(4)), width = Byte.toUnsignedInt(q.get(5));
        size(q, 8 + 4 * width * count);
        check(first >= FIRST_KEY && first + count <= 256, 2, first);
        check(count > 0 && width > 0, 2, 0);
        // Keep the global reply size bounded even when a client asks for every keycode.
        check(width <= (REPLY_BYTES - 32) / ((256 - FIRST_KEY) * 4), 11, 0);
        if (width > symbols[0].length) {
            for (int i = 0; i < symbols.length; i++) symbols[i] = Arrays.copyOf(symbols[i], width);
        }
        for (int i = 0; i < count; i++) {
            var row = symbols[first + i];
            Arrays.fill(row, 0);
            for (int j = 0; j < width; j++) row[j] = q.getInt(8 + 4 * (i * width + j));
        }
        desktop.mappingChanged(1, first, count);
    }

    /** Returns the current keysyms, including NoSymbol padding for shorter rows. */
    byte[] keyboard(ByteBuffer q, ByteBuffer header) throws ProtocolError {
        size(q, 8);
        int start = Byte.toUnsignedInt(q.get(4)), count = Byte.toUnsignedInt(q.get(5));
        check(start >= FIRST_KEY && start + count <= 256, 2, start);
        int width = symbols[0].length;
        var reply = extend(header, 32 + 4 * width * count);
        reply.put(1, (byte) width).position(32);
        for (int code = start; code < start + count; code++)
            for (int symbol : symbols[code]) reply.putInt(symbol);
        return reply.array();
    }

    /** Gets the logical button map or replaces it when all affected buttons are released. */
    byte[] pointerMapping(
            ByteBuffer q, ByteBuffer header, IntPredicate pressed, VirtualDesktop desktop)
            throws ProtocolError {
        if (Byte.toUnsignedInt(q.get(0)) == 117) {
            size(q, 4);
            return withData(header.put(1, (byte) buttons.length), buttons, 0, buttons.length);
        }
        int count = Byte.toUnsignedInt(q.get(1));
        size(q, 4 + ((count + 3) & ~3));
        check(count == buttons.length, 2, count);
        boolean[] seen = new boolean[256];
        for (int i = 0; i < count; i++) {
            int value = Byte.toUnsignedInt(q.get(4 + i));
            check(value == 0 || !seen[value], 2, value);
            seen[value] = true;
        }
        for (int i = 0; i < count; i++)
            if (q.get(4 + i) != buttons[i] && pressed.test(button(i + 1)))
                return header.put(1, (byte) 1).array();
        buttons = Arrays.copyOfRange(q.array(), 4, 4 + count);
        desktop.mappingChanged(2, 0, 0);
        return header.array();
    }

    /**
     * Gets or replaces the virtual modifier groups, rejecting changes while relevant keys are held.
     */
    byte[] modifierMapping(
            ByteBuffer q, ByteBuffer header, Set<Integer> pressed, VirtualDesktop desktop)
            throws ProtocolError {
        if (Byte.toUnsignedInt(q.get(0)) == 119) {
            size(q, 4);
            return withData(
                    header.put(1, (byte) (modifierKeys.length / 8)),
                    modifierKeys,
                    0,
                    modifierKeys.length);
        }
        int width = Byte.toUnsignedInt(q.get(1));
        size(q, 4 + 8 * width);
        byte[] replacement = Arrays.copyOfRange(q.array(), 4, q.capacity());
        for (byte key : replacement) {
            int code = Byte.toUnsignedInt(key);
            check(code == 0 || code >= FIRST_KEY, 2, code);
        }
        for (byte key : modifierKeys)
            if (pressed.contains(Byte.toUnsignedInt(key))) return header.put(1, (byte) 1).array();
        for (byte key : replacement)
            if (pressed.contains(Byte.toUnsignedInt(key))) return header.put(1, (byte) 1).array();
        modifierKeys = replacement;
        desktop.mappingChanged(0, 0, 0);
        return header.array();
    }
}
