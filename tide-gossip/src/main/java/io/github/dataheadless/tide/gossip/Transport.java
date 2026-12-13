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

import java.util.function.Consumer;

/**
 * The service-provider interface between a {@link GossipNode} and the network — a one-method send and a
 * one-method receive hook, over opaque bytes. Keeping the node ignorant of the wire lets the same coordinator
 * run against an {@link InMemoryTransport} (deterministic, in-process, partition-injectable) in tests and a
 * real UDP transport in production (M2 Phase 3) with no change to the control path.
 *
 * <p>The contract is intentionally weak, matching a datagram network: {@link #broadcast} is best-effort and
 * unacknowledged, messages may be lost, duplicated, or reordered, and delivery to the handler may happen on any
 * thread. A {@link GossipNode} is built to tolerate all of that — stale peers age out, out-of-order gossip is
 * resolved by sequence number, and loss merely narrows a node's view (the same effect as a partition).
 */
public interface Transport extends AutoCloseable {

    /** Best-effort send of one frame to every currently reachable peer. Never blocks on acknowledgement. */
    void broadcast(byte[] message);

    /**
     * Registers the handler invoked with each inbound frame. Called at most once; the handler must be set
     * before the owning node starts gossiping. The handler may run on a transport-internal thread.
     */
    void onReceive(Consumer<byte[]> handler);

    /** Releases transport resources. Idempotent. Overridden to not declare a checked exception. */
    @Override
    void close();
}
