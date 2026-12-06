package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.helper.DisplayState.*;
import static de.neitzel.weirdx.helper.VirtualDesktop.*;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;

/** Display-local keysyms and button/keyboard mappings with no host device modification. */
final class VirtualInput {
    /** First advertised core keycode. */
    private static final int FIRST_KEY = 8;

    /** Mask of the core Shift modifier group. */
    private static final int SHIFT_MASK = 1;

    /** Keysym that selects the second core symbol group. */
    private static final int MODE_SWITCH = 0xff7e;

    /** Core keycode assigned to Mode_switch by the initial German map. */
    static final int MODE_CODE = 114;

    /** Core keycode assigned to left Super by the initial configured maps. */
    static final int SUPER_CODE = 115;

    /**
     * Keycode and ordered modifier presses required to generate one keysym.
     * @param key keycode that produces the character
     * @param modifiers target modifiers to acquire and release during the stroke
     */
    record Stroke(int key, List<Integer> modifiers) { }

    /** Initial button report matches three JavaFX mouse buttons plus vertical scrolling. */
    private byte[] buttons = {1, 2, 3, 4, 5};

    /** Modifier groups in Shift, Lock, Control, Mod1 through Mod5 order. */
    private byte[] modifierKeys = {50, 62, 66, 0, 37, 105, 64, 108, 77, 0, 0, 0, 0, 0, 0, 0};

    /** Keysyms indexed by keycode; all populated rows share one width. */
    private int[][] symbols = new int[256][2];

    /**
     * Installs a display-local initial map with the selected layout and its modifier groups.
     * @param keyboard initial layout and policy of this display
     */
    VirtualInput(KeyboardConfiguration keyboard) {
        for (int i = 0; i < CoreTables.US_KEYSYMS.length; i++)
            symbols[9 + i / 2][i % 2] = CoreTables.US_KEYSYMS[i];
        if (!keyboard.enabled()) return;
        symbols[SUPER_CODE][0] = 0xffeb;
        modifierKeys = new byte[] {
                50, 62, 66, 0, 37, 109, 64, 113, 77, 0, SUPER_CODE, 0, 0, 0, 0, 0};
        if (keyboard.german()) installGerman();
    }

    /** Defines the German PC alphanumeric block and its Mode_switch group. */
    private void installGerman() {
        for (int code = 0; code < symbols.length; code++) symbols[code] = Arrays.copyOf(symbols[code], 4);
        set(11, '2', '"', '²', 0);
        set(12, '3', '§', '³', 0);
        set(15, '6', '&', 0, 0);
        set(16, '7', '/', '{', 0);
        set(17, '8', '(', '[', 0);
        set(18, '9', ')', ']', 0);
        set(19, '0', '=', '}', 0);
        set(20, 'ß', '?', '\\', 0);
        set(21, 0xfe51, 0xfe50, 0, 0); // Dead acute and grave.
        set(24, 'q', 'Q', '@', 0);
        set(26, 'e', 'E', 0x20ac, 0);
        set(29, 'z', 'Z', 0, 0);
        set(34, 'ü', 'Ü', 0, 0);
        set(35, '+', '*', '~', 0);
        set(47, 'ö', 'Ö', 0, 0);
        set(48, 'ä', 'Ä', 0, 0);
        set(49, '^', '°', 0, 0);
        set(51, '#', '\'', 0, 0);
        set(52, 'y', 'Y', 0, 0);
        set(58, 'm', 'M', 'µ', 0);
        set(59, ',', ';', 0, 0);
        set(60, '.', ':', 0, 0);
        set(61, '-', '_', 0, 0);
        set(94, '<', '>', '|', 0);
        set(MODE_CODE, MODE_SWITCH, 0, 0, 0);
        modifierKeys[14] = MODE_CODE;
    }

    /**
     * Replaces a single German key's two declared core groups.
     * @param code target core keycode
     * @param lower first group's unshifted symbol
     * @param upper first group's shifted symbol
     * @param alternate second group's unshifted symbol
     * @param alternateShift second group's shifted symbol
     */
    private void set(int code, int lower, int upper, int alternate, int alternateShift) {
        symbols[code] = new int[] {lower, upper, alternate, alternateShift};
    }

    /**
     * Resolves a character against the live keymap and only adds modifiers it needs.
     * @param character Unicode code point to send
     * @param pressed keys already held by active gestures
     * @return matching stroke, or null when the character is unavailable
     */
    Stroke character(int character, Set<Integer> pressed) {
        if (Character.isISOControl(character)) return null;
        int width = modifierKeys.length / 8;
        int groupMask = 0, modeKey = 0;
        for (int i = 3 * width; i < modifierKeys.length; i++) {
            int code = Byte.toUnsignedInt(modifierKeys[i]);
            for (int symbol : symbols[code]) {
                if (symbol == MODE_SWITCH) {
                    groupMask |= 1 << (i / width);
                    if (modeKey == 0) modeKey = code;
                }
            }
        }
        int state = modifiers(pressed);
        int shiftKey = 0;
        for (int i = 0; i < width && shiftKey == 0; i++) shiftKey = Byte.toUnsignedInt(modifierKeys[i]);
        Stroke stroke = findStroke(character, pressed, List.of(), state, groupMask);
        if (stroke != null) return stroke;
        boolean addShift = shiftKey != 0 && (state & SHIFT_MASK) == 0;
        boolean addMode = modeKey != 0 && (state & groupMask) == 0;
        if (addShift) {
            stroke = findStroke(character, pressed, List.of(shiftKey), state, groupMask);
            if (stroke != null) return stroke;
        }
        if (addMode) {
            stroke = findStroke(character, pressed, List.of(modeKey), state, groupMask);
            if (stroke != null) return stroke;
        }
        if (addShift && addMode && shiftKey != modeKey)
            return findStroke(character, pressed, List.of(shiftKey, modeKey), state, groupMask);
        return null;
    }

    /**
     * Looks up a keysym after applying the live groups for the additional modifiers.
     * @param character Unicode code point to send
     * @param pressed keys already held by active gestures
     * @param extras proposed modifier keys to add temporarily
     * @param state modifier mask of held keys
     * @param groupMask mask of modifier groups that switch symbol groups
     * @return matching stroke, or null when these modifiers cannot express it
     */
    private Stroke findStroke(int character, Set<Integer> pressed, List<Integer> extras, int state, int groupMask) {
        state |= modifiers(Set.copyOf(extras));
        int keysym = character <= 0xff || character == 0x20ac ? character : 0x01000000 | character;
        for (int code = FIRST_KEY; code < symbols.length; code++) {
            if (pressed.contains(code) || extras.contains(code)) continue;
            int symbol = symbol(code, state, groupMask);
            if (symbol == keysym || symbol == (0x01000000 | character)) return new Stroke(code, extras);
        }
        return null;
    }

    /**
     * Applies core X11 group fallback and Shift case selection to a live mapping row.
     * @param code X core keycode whose row is used
     * @param state effective modifier bits for the stroke
     * @param groupMask mask of modifier groups that switch symbol groups
     * @return keysym produced by the stroke
     */
    private int symbol(int code, int state, int groupMask) {
        int[] row = symbols[code];
        boolean alternate = (state & groupMask) != 0 && row.length >= 3
                && (row[2] != 0 || row.length >= 4 && row[3] != 0);
        int group = alternate ? 2 : 0;
        int symbol = row[group];
        int upper = group + 1 < row.length ? row[group + 1] : 0;
        boolean shifted = (state & SHIFT_MASK) != 0;
        boolean capsLocked = (state & 2) != 0 && symbol <= 0xff && Character.isLetter(symbol);
        if (capsLocked) shifted = !shifted;
        if (shifted && upper != 0) return upper;
        if (upper == 0 && symbol <= 0xff && Character.isLetter(symbol)) {
            int converted = shifted ? Character.toUpperCase(symbol) : Character.toLowerCase(symbol);
            if (converted <= 0xff) return converted;
        }
        return symbol;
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
