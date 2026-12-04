package de.neitzel.weirdx.helper;

import static org.junit.jupiter.api.Assertions.*;
import static de.neitzel.weirdx.helper.DisplayState.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Exercises both client byte orders at the pilot allocation boundaries. */
class DisplayStateTest {
    private enum Order {
        LSB(ByteOrder.LITTLE_ENDIAN), MSB(ByteOrder.BIG_ENDIAN);
        final ByteOrder wire;
        Order(ByteOrder wire) { this.wire = wire; }
    }

    /** At capacity a second slot receives BadAlloc; disconnect restores capacity. */
    @ParameterizedTest @EnumSource(Order.class)
    void resourceBudget(Order order) throws IOException {
        var state = new DisplayState();
        for (int id = 0; id < RESOURCE_LIMIT; ++id)
            assertEquals(0, state.reply(1, gc(order, (1 << 21) + id), id).length);
        assertEquals(11, state.reply(2, gc(order, 2 << 21), 17)[1]);
        assertEquals(14, state.reply(2, gc(order, 1 << 21), 18)[1]);
        state.release(1);
        assertEquals(0, state.reply(2, gc(order, 2 << 21), 19).length);
    }

    /** Verifies the inclusive byte cap and unsigned width/height multiplication. */
    @ParameterizedTest @EnumSource(Order.class)
    void pixelBudget(Order order) throws IOException {
        var state = new DisplayState();
        assertEquals(0, state.reply(1, pixmap(order, 1024, 1024, 0), 1).length);
        assertEquals(11, state.reply(1, pixmap(order, 1, 1, 1), 2)[1]);
        state.release(1);
        assertEquals(11, state.reply(1, pixmap(order, 65535, 65535, 0), 3)[1]);
        assertEquals(0, state.reply(1, pixmap(order, 1024, 1024, 0), 4).length);
    }

    /** Root property length and padded payload must agree before the value is stored. */
    @ParameterizedTest @EnumSource(Order.class)
    void propertyBudget(Order order) throws IOException {
        var state = new DisplayState();
        var q = request(order, 18, 24 + PROPERTY_BYTES);
        q.putInt(4, ROOT).putInt(8, 39).putInt(12, 31).put(16, (byte) 8).putInt(20, PROPERTY_BYTES);
        assertEquals(0, state.reply(1, q, 1).length);
        q.putInt(20, PROPERTY_BYTES + 1);
        assertEquals(11, state.reply(1, q, 2)[1]);
        q.putInt(20, PROPERTY_BYTES - 4);
        assertEquals(16, state.reply(1, q, 3)[1]);
        var read = request(order, 20, 24).putInt(4, ROOT).putInt(8, 39).putInt(20, -1);
        assertEquals(32 + PROPERTY_BYTES, state.reply(2, read, 4).length);
    }

    private ByteBuffer gc(Order order, int id) {
        return request(order, 55, 16).putInt(4, id).putInt(8, ROOT);
    }

    private ByteBuffer pixmap(Order order, int width, int height, int id) {
        return request(order, 53, 16).put(1, (byte) 24).putInt(4, (1 << 21) + id)
                .putInt(8, ROOT).putShort(12, (short) width).putShort(14, (short) height);
    }

    private ByteBuffer request(Order order, int opcode, int size) {
        return ByteBuffer.allocate(size).order(order.wire).put(0, (byte) opcode).putShort(2, (short) (size / 4));
    }
}
