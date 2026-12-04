package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.helper.DisplayState.check;
import static de.neitzel.weirdx.helper.VirtualDesktop.u16;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;

/** A copied bitmap cursor that can stay attached to a window after its XID is released. */
final class VirtualCursor {
    /** Software cursor limit in either dimension. */
    static final int MAX_SIZE = 64;

    /** Fallback for an allocated glyph cursor pending real cursor-font rendering. */
    static final VirtualCursor GLYPH_FALLBACK = new VirtualCursor(0, 0, 0, 0, new byte[0]);

    /** Immutable raster and hotspot published to the JavaFX thread. */
    record Image(int width, int height, int hotX, int hotY, int[] pixels) {}

    /** Original bitmap dimensions and hotspot. */
    private final int width, height, x, y;

    /** One entry per pixel: transparent, foreground, or background. */
    private final byte[] roles;

    /** Current recolored raster. */
    private Image image;

    /** Retains decoded bitmap roles independently of the pixmap resources. */
    private VirtualCursor(int width, int height, int x, int y, byte[] roles) {
        this.width = width;
        this.height = height;
        this.x = x;
        this.y = y;
        this.roles = roles;
    }

    /** Copies the supplied source and optional mask in the client's CreateCursor request. */
    static VirtualCursor bitmap(BufferedImage source, BufferedImage mask, ByteBuffer q)
            throws DisplayState.ProtocolError {
        int width = source.getWidth(), height = source.getHeight();
        int hotX = u16(q, 28), hotY = u16(q, 30);
        check(mask == null || (mask.getWidth() == width && mask.getHeight() == height), 8, 0);
        check(width <= MAX_SIZE && height <= MAX_SIZE, 11, 0);
        var roles = new byte[width * height];
        for (int row = 0; row < height; row++) {
            for (int column = 0; column < width; column++) {
                if (mask != null && (mask.getRGB(column, row) & 1) == 0) continue;
                roles[row * width + column] =
                        (byte) ((source.getRGB(column, row) & 1) == 0 ? 2 : 1);
            }
        }
        // GTK uses X.Org's one-past-the-end hotspot convention for its invisible 1x1 cursor.
        boolean blank = width == 1 && height == 1 && roles[0] == 0 && hotX <= 1 && hotY <= 1;
        check(blank || (hotX < width && hotY < height), 8, 0);
        var cursor =
                new VirtualCursor(
                        width,
                        height,
                        Math.min(hotX, width - 1),
                        Math.min(hotY, height - 1),
                        roles);
        cursor.recolor(q, 16);
        return cursor;
    }

    /** Sets the visible colors without reallocating the source or transparency mask. */
    void recolor(ByteBuffer request, int start) {
        if (roles.length == 0) return;
        int[] colors = {0, rgb(request, start), rgb(request, start + 6)};
        var pixels = new int[roles.length];
        for (int i = 0; i < roles.length; i++) pixels[i] = colors[roles[i]];
        image = new Image(width, height, x, y, pixels);
    }

    /** Returns the current image, or null for the platform default glyph fallback. */
    Image image() {
        return image;
    }

    /** Converts three core CARD16 components to an opaque JavaFX pixel. */
    private static int rgb(ByteBuffer request, int start) {
        return 0xff000000
                | (u16(request, start) >>> 8) << 16
                | (u16(request, start + 2) >>> 8) << 8
                | u16(request, start + 4) >>> 8;
    }
}
