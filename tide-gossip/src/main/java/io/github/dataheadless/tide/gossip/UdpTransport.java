/*
 * Copyright 2026 The Tide Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.dataheadless.tide.gossip;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * A real {@link Transport} over UDP datagrams — the production wire for {@link GossipNode}. One frame is one
 * {@link GossipState} ({@link MessageCodec}), one frame is one datagram, and {@link #broadcast} fans a frame
 * out to every peer {@link Membership#peers()} lists.
 *
 * <p>UDP is the honest fit for gossip: each tick is a fresh, self-contained snapshot, so a lost, duplicated, or
 * reordered datagram costs nothing — the next tick supersedes it, and {@link GossipNode} already resolves
 * stale state by sequence number and ages out peers it stops hearing from. There is no connection, no
 * retransmit, and no head-of-line blocking on the request path (which never touches this class at all).
 *
 * <p>A background daemon thread receives datagrams and hands each one to the registered handler; a frame that
 * does not decode is dropped there. Datagrams are capped at {@link #MAX_FRAME_BYTES}; a single per-tenant state
 * frame is far smaller, which is exactly why coordination is scoped per tenant/policy.
 *
 * <p><b>Security.</b> Within one cooperative trust domain datagrams are unauthenticated. Do not expose the
 * gossip port across a trust boundary until signed frames land in M2 Phase 4; bind it to a private interface.
 */
public final class UdpTransport implements Transport {

    /** Receive-buffer size. A state frame is well under this; it bounds what one datagram may carry. */
    public static final int MAX_FRAME_BYTES = 1024;

    private final DatagramSocket socket;
    private final Membership membership;
    private final Thread receiver;
    private volatile Consumer<byte[]> handler = frame -> { };
    private volatile boolean running = true;

    /**
     * Binds a UDP socket on {@code localPort} (0 for an ephemeral port) and starts receiving.
     *
     * @param localPort  the port to bind, or 0 to let the OS choose (read it back with {@link #localPort()})
     * @param membership the peers to broadcast to
     * @throws UncheckedIOException if the socket cannot be bound
     */
    public UdpTransport(int localPort, Membership membership) {
        this.membership = membership;
        try {
            this.socket = new DatagramSocket(localPort);
        } catch (SocketException e) {
            throw new UncheckedIOException("binding UDP gossip socket on port " + localPort, e);
        }
        this.receiver = new Thread(this::receiveLoop, "tide-udp-recv-" + socket.getLocalPort());
        this.receiver.setDaemon(true);
        this.receiver.start();
    }

    /** The local port actually bound (useful when 0 was requested). */
    public int localPort() {
        return socket.getLocalPort();
    }

    @Override
    public void broadcast(byte[] message) {
        if (message.length > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("frame of " + message.length + " bytes exceeds the "
                    + MAX_FRAME_BYTES + "-byte datagram cap");
        }
        for (InetSocketAddress peer : membership.peers()) {
            try {
                socket.send(new DatagramPacket(message, message.length, peer));
            } catch (IOException dropped) {
                // Best-effort: a send failure is one lost gossip tick, which the next tick supersedes.
            }
        }
    }

    @Override
    public void onReceive(Consumer<byte[]> handler) {
        this.handler = handler;
    }

    private void receiveLoop() {
        byte[] buffer = new byte[MAX_FRAME_BYTES];
        while (running) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
            } catch (IOException e) {
                if (running) {
                    continue; // transient receive error; keep listening
                }
                break; // socket closed by close()
            }
            byte[] frame = Arrays.copyOfRange(packet.getData(), packet.getOffset(),
                    packet.getOffset() + packet.getLength());
            try {
                handler.accept(frame);
            } catch (RuntimeException ignored) {
                // A bad frame must not kill the receive loop.
            }
        }
    }

    @Override
    public void close() {
        running = false;
        socket.close(); // unblocks receive()
    }
}
