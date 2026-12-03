package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.helper.DisplayState.*;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Server-side core drawing into fixed RGB pixel surfaces. No host windows or input APIs. */
final class Raster {
    /** Logical JVM font used for the fixed-width pilot font. */
    static final Font FIXED = new Font(Font.MONOSPACED, Font.PLAIN, 12);

    /** Allocates opaque RGB storage for an admitted drawable. */
    static BufferedImage image(int width, int height) {
        return new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    }

    /** Drawing state copied from the X11 GC value list. */
    static final class GC {
        /** Core colors, raster function, stroke width and clip origin. */
        int foreground, background = 0xffffff, function = 3, lineWidth, clipX, clipY;

        /** Drawable clip expressed relative to the GC clip origin. */
        Shape clip;

        /** Applies the selected GC fields after checking the value list length. */
        void change(ByteBuffer q, int mask, int offset) throws ProtocolError {
            size(q, offset + 4 * Integer.bitCount(mask));
            check((mask & ~0x7fffff) == 0, 2, mask);
            for (int bit = 0; bit < 23; ++bit) {
                if ((mask & (1 << bit)) == 0) continue;
                int value = q.getInt(offset);
                offset += 4;
                switch (bit) {
                    case 0 -> function = value;
                    case 2 -> foreground = value;
                    case 3 -> background = value;
                    case 4 -> lineWidth = Math.min(256, value & 0xffff);
                    case 17 -> clipX = (short) value;
                    case 18 -> clipY = (short) value;
                    case 19 -> {
                        if (value == 0) clip = null;
                    }
                    default -> {
                        /* Other GC fields are outside the pilot drawing subset. */
                    }
                }
            }
        }

        /** Creates a configured drawing context which the caller must dispose. */
        Graphics2D graphics(BufferedImage target) {
            var g = target.createGraphics();
            g.setColor(new Color(foreground));
            if (function == 6) g.setXORMode(Color.BLACK);
            g.setStroke(new BasicStroke(Math.max(1, lineWidth)));
            g.setFont(FIXED);
            if (clip != null) {
                g.translate(clipX, clipY);
                g.setClip(clip);
                g.translate(-clipX, -clipY);
            }
            return g;
        }
    }

    /**
     * Rasterizes lines, rectangles, arcs, polygons and fixed-width text in drawable coordinates.
     */
    static void draw(ByteBuffer q, int op, BufferedImage target, GC gc) throws ProtocolError {
        var g = gc.graphics(target);
        try {
            int start = op == 69 ? 16 : 12;
            int stride =
                    switch (op) {
                        case 64, 65, 69 -> 4;
                        case 68, 71 -> 12;
                        default -> 8;
                    };
            if (op >= 74) {
                text(q, op, gc, g);
                return;
            }
            check(q.capacity() >= start && (q.capacity() - start) % stride == 0, 16, 0);
            int count = (q.capacity() - start) / stride;
            check(count <= 2048, 11, 0);
            long remainingPixels = 16L * 1024 * 1024;
            int[] xs = new int[count], ys = new int[count];
            for (int i = 0, p = start; i < count; i++, p += stride) {
                int x = q.getShort(p), y = q.getShort(p + 2);
                if (stride == 4 && i > 0 && q.get(op == 69 ? 13 : 1) == 1) {
                    x += xs[i - 1];
                    y += ys[i - 1];
                }
                xs[i] = x;
                ys[i] = y;
                if (stride == 4) {
                    if (op == 64) g.fillRect(x, y, 1, 1);
                    continue;
                }
                int w = Short.toUnsignedInt(q.getShort(p + 4)),
                        h = Short.toUnsignedInt(q.getShort(p + 6));
                if (op != 66) {
                    check(w <= 8192 && h <= 8192, 11, 0);
                    remainingPixels -=
                            (long) Math.min(w + 1, target.getWidth())
                                    * Math.min(h + 1, target.getHeight());
                    check(remainingPixels >= 0, 11, 0);
                }
                switch (op) {
                    case 66 -> g.drawLine(x, y, (short) w, (short) h);
                    case 67 -> g.drawRect(x, y, w, h);
                    case 70 -> g.fillRect(x, y, w, h);
                    case 68 ->
                            g.drawArc(x, y, w, h, q.getShort(p + 8) / 64, q.getShort(p + 10) / 64);
                    case 71 ->
                            g.fillArc(x, y, w, h, q.getShort(p + 8) / 64, q.getShort(p + 10) / 64);
                    default -> throw new ProtocolError(1, 0);
                }
            }
            if (op == 65) g.drawPolyline(xs, ys, count);
            if (op == 69) g.fillPolygon(xs, ys, count);
        } finally {
            g.dispose();
        }
    }

    /** Renders bounded PolyText or ImageText using fixed cell advances and baseline coordinates. */
    private static void text(ByteBuffer q, int op, GC gc, Graphics2D g) throws ProtocolError {
        check(q.capacity() >= 16, 16, 0);
        int x = q.getShort(12), y = q.getShort(14), p = 16;
        boolean image = op >= 76;
        int unit = (op == 75 || op == 77) ? 2 : 1;
        while (p < q.capacity()) {
            int n;
            if (image) n = Byte.toUnsignedInt(q.get(1));
            else {
                if (q.capacity() - p < 2) break;
                n = Byte.toUnsignedInt(q.get(p++));
                if (n == 255) {
                    check(p + 4 <= q.capacity(), 16, 0);
                    p += 4;
                    continue;
                }
                x += q.get(p++);
            }
            check(p + n * unit <= q.capacity(), 16, 0);
            if (image) {
                g.setColor(new Color(gc.background));
                g.fillRect(x, y - 11, n * 7, 14);
                g.setColor(new Color(gc.foreground));
            }
            String text =
                    new String(
                            q.array(),
                            p,
                            n * unit,
                            unit == 1 ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_16BE);
            g.drawString(text, x, y);
            x += 7 * n;
            p += n * unit;
            if (image) break;
        }
    }
}
