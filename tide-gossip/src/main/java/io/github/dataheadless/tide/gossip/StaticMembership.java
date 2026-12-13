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

import java.net.InetSocketAddress;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A fixed, config-supplied peer list — the Phase 3 membership for a small fleet of known gateways. Thread-safe
 * and lightly mutable (peers may be added after construction, which lets two nodes on ephemeral ports learn
 * each other's address once both sockets are bound); a later SWIM implementation replaces it behind
 * {@link Membership}.
 */
public final class StaticMembership implements Membership {

    private final List<InetSocketAddress> peers = new CopyOnWriteArrayList<>();

    public StaticMembership(InetSocketAddress... peers) {
        for (InetSocketAddress p : peers) {
            add(p);
        }
    }

    public StaticMembership(Collection<InetSocketAddress> peers) {
        peers.forEach(this::add);
    }

    /** Adds a peer address. Idempotent. */
    public StaticMembership add(InetSocketAddress peer) {
        Objects.requireNonNull(peer, "peer");
        if (!peers.contains(peer)) {
            peers.add(peer);
        }
        return this;
    }

    @Override
    public Collection<InetSocketAddress> peers() {
        return peers;
    }
}
