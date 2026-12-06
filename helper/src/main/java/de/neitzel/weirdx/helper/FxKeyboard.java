package de.neitzel.weirdx.helper;

import javafx.animation.PauseTransition;
import javafx.geometry.Point2D;
import javafx.scene.Scene;
import javafx.scene.input.InputMethodRequests;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static de.neitzel.weirdx.helper.KeyboardConfiguration.*;

/** Translates native events for one focused display surface. */
final class FxKeyboard {
    /** Receives X core press and release transitions through the ordinary display routing. */
    @FunctionalInterface
    interface KeyTarget {
        /**
         * Dispatches a transition for a virtual keycode.
         * @param code target core keycode
         * @param down true for a press or repeat, false for a release
         */
        void key(int code, boolean down);
    }

    /** Tracks the disposition and held output of one native key press. */
    private static final class Press {
        /** Source key held in our focused surface. */
        final KeyCode key;

        /** Output selected for automatic repeat, if this press matched a rule. */
        final Output rule;

        /** Whether the OS decides the text for this key. */
        final boolean typed;

        /** Target keys acquired in press order. */
        final List<Integer> held = new ArrayList<>();

        /** Whether this deferred modifier took part in another action. */
        boolean used;

        /**
         * Tracks the press until its native release.
         * @param key local virtual key
         * @param rule selected replacement, or null for ordinary input
         * @param typed whether JavaFX will supply the finalized text
         */
        Press(KeyCode key, Output rule, boolean typed) {
            this.key = key;
            this.rule = rule;
            this.typed = typed;
        }

        /**
         * Whether to defer this modifier's initial press.
         * @return whether the key denotes a modifier whose press is deferred
         */
        boolean modifier() {
            return switch (key) {
                case SHIFT, ALT, ALT_GRAPH, CONTROL, COMMAND, WINDOWS, META -> true;
                default -> false;
            };
        }
    }

    /** Installed policy and available rules at session creation. */
    private final KeyboardConfiguration configuration;

    /** Routes all target transitions through the current focus and grab policies. */
    private final KeyTarget target;

    /** Emits one committed string, returning false if the active map cannot express it. */
    private final Function<String, Boolean> text;

    /** Local feedback for a character or chord that cannot be sent. */
    private final Runnable unavailable;

    /** Native presses in arrival order, including deferred modifiers and text candidates. */
    private final Map<KeyCode, Press> presses = new LinkedHashMap<>();

    /** Number of active direct or rule releases that own each target key. */
    private final Map<Integer, Integer> held = new LinkedHashMap<>();

    /** Whether the latest press was handled without the typed event. */
    private boolean suppressTyped;

    /** Last committed value, used only to merge adjacent mirrors from the other event source. */
    private String previousText;

    /** Whether the previous commit used the JavaFX input method. */
    private boolean previousIme;

    /**
     * Binds one focused surface to the display-local keymap and ordinary routing.
     * @param configuration initial keymap selection and replacement rules
     * @param target routes key transitions to the focused virtual surface
     * @param text attempts to type committed text through the active keymap
     * @param unavailable shows local feedback for unsupported input
     */
    FxKeyboard(KeyboardConfiguration configuration, KeyTarget target, Function<String, Boolean> text,
            Runnable unavailable) {
        this.configuration = configuration;
        this.target = target;
        this.text = text;
        this.unavailable = unavailable;
    }

    /**
     * Installs the same event handlers for the virtual screen and Rootless stages.
     * @param scene scene containing the local presentation surface
     * @param stage native window owning the scene and its focus
     * @param desktop private display that owns the active keymap
     * @param route dispatch scoped to the presentation surface
     */
    static void bind(Scene scene, Stage stage, VirtualDesktop desktop, KeyTarget route) {
        if (!desktop.keyboard.enabled()) {
            scene.addEventHandler(KeyEvent.KEY_PRESSED, event -> route.key(FxScreen.keycode(event.getCode()), true));
            scene.addEventHandler(KeyEvent.KEY_RELEASED, event -> route.key(FxScreen.keycode(event.getCode()), false));
            return;
        }
        var pane = (Pane) scene.getRoot();
        var keyboard = new FxKeyboard(desktop.keyboard, route, value -> desktop.type(value, route), feedback(pane));
        pane.setFocusTraversable(true);
        pane.setInputMethodRequests(new ScreenInputMethod(pane));
        pane.setOnInputMethodTextChanged(event -> keyboard.commit(event.getCommitted(), true));
        stage.setOnShown(event -> pane.requestFocus());
        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> keyboard.flushModifiers());
        scene.addEventHandler(KeyEvent.KEY_PRESSED, keyboard::press);
        scene.addEventHandler(KeyEvent.KEY_RELEASED, event -> keyboard.release(event.getCode()));
        scene.addEventHandler(KeyEvent.KEY_TYPED, event -> keyboard.commit(event.getCharacter(), false));
        stage.focusedProperty().addListener((o, old, focused) -> {
            if (!focused) keyboard.clear();
        });
    }

    /**
     * Provides the local window origin as the candidate-list anchor to JavaFX.
     * @param pane focused surface receiving the commit
     */
    private record ScreenInputMethod(Pane pane) implements InputMethodRequests {
        /**
         * Uses the visible surface as an anchor since the remote caret position is unavailable.
         * @param offset composition offset ignored because X11 owns the caret
         * @return a screen position for the local candidate list
         */
        @Override public Point2D getTextLocation(int offset) {
            var anchor = pane.localToScreen(12, 24);
            return anchor == null ? Point2D.ZERO : anchor;
        }

        /**
         * Remote text has no local editable offsets.
         * @param x screen x coordinate
         * @param y screen y coordinate
         * @return the only available local composition offset
         */
        @Override public int getLocationOffset(int x, int y) { return 0; }

        /** An X key event cannot be retracted after commit. */
        @Override public void cancelLatestCommittedText() { }

        /**
         * Remote selections do not participate in local IME replacement.
         * @return an empty value because this surface has no local editable selection
         */
        @Override public String getSelectedText() { return ""; }
    }

    /**
     * Displays a short local message without altering the X window or its pointer input.
     * @param pane local stage surface
     * @return operation that shows or refreshes the message
     */
    private static Runnable feedback(Pane pane) {
        var message = new Text(12, 24, "The active X11 keymap cannot send this input.");
        message.setStyle("-fx-fill: white; -fx-stroke: black; -fx-stroke-width: 0.6px; -fx-font-size: 15px;");
        message.setMouseTransparent(true);
        message.setManaged(false);
        var timeout = new PauseTransition(Duration.seconds(3));
        timeout.setOnFinished(event -> pane.getChildren().remove(message));
        return () -> {
            if (!pane.getChildren().contains(message)) pane.getChildren().add(message);
            timeout.playFromStart();
        };
    }

    /**
     * Selects a rule, native text composition, or a direct press before emitting modifiers.
     * @param event native key press or repeat
     */
    void press(KeyEvent event) {
        var key = event.getCode();
        previousText = null;
        var existing = presses.get(key);
        if (existing != null) {
            if (existing.modifier()) return;
            suppressTyped = !existing.typed;
            if (existing.rule != null && existing.rule.text() != null) emit(existing.rule.text());
            else if (!existing.held.isEmpty()) target.key(existing.held.getLast(), true);
            return;
        }
        int modifiers = flags(event);
        var rule = configuration.rules().get(new Chord(key, modifiers));
        boolean typed = rule == null && textKey(key) && (modifiers & (CONTROL | META)) == 0
                && ((modifiers & ALT) == 0 || configuration.apple());
        var press = new Press(key, rule, typed);
        if (!press.modifier()) suppressTyped = !typed;
        if (rule != null || typed) {
            for (var pending : presses.values()) {
                if (pending.modifier()) pending.used = true;
            }
        }
        if (rule != null) {
            if (rule.text() != null) emit(rule.text());
            else {
                releaseSourceModifiers();
                chord(press, rule.chord());
            }
        } else if (!typed && !press.modifier()) {
            flushModifiers();
            hold(press, keycode(key));
        }
        presses.put(key, press);
    }

    /** Delivers deferred modifiers for a real key chord or modifier-assisted pointer action. */
    private void flushModifiers() {
        for (var pending : presses.values()) {
            if (pending.modifier() && pending.held.isEmpty()) {
                hold(pending, keycode(pending.key));
                pending.used = true;
            }
        }
    }

    /**
     * Distinguishes composition candidates from function, navigation and editing keys.
     * @param key pressed JavaFX virtual key
     * @return whether JavaFX may commit text for the key
     */
    private static boolean textKey(KeyCode key) {
        if (key == KeyCode.UNDEFINED || key.name().startsWith("DEAD_")) return true;
        int code = key.getCode();
        return key.isLetterKey() || key.isDigitKey() || key == KeyCode.SPACE
                || !key.isFunctionKey() && !key.isNavigationKey() && !key.isArrowKey()
                && !key.isModifierKey() && code >= 32 && code <= 126
                && switch (key) {
                    case CAPS, INSERT, DELETE, PRINTSCREEN, NUM_LOCK, SCROLL_LOCK, PAUSE, CONTEXT_MENU -> false;
                    default -> true;
                };
    }

    /**
     * Reads exact native modifier flags, including the independent AltGraph key if present.
     * @param event native key press carrying modifier flags
     * @return modifier bits encoded by the keyboard configuration protocol
     */
    private int flags(KeyEvent event) {
        int mask = 0;
        boolean altGraph = presses.containsKey(KeyCode.ALT_GRAPH);
        if (event.isShiftDown()) mask |= SHIFT;
        if (event.isControlDown() && (!altGraph || presses.containsKey(KeyCode.CONTROL))) mask |= CONTROL;
        if (event.isMetaDown()) mask |= META;
        if (altGraph) mask |= ALT_GRAPH;
        else if (event.isAltDown()) mask |= ALT;
        return mask;
    }

    /**
     * Dispatches a configured chord without adding source modifiers.
     * @param press native press that owns the resulting transitions
     * @param chord target key and modifiers from the rule
     */
    private void chord(Press press, Chord chord) {
        int code = keycode(chord.key());
        if (code == 0 || ((chord.modifiers() & ALT_GRAPH) != 0 && !configuration.german())) {
            unavailable.run();
            return;
        }
        int bits = chord.modifiers();
        if ((bits & SHIFT) != 0) hold(press, keycode(KeyCode.SHIFT));
        if ((bits & CONTROL) != 0) hold(press, keycode(KeyCode.CONTROL));
        if ((bits & ALT) != 0) hold(press, keycode(KeyCode.ALT));
        if ((bits & META) != 0) hold(press, keycode(KeyCode.META));
        if ((bits & ALT_GRAPH) != 0) hold(press, keycode(KeyCode.ALT_GRAPH));
        hold(press, code);
    }

    /**
     * Maps a JavaFX virtual key to its position on the selected initial layout.
     * @param key virtual key in the rule or native shortcut
     * @return target X core keycode or zero when absent
     */
    private int keycode(KeyCode key) {
        return switch (key) {
            case Y -> configuration.german() ? 52 : 29;
            case Z -> configuration.german() ? 29 : 52;
            case ALT_GRAPH -> configuration.german() ? VirtualInput.MODE_CODE : 0;
            case META, COMMAND, WINDOWS -> VirtualInput.SUPER_CODE;
            case PAGE_UP -> 99;
            case PAGE_DOWN -> 105;
            case INSERT -> 106;
            case CAPS -> 66;
            default -> FxScreen.keycode(key);
        };
    }

    /**
     * Acquires the target key for this press, leaving previously held keys down.
     * @param press native press acquiring the key
     * @param code target X core keycode, or zero when unmapped
     */
    private void hold(Press press, int code) {
        if (code == 0 || press.held.contains(code)) return;
        if (held.merge(code, 1, Integer::sum) == 1) target.key(code, true);
        press.held.add(code);
    }

    /**
     * Releases exactly the acquired transitions, or delivers a modifier tapped on its own.
     * @param key released native virtual key
     */
    void release(KeyCode key) {
        var press = presses.remove(key);
        if (press == null) return;
        if (press.modifier() && press.held.isEmpty() && !press.used) hold(press, keycode(key));
        releaseHeld(press);
    }

    /**
     * Relinquishes only the target transitions acquired by this native press.
     * @param press native press releasing its target keys
     */
    private void releaseHeld(Press press) {
        for (int code : press.held.reversed()) {
            int owners = held.get(code);
            if (owners == 1) {
                held.remove(code);
                target.key(code, false);
            } else held.put(code, owners - 1);
        }
        press.held.clear();
    }

    /** Ends source modifier transitions before translating text or an explicit rule. */
    private void releaseSourceModifiers() {
        for (var press : presses.values()) {
            if (press.modifier()) {
                press.used = true;
                releaseHeld(press);
            }
        }
    }

    /**
     * Accepts a committed text report while ignoring duplicates from the other event source.
     * @param value text finalized by JavaFX
     * @param ime whether the event came from the input method
     */
    void commit(String value, boolean ime) {
        if (value.isEmpty() || KeyEvent.CHAR_UNDEFINED.equals(value)
                || value.codePoints().anyMatch(Character::isISOControl)) return;
        if (suppressTyped) return;
        if (value.equals(previousText) && ime != previousIme) {
            previousText = null;
            return;
        }
        emit(value);
        previousText = value;
        previousIme = ime;
    }

    /**
     * Emits text once and shows the local keymap failure to the typist.
     * @param value committed or replacement text
     */
    private void emit(String value) {
        releaseSourceModifiers();
        if (!text.apply(value)) unavailable.run();
    }

    /** Clears local presses when the display has already released its X input on blur. */
    void clear() {
        presses.clear();
        held.clear();
        previousText = null;
        suppressTyped = false;
    }
}
