package de.neitzel.weirdx.helper;

import java.nio.ByteBuffer;

/** Synthetic core event layouts from X11 protocol Appendix B. */
final class CoreEvents {
    /** Copies the event body and converts multibyte fields to the recipient's byte order. */
    static void translate(ByteBuffer source, ByteBuffer event) {
        int type = Byte.toUnsignedInt(source.get(0));
        if (type == 11) {
            // KeymapNotify uses the entire body as a bit map and has no sequence field.
            event.put(1, source, 1, 31);
            return;
        }
        event.put(4, source, 4, 28);
        switch (type) {
            case 2, 3, 4, 5, 6, 7, 8 -> fields(source, event, 20, 30, 4);
            case 9, 10, 15 -> fields(source, event, 8, 8, 4);
            case 12 -> fields(source, event, 8, 18, 4);
            case 13 -> fields(source, event, 8, 20, 4);
            case 14 -> fields(source, event, 8, 10, 4);
            case 16 -> fields(source, event, 12, 22, 4);
            case 17, 18, 19, 20, 32 -> fields(source, event, 12, 12, 4);
            case 21 -> fields(source, event, 16, 20, 4);
            case 22 -> fields(source, event, 16, 26, 4);
            case 23 -> fields(source, event, 16, 28, 4);
            case 24 -> fields(source, event, 12, 16, 4);
            case 25 -> fields(source, event, 8, 12, 4);
            case 26, 27, 28, 29 -> fields(source, event, 16, 16, 4);
            case 30 -> fields(source, event, 28, 28, 4);
            case 31 -> fields(source, event, 24, 24, 4);
            case 33 -> {
                fields(source, event, 12, 12, 4);
                int format = Byte.toUnsignedInt(source.get(1));
                if (format > 8) fields(source, event, format == 32 ? 32 : 12, 32, 12);
            }
            case 34 -> {
                /* MappingNotify carries only byte-sized values. */
            }
            default -> throw new IllegalArgumentException("Invalid core event");
        }
    }

    /** Translates the contiguous CARD32 and CARD16 spans of one event. */
    private static void fields(
            ByteBuffer source, ByteBuffer event, int end32, int end16, int start) {
        for (int offset = start; offset < end32; offset += 4)
            event.putInt(offset, source.getInt(offset));
        for (int offset = end32; offset < end16; offset += 2)
            event.putShort(offset, source.getShort(offset));
    }

    /** Static protocol operations only. */
    private CoreEvents() {}
}
