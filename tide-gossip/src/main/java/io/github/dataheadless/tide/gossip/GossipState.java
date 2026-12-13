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

import java.util.Objects;

/**
 * One node's gossiped view of itself for a single coordination target (tenant/policy): the two quantities the
 * {@link io.github.dataheadless.tide.ShareController} needs from every peer, plus the metadata that lets a
 * receiver order and age the reports.
 *
 * <ul>
 *   <li>{@code demandPerSecond} — the offered load (cost units/s) this node measured over the epoch just
 *       finished. Drives the demand-proportional share.</li>
 *   <li>{@code cumulativeAdmitted} — the total cost this node has admitted since accounting began. Summed
 *       across visible peers it reconstructs the credit ledger {@code E = Σadmitted − R·elapsed}.</li>
 * </ul>
 *
 * <p>{@code epoch} is the sender's control-tick count and {@code sequence} a monotonic per-node counter; a
 * receiver keeps only the highest {@code sequence} seen from each node, so reordered or duplicated gossip is
 * harmless. {@code sentAtNanos} is the sender's monotonic clock at send time, used only to <em>age out</em> a
 * peer whose gossip has stopped arriving (e.g. because a partition now separates us) — not for ordering.
 *
 * <p>The record is immutable and carries no identity beyond {@code nodeId}; it is the on-the-wire unit that
 * {@link MessageCodec} serializes. Trust (signing, sequence-gap detection) is layered on in M2 Phase 4; within
 * a single cooperative trust domain the fields are taken at face value.
 */
public record GossipState(
        String nodeId,
        long epoch,
        long sequence,
        double demandPerSecond,
        double cumulativeAdmitted,
        long sentAtNanos) {

    public GossipState {
        Objects.requireNonNull(nodeId, "nodeId");
        if (nodeId.isEmpty()) {
            throw new IllegalArgumentException("nodeId must not be empty");
        }
        if (demandPerSecond < 0) {
            throw new IllegalArgumentException("demandPerSecond must be >= 0, was " + demandPerSecond);
        }
        if (cumulativeAdmitted < 0) {
            throw new IllegalArgumentException("cumulativeAdmitted must be >= 0, was " + cumulativeAdmitted);
        }
    }
}
