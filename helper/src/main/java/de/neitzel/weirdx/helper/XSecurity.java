package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.helper.DisplayState.*;
import static de.neitzel.weirdx.helper.VirtualDesktop.*;

import de.neitzel.weirdx.core.DisplayProtocol;
import de.neitzel.weirdx.core.Setup;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Display-local X11 SECURITY authorizations and the restricted clients admitted by them. */
final class XSecurity {
    /** Extension name and assigned wire codes on this display. */
    static final String NAME = "SECURITY";

    static final int OPCODE = 128, EVENT = 64, ERROR = 128;

    /** Number of concurrent generated authorizations, independent of client channels. */
    private static final int LIMIT = 32;

    /** Accepted authorization mechanism. */
    private static final byte[] METHOD = "MIT-MAGIC-COOKIE-1".getBytes(StandardCharsets.US_ASCII);

    /** State and resource retirement callbacks, accessed under the desktop monitor. */
    private final DisplayState display;

    /** Random source for independent authorization cookies. */
    private final SecureRandom random = new SecureRandom();

    /** Display-local generated credentials. */
    private final Map<Integer, Authorization> authorizations = new LinkedHashMap<>();

    /**
     * Generated authorization for each IPC slot. Null means admitted through the bootstrap cookie.
     */
    private final Authorization[] connections = new Authorization[DisplayProtocol.CLIENTS + 1];

    /** Initial authorizations can be constrained by the server policy. */
    private final boolean[] restrictedBootstrap = new boolean[connections.length];

    /** Next nonzero authorization ID. Separate from XIDs. */
    private int nextId = 1;

    /** Wires authorization retirement to the owning display. */
    XSecurity(DisplayState display) {
        this.display = display;
    }

    /** Binds a client to its verified bootstrap or generated cookie at setup. */
    void admit(int slot, byte[] frame, byte[] bootstrap, boolean restricted) throws IOException {
        byte[] setup = Setup.read(new DataInputStream(new ByteArrayInputStream(frame)));
        try {
            if (Setup.usesCookie(setup, bootstrap)) {
                restrictedBootstrap[slot] = restricted;
                return;
            }
            for (var authorization : authorizations.values()) {
                if (!Setup.usesCookie(setup, authorization.cookie)) continue;
                connections[slot] = authorization;
                authorization.active++;
                return;
            }
            throw new IOException("X11 authorization rejected");
        } finally {
            Arrays.fill(setup, (byte) 0);
        }
    }

    /** Returns the fixed trust of an admitted connection. Server resources use slot zero. */
    boolean restricted(int slot) {
        var authorization = connections[slot];
        return restrictedBootstrap[slot] || (authorization != null && authorization.restricted);
    }

    /** Rejects requests and event polls from an explicitly revoked live connection. */
    void requireLive(int slot) throws IOException {
        var authorization = connections[slot];
        if (authorization != null && authorization.revoked)
            throw new IOException("X11 authorization revoked");
    }

    /** Drops a connection and starts the idle timeout when its last client leaves. */
    void disconnected(int slot) {
        var authorization = connections[slot];
        connections[slot] = null;
        restrictedBootstrap[slot] = false;
        if (authorization != null && --authorization.active == 0)
            authorization.idleSince = System.nanoTime();
        for (var entry : authorizations.values()) {
            if (entry.subscriber == slot) entry.subscriber = 0;
        }
    }

    /** Purges unused expired authorizations, with events delivered on the same display. */
    void expire() {
        long now = System.nanoTime();
        for (var entry : new ArrayList<>(authorizations.values())) {
            if (entry.active == 0 && entry.timeout != 0 && now - entry.idleSince >= entry.timeout)
                revoke(entry);
        }
    }

    /** Dispatches trusted SECURITY 1.0 requests. Untrusted clients cannot call this extension. */
    byte[] request(int slot, ByteBuffer q, ByteBuffer reply) throws ProtocolError {
        check(!restricted(slot), 1, 0);
        return switch (Byte.toUnsignedInt(q.get(1))) {
            case 0 -> {
                size(q, 8);
                yield reply.putShort(8, (short) 1).array();
            }
            case 1 -> generate(slot, q, reply);
            case 2 -> {
                size(q, 8);
                int id = q.getInt(4);
                var authorization = authorizations.get(id);
                check(authorization != null, ERROR, id);
                revoke(authorization);
                yield EMPTY;
            }
            default -> throw new ProtocolError(1, 0);
        };
    }

    /** Parses authorization fields, allocates a fresh cookie and encodes the generation reply. */
    private byte[] generate(int slot, ByteBuffer q, ByteBuffer reply) throws ProtocolError {
        check(q.capacity() >= 12, 16, 0);
        int nameLength = u16(q, 4), dataLength = u16(q, 6);
        // X.Org securproto.h places the mask before the independently padded name and data.
        int at = 12 + ((nameLength + 3) & ~3) + ((dataLength + 3) & ~3);
        int mask = q.getInt(8);
        size(q, at + 4 * Integer.bitCount(mask));
        check((mask & ~15) == 0, 2, mask);
        check(
                nameLength == METHOD.length
                        && Arrays.equals(q.array(), 12, 12 + nameLength, METHOD, 0, METHOD.length),
                ERROR + 1,
                0);
        long lifetime = 60;
        boolean restricted = true;
        int subscriber = 0;
        if ((mask & 1) != 0) {
            lifetime = Integer.toUnsignedLong(q.getInt(at));
            at += 4;
        }
        if ((mask & 2) != 0) {
            int value = q.getInt(at);
            check(value == 0 || value == 1, 2, value);
            restricted = value == 1;
            at += 4;
        }
        if ((mask & 4) != 0) {
            int group = q.getInt(at);
            check(group == 0, 2, group);
            at += 4;
        }
        if ((mask & 8) != 0) {
            int events = q.getInt(at);
            check(events == 0 || events == 1, 2, events);
            if (events != 0) subscriber = slot;
        }
        check(authorizations.size() < LIMIT, 11, 0);
        while (nextId == 0 || authorizations.containsKey(nextId)) nextId++;
        int id = nextId++;
        var authorization = new Authorization(id, restricted, lifetime, subscriber);
        random.nextBytes(authorization.cookie);
        authorizations.put(id, authorization);
        return extend(reply, 48)
                .putInt(8, id)
                .putShort(12, (short) 16)
                .put(32, authorization.cookie)
                .array();
    }

    /** Retires the authorization, disconnects its resources and queues the revocation event. */
    private void revoke(Authorization entry) {
        authorizations.remove(entry.id);
        entry.revoked = true;
        Arrays.fill(entry.cookie, (byte) 0);
        for (int slot = 1; slot < connections.length; slot++) {
            if (connections[slot] == entry) display.retireResources(slot);
        }
        if (entry.subscriber != 0)
            display.desktop.send(entry.subscriber, EVENT, 0, e -> e.putInt(4, entry.id));
    }

    /** Wipes remaining cookie buffers when the private pipe closes. */
    void clear() {
        for (var entry : authorizations.values()) Arrays.fill(entry.cookie, (byte) 0);
        authorizations.clear();
    }

    /** Generated cookie, authorization properties, and live references. */
    private static final class Authorization {
        final int id;
        final boolean restricted;
        final long timeout;
        final byte[] cookie = new byte[16];
        int subscriber;
        int active;
        long idleSince = System.nanoTime();
        boolean revoked;

        /** Starts the idle lifetime at generation. */
        Authorization(int id, boolean restricted, long timeoutSeconds, int subscriber) {
            this.id = id;
            this.restricted = restricted;
            this.timeout = TimeUnit.SECONDS.toNanos(timeoutSeconds);
            this.subscriber = subscriber;
        }
    }
}
