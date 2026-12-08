package de.neitzel.weirdx.helper;

import javafx.scene.input.KeyCode;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Immutable startup configuration for one display's native keyboard adapter.
 * @param enabled selects the configured adapter and modifier table
 * @param apple treats Option as text composition for eligible keys
 * @param german selects the German virtual keymap
 * @param rules exact local chords and their replacement output
 */
record KeyboardConfiguration(boolean enabled, boolean apple, boolean german, Map<Chord, Output> rules) {
    /** Raw US mapping for existing callers and launchers without a configuration file. */
    static final KeyboardConfiguration LEGACY = new KeyboardConfiguration(false, false, false, Map.of());

    /** Maximum serialized rule count accepted from the launcher. */
    private static final int MAX_RULES = 256;

    /** Maximum serialized configuration size in bytes. */
    private static final int MAX_BYTES = 64 * 1024;

    /** Shift modifier in the launcher protocol. */
    static final int SHIFT = 1;

    /** Control modifier in the launcher protocol. */
    static final int CONTROL = 2;

    /** Alt modifier in the launcher protocol. */
    static final int ALT = 4;

    /** Meta modifier in the launcher protocol. */
    static final int META = 8;

    /** AltGr modifier in the launcher protocol. */
    static final int ALT_GRAPH = 16;

    /**
     * A JavaFX virtual key and its exact set of modifiers.
     * @param key key initiating or receiving the chord
     * @param modifiers bit mask of its modifiers
     */
    record Chord(KeyCode key, int modifiers) { }

    /**
     * Exactly one output, committed text or a chord in the virtual display.
     * @param text committed text or null for a chord
     * @param chord target chord or null for text
     */
    record Output(String text, Chord chord) { }

    /**
     * Reads the bounded version-one startup file and acknowledges a compatible launcher.
     * @param file private keyboard settings, or null for the original keyboard policy
     * @return decoded display keyboard settings
     * @throws IOException if the file is invalid, unreadable or cannot be acknowledged
     */
    static KeyboardConfiguration read(Path file) throws IOException {
        if (file == null) return LEGACY;
        if (Files.size(file) > MAX_BYTES) throw new IOException("Keyboard configuration is too large");
        KeyboardConfiguration configuration;
        try (var in = new DataInputStream(Files.newInputStream(file))) {
            boolean apple = in.readBoolean();
            boolean german = in.readBoolean();
            int count = in.readUnsignedShort();
            if (count > MAX_RULES) throw new IOException("Too many keyboard rules");
            var rules = new HashMap<Chord, Output>();
            for (int i = 0; i < count; i++) {
                var trigger = chord(in);
                var output = switch (in.readUnsignedByte()) {
                    case 0 -> new Output(in.readUTF(), null);
                    case 1 -> new Output(null, chord(in));
                    default -> throw new IOException("Unknown keyboard rule output");
                };
                if (rules.putIfAbsent(trigger, output) != null) throw new IOException("Duplicate keyboard rule");
            }
            if (in.read() != -1) throw new IOException("Unexpected keyboard configuration data");
            configuration = new KeyboardConfiguration(true, apple, german, Map.copyOf(rules));
        }
        Files.createFile(file.resolveSibling(file.getFileName() + ".ready"));
        return configuration;
    }

    /**
     * Reads a virtual key name and checked modifier mask.
     * @param in version-one input positioned at a chord
     * @return decoded key and modifiers
     * @throws IOException if the chord cannot be decoded
     */
    private static Chord chord(DataInputStream in) throws IOException {
        String name = in.readUTF();
        int modifiers = in.readUnsignedByte();
        if ((modifiers & ~(SHIFT | CONTROL | ALT | META | ALT_GRAPH)) != 0)
            throw new IOException("Unknown keyboard rule modifiers");
        try {
            return new Chord(KeyCode.valueOf(name), modifiers);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Unknown keyboard rule key " + name, failure);
        }
    }
}
