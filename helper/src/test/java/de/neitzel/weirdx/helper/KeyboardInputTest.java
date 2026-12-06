package de.neitzel.weirdx.helper;

import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static de.neitzel.weirdx.helper.DisplayState.ROOT;
import static de.neitzel.weirdx.helper.KeyboardConfiguration.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises JavaFX keyboard fixtures against X11 event routing and the published keymap. */
class KeyboardInputTest {
    /** ID of the mapped root child owned by the test client. */
    private static final int WINDOW = 1 << 21;

    /** Test client slot in the ordinary request and event queues. */
    private static final int SLOT = 1;

    /** Temporary keyboard startup files. */
    @TempDir Path temp;

    /** Reads the advertised map and observes exactly one @ gesture including its active modifiers. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void optionLWithGermanMapUsesModeSwitchInBothDisplayModes(boolean rootless) throws Exception {
        var state = display(configuration(true), rootless);
        var map = reply(state, request(101, 8).put(4, (byte) 24).put(5, (byte) 1));
        assertEquals(4, map.get(1));
        assertEquals('@', map.getInt(40));
        var modifiers = reply(state, request(119, 4));
        assertEquals(2, modifiers.get(1));
        assertEquals(VirtualInput.MODE_CODE, modifiers.get(46));
        optionL(keyboard(state, rootless));
        assertEquals(List.of("2:114:0", "2:24:128", "3:24:128", "3:114:128"), events(state.desktop));
    }

    /** Observes the different gesture for US and confirms a client-updated map is used immediately. */
    @Test
    void settingsAndClientChangesAreLocalToTheirDisplays() throws Exception {
        var one = display(configuration(false), false);
        var two = display(configuration(false), false);
        one.reply(SLOT, remap(38, '@'), 1);
        optionL(keyboard(one, false));
        assertEquals(List.of("2:38:0", "3:38:0"), events(one.desktop));
        optionL(keyboard(two, false));
        assertEquals(List.of("2:50:0", "2:11:1", "3:11:1", "3:50:1"), events(two.desktop));
    }

    /** Covers German characters, an unsupported US character and exact replacement chords. */
    @Test
    void germanCharactersAndExplicitChords() throws Exception {
        var us = new VirtualInput(configuration(false));
        var de = new VirtualInput(configuration(true));
        for (int character : "@€[]{}|\\~äöüßyz".codePoints().toArray()) {
            assertNotNull(de.character(character, Set.of()), Character.toString(character));
        }
        assertNull(us.character('ä', Set.of()));
        assertEquals(List.of(), us.character('@', Set.of(50)).modifiers());
        var rules = Map.of(new Chord(KeyCode.L, ALT), new Output(null, new Chord(KeyCode.DIGIT2, SHIFT)));
        var state = display(new KeyboardConfiguration(true, true, true, rules), false);
        optionL(keyboard(state, false));
        assertEquals(List.of("2:50:0", "2:11:1", "3:11:1", "3:50:1"), events(state.desktop));
    }

    /** A text rule ends a previously sent source modifier before typing its replacement. */
    @Test
    void explicitTextRuleDoesNotLeakItsSourceControlModifier() throws Exception {
        var rules = Map.of(new Chord(KeyCode.F, CONTROL), new Output("@", null));
        var state = display(new KeyboardConfiguration(true, true, true, rules), false);
        var keyboard = keyboard(state, false);
        keyboard.press(controlPress(KeyCode.CONTROL));
        keyboard.press(controlPress(KeyCode.C));
        keyboard.release(KeyCode.C);
        assertEquals(List.of("2:37:0", "2:54:4", "3:54:4"), events(state.desktop));
        keyboard.press(controlPress(KeyCode.F));
        keyboard.release(KeyCode.F);
        keyboard.release(KeyCode.CONTROL);
        assertEquals(List.of("3:37:4", "2:114:0", "2:24:128", "3:24:128", "3:114:128"), events(state.desktop));
    }

    /** Exercises real Alt combinations, repeated input, dropped state and a dead-key commit. */
    @Test
    void shortcutFocusAndCommitFixtures() throws Exception {
        var state = display(configuration(true), false);
        var keyboard = keyboard(state, false);
        keyboard.press(press(KeyCode.ALT, true));
        keyboard.press(press(KeyCode.F5, true));
        keyboard.press(press(KeyCode.F5, true));
        state.desktop.releaseInput();
        keyboard.clear();
        keyboard.release(KeyCode.F5);
        keyboard.release(KeyCode.ALT);
        assertEquals(List.of("2:64:0", "2:71:8", "2:71:8", "3:71:8", "3:64:8"), events(state.desktop));
        state.reply(SLOT, remap(117, 'é'), 2);
        keyboard.press(press(KeyCode.ALT, true));
        keyboard.press(press(KeyCode.DEAD_ACUTE, true));
        keyboard.release(KeyCode.DEAD_ACUTE);
        keyboard.release(KeyCode.ALT);
        assertTrue(events(state.desktop).isEmpty());
        keyboard.press(press(KeyCode.E, false));
        keyboard.commit("é", true);
        keyboard.commit("é", false);
        keyboard.release(KeyCode.E);
        assertEquals(List.of("2:117:0", "3:117:0"), events(state.desktop));
    }

    /** Decodes a concrete startup file and acknowledges only a recognized configuration. */
    @Test
    void acceptsVersionOneStartupFile() throws Exception {
        Path file = temp.resolve("keyboard-v1");
        try (var out = new DataOutputStream(Files.newOutputStream(file))) {
            out.writeBoolean(true);
            out.writeBoolean(true);
            out.writeShort(1);
            out.writeUTF("L");
            out.writeByte(ALT);
            out.writeByte(0);
            out.writeUTF("@");
        }
        assertEquals(new KeyboardConfiguration(true, true, true,
                Map.of(new Chord(KeyCode.L, ALT), new Output("@", null))), KeyboardConfiguration.read(file));
        assertTrue(Files.isRegularFile(temp.resolve("keyboard-v1.ready")));
        Path invalid = Files.write(temp.resolve("invalid"), new byte[] {1, 0, 0, 1});
        assertThrows(java.io.IOException.class, () -> KeyboardConfiguration.read(invalid));
        assertFalse(Files.exists(temp.resolve("invalid.ready")));
    }

    /** Sends Apple Option-L with duplicate native and IME text notifications in the fixture. */
    private static void optionL(FxKeyboard keyboard) {
        keyboard.press(press(KeyCode.ALT, true));
        keyboard.press(press(KeyCode.L, true));
        keyboard.commit("@", false);
        keyboard.release(KeyCode.L);
        keyboard.commit("@", true);
        keyboard.release(KeyCode.ALT);
    }

    /** Creates a JavaFX virtual key event without opening a native window. */
    private static KeyEvent press(KeyCode key, boolean alt) {
        return new KeyEvent(KeyEvent.KEY_PRESSED, KeyEvent.CHAR_UNDEFINED, "", key, false, false, alt, false);
    }

    /** Creates a JavaFX press as reported while Control is held. */
    private static KeyEvent controlPress(KeyCode key) {
        return new KeyEvent(KeyEvent.KEY_PRESSED, KeyEvent.CHAR_UNDEFINED, "", key, false, true, false, false);
    }

    /** Creates an Apple source configuration without user rules. */
    private static KeyboardConfiguration configuration(boolean german) {
        return new KeyboardConfiguration(true, true, german, Map.of());
    }

    /** Binds a fixture to normal wire dispatch on the chosen display presentation. */
    private static FxKeyboard keyboard(DisplayState state, boolean rootless) {
        var desktop = state.desktop;
        var stage = desktop.root.children.getFirst();
        if (rootless) desktop.rootlessFocus(stage, true);
        FxKeyboard.KeyTarget route = rootless ? (code, down) -> desktop.rootlessKey(stage, code, down) : desktop::key;
        return new FxKeyboard(desktop.keyboard, route, value -> desktop.type(value, route),
                () -> fail("expected representable input"));
    }

    /** Creates a display, maps a client window and selects key events. */
    private static DisplayState display(KeyboardConfiguration keyboard, boolean rootless) throws Exception {
        var display = new DisplayState(false, rootless, keyboard);
        display.desktop.open(SLOT, ByteOrder.LITTLE_ENDIAN);
        var create = request(1, 36).putInt(4, WINDOW).putInt(8, ROOT).putShort(16, (short) 100)
                .putShort(18, (short) 100).putInt(28, 1 << 11).putInt(32, 3);
        assertArrayEquals(new byte[0], display.reply(SLOT, create, 1));
        assertArrayEquals(new byte[0], display.reply(SLOT, request(8, 8).putInt(4, WINDOW), 2));
        return display;
    }

    /** Builds a single-key ChangeKeyboardMapping request. */
    private static ByteBuffer remap(int key, int keysym) {
        return request(100, 16).put(1, (byte) 1).put(4, (byte) key).put(5, (byte) 2)
                .putInt(8, keysym).putInt(12, 0);
    }

    /** Serializes a little-endian core request header. */
    private static ByteBuffer request(int opcode, int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
                .put(0, (byte) opcode).putShort(2, (short) (size / 4));
    }

    /** Reads the chosen client's immediate protocol reply in request byte order. */
    private static ByteBuffer reply(DisplayState state, ByteBuffer request) throws Exception {
        return ByteBuffer.wrap(state.reply(SLOT, request, 1)).order(request.order());
    }

    /** Extracts event type, keycode and core modifier state from the ordered client queue. */
    private static List<String> events(VirtualDesktop desktop) throws Exception {
        var wire = ByteBuffer.wrap(desktop.eventsAndReply(SLOT, VirtualDesktop.EMPTY)).order(ByteOrder.LITTLE_ENDIAN);
        var events = new ArrayList<String>();
        for (int index = 0; index < wire.capacity(); index += 32) {
            int type = wire.get(index);
            if (type == 2 || type == 3) events.add(type + ":" + Byte.toUnsignedInt(wire.get(index + 1))
                    + ":" + Short.toUnsignedInt(wire.getShort(index + 28)));
        }
        return events;
    }
}
