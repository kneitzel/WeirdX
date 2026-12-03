package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.helper.DisplayState.ROOT;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Compares wire-level drawing with exact RGB values in the composited virtual screen. */
class DesktopPixelsTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void clippedPixmapAndWindowLifetime(boolean little) throws Exception {
        ByteOrder order = little ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
        DisplayState display = new DisplayState();
        int window = 1 << 21, gc = window + 1, pixmap = window + 2;
        var create =
                request(order, 1, 36)
                        .putInt(4, window)
                        .putInt(8, ROOT)
                        .putShort(12, (short) 10)
                        .putShort(14, (short) 20)
                        .putShort(16, (short) 5)
                        .putShort(18, (short) 4)
                        .putInt(28, 2)
                        .putInt(32, 0x334455);
        draw(display, create);
        draw(
                display,
                request(order, 53, 16)
                        .put(1, (byte) 24)
                        .putInt(4, pixmap)
                        .putInt(8, ROOT)
                        .putShort(12, (short) 5)
                        .putShort(14, (short) 4));
        draw(
                display,
                request(order, 55, 20)
                        .putInt(4, gc)
                        .putInt(8, pixmap)
                        .putInt(12, 4)
                        .putInt(16, 0x123456));
        draw(
                display,
                request(order, 59, 20)
                        .putInt(4, gc)
                        .putShort(8, (short) 1)
                        .putShort(12, (short) 1)
                        .putShort(14, (short) 1)
                        .putShort(16, (short) 2)
                        .putShort(18, (short) 2));
        draw(
                display,
                request(order, 70, 20)
                        .putInt(4, pixmap)
                        .putInt(8, gc)
                        .putShort(16, (short) 5)
                        .putShort(18, (short) 4));
        // Releasing the clip allows the entire source rectangle to be copied into the window.
        draw(display, request(order, 56, 16).putInt(4, gc).putInt(8, 1 << 19));
        draw(
                display,
                request(order, 62, 28)
                        .putInt(4, pixmap)
                        .putInt(8, window)
                        .putInt(12, gc)
                        .putShort(24, (short) 5)
                        .putShort(26, (short) 4));
        assertNull(display.desktop.snapshot());
        draw(display, request(order, 8, 8).putInt(4, window));
        var frame = display.desktop.snapshot();
        assertEquals(new java.awt.Rectangle(10, 20, 5, 4), frame.region());
        int black = 0xff000000, ink = 0xff123456;
        assertArrayEquals(
                new int[] {
                    black, black, black, black, black, black, black, ink, ink, black, black, black,
                    ink, ink, black, black, black, black, black, black
                },
                frame.pixels());
        draw(display, request(order, 4, 8).putInt(4, window));
        assertTrue(
                java.util.Arrays.stream(display.desktop.snapshot().pixels())
                        .allMatch(pixel -> pixel == 0xff65707a));
        assertEquals(9, display.reply(1, request(order, 14, 8).putInt(4, window), 10)[1]);
    }

    private static ByteBuffer request(ByteOrder order, int opcode, int size) {
        return ByteBuffer.allocate(size)
                .order(order)
                .put(0, (byte) opcode)
                .putShort(2, (short) (size / 4));
    }

    private static void draw(DisplayState display, ByteBuffer request) throws Exception {
        assertArrayEquals(new byte[0], display.reply(1, request, 1));
    }
}
