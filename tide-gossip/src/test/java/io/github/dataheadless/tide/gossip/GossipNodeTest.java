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

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dataheadless.tide.ShareController;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Drives the <em>real</em> {@link GossipNode} coordinator — local limiter, {@link ShareController}, and gossip
 * over an {@link InMemoryTransport} — through the same partition scenario the multi-node simulator uses, and
 * asserts the same emergent behaviour: naive demand-proportional shares over-admit and never repay, while the
 * ledger-corrected (Tide) policy repays the overshoot once the fleet view heals. This is the Phase 2 bridge:
 * the deterministic result the simulator proved is reproduced by the code that will run over a socket.
 */
class GossipNodeTest {

    private static final double R = 100.0;        // fleet-wide per-tenant target (cost units/s)
    private static final double BURST = 20.0;
    private static final double EPOCH = 0.1;       // seconds
    private static final long EPOCH_NANOS = 100_000_000L;
    private static final long PEER_TTL = 150_000_000L; // 1.5 epochs: a peer missing one round ages out
    private static final int ROUNDS = 80;
    private static final int PARTITION_START = 20;
    private static final int PARTITION_END = 40;
    private static final int OFFERED_PER_EPOCH = 15; // 1.5·R·epoch unit-cost requests per node per epoch

    private ShareController controller(ShareController.Policy policy) {
        return switch (policy) {
            case DEMAND_PROPORTIONAL -> ShareController.builder(R, policy).build();
            case LEDGER_CORRECTED -> ShareController.builder(R, policy).gainK(2.0).build();
            case LOCAL_STATIC -> ShareController.builder(R, policy).nodes(2).build();
        };
    }

    /** Runs the two-node scenario and returns the final fleet debt (totalAdmitted − R·elapsed). */
    private double runTwoNode(ShareController.Policy policy, boolean partition) {
        InMemoryTransport.Fabric fabric = new InMemoryTransport.Fabric();
        List<GossipNode> nodes = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String id = "gw-" + i;
            nodes.add(GossipNode.builder(id, R, BURST, controller(policy))
                    .transport(fabric.join(id))
                    .epochSeconds(EPOCH)
                    .peerTtlNanos(PEER_TTL)
                    .initialRate(R / 2)   // start at the fair share, so there is no startup transient
                    .startNanos(0L)
                    .build());
        }

        for (int r = 0; r < ROUNDS; r++) {
            if (partition && r == PARTITION_START) {
                fabric.splitInHalf();
            }
            if (partition && r == PARTITION_END) {
                fabric.heal();
            }
            // Offer each node 1.5·R of load spread across the epoch, replayed against its live limiter.
            long epochStart = (long) r * EPOCH_NANOS;
            for (GossipNode node : nodes) {
                for (int j = 0; j < OFFERED_PER_EPOCH; j++) {
                    node.allowAt(1.0, epochStart + j * (EPOCH_NANOS / OFFERED_PER_EPOCH));
                }
            }
            // Two-phase lockstep tick: everyone publishes, then everyone recomputes from the fresh view.
            long tickTime = (long) (r + 1) * EPOCH_NANOS;
            for (GossipNode node : nodes) {
                node.publish(tickTime);
            }
            for (GossipNode node : nodes) {
                node.recompute(tickTime);
            }
        }

        double totalAdmitted = nodes.stream().mapToDouble(GossipNode::admittedTotal).sum();
        double elapsedSeconds = ROUNDS * EPOCH;
        nodes.forEach(GossipNode::close);
        return totalAdmitted - R * elapsedSeconds;
    }

    @Test
    @DisplayName("fully connected, the fleet tracks the target: debt stays near zero")
    void connectedTracksTarget() {
        double debtNaive = runTwoNode(ShareController.Policy.DEMAND_PROPORTIONAL, false);
        double debtTide = runTwoNode(ShareController.Policy.LEDGER_CORRECTED, false);
        // Connected, the only slack is the fleet's aggregate burst allowance N·B; there is no drift.
        double burstSlack = 2 * BURST + 5.0;
        assertTrue(Math.abs(debtNaive) <= burstSlack, "connected naive debt should be within burst slack, was "
                + debtNaive);
        assertTrue(Math.abs(debtTide) <= burstSlack, "connected Tide debt should be within burst slack, was "
                + debtTide);
    }

    @Test
    @DisplayName("under a partition, naive gossip over-admits and never repays")
    void naiveOverAdmitsAndNeverRepays() {
        double debt = runTwoNode(ShareController.Policy.DEMAND_PROPORTIONAL, true);
        assertTrue(debt > 100.0,
                "an isolated node normalizes its demand to the full target, so the fleet should be well over "
                        + "target with no repayment; final debt was " + debt);
    }

    @Test
    @DisplayName("under the same partition, Tide over-admits then repays once the view heals")
    void tideRepaysAfterPartition() {
        double tideDebt = runTwoNode(ShareController.Policy.LEDGER_CORRECTED, true);
        double naiveDebt = runTwoNode(ShareController.Policy.DEMAND_PROPORTIONAL, true);

        assertTrue(Math.abs(tideDebt) < 40.0,
                "Tide should repay its partition overshoot back toward zero; final debt was " + tideDebt);
        assertTrue(naiveDebt - tideDebt > 100.0,
                "Tide should end far closer to target than naive (naive=" + naiveDebt + ", tide=" + tideDebt + ")");
    }

    @Test
    @DisplayName("three equal-demand nodes converge to a fair ~R/3 share each")
    void fairShareConvergence() {
        InMemoryTransport.Fabric fabric = new InMemoryTransport.Fabric();
        List<GossipNode> nodes = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            String id = "n-" + i;
            nodes.add(GossipNode.builder(id, R, BURST,
                            ShareController.builder(R, ShareController.Policy.DEMAND_PROPORTIONAL).build())
                    .transport(fabric.join(id))
                    .epochSeconds(EPOCH)
                    .peerTtlNanos(PEER_TTL)
                    .initialRate(R / 3)
                    .startNanos(0L)
                    .build());
        }
        for (int r = 0; r < 30; r++) {
            long epochStart = (long) r * EPOCH_NANOS;
            for (GossipNode node : nodes) {
                for (int j = 0; j < OFFERED_PER_EPOCH; j++) {
                    node.allowAt(1.0, epochStart + j * (EPOCH_NANOS / OFFERED_PER_EPOCH));
                }
            }
            long tickTime = (long) (r + 1) * EPOCH_NANOS;
            nodes.forEach(n -> n.publish(tickTime));
            nodes.forEach(n -> n.recompute(tickTime));
        }
        for (GossipNode node : nodes) {
            assertTrue(Math.abs(node.currentRate() - R / 3) < 5.0,
                    node.nodeId() + " should converge near R/3≈33.3, was " + node.currentRate());
            node.close();
        }
    }
}
