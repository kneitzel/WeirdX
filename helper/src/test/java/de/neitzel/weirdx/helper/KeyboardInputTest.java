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
    /** Creates the keyboard input fixture. */
    KeyboardInputTest() { }

    /** ID of the mapped root child owned by the test client. */
    private static final int WINDOW = 1 << 21;

    /** Test client slot in the ordinary request and event queues. */
    private static final int SLOT = 1;

    /** Temporary keyboard startup files. */
    @TempDir Path temp;

    /**
     * Reads the advertised map and observes exactly one @ gesture including its active modifiers.
     * @param rootless whether the fixture dispatches through a separate native-window route
     * @throws Exception if the simulated client requests or event delivery fail
     */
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

    /**
     * Observes the different gesture for US and confirms a client-updated map is used immediately.
     * @throws Exception if the simulated client requests or event delivery fail
     */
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

    /**
     * Covers German characters, an unsupported US character and exact replacement chords.
     * @throws Exception if the simulated client requests or event delivery fail
     */
    @Test
    void germanCharactersAndExplicitChords() throws Exception {
        var us = new VirtualInput(configuration(false));
        var de = new VirtualInput(configuration(true));
        for (int character = ' '; character <= '~'; character++) {
            assertNotNull(us.character(character, Set.of()), Character.toString(character));
            if (character != '`') assertNotNull(de.character(character, Set.of()), Character.toString(character));
        }
        for (int character : "äöüÄÖÜß€°²³µ§".codePoints().toArray()) {
            assertNotNull(de.character(character, Set.of()), Character.toString(character));
        }
        assertNull(de.character('`', Set.of()));
        assertNull(us.character('ä', Set.of()));
        assertEquals(List.of(), us.character('@', Set.of(50)).modifiers());
        var rules = Map.of(new Chord(KeyCode.L, ALT), new Output(null, new Chord(KeyCode.DIGIT2, SHIFT)));
        var state = display(new KeyboardConfiguration(true, true, true, rules), false);
        optionL(keyboard(state, false));
        assertEquals(List.of("2:50:0", "2:11:1", "3:11:1", "3:50:1"), events(state.desktop));
    }

    /**
     * Matches AltGr shortcuts consistently with the application recorder, including Windows flags.
     * @throws Exception if the simulated client requests or event delivery fail
     */
    @Test
    void distinguishesSyntheticAndPhysicalControlInAltGrChords() throws Exception {
        var rules = Map.of(new Chord(KeyCode.Q, ALT_GRAPH), new Output("@", null),
                new Chord(KeyCode.Q, ALT_GRAPH | CONTROL), new Output("`", null));
        var state = display(new KeyboardConfiguration(true, false, false, rules), false);
        var keyboard = keyboard(state, false);
        keyboard.press(altGrPress(KeyCode.ALT_GRAPH));
        keyboard.press(altGrPress(KeyCode.Q));
        keyboard.release(KeyCode.Q);
        keyboard.release(KeyCode.ALT_GRAPH);
        assertEquals(List.of("2:50:0", "2:11:1", "3:11:1", "3:50:1"), events(state.desktop));
        keyboard.press(controlPress(KeyCode.CONTROL));
        keyboard.press(altGrPress(KeyCode.ALT_GRAPH));
        keyboard.press(altGrPress(KeyCode.Q));
        keyboard.release(KeyCode.Q);
        keyboard.release(KeyCode.ALT_GRAPH);
        keyboard.release(KeyCode.CONTROL);
        assertEquals(List.of("2:49:0", "3:49:0"), events(state.desktop));
    }

    /**
     * Sends the genuine AltGr character through the target layout even when Windows reports Ctrl.
     * @throws Exception if the simulated client requests or event delivery fail
     */
    @Test
    void usesCommittedAltGrTextIndependentlyOfTheTargetLayout() throws Exception {
        var state = display(new KeyboardConfiguration(true, false, false, Map.of()), false);
        var keyboard = keyboard(state, false);
        keyboard.press(altGrPress(KeyCode.ALT_GRAPH));
        keyboard.press(altGrPress(KeyCode.Q));
        keyboard.commit("@", false);
        keyboard.release(KeyCode.Q);
        keyboard.release(KeyCode.ALT_GRAPH);
        assertEquals(List.of("2:50:0", "2:11:1", "3:11:1", "3:50:1"), events(state.desktop));
    }

    /**
     * A text rule ends a previously sent source modifier before typing its replacement.
     * @throws Exception if the simulated client requests or event delivery fail
     */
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

    /**
     * Exercises real Alt combinations, repeated input, dropped state and a dead-key commit.
     * @throws Exception if the simulated client requests or event delivery fail
     */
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

    /**
     * Decodes a concrete startup file and acknowledges only a recognized configuration.
     * @throws Exception if fixture files or their version-one payload cannot be processed
     */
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

    /**
     * Sends Apple Option-L with duplicate native and IME text notifications in the fixture.
     * @param keyboard keyboard handler under test
     */
    private static void optionL(FxKeyboard keyboard) {
        keyboard.press(press(KeyCode.ALT, true));
        keyboard.press(press(KeyCode.L, true));
        keyboard.commit("@", false);
        keyboard.release(KeyCode.L);
        keyboard.commit("@", true);
        keyboard.release(KeyCode.ALT);
    }

    /**
     * Creates a JavaFX virtual key event without opening a native window.
     * @param key locally pressed virtual key
     * @param alt whether Option is held
     * @return synthetic JavaFX press event
     */
    private static KeyEvent press(KeyCode key, boolean alt) {
        return new KeyEvent(KeyEvent.KEY_PRESSED, KeyEvent.CHAR_UNDEFINED, "", key, false, false, alt, false);
    }

    /**
     * Creates a JavaFX press as reported while Control is held.
     * @param key locally pressed virtual key
     * @return synthetic JavaFX press with its Control flag set
     */
    private static KeyEvent controlPress(KeyCode key) {
        return new KeyEvent(KeyEvent.KEY_PRESSED, KeyEvent.CHAR_UNDEFINED, "", key, false, true, false, false);
    }

    /**
     * Creates a JavaFX press as reported when Windows generates AltGr's Ctrl and Alt flags.
     * @param key locally pressed virtual key
     * @return synthetic JavaFX press with its Alt and Control flags set
     */
    private static KeyEvent altGrPress(KeyCode key) {
        return new KeyEvent(KeyEvent.KEY_PRESSED, KeyEvent.CHAR_UNDEFINED, "", key, false, true, true, false);
    }

    /**
     * Creates an Apple source configuration without user rules.
     * @param german selects German rather than US target layout
     * @return per-display fixture configuration
     */
    private static KeyboardConfiguration configuration(boolean german) {
        return new KeyboardConfiguration(true, true, german, Map.of());
    }

    /**
     * Binds a fixture to normal wire dispatch on the chosen display presentation.
     * @param state initialized virtual display
     * @param rootless uses the input route of a separate native window
     * @return keyboard fixture whose transitions the test client can observe
     */
    private static FxKeyboard keyboard(DisplayState state, boolean rootless) {
        var desktop = state.desktop;
        var stage = desktop.root.children.getFirst();
        if (rootless) desktop.rootlessFocus(stage, true);
        FxKeyboard.KeyTarget route = rootless ? (code, down) -> desktop.rootlessKey(stage, code, down) : desktop::key;
        return new FxKeyboard(desktop.keyboard, route, value -> desktop.type(value, route),
                () -> fail("expected representable input"));
    }

    /**
     * Creates a display, maps a client window and selects key events.
     * @param keyboard initial display keyboard and source policy
     * @param rootless uses the input route of a separate native window
     * @return display with an initialized client selecting key events
     * @throws Exception if the simulated client cannot initialize its window
     */
    private static DisplayState display(KeyboardConfiguration keyboard, boolean rootless) throws Exception {
        var display = new DisplayState(false, rootless, keyboard);
        display.desktop.open(SLOT, ByteOrder.LITTLE_ENDIAN);
        var create = request(1, 36).putInt(4, WINDOW).putInt(8, ROOT).putShort(16, (short) 100)
                .putShort(18, (short) 100).putInt(28, 1 << 11).putInt(32, 3);
        assertArrayEquals(new byte[0], display.reply(SLOT, create, 1));
        assertArrayEquals(new byte[0], display.reply(SLOT, request(8, 8).putInt(4, WINDOW), 2));
        return display;
    }

    /**
     * Builds a single-key ChangeKeyboardMapping request.
     * @param key target keycode being changed
     * @param keysym replacement unshifted symbol
     * @return little-endian request bytes
     */
    private static ByteBuffer remap(int key, int keysym) {
        return request(100, 16).put(1, (byte) 1).put(4, (byte) key).put(5, (byte) 2)
                .putInt(8, keysym).putInt(12, 0);
    }

    /**
     * Serializes a little-endian core request header.
     * @param opcode core request opcode
     * @param size total request size in bytes
     * @return writable request buffer with the header populated
     */
    private static ByteBuffer request(int opcode, int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
                .put(0, (byte) opcode).putShort(2, (short) (size / 4));
    }

    /**
     * Reads the chosen client's immediate protocol reply in request byte order.
     * @param state display processing the request
     * @param request bytes of the core request
     * @return reply in the client's byte order
     * @throws Exception if the display cannot process the request
     */
    private static ByteBuffer reply(DisplayState state, ByteBuffer request) throws Exception {
        return ByteBuffer.wrap(state.reply(SLOT, request, 1)).order(request.order());
    }

    /**
     * Extracts event type, keycode and core modifier state from the ordered client queue.
     * @param desktop initialized display holding the client event queue
     * @return key transitions described by event type, keycode and modifier state
     * @throws Exception if the display cannot deliver pending events
     */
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
