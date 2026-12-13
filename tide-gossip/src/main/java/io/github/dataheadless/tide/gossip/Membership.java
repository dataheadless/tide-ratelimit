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

/**
 * The set of peers a {@link UdpTransport} should gossip to right now. Queried on every broadcast, so an
 * implementation is free to change the set over time.
 *
 * <p>Phase 3 ships only {@link StaticMembership} — a fixed, config-supplied peer list, which is all a small
 * fleet of known gateways needs. A failure-detecting implementation (SWIM: membership that adds nodes it hears
 * from and drops nodes that stop responding) is M2 Phase 4 and slots in behind this same interface with no
 * change to the transport or the coordinator.
 */
public interface Membership {

    /** The peers to send to on the next broadcast. May be empty (a lone node); never {@code null}. */
    Collection<InetSocketAddress> peers();
}
