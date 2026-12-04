package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.core.DisplayProtocol.CLIENTS;
import static de.neitzel.weirdx.core.DisplayProtocol.FRAME_BYTES;
import static de.neitzel.weirdx.helper.VirtualDesktop.EMPTY;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.IntPredicate;

/** Bounded server-grab scheduling for short atomic sequences within one display. */
final class ServerGrab {
    /** One grab may defer peer requests for a quarter second. Repeated grabs cannot extend it. */
    private static final long GRAB_NANOS = TimeUnit.MILLISECONDS.toNanos(250);

    /** Maximum number of delayed requests, each already limited by IPC framing. */
    private static final int DELAYED_LIMIT = 16;

    /** Executes an admitted wire request and returns its bounded payload. */
    @FunctionalInterface
    interface Execute {
        byte[] apply(int slot, byte[] request) throws IOException;
    }

    /** Request retained until the holder releases the display. */
    private record Pending(int slot, byte[] request) {}

    /** Raw requests and replies between independently scheduled adapter operations. */
    private final List<Pending> waiting = new ArrayList<>();

    private final List<ArrayDeque<byte[]>> replies = new ArrayList<>(CLIENTS + 1);
    private final int[] queuedBytes = new int[CLIENTS + 1];
    private final boolean[] failed = new boolean[CLIENTS + 1];

    /** Executes requests only from the display monitor. */
    private final Execute execute;

    /** Whether the request came from a client allowed to grab the display. */
    private final IntPredicate trusted;

    /** The holder and its original deadline, or holder zero when the display is available. */
    private int holder;

    private long deadline;

    /** Allocates bounded per-slot reply queues. */
    ServerGrab(Execute execute, IntPredicate trusted) {
        this.execute = execute;
        this.trusted = trusted;
        for (int slot = 0; slot <= CLIENTS; slot++) replies.add(new ArrayDeque<>());
    }

    /** Accepts a request without waiting on the pipe if another client holds the grab. */
    byte[] request(int slot, byte[] frame) throws IOException {
        ensureLive(slot);
        if ((holder != 0 && holder != slot)
                || waiting.stream().anyMatch(next -> next.slot == slot)) {
            if (waiting.size() == DELAYED_LIMIT)
                throw new IOException("X11 grab request queue full");
            waiting.add(new Pending(slot, frame));
            return poll(slot);
        }
        byte[] reply = invoke(slot, frame);
        if (replies.get(slot).isEmpty()) return reply;
        enqueue(slot, reply);
        return poll(slot);
    }

    /** Records the successful GrabServer or UngrabServer request from a trusted client. */
    private void applied(int slot, int opcode) {
        if (opcode == 36 && holder == 0) {
            holder = slot;
            deadline = System.nanoTime() + GRAB_NANOS;
        } else if (opcode == 37 && holder == slot) {
            holder = 0;
        }
    }

    /** Runs one eligible queued frame and expires a stalled grab before the next IPC operation. */
    void advance() {
        if (holder != 0 && System.nanoTime() - deadline >= 0) holder = 0;
        for (int index = 0; index < waiting.size(); index++) {
            var next = waiting.get(index);
            if (holder != 0 && holder != next.slot) continue;
            waiting.remove(index);
            try {
                ensureLive(next.slot);
                enqueue(next.slot, invoke(next.slot, next.request));
            } catch (IOException failure) {
                closed(next.slot);
                failed[next.slot] = true;
            }
            return;
        }
    }

    /** Applies a valid grab control after its ordinary protocol and trust checks have run. */
    private byte[] invoke(int slot, byte[] request) throws IOException {
        byte[] response = execute.apply(slot, request);
        if (request.length == 4 && trusted.test(slot))
            applied(slot, Byte.toUnsignedInt(request[0]));
        return response;
    }

    /** Delivers the next deferred reply ahead of later asynchronous events. */
    byte[] poll(int slot) throws IOException {
        ensureLive(slot);
        byte[] reply = replies.get(slot).poll();
        if (reply == null) return EMPTY;
        queuedBytes[slot] -= reply.length;
        return reply;
    }

    /** Releases a closed channel's pending requests, replies and grab. */
    void closed(int slot) {
        waiting.removeIf(request -> request.slot == slot);
        replies.get(slot).clear();
        queuedBytes[slot] = 0;
        failed[slot] = false;
        if (holder == slot) holder = 0;
    }

    /** Records at most two IPC payloads worth of deferred replies for one peer. */
    private void enqueue(int slot, byte[] reply) throws IOException {
        if (reply.length == 0) return;
        if (queuedBytes[slot] + reply.length > 2 * FRAME_BYTES)
            throw new IOException("X11 grab reply queue full");
        replies.get(slot).add(reply);
        queuedBytes[slot] += reply.length;
    }

    /** Closes only the peer whose delayed frames could no longer be serviced. */
    private void ensureLive(int slot) throws IOException {
        if (failed[slot]) throw new IOException("X11 grab frame rejected");
    }
}
