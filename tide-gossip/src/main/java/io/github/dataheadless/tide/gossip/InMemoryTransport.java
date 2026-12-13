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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * An in-process {@link Transport} whose nodes exchange frames through a shared {@link Fabric}. It is the
 * production coordinator's test harness: the same {@link GossipNode} code that will run over UDP runs here, but
 * the "network" is a map of handlers the test fully controls — so it can inject the exact adversity the
 * multi-node simulator models (a partition that splits the fleet, then heals) and assert, deterministically,
 * that the <em>real</em> coordinator over-admits under naive gossip and repays under Tide.
 *
 * <p>Delivery is synchronous on the caller's thread: a {@link #broadcast} returns only after every reachable
 * peer's handler has run. That makes a tick-then-assert test reproducible with no scheduler or sleep. The
 * {@link Fabric} decides reachability, so toggling a partition is a single call ({@link Fabric#splitInHalf()} /
 * {@link Fabric#heal()}); an unreachable peer simply never receives the frame, exactly as a dropped datagram.
 */
public final class InMemoryTransport implements Transport {

    private final String nodeId;
    private final Fabric fabric;
    private volatile Consumer<byte[]> handler = msg -> { };

    private InMemoryTransport(String nodeId, Fabric fabric) {
        this.nodeId = nodeId;
        this.fabric = fabric;
    }

    @Override
    public void broadcast(byte[] message) {
        fabric.deliver(nodeId, message);
    }

    @Override
    public void onReceive(Consumer<byte[]> handler) {
        this.handler = handler;
    }

    void receive(byte[] message) {
        handler.accept(message);
    }

    @Override
    public void close() {
        fabric.leave(nodeId);
    }

    /**
     * The shared medium every {@link InMemoryTransport} plugs into. Holds the live nodes and the current
     * reachability relation; a test mutates the relation to model partitions.
     */
    public static final class Fabric {

        private final Map<String, InMemoryTransport> members = new ConcurrentHashMap<>();
        /** Group id per node; two nodes can exchange frames iff they share a group. Absent ⇒ group 0. */
        private final Map<String, Integer> group = new ConcurrentHashMap<>();

        /** Attaches a transport for {@code nodeId} to this fabric. */
        public Transport join(String nodeId) {
            InMemoryTransport t = new InMemoryTransport(nodeId, this);
            if (members.putIfAbsent(nodeId, t) != null) {
                throw new IllegalArgumentException("nodeId already joined: " + nodeId);
            }
            return t;
        }

        void leave(String nodeId) {
            members.remove(nodeId);
            group.remove(nodeId);
        }

        void deliver(String from, byte[] message) {
            int fromGroup = groupOf(from);
            for (Map.Entry<String, InMemoryTransport> e : members.entrySet()) {
                String to = e.getKey();
                if (!to.equals(from) && groupOf(to) == fromGroup) {
                    e.getValue().receive(message.clone());
                }
            }
        }

        private int groupOf(String nodeId) {
            return group.getOrDefault(nodeId, 0);
        }

        /** Puts {@code nodeId} into a reachability group; nodes sharing a group can gossip, others cannot. */
        public Fabric assignGroup(String nodeId, int groupId) {
            group.put(nodeId, groupId);
            return this;
        }

        /** Splits the fleet into two halves by join order (alternating), modelling a symmetric partition. */
        public Fabric splitInHalf() {
            int i = 0;
            for (String id : members.keySet()) {
                group.put(id, i++ % 2);
            }
            return this;
        }

        /** Heals every partition: all nodes return to one group and can gossip freely again. */
        public Fabric heal() {
            group.clear();
            return this;
        }

        /** The number of nodes currently reachable from {@code nodeId}, including itself. */
        public int reachableCount(String nodeId) {
            int g = groupOf(nodeId);
            int count = 0;
            for (String id : members.keySet()) {
                if (groupOf(id) == g) {
                    count++;
                }
            }
            return count;
        }
    }
}
