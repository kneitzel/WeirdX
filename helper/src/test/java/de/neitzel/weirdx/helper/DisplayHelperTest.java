package de.neitzel.weirdx.helper;

import static org.junit.jupiter.api.Assertions.*;
import static de.neitzel.weirdx.core.DisplayProtocol.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Checks the real dispatcher through its versioned byte stream, without a desktop. */
class DisplayHelperTest {
    /** Failed slot admission leaves all previously opened channels usable. */
    @Test void admissionAndClose() throws IOException {
        var input = new ByteArrayOutputStream();
        var frames = new DataOutputStream(input);
        frames.writeInt(VERSION);
        frames.write(new byte[16]);
        byte[] setup = ByteBuffer.allocate(48).put((byte) 'B').put((byte) 0).putShort((short) 11)
                .putShort((short) 0).putShort((short) 18).putShort((short) 16).putShort((short) 0)
                .put("MIT-MAGIC-COOKIE-1".getBytes(StandardCharsets.US_ASCII)).array();
        for (int slot = 1; slot <= CLIENTS; slot++) frame(frames, OPEN, slot, setup);
        frame(frames, CLOSE, CLIENTS, new byte[0]);
        setup[32] = 1;
        frame(frames, OPEN, CLIENTS, setup);
        frame(frames, REQUEST, CLIENTS, new byte[]{43,0,0,1});
        frame(frames, REQUEST, 1, new byte[]{43,0,0,1});
        var replies = dispatch(input.toByteArray());
        assertEquals(VERSION, replies.readInt());
        for (int slot = 1; slot <= CLIENTS; slot++) {
            byte[] ready = replies.readNBytes(replies.readInt());
            assertEquals(slot << 21, ByteBuffer.wrap(ready).getInt(12));
        }
        assertEquals(0, replies.readInt());
        assertEquals(REJECTED, replies.readInt());
        assertEquals(REJECTED, replies.readInt());
        assertEquals(32, replies.readInt());
        assertEquals(1, replies.readUnsignedByte());
    }

    /** Length and bootstrap failures end the private pipe before allocation or readiness. */
    @Test void invalidFraming() throws IOException {
        assertThrows(EOFException.class, () -> dispatch(ByteBuffer.allocate(19).putInt(VERSION).array()));
        byte[] header = ByteBuffer.allocate(26).putInt(VERSION).position(20)
                .put((byte) REQUEST).put((byte) 1).putInt(FRAME_BYTES + 1).array();
        assertThrows(IOException.class, () -> dispatch(header));
        ByteBuffer.wrap(header).putInt(22, 4);
        assertThrows(EOFException.class, () -> dispatch(header));
    }

    private static void frame(DataOutputStream out, int type, int slot, byte[] payload) throws IOException {
        out.writeByte(type);
        out.writeByte(slot);
        out.writeInt(payload.length);
        out.write(payload);
    }

    private static DataInputStream dispatch(byte[] input) throws IOException {
        var output = new ByteArrayOutputStream();
        DisplayHelper.serve(new DataInputStream(new ByteArrayInputStream(input)), new DataOutputStream(output));
        return new DataInputStream(new ByteArrayInputStream(output.toByteArray()));
    }
}
