package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.core.DisplayProtocol.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.*;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Same byte-level clients and assertions for the private helper and an optional isolated Xvfb. */
@Timeout(value = 12, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CoreWireTest {
    /** Selects a transport and client byte order independently. */
    record Target(ByteOrder order, String referenceSocket) {
        /** Identifies the server and client byte order in parameterized results. */
        @Override
        public String toString() {
            return order + (referenceSocket == null ? " WeirdX" : " Xvfb");
        }
    }

    /** Supplies both client byte orders for each available backend. */
    static Stream<Target> targets() {
        return Stream.of(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)
                .flatMap(
                        order -> {
                            String reference = System.getProperty("x11.reference.socket");
                            var helper = new Target(order, null);
                            return reference == null
                                    ? Stream.of(helper)
                                    : Stream.of(helper, new Target(order, reference));
                        });
    }

    /** An ordinary failed request consumes one sequence and leaves both clients usable. */
    @ParameterizedTest
    @MethodSource("targets")
    void setupAndRequestSequences(Target target) throws Exception {
        try (var display = new Display(target);
                var a = display.connect(1);
                var b = display.connect(2)) {
            assertEquals(24, a.depth);
            assertEquals(a.root, b.root);
            assertNotEquals(a.resourceBase, b.resourceBase);
            a.send(a.request(15, 12).putInt(4, a.root));
            a.send(a.request(14, 8).putInt(4, 0));
            b.send(b.request(43, 4));
            b.receiveThroughReply(1);
            assertEquals(1, b.messages.size());
            var barrier = a.roundTrip(a.request(43, 4));
            assertEquals(3, Short.toUnsignedInt(barrier.getShort(2)));
            assertEquals(3, a.messages.size());
            a.error(0, 16, 1, 15);
            a.error(1, 9, 2, 14);
        }
    }

    /**
     * Property edits preserve cross-client byte order and deliver generation-time notifications.
     */
    @ParameterizedTest
    @MethodSource("targets")
    void propertyTransactions(Target target) throws Exception {
        try (var display = new Display(target);
                var a = display.connect(1);
                var b =
                        display.connect(
                                2,
                                target.order() == ByteOrder.BIG_ENDIAN
                                        ? ByteOrder.LITTLE_ENDIAN
                                        : ByteOrder.BIG_ENDIAN)) {
            int window = a.resourceBase | 1;
            a.send(a.createWindow(window, a.root, 1 << 22));
            a.roundTrip(a.request(43, 4));
            b.send(b.property(window, 39, 0, 0x11223344));
            b.send(b.property(window, 39, 2, 0x55667788));
            b.send(b.property(window, 39, 1, 0x99aabbcc));
            b.send(b.property(window, 37, 0, 0x01234567));
            var list = b.roundTrip(b.request(21, 8).putInt(4, window));
            assertEquals(2, u16(list, 8));
            assertEquals(
                    java.util.Set.of(37, 39), java.util.Set.of(list.getInt(32), list.getInt(36)));
            var first = a.roundTrip(a.getProperty(window, 39));
            assertEquals(32, first.get(1));
            assertEquals(6, first.getInt(8));
            assertEquals(3, first.getInt(16));
            assertEquals(0x99aabbcc, first.getInt(32));
            assertEquals(0x11223344, first.getInt(36));
            assertEquals(0x55667788, first.getInt(40));
            for (int i = 1; i <= 4; i++) a.propertyEvent(i, 2, window, i == 4 ? 37 : 39, 0);

            int failed = b.sequence + 1;
            b.send(
                    b.request(114, 16)
                            .putInt(4, window)
                            .putShort(8, (short) 2)
                            .putShort(10, (short) 1)
                            .putInt(12, 39));
            b.roundTrip(b.request(43, 4));
            b.error(b.messages.size() - 2, 16, failed, 114);
            b.send(
                    b.request(114, 20)
                            .putInt(4, window)
                            .putShort(8, (short) 2)
                            .putShort(10, (short) 1)
                            .putInt(12, 39)
                            .putInt(16, 39));
            b.roundTrip(b.request(43, 4));
            b.error(b.messages.size() - 2, 8, failed + 2, 114);
            b.send(
                    b.request(114, 20)
                            .putInt(4, window)
                            .putShort(8, (short) 2)
                            .putShort(10, (short) 1)
                            .putInt(12, 39)
                            .putInt(16, 37));
            b.roundTrip(b.request(43, 4));
            assertEquals(0x01234567, a.roundTrip(a.getProperty(window, 39)).getInt(32));
            a.propertyEvent(6, 3, window, 39, 0);
            a.propertyEvent(7, 3, window, 37, 0);
            a.send(a.request(19, 12).putInt(4, window).putInt(8, 39));
            assertEquals(0, a.roundTrip(a.getProperty(window, 39)).get(1));
            a.propertyEvent(9, 5, window, 39, 1);
        }
    }

    /** A selection round-trip stays inside its display and survives mixed wire byte order. */
    @ParameterizedTest
    @MethodSource("targets")
    void selectionRoutingAndDestroy(Target target) throws Exception {
        try (var display = new Display(target);
                var a = display.connect(1);
                var b =
                        display.connect(
                                2,
                                target.order() == ByteOrder.BIG_ENDIAN
                                        ? ByteOrder.LITTLE_ENDIAN
                                        : ByteOrder.BIG_ENDIAN)) {
            int owner = a.resourceBase | 1, requestor = b.resourceBase | 1;
            a.send(a.createWindow(owner, a.root, 0));
            b.send(b.createWindow(requestor, b.root, 0));
            a.send(a.request(22, 16).putInt(4, owner).putInt(8, 1));
            a.roundTrip(a.request(43, 4));
            assertEquals(owner, b.roundTrip(b.request(23, 8).putInt(4, 1)).getInt(8));
            var conversion =
                    b.request(24, 24)
                            .putInt(4, requestor)
                            .putInt(8, 1)
                            .putInt(12, 31)
                            .putInt(16, 39);
            int bCount = b.messages.size();
            b.send(conversion);
            b.roundTrip(b.request(43, 4));
            assertEquals(bCount + 1, b.messages.size());
            var request = a.nextEvent(30);
            assertEquals(owner, request.getInt(8));
            assertEquals(requestor, request.getInt(12));
            assertEquals(1, request.getInt(16));
            assertEquals(31, request.getInt(20));
            assertEquals(39, request.getInt(24));

            a.send(
                    a.request(25, 44)
                            .putInt(4, requestor)
                            .put(12, (byte) 31)
                            .putInt(20, requestor)
                            .putInt(24, 1)
                            .putInt(28, 31)
                            .putInt(32, 39));
            a.roundTrip(a.request(43, 4));
            var response = b.nextEvent(128 | 31);
            assertEquals(requestor, response.getInt(8));
            assertEquals(39, response.getInt(20));

            b.send(b.request(22, 16).putInt(4, requestor).putInt(8, 1));
            b.roundTrip(b.request(43, 4));
            var clear = a.nextEvent(29);
            assertEquals(owner, clear.getInt(8));
            assertEquals(1, clear.getInt(12));
            b.send(b.request(4, 8).putInt(4, requestor));
            assertEquals(0, b.roundTrip(b.request(23, 8).putInt(4, 1)).getInt(8));
            a.send(a.request(24, 24).putInt(4, owner).putInt(8, 1).putInt(12, 31).putInt(16, 39));
            assertEquals(0, a.nextEvent(31).getInt(20));
        }
    }

    /** Checks parent/child notifications, reparenting, stacking and focus reversion. */
    @ParameterizedTest
    @MethodSource("targets")
    void windowTreeAndFocus(Target target) throws Exception {
        try (var display = new Display(target);
                var a = display.connect(1)) {
            int parent = a.resourceBase | 1,
                    child = a.resourceBase | 2,
                    sibling = a.resourceBase | 3;
            a.send(a.createWindow(parent, a.root, (1 << 19) | (1 << 17)));
            a.send(a.createWindow(child, parent, (1 << 17) | (1 << 21)));
            var created = a.nextEvent(16);
            assertEquals(parent, created.getInt(4));
            assertEquals(child, created.getInt(8));
            assertEquals(24, u16(created, 16));
            a.send(a.request(42, 12).put(1, (byte) 2).putInt(4, child));
            a.roundTrip(a.request(43, 4));
            a.error(a.messages.size() - 2, 8, 4, 42);
            a.send(a.request(8, 8).putInt(4, parent));
            a.send(a.request(8, 8).putInt(4, child));
            var mapped = a.nextEvent(19);
            assertEquals(parent, mapped.getInt(8));
            var firstChildMap = a.nextEvent(19);
            assertEquals(child, firstChildMap.getInt(8));
            a.send(a.request(42, 12).put(1, (byte) 2).putInt(4, child));
            assertEquals(child, a.roundTrip(a.request(43, 4)).getInt(8));
            assertEquals(child, a.nextEvent(9).getInt(4));
            a.send(a.request(10, 8).putInt(4, child));
            assertEquals(parent, a.roundTrip(a.request(43, 4)).getInt(8));
            var focusOut = a.nextEvent(10);
            assertEquals(child, focusOut.getInt(4));
            assertEquals(0, focusOut.get(1));
            a.send(a.createWindow(sibling, a.root, 0));
            a.send(a.request(7, 16).putInt(4, child).putInt(8, sibling).putShort(12, (short) 7));
            var reparented = a.nextEvent(21);
            assertEquals(sibling, reparented.getInt(12));
            assertEquals(7, u16(reparented, 16));
            assertEquals(sibling, a.roundTrip(a.request(15, 8).putInt(4, child)).getInt(12));
            a.send(a.request(5, 8).putInt(4, sibling));
            assertEquals(child, a.nextEvent(17).getInt(8));
            a.send(a.request(14, 8).putInt(4, child));
            a.roundTrip(a.request(43, 4));
            a.error(a.messages.size() - 2, 9, a.sequence - 1, 14);
        }
    }

    /** Checks drawable depths, plane-mask logic, GC copying and X11 image byte order. */
    @ParameterizedTest
    @MethodSource("targets")
    void pixmapPlanesAndRasterFunctions(Target target) throws Exception {
        try (var display = new Display(target);
                var a = display.connect(1)) {
            int bitmap = a.resourceBase | 1, image = a.resourceBase | 2;
            int bits = a.resourceBase | 3,
                    source = a.resourceBase | 4,
                    destination = a.resourceBase | 5;
            for (int id : new int[] {bitmap, image}) {
                int depth = id == bitmap ? 1 : 24;
                a.send(
                        a.request(53, 16)
                                .put(1, (byte) depth)
                                .putInt(4, id)
                                .putInt(8, a.root)
                                .putShort(12, (short) 4)
                                .putShort(14, (short) 1));
                assertEquals(depth, a.roundTrip(a.request(14, 8).putInt(4, id)).get(1));
            }
            a.send(
                    a.request(55, 24)
                            .putInt(4, bits)
                            .putInt(8, bitmap)
                            .putInt(12, 12)
                            .putInt(16, 1));
            a.send(
                    a.request(72, 28)
                            .putInt(4, bitmap)
                            .putInt(8, bits)
                            .putShort(12, (short) 4)
                            .putShort(14, (short) 1)
                            .put(21, (byte) 1)
                            .put(24, (byte) 0b0101));
            assertEquals(5, a.roundTrip(a.getImage(bitmap, 2, 1)).get(32));
            a.send(
                    a.request(55, 32)
                            .putInt(4, source)
                            .putInt(8, image)
                            .putInt(12, 15)
                            .putInt(16, 6)
                            .putInt(20, 0xff00)
                            .putInt(24, 0xff00ff)
                            .putInt(28, 0x010203));
            a.send(a.request(55, 16).putInt(4, destination).putInt(8, image));
            var seed =
                    a.request(72, 40)
                            .put(1, (byte) 2)
                            .putInt(4, image)
                            .putInt(8, destination)
                            .putShort(12, (short) 4)
                            .putShort(14, (short) 1)
                            .put(21, (byte) 24);
            for (int i = 0; i < 4; i++)
                seed.put(24 + 4 * i, (byte) 0x33)
                        .put(25 + 4 * i, (byte) 0x22)
                        .put(26 + 4 * i, (byte) 0x11);
            a.send(seed);
            a.send(a.request(57, 16).putInt(4, source).putInt(8, destination).putInt(12, 15));
            a.send(
                    a.request(63, 32)
                            .putInt(4, bitmap)
                            .putInt(8, image)
                            .putInt(12, destination)
                            .putShort(24, (short) 4)
                            .putShort(26, (short) 1)
                            .putInt(28, 1));
            var exposure = a.nextEvent(14);
            assertEquals(image, exposure.getInt(4));
            assertEquals(63, exposure.get(10));
            var pixels = a.roundTrip(a.getImage(image, 2, -1)).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(0x112233, pixels.getInt(32) & 0xffffff);
            assertEquals(0x112033, pixels.getInt(36) & 0xffffff);
            assertEquals(0x112233, pixels.getInt(40) & 0xffffff);
            assertEquals(0x112033, pixels.getInt(44) & 0xffffff);
            var planes = a.roundTrip(a.getImage(image, 1, 0x0300));
            assertEquals(40, planes.capacity());
            assertEquals(0x05, planes.get(32));
            assertEquals(0, planes.get(36));
        }
    }

    /** Queries advertised device state and changes a virtual key without a native keyboard. */
    @ParameterizedTest
    @MethodSource("targets")
    void deviceMappingAndDiscovery(Target target) throws Exception {
        try (var display = new Display(target);
                var a = display.connect(1);
                var b = display.connect(2)) {
            var keymap = a.roundTrip(a.request(44, 4));
            assertEquals(40, keymap.capacity());
            for (int i = 8; i < 40; i++) assertEquals(0, keymap.get(i));
            var buttons = a.roundTrip(a.request(117, 4));
            assertTrue(Byte.toUnsignedInt(buttons.get(1)) >= 3);
            assertEquals(1, buttons.get(32));
            assertEquals(2, buttons.get(33));
            assertEquals(3, buttons.get(34));
            var mods = a.roundTrip(a.request(119, 4));
            assertEquals(32 + 8 * Byte.toUnsignedInt(mods.get(1)), mods.capacity());

            int symbol = target.order() == ByteOrder.LITTLE_ENDIAN ? 'A' : 'B';
            a.send(
                    a.request(100, 12)
                            .put(1, (byte) 1)
                            .put(4, (byte) 200)
                            .put(5, (byte) 1)
                            .putInt(8, symbol));
            a.roundTrip(a.request(43, 4));
            var event = b.nextEvent(34);
            assertEquals(1, event.get(4));
            assertEquals(200, Byte.toUnsignedInt(event.get(5)));
            assertEquals(1, event.get(6));
            var keys = b.roundTrip(b.request(101, 8).put(4, (byte) 200).put(5, (byte) 1));
            // XKB may canonicalize 'A' to the unshifted 'a' and add a shifted symbol.
            assertTrue(
                    keys.getInt(32) == symbol || keys.getInt(32) == Character.toLowerCase(symbol));

            var list = a.roundTrip(a.request(99, 4));
            int extensions = Byte.toUnsignedInt(list.get(1)), offset = 32;
            for (int i = 0; i < extensions; i++) offset += 1 + Byte.toUnsignedInt(list.get(offset));
            assertEquals(list.capacity(), (offset + 3) & ~3);
            byte[] name = "WEIRDX-CORE-TEST-ABSENT".getBytes(StandardCharsets.US_ASCII);
            var extension =
                    a.request(98, 8 + ((name.length + 3) & ~3))
                            .putShort(4, (short) name.length)
                            .put(8, name);
            assertEquals(0, a.roundTrip(extension).get(8));
        }
    }

    /** Wire serials wrap at sixteen bits and XIDs become invalid when their client disconnects. */
    @ParameterizedTest
    @MethodSource("targets")
    void sequenceWrapAndResourceRetirement(Target target) throws Exception {
        try (var display = new Display(target);
                var observer = display.connect(2)) {
            int pixmap;
            try (var owner = display.connect(1)) {
                pixmap = owner.resourceBase | 1;
                owner.send(
                        owner.request(53, 16)
                                .put(1, (byte) 24)
                                .putInt(4, pixmap)
                                .putInt(8, owner.root)
                                .putShort(12, (short) 4)
                                .putShort(14, (short) 4));
                owner.roundTrip(owner.request(43, 4));
                assertEquals(
                        4, u16(observer.roundTrip(observer.request(14, 8).putInt(4, pixmap)), 16));
                observer.send(
                        observer.request(53, 16)
                                .put(1, (byte) 24)
                                .putInt(4, pixmap)
                                .putInt(8, observer.root)
                                .putShort(12, (short) 4)
                                .putShort(14, (short) 4));
                observer.roundTrip(observer.request(43, 4));
                observer.error(observer.messages.size() - 2, 14, 2, 53);
                var noOp = owner.request(127, 4);
                for (int i = owner.sequence; i < 65535; i++) owner.send(noOp);
                assertEquals(0, u16(owner.roundTrip(owner.request(43, 4)), 2));
                assertEquals(1, u16(owner.roundTrip(owner.request(43, 4)), 2));
            }
            for (int attempt = 0; attempt < 30; attempt++) {
                int offset = observer.messages.size();
                observer.send(observer.request(14, 8).putInt(4, pixmap));
                observer.roundTrip(observer.request(43, 4));
                if (observer.messages.get(offset).get(0) == 0) {
                    observer.error(offset, 9, observer.sequence - 1, 14);
                    return;
                }
                Thread.sleep(10);
            }
            fail("Disconnected owner's pixmap is still present");
        }
    }

    /** Movement, stacking and save-set cleanup preserve the surviving client's window. */
    @ParameterizedTest
    @MethodSource("targets")
    void stackingAndSaveSet(Target target) throws Exception {
        try (var display = new Display(target);
                var b = display.connect(2)) {
            int saved = b.resourceBase | 1;
            try (var a = display.connect(1)) {
                int parent = a.resourceBase | 1,
                        bottom = a.resourceBase | 2,
                        top = a.resourceBase | 3;
                a.send(a.createWindow(parent, a.root, 1 << 19));
                a.send(a.createWindow(bottom, parent, 0));
                a.send(a.createWindow(top, parent, 0));
                a.send(a.request(8, 8).putInt(4, parent));
                a.send(a.request(9, 8).putInt(4, parent));
                a.send(a.request(12, 16).putInt(4, bottom).putShort(8, (short) 64).putInt(12, 0));
                var tree = a.roundTrip(a.request(15, 8).putInt(4, parent));
                assertEquals(top, tree.getInt(32));
                assertEquals(bottom, tree.getInt(36));
                a.send(a.request(13, 8).putInt(4, parent));
                var circulated = a.nextEvent(26);
                assertEquals(top, circulated.getInt(8));
                assertEquals(0, circulated.get(16));
                assertEquals(bottom, a.roundTrip(a.request(15, 8).putInt(4, parent)).getInt(32));
                b.send(
                        b.createWindow(saved, parent, 1 << 17)
                                .putShort(12, (short) 5)
                                .putShort(14, (short) 7));
                b.roundTrip(b.request(43, 4));
                a.send(a.request(6, 8).putInt(4, saved));
                a.roundTrip(a.request(43, 4));
            }
            var restored = b.nextEvent(21);
            assertEquals(saved, restored.getInt(8));
            assertEquals(b.root, restored.getInt(12));
            assertEquals(5, u16(restored, 16));
            assertEquals(7, u16(restored, 18));
            assertEquals(saved, b.nextEvent(19).getInt(8));
            assertEquals(b.root, b.roundTrip(b.request(15, 8).putInt(4, saved)).getInt(12));
        }
    }

    /** Checks discovery of a fixed font and a named color in a TrueColor colormap. */
    @ParameterizedTest
    @MethodSource("targets")
    void fontsAndTrueColor(Target target) throws Exception {
        try (var display = new Display(target);
                var a = display.connect(1)) {
            int font = a.resourceBase | 1,
                    colormap = a.resourceBase | 2,
                    window = a.resourceBase | 3;
            a.send(a.request(78, 16).putInt(4, colormap).putInt(8, a.root).putInt(12, a.visual));
            a.send(a.createWindow(window, a.root, 1 << 23));
            a.send(a.request(2, 16).putInt(4, window).putInt(8, 1 << 13).putInt(12, colormap));
            var associated = a.nextEvent(32);
            assertEquals(window, associated.getInt(4));
            assertEquals(colormap, associated.getInt(8));
            assertEquals(1, associated.get(12));
            assertEquals(0, associated.get(13));
            assertEquals(0, a.roundTrip(a.request(3, 8).putInt(4, window)).get(25));
            a.send(a.request(81, 8).putInt(4, colormap));
            var installation = a.nextEvent(32);
            assertEquals(colormap, installation.getInt(8));
            assertEquals(0, installation.get(12));
            assertEquals(1, installation.get(13));
            assertEquals(1, a.roundTrip(a.request(3, 8).putInt(4, window)).get(25));
            var installed = a.roundTrip(a.request(83, 8).putInt(4, a.root));
            assertTrue(
                    java.util.stream.IntStream.range(0, u16(installed, 8))
                            .anyMatch(i -> installed.getInt(32 + 4 * i) == colormap));
            byte[] color = "red".getBytes(StandardCharsets.US_ASCII);
            var lookup =
                    a.roundTrip(
                            a.request(92, 16)
                                    .putInt(4, colormap)
                                    .putShort(8, (short) color.length)
                                    .put(12, color));
            assertEquals(65535, u16(lookup, 8));
            assertEquals(0, u16(lookup, 10));
            assertEquals(0, u16(lookup, 12));
            var allocated =
                    a.roundTrip(
                            a.request(85, 16)
                                    .putInt(4, colormap)
                                    .putShort(8, (short) color.length)
                                    .put(12, color));
            assertEquals(0xff0000, allocated.getInt(8));
            a.send(a.request(79, 8).putInt(4, colormap));
            a.send(a.request(91, 12).putInt(4, colormap).putInt(8, 0));
            a.roundTrip(a.request(43, 4));
            a.error(a.messages.size() - 2, 12, a.sequence - 1, 91);

            byte[] fixed =
                    "-*-*-*-R-*-*-*-120-*-*-*-*-ISO8859-1".getBytes(StandardCharsets.US_ASCII);
            int padded = (fixed.length + 3) & ~3;
            var fonts =
                    a.roundTrip(
                            a.request(49, 8 + padded)
                                    .putShort(4, (short) 1)
                                    .putShort(6, (short) fixed.length)
                                    .put(8, fixed));
            assertTrue(u16(fonts, 8) > 0);
            a.send(
                    a.request(45, 12 + padded)
                            .putInt(4, font)
                            .putShort(8, (short) fixed.length)
                            .put(12, fixed));
            var info = a.roundTrip(a.request(47, 8).putInt(4, font));
            assertTrue(u16(info, 52) > 0);
            var extents =
                    a.roundTrip(
                            a.request(48, 12).put(1, (byte) 1).putInt(4, font).put(9, (byte) 'A'));
            assertTrue(extents.getInt(16) > 0);
            a.send(a.request(46, 8).putInt(4, font));
            a.send(a.request(47, 8).putInt(4, font));
            a.roundTrip(a.request(43, 4));
            a.error(a.messages.size() - 2, 7, a.sequence - 1, 47);
        }
    }

    /** Sends every core event layout from a client with the opposite wire order. */
    @ParameterizedTest
    @MethodSource("targets")
    void syntheticEventLayouts(Target target) throws Exception {
        try (var display = new Display(target);
                var sender = display.connect(1);
                var receiver =
                        display.connect(
                                2,
                                target.order() == ByteOrder.BIG_ENDIAN
                                        ? ByteOrder.LITTLE_ENDIAN
                                        : ByteOrder.BIG_ENDIAN)) {
            int window = receiver.resourceBase | 1;
            receiver.send(receiver.createWindow(window, receiver.root, 0));
            receiver.roundTrip(receiver.request(43, 4));
            for (int type = 2; type <= 34; type++) {
                if (type == 33) {
                    for (int format : new int[] {8, 16, 32}) {
                        assertSyntheticLayout(sender, receiver, window, type, format);
                    }
                } else {
                    assertSyntheticLayout(sender, receiver, window, type, 0);
                }
            }
        }
    }

    /** Exercises exclusive redirect ownership, batch mapping and resize requests. */
    @ParameterizedTest
    @MethodSource("targets")
    void windowRedirects(Target target) throws Exception {
        try (var display = new Display(target);
                var manager = display.connect(1);
                var app = display.connect(2)) {
            int parent = manager.resourceBase | 1, child = app.resourceBase | 1;
            manager.send(manager.createWindow(parent, manager.root, 1 << 20));
            manager.send(manager.request(8, 8).putInt(4, parent));
            manager.roundTrip(manager.request(43, 4));
            app.send(app.createWindow(child, parent, 1 << 17));
            app.send(app.request(2, 16).putInt(4, parent).putInt(8, 1 << 11).putInt(12, 1 << 20));
            app.roundTrip(app.request(43, 4));
            app.error(app.messages.size() - 2, 10, app.sequence - 1, 2);

            app.send(app.request(8, 8).putInt(4, child));
            var before = app.roundTrip(app.request(3, 8).putInt(4, child));
            assertEquals(0, before.get(26));
            var requested = manager.nextEvent(20);
            assertEquals(parent, requested.getInt(4));
            assertEquals(child, requested.getInt(8));
            manager.send(manager.request(9, 8).putInt(4, parent));
            manager.roundTrip(manager.request(43, 4));
            assertEquals(child, app.nextEvent(19).getInt(8));
            var mapped = app.roundTrip(app.request(3, 8).putInt(4, child));
            assertEquals(2, mapped.get(26));
            assertEquals(1 << 17, mapped.getInt(36));

            manager.send(
                    manager.request(2, 16).putInt(4, child).putInt(8, 1 << 11).putInt(12, 1 << 18));
            manager.roundTrip(manager.request(43, 4));
            app.send(app.request(12, 16).putInt(4, child).putShort(8, (short) 4).putInt(12, 18));
            app.roundTrip(app.request(43, 4));
            assertEquals(18, u16(manager.nextEvent(23), 20));
            app.send(
                    app.request(2, 20)
                            .putInt(4, child)
                            .putInt(8, (1 << 4) | (1 << 9))
                            .putInt(12, 1)
                            .putInt(16, 1));
            var attributes = app.roundTrip(app.request(3, 8).putInt(4, child));
            assertEquals(1, attributes.get(14));
            assertEquals(1, attributes.get(27));
            app.send(app.request(12, 16).putInt(4, child).putShort(8, (short) 4).putInt(12, 18));
            assertEquals(24, u16(app.roundTrip(app.request(14, 8).putInt(4, child)), 16));
            var resize = manager.nextEvent(25);
            assertEquals(child, resize.getInt(4));
            assertEquals(18, u16(resize, 8));
            manager.send(manager.request(11, 8).putInt(4, parent));
            manager.roundTrip(manager.request(43, 4));
            assertEquals(child, app.nextEvent(18).getInt(8));
        }
    }

    /** Compares every bitwise GC function, rectangular clipping and overlapping CopyArea. */
    @ParameterizedTest
    @MethodSource("targets")
    void rasterFunctionsAndClipping(Target target) throws Exception {
        try (var display = new Display(target);
                var a = display.connect(1)) {
            int pixmap = a.resourceBase | 1, gc = a.resourceBase | 2;
            a.send(
                    a.request(53, 16)
                            .put(1, (byte) 24)
                            .putInt(4, pixmap)
                            .putInt(8, a.root)
                            .putShort(12, (short) 4)
                            .putShort(14, (short) 1));
            a.send(a.request(55, 16).putInt(4, gc).putInt(8, pixmap));
            int[] truth = {0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15};
            for (int function = 0; function < truth.length; function++) {
                a.send(
                        a.request(56, 20)
                                .putInt(4, gc)
                                .putInt(8, 5)
                                .putInt(12, 3)
                                .putInt(16, 0x11223a));
                a.send(
                        a.request(70, 20)
                                .putInt(4, pixmap)
                                .putInt(8, gc)
                                .putShort(16, (short) 4)
                                .putShort(18, (short) 1));
                a.send(
                        a.request(56, 24)
                                .putInt(4, gc)
                                .putInt(8, 7)
                                .putInt(12, function)
                                .putInt(16, 15)
                                .putInt(20, 12));
                a.send(
                        a.request(70, 20)
                                .putInt(4, pixmap)
                                .putInt(8, gc)
                                .putShort(16, (short) 4)
                                .putShort(18, (short) 1));
                var image = a.roundTrip(a.getImage(pixmap, 2, -1)).order(ByteOrder.LITTLE_ENDIAN);
                assertEquals(
                        0x112230 | truth[function], image.getInt(32) & 0xffffff, "GX " + function);
                a.send(a.request(56, 16).putInt(4, gc).putInt(8, 2).putInt(12, -1));
            }
            a.send(
                    a.request(59, 20)
                            .putInt(4, gc)
                            .putShort(8, (short) 2)
                            .putShort(16, (short) 1)
                            .putShort(18, (short) 1));
            a.send(a.request(56, 20).putInt(4, gc).putInt(8, 5).putInt(12, 3).putInt(16, 0x654321));
            a.send(
                    a.request(70, 20)
                            .putInt(4, pixmap)
                            .putInt(8, gc)
                            .putShort(16, (short) 4)
                            .putShort(18, (short) 1));
            a.send(a.request(56, 16).putInt(4, gc).putInt(8, 1 << 19));
            a.send(
                    a.request(62, 28)
                            .putInt(4, pixmap)
                            .putInt(8, pixmap)
                            .putInt(12, gc)
                            .putShort(20, (short) 1)
                            .putShort(24, (short) 3)
                            .putShort(26, (short) 1));
            assertEquals(62, a.nextEvent(14).get(10));
            var image = a.roundTrip(a.getImage(pixmap, 2, -1)).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(0x11223f, image.getInt(32) & 0xffffff);
            assertEquals(0x11223f, image.getInt(36) & 0xffffff);
            assertEquals(0x11223f, image.getInt(40) & 0xffffff);
            assertEquals(0x654321, image.getInt(44) & 0xffffff);
        }
    }

    /** Checks the defined multibyte fields and the exceptional KeymapNotify bitmap. */
    private static void assertSyntheticLayout(
            Client sender, Client receiver, int window, int type, int format) throws IOException {
        int[] words =
                switch (type) {
                    case 2, 3, 4, 5, 6, 7, 8 -> new int[] {4, 8, 12, 16};
                    case 9, 10, 12, 13, 14, 15, 25 -> new int[] {4};
                    case 16, 17, 18, 19, 20, 24, 26, 27, 32 -> new int[] {4, 8};
                    case 21, 22, 23, 28, 29 -> new int[] {4, 8, 12};
                    case 30 -> new int[] {4, 8, 12, 16, 20, 24};
                    case 31 -> new int[] {4, 8, 12, 16, 20};
                    case 33 ->
                            format == 32 ? new int[] {4, 8, 12, 16, 20, 24, 28} : new int[] {4, 8};
                    default -> new int[0];
                };
        int[] halves =
                switch (type) {
                    case 2, 3, 4, 5, 6, 7, 8 -> new int[] {20, 22, 24, 26, 28};
                    case 12 -> new int[] {8, 10, 12, 14, 16};
                    case 13 -> new int[] {8, 10, 12, 14, 16, 18};
                    case 14 -> new int[] {8};
                    case 16 -> new int[] {12, 14, 16, 18, 20};
                    case 21 -> new int[] {16, 18};
                    case 22 -> new int[] {16, 18, 20, 22, 24};
                    case 23 -> new int[] {16, 18, 20, 22, 24, 26};
                    case 24 -> new int[] {12, 14};
                    case 25 -> new int[] {8, 10};
                    case 33 ->
                            format == 16
                                    ? new int[] {12, 14, 16, 18, 20, 22, 24, 26, 28, 30}
                                    : new int[0];
                    default -> new int[0];
                };
        var q =
                sender.request(25, 44)
                        .putInt(4, window)
                        .put(12, (byte) type)
                        .put(13, (byte) format);
        for (int offset : words) q.putInt(12 + offset, 0x11223340 + offset);
        for (int offset : halves) q.putShort(12 + offset, (short) (0x1234 + offset));
        int octetsStart = type == 11 ? 1 : type == 33 && format == 8 ? 12 : 32;
        for (int offset = octetsStart; offset < 32; offset++)
            q.put(12 + offset, (byte) (offset + 43));
        sender.send(q);
        sender.roundTrip(sender.request(43, 4));
        var event = receiver.nextEvent(128 | type);
        for (int offset : words)
            assertEquals(q.getInt(12 + offset), event.getInt(offset), "event " + type);
        for (int offset : halves)
            assertEquals(q.getShort(12 + offset), event.getShort(offset), "event " + type);
        for (int offset = octetsStart; offset < 32; offset++) {
            assertEquals(q.get(12 + offset), event.get(offset), "event " + type);
        }
    }

    /** A generated authorization sets trust at setup, hides protected data, and can be revoked. */
    @org.junit.jupiter.api.Test
    void generatedAuthorizationsRestrictAndRevokeClients() throws Exception {
        try (var display = new Display(new Target(ByteOrder.LITTLE_ENDIAN, null));
                var trusted = display.connect(1)) {
            byte[] extension = "SECURITY".getBytes(StandardCharsets.US_ASCII);
            var discovery =
                    trusted.roundTrip(
                            trusted.request(98, 16).putShort(4, (short) 8).put(8, extension));
            assertEquals(1, discovery.get(8));
            int opcode = Byte.toUnsignedInt(discovery.get(9));
            int event = Byte.toUnsignedInt(discovery.get(10));
            var version = trusted.roundTrip(trusted.request(opcode, 8).putShort(4, (short) 1));
            assertEquals(1, u16(version, 8));
            assertEquals(0, u16(version, 10));
            var authorization = generate(trusted, opcode, 60);
            byte[] cookie = new byte[16];
            authorization.get(32, cookie);
            int window = trusted.resourceBase | 1;
            trusted.send(trusted.createWindow(window, trusted.root, 0));
            trusted.send(trusted.request(8, 8).putInt(4, window));
            trusted.send(trusted.property(window, 39, 0, 0x1234));
            trusted.send(trusted.property(trusted.root, 39, 0, 0x5678));
            trusted.send(trusted.request(22, 16).putInt(4, window).putInt(8, 1));
            trusted.roundTrip(trusted.request(43, 4));
            try (var guest = new Client(display, 2, ByteOrder.BIG_ENDIAN, cookie)) {
                assertEquals(0, guest.roundTrip(guest.request(99, 4)).get(1));
                assertEquals(
                        0,
                        guest.roundTrip(
                                        guest.request(98, 16)
                                                .putShort(4, (short) 8)
                                                .put(8, extension))
                                .get(8));
                int firstError = guest.messages.size();
                guest.send(guest.getProperty(window, 39));
                guest.send(guest.getImage(window, 2, -1));
                guest.send(guest.request(42, 12).putInt(4, window));
                guest.send(guest.request(opcode, 8).putShort(4, (short) 1));
                guest.roundTrip(guest.request(43, 4));
                guest.error(firstError, 3, 3, 20);
                guest.error(firstError + 1, 9, 4, 73);
                guest.error(firstError + 2, 3, 5, 42);
                guest.error(firstError + 3, 1, 6, opcode);
                int own = guest.resourceBase | 1;
                guest.send(guest.createWindow(own, guest.root, 0));
                guest.send(guest.property(own, 39, 0, 42));
                assertEquals(42, guest.roundTrip(guest.getProperty(own, 39)).getInt(32));
                assertEquals(0, guest.roundTrip(guest.getProperty(guest.root, 39)).getInt(8));
                assertEquals(
                        0, u16(guest.roundTrip(guest.request(21, 8).putInt(4, guest.root)), 8));
                guest.send(
                        guest.request(24, 24)
                                .putInt(4, own)
                                .putInt(8, 1)
                                .putInt(12, 31)
                                .putInt(16, 39));
                assertEquals(0, guest.nextEvent(31).getInt(20));
                var keyboard = guest.roundTrip(guest.request(44, 4));
                for (int i = 8; i < keyboard.capacity(); i++) assertEquals(0, keyboard.get(i));
                guest.send(guest.request(110, 4));
                guest.roundTrip(guest.request(43, 4));
                guest.error(guest.messages.size() - 2, 10, guest.sequence - 1, 110);
                trusted.send(
                        trusted.request(opcode, 8)
                                .put(1, (byte) 2)
                                .putInt(4, authorization.getInt(8)));
                assertEquals(authorization.getInt(8), trusted.nextEvent(event).getInt(4));
                assertThrows(IOException.class, () -> guest.roundTrip(guest.request(43, 4)));
                assertThrows(
                        IOException.class,
                        () -> new Client(display, 2, ByteOrder.BIG_ENDIAN, cookie));
            }
            var expiring = generate(trusted, opcode, 1);
            expiring.get(32, cookie);
            Thread.sleep(1100);
            assertEquals(expiring.getInt(8), trusted.nextEvent(event).getInt(4));
            assertThrows(
                    IOException.class, () -> new Client(display, 2, ByteOrder.BIG_ENDIAN, cookie));
        }
    }

    /** A trusted grab defers peer requests until release or its bounded lease expires. */
    @org.junit.jupiter.api.Test
    void boundedServerGrab() throws Exception {
        try (var display = new Display(new Target(ByteOrder.LITTLE_ENDIAN, null));
                var holder = display.connect(1);
                var peer = display.connect(2)) {
            holder.send(holder.request(36, 4));
            peer.send(peer.request(43, 4));
            assertTrue(peer.messages.isEmpty());
            holder.roundTrip(holder.request(43, 4));
            holder.send(holder.request(37, 4));
            peer.accept(display.exchange(EVENTS, 2, new byte[0]));
            peer.receiveThroughReply(1);

            holder.send(holder.request(36, 4));
            peer.send(peer.request(43, 4));
            assertEquals(1, peer.messages.size());
            Thread.sleep(350);
            peer.accept(display.exchange(EVENTS, 2, new byte[0]));
            peer.receiveThroughReply(2);
            holder.roundTrip(holder.request(43, 4));
        }
    }

    /** Generates an untrusted MIT cookie with a lifetime and a revocation subscription. */
    private static ByteBuffer generate(Client trusted, int opcode, int timeout) throws IOException {
        return trusted.roundTrip(
                trusted.request(opcode, 40)
                        .put(1, (byte) 1)
                        .putShort(4, (short) 18)
                        .putInt(8, 9)
                        .put(12, "MIT-MAGIC-COOKIE-1".getBytes(StandardCharsets.US_ASCII))
                        .putInt(32, timeout)
                        .putInt(36, 1));
    }

    /** A bitmap cursor validates depth and hotspot, and can outlive its pixmap and cursor IDs. */
    @ParameterizedTest
    @MethodSource("targets")
    void bitmapCursorLifecycle(Target target) throws Exception {
        try (var display = new Display(target);
                var a = display.connect(1)) {
            int pixmap = a.resourceBase | 1,
                    cursor = a.resourceBase | 2,
                    window = a.resourceBase | 3;
            a.send(a.createWindow(window, a.root, 0));
            a.send(
                    a.request(53, 16)
                            .put(1, (byte) 1)
                            .putInt(4, pixmap)
                            .putInt(8, a.root)
                            .putShort(12, (short) 16)
                            .putShort(14, (short) 16));
            var best =
                    a.roundTrip(
                            a.request(97, 12)
                                    .putInt(4, a.root)
                                    .putShort(8, (short) 16)
                                    .putShort(10, (short) 16));
            assertEquals(16, u16(best, 8));
            assertEquals(16, u16(best, 10));
            var create = a.request(93, 32).putInt(4, cursor).putInt(8, pixmap);
            a.send(create.putShort(28, (short) 17));
            a.roundTrip(a.request(43, 4));
            a.error(a.messages.size() - 2, 8, a.sequence - 1, 93);
            int start = a.messages.size();
            a.send(create.putShort(28, (short) 2));
            a.send(a.request(54, 8).putInt(4, pixmap));
            a.send(a.request(2, 16).putInt(4, window).putInt(8, 1 << 14).putInt(12, cursor));
            a.send(a.request(96, 20).putInt(4, cursor).putShort(8, (short) 0xffff));
            a.send(a.request(95, 8).putInt(4, cursor));
            a.roundTrip(a.request(43, 4));
            assertEquals(start + 1, a.messages.size());
            a.send(a.request(96, 20).putInt(4, cursor));
            a.roundTrip(a.request(43, 4));
            a.error(a.messages.size() - 2, 6, a.sequence - 1, 96);
        }
    }

    /** Checks typed protocol errors, including the offending ID where the protocol specifies it. */
    @ParameterizedTest
    @MethodSource("targets")
    void typedResourceErrors(Target target) throws Exception {
        try (var display = new Display(target);
                var a = display.connect(1)) {
            int unused = a.resourceBase | 99;
            a.send(a.request(120, 4));
            a.send(a.request(3, 8).putInt(4, unused));
            a.send(a.request(54, 8).putInt(4, unused));
            a.send(a.request(17, 8).putInt(4, -1));
            a.send(a.request(95, 8).putInt(4, unused));
            a.send(a.request(60, 8).putInt(4, unused));
            byte[] missing = "weirdx-nonexistent".getBytes(StandardCharsets.US_ASCII);
            a.send(
                    a.request(45, 12 + ((missing.length + 3) & ~3))
                            .putInt(4, unused)
                            .putShort(8, (short) missing.length)
                            .put(12, missing));
            a.roundTrip(a.request(43, 4));
            a.error(0, 1, 1, 120);
            a.error(1, 3, 2, 3);
            a.error(2, 4, 3, 54);
            a.error(3, 5, 4, 17);
            a.error(4, 6, 5, 95);
            a.error(5, 13, 6, 60);
            a.error(6, 15, 7, 45);
            for (int index : new int[] {1, 2, 4, 5})
                assertEquals(unused, a.messages.get(index).getInt(4));
            assertEquals(-1, a.messages.get(3).getInt(4));
        }
    }

    /**
     * Connects clients to one in-process helper via its normal authenticated pipe protocol or to
     * Xvfb.
     */
    private static final class Display implements AutoCloseable {
        /** Transport and default byte order for this fixture. */
        final Target target;

        /** Private helper pipes, absent for the reference transport. */
        final DataInputStream responses;

        final DataOutputStream requests;

        /** Background helper, absent when talking to Xvfb. */
        final Thread helper;

        /** Starts a helper only when the target uses the private transport. */
        Display(Target target) throws IOException {
            this.target = target;
            if (target.referenceSocket() != null) {
                requests = null;
                responses = null;
                helper = null;
                return;
            }
            var incoming = new PipedInputStream(FRAME_BYTES + 32);
            var outgoing = new PipedInputStream(FRAME_BYTES + 32);
            requests = new DataOutputStream(new PipedOutputStream(incoming));
            responses = new DataInputStream(outgoing);
            var output = new DataOutputStream(new PipedOutputStream(outgoing));
            helper =
                    Thread.ofPlatform()
                            .daemon()
                            .start(
                                    () -> {
                                        try (output;
                                                incoming) {
                                            DisplayHelper.serve(
                                                    new DataInputStream(incoming), output);
                                        } catch (IOException failure) {
                                            throw new UncheckedIOException(failure);
                                        }
                                    });
            requests.writeInt(VERSION);
            requests.write(new byte[16]);
            requests.flush();
            assertEquals(VERSION, responses.readInt());
        }

        /** Opens a fresh setup using the caller's slot and selected wire order. */
        Client connect(int slot) throws IOException {
            return connect(slot, target.order());
        }

        /** Opens a client in the requested byte order on the same display. */
        Client connect(int slot, ByteOrder order) throws IOException {
            return new Client(this, slot, order, new byte[16]);
        }

        /** Executes one bounded IPC transaction. */
        byte[] exchange(int type, int slot, byte[] payload) throws IOException {
            requests.writeByte(type);
            requests.writeByte(slot);
            requests.writeInt(payload.length);
            requests.write(payload);
            requests.flush();
            int length = responses.readInt();
            if (length < 0 || length > FRAME_BYTES)
                throw new IOException("Unexpected frame result: " + length);
            return read(responses, length);
        }

        @Override
        public void close() throws Exception {
            if (helper != null) {
                requests.close();
                helper.join(1000);
                assertFalse(helper.isAlive());
                responses.close();
            }
        }
    }

    /** Minimal X client with real setup, connection-specific resource IDs and reply barriers. */
    private static final class Client implements AutoCloseable {
        /** Shared display and identity for the private transport. */
        final Display display;

        final int slot;

        /** Independently negotiated wire byte order. */
        final ByteOrder order;

        /** Socket and streams for the reference transport. */
        final SocketChannel socket;

        final InputStream input;
        final OutputStream output;

        /** Server-selected setup values used by the conformance cases. */
        final int root, resourceBase, depth, visual;

        /** Complete decoded messages in wire order. */
        final List<ByteBuffer> messages = new ArrayList<>();

        /** Number of X requests sent to this server. */
        int sequence;

        /** First unexamined message when reading the next event. */
        int eventCursor;

        /** Negotiates real X setup and reads the shared geometry and resource identity. */
        Client(Display display, int slot, ByteOrder order, byte[] cookie) throws IOException {
            this.display = display;
            this.slot = slot;
            this.order = order;
            byte[] data;
            if (display.helper == null) {
                socket = SocketChannel.open(StandardProtocolFamily.UNIX);
                socket.connect(UnixDomainSocketAddress.of(display.target.referenceSocket()));
                input = new BufferedInputStream(Channels.newInputStream(socket));
                output = Channels.newOutputStream(socket);
                output.write(setup(null));
                byte[] header = read(input, 8);
                var setup = new ByteArrayOutputStream();
                setup.write(header);
                setup.write(read(input, 4 * u16(buffer(header), 6)));
                data = setup.toByteArray();
            } else {
                socket = null;
                input = null;
                output = null;
                data = display.exchange(OPEN, slot, setup(cookie));
            }
            var info = buffer(data);
            assertEquals(1, info.get(0));
            assertEquals(11, u16(info, 2));
            assertEquals(data.length, 8 + 4 * u16(info, 6));
            resourceBase = info.getInt(12);
            int screen = 40 + ((u16(info, 24) + 3) & ~3) + 8 * Byte.toUnsignedInt(info.get(29));
            root = info.getInt(screen);
            depth = Byte.toUnsignedInt(info.get(screen + 38));
            visual = info.getInt(screen + 32);
        }

        /** Builds the setup for the private cookie or the no-auth Unix fixture. */
        private byte[] setup(byte[] cookie) {
            var b = ByteBuffer.allocate(cookie != null ? 48 : 12).order(order);
            b.put(0, (byte) (order == ByteOrder.LITTLE_ENDIAN ? 'l' : 'B')).putShort(2, (short) 11);
            if (cookie != null) {
                b.putShort(6, (short) 18).putShort(8, (short) 16).position(12);
                b.put("MIT-MAGIC-COOKIE-1".getBytes(StandardCharsets.US_ASCII));
                b.position(32).put(cookie);
            }
            return b.array();
        }

        /** Allocates a request in client byte order, including its basic header. */
        ByteBuffer request(int opcode, int size) {
            return buffer(new byte[size]).put(0, (byte) opcode).putShort(2, (short) (size / 4));
        }

        /** Builds a simple InputOutput window and selects a mask on creation. */
        ByteBuffer createWindow(int id, int parent, int mask) {
            return request(1, 36)
                    .putInt(4, id)
                    .putInt(8, parent)
                    .putShort(16, (short) 24)
                    .putShort(18, (short) 20)
                    .putShort(22, (short) 1)
                    .putInt(28, 1 << 11)
                    .putInt(32, mask);
        }

        /** Builds a one-element CARDINAL property change request. */
        ByteBuffer property(int window, int atom, int mode, int value) {
            return request(18, 28)
                    .put(1, (byte) mode)
                    .putInt(4, window)
                    .putInt(8, atom)
                    .putInt(12, 6)
                    .put(16, (byte) 32)
                    .putInt(20, 1)
                    .putInt(24, value);
        }

        /** Requests a complete property, irrespective of type. */
        ByteBuffer getProperty(int window, int atom) {
            return request(20, 24).putInt(4, window).putInt(8, atom).putInt(20, -1);
        }

        /** Checks PropertyNotify without assuming the server clock. */
        void propertyEvent(int index, int serial, int window, int atom, int state) {
            var e = messages.get(index);
            assertEquals(28, e.get(0));
            assertEquals(serial, u16(e, 2));
            assertEquals(window, e.getInt(4));
            assertEquals(atom, e.getInt(8));
            assertEquals(state, e.get(16));
        }

        /** Reads the four pixels created by the raster test. */
        ByteBuffer getImage(int drawable, int format, int mask) {
            return request(73, 20)
                    .put(1, (byte) format)
                    .putInt(4, drawable)
                    .putShort(12, (short) 4)
                    .putShort(14, (short) 1)
                    .putInt(16, mask);
        }

        /** Writes a request, collecting complete helper messages from the framed reply. */
        void send(ByteBuffer request) throws IOException {
            sequence++;
            if (socket != null) output.write(request.array());
            else accept(display.exchange(REQUEST, slot, request.array()));
        }

        /** Sends a reply-producing request and waits through that request's reply. */
        ByteBuffer roundTrip(ByteBuffer request) throws IOException {
            send(request);
            receiveThroughReply(sequence);
            return messages.getLast();
        }

        /** Reads the X wire until the barrier reply, or drains the private event queue. */
        void receiveThroughReply(int expected) throws IOException {
            if (socket == null) {
                assertTrue(
                        messages.stream()
                                .anyMatch(m -> m.get(0) == 1 && u16(m, 2) == (expected & 0xffff)));
                return;
            }
            while (true) {
                byte[] header = read(input, 32);
                var b = buffer(header);
                if (b.get(0) == 1) {
                    byte[] data = read(input, 4 * b.getInt(4));
                    byte[] all = java.util.Arrays.copyOf(header, 32 + data.length);
                    System.arraycopy(data, 0, all, 32, data.length);
                    b = buffer(all);
                }
                messages.add(b);
                if (b.get(0) == 1 && u16(b, 2) == (expected & 0xffff)) return;
            }
        }

        /**
         * Uses a barrier to collect the next expected event without depending on transport timing.
         */
        ByteBuffer nextEvent(int type) throws IOException {
            roundTrip(request(43, 4));
            while (eventCursor < messages.size()) {
                var message = messages.get(eventCursor++);
                if (Byte.toUnsignedInt(message.get(0)) == type) return message;
            }
            throw new AssertionError("Missing event " + type);
        }

        /** Parses a bounded response containing X replies, errors and queued events. */
        private void accept(byte[] bytes) {
            var payload = buffer(bytes);
            while (payload.hasRemaining()) {
                int offset = payload.position();
                int size = 32 + (payload.get(offset) == 1 ? 4 * payload.getInt(offset + 4) : 0);
                byte[] message = new byte[size];
                payload.get(message);
                messages.add(buffer(message));
            }
        }

        /** Finds the expected error and asserts its wire sequence and major/minor opcode. */
        void error(int index, int code, int serial, int opcode) {
            var e = messages.get(index);
            assertEquals(0, e.get(0));
            assertEquals(code, Byte.toUnsignedInt(e.get(1)));
            assertEquals(serial & 0xffff, u16(e, 2));
            assertEquals(0, u16(e, 8));
            assertEquals(opcode, Byte.toUnsignedInt(e.get(10)));
        }

        /** Wraps bytes in this client's negotiated order. */
        ByteBuffer buffer(byte[] bytes) {
            return ByteBuffer.wrap(bytes).order(order);
        }

        @Override
        public void close() throws IOException {
            if (socket == null) display.exchange(CLOSE, slot, new byte[0]);
            else socket.close();
        }
    }

    /** Reads one complete field or throws at EOF. */
    private static byte[] read(InputStream input, int length) throws IOException {
        byte[] bytes = input.readNBytes(length);
        if (bytes.length != length) throw new EOFException("Incomplete X wire message");
        return bytes;
    }

    /** Reads an unsigned wire CARD16. */
    private static int u16(ByteBuffer b, int offset) {
        return Short.toUnsignedInt(b.getShort(offset));
    }
}
