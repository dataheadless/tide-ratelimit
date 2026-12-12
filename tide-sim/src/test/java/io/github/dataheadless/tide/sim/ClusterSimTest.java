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
package io.github.dataheadless.tide.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dataheadless.tide.sim.ClusterSim.Config;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Validates the discrete per-request, multi-node simulator (SIMULATION.md §4 scenarios and §5 adversarial
 * mode). These assertions are the whole point of {@link ClusterSim}: the behaviour the analytical models
 * ({@link PartitionModel}, {@link FluidLedger}) assert in closed form must <em>emerge</em> from individual
 * admission decisions taken by the real {@link io.github.dataheadless.tide.Gcra} kernel.
 */
class ClusterSimTest {

    private static final int N = 2;
    private static final double R = 100.0;
    private static final double BURST = 20.0;

    private static RunResult partition(SharePolicy policy, double tau) {
        double start = 2.0;
        double duration = start + tau + 13.0; // 13s of post-heal runway for repayment to settle
        return new ClusterSim(Config.partitionScenario(policy, N, R, BURST, start, start + tau, duration)).run();
    }

    // ---- S1: steady state (no partition) --------------------------------------------------------

    @Test
    @DisplayName("S1 steady state: every policy tracks the target with only burst-order error")
    void steadyStateStaysNearTarget() {
        GossipBus bus = new GossipBus(N); // no partition windows => always fully connected
        List<Arrival> trace = Workload.uniform(N, 1, 1.5 * R, 1.0, 10.0);
        for (SharePolicy policy : SharePolicy.values()) {
            Config cfg = new Config(N, 1, R, BURST, 0.1, 2.0, 10.0, false, policy, bus, trace);
            RunResult res = new ClusterSim(cfg).run();
            assertTrue(res.maxAbsDebt() <= N * BURST + 2.0,
                    policy + " steady-state error should be burst-order, was " + res.maxAbsDebt());
        }
    }

    // ---- S3: partition — the core result --------------------------------------------------------

    @Test
    @DisplayName("S3: central authority holds the invariant through a partition (debt stays burst-order)")
    void centralHoldsThroughPartition() {
        RunResult res = partition(SharePolicy.CENTRAL, 5.0);
        assertTrue(res.maxAbsDebt() <= 2 * BURST,
                "central debt should stay flat near zero, was " + res.maxAbsDebt());
    }

    @Test
    @DisplayName("S3: naive shares over-admit during the split and NEVER repay (the honest counterexample)")
    void gossipNaiveAccruesAndNeverRepays() {
        RunResult res = partition(SharePolicy.GOSSIP_NAIVE, 5.0);
        // Two isolated gateways each admit ~R, so debt grows at ~(N-1)*R per second over the 5s split.
        double expected = (N - 1) * R * 5.0;
        assertTrue(res.maxAbsDebt() >= 0.9 * expected,
                "naive debt should reach ~" + expected + ", was " + res.maxAbsDebt());
        // With no ledger, the debt is permanent: final debt ~ peak, and repayment never completes.
        assertTrue(Math.abs(res.finalDebt() - res.maxAbsDebt()) <= 2 * BURST,
                "naive final debt should stay at the peak (never repaid)");
        assertEquals(-1.0, res.repaymentTimeSeconds(0.10), "naive never repays to tolerance");
    }

    @Test
    @DisplayName("S3: Tide accrues like naive during the split, then repays the debt to burst-order after heal")
    void tideRepaysAfterHeal() {
        RunResult naive = partition(SharePolicy.GOSSIP_NAIVE, 5.0);
        RunResult tide = partition(SharePolicy.TIDE, 5.0);
        // Honest framing: Tide does NOT prevent over-admission during the split — its peak matches naive's.
        assertTrue(tide.maxAbsDebt() >= 0.9 * naive.maxAbsDebt(),
                "Tide should accrue comparable debt during the split, was " + tide.maxAbsDebt());
        // The contribution is that the debt is repayable: after heal it returns to burst-order.
        assertTrue(Math.abs(tide.finalDebt()) <= 2 * BURST,
                "Tide should repay the debt to near zero, final was " + tide.finalDebt());
        double repay = tide.repaymentTimeSeconds(0.10);
        assertTrue(repay > 0.0 && repay < 13.0, "Tide should repay within the post-heal window, was " + repay);
    }

    @Test
    @DisplayName("S3/A1: naive debt is UNBOUNDED in partition duration; escrow holds a duration-independent bound")
    void durationIndependenceContrast() {
        double naive5 = partition(SharePolicy.GOSSIP_NAIVE, 5.0).maxAbsDebt();
        double naive10 = partition(SharePolicy.GOSSIP_NAIVE, 10.0).maxAbsDebt();
        double naive20 = partition(SharePolicy.GOSSIP_NAIVE, 20.0).maxAbsDebt();
        // Doubling, then quadrupling, the split roughly scales the debt: no finite, duration-independent bound.
        assertTrue(naive10 >= 1.8 * naive5, "naive debt must grow with duration (" + naive5 + " -> " + naive10 + ")");
        assertTrue(naive20 >= 1.8 * naive10, "naive debt keeps growing (" + naive10 + " -> " + naive20 + ")");

        // Escrow's conserved rights give a hard envelope that does not grow with the partition duration.
        double escrow5 = partition(SharePolicy.ESCROW, 5.0).maxAbsDebt();
        double escrow20 = partition(SharePolicy.ESCROW, 20.0).maxAbsDebt();
        double envelope = N * BURST;
        assertTrue(escrow5 <= envelope, "escrow debt within envelope " + envelope + ", was " + escrow5);
        assertTrue(escrow20 <= envelope, "escrow debt within envelope " + envelope + ", was " + escrow20);
        assertTrue(escrow20 <= escrow5 + 1.0, "escrow envelope must be duration-independent");
    }

    // ---- A2: lying node — robust vs. naive aggregation ------------------------------------------

    @Test
    @DisplayName("A2: a liar inflating demand starves honest gateways under naive aggregation, not under robust")
    void robustAggregationResistsDemandInflation() {
        List<Arrival> trace = Workload.uniform(N, 1, 1.5 * R, 1.0, 10.0);

        // Node 1 lies, reporting 10x its true demand to grab quota; node 0 is honest.
        GossipBus naiveBus = new GossipBus(N).liars(10.0, 1.0, 1);
        RunResult naive = new ClusterSim(
                new Config(N, 1, R, BURST, 0.1, 2.0, 10.0, false, SharePolicy.GOSSIP_NAIVE, naiveBus, trace)).run();

        GossipBus robustBus = new GossipBus(N).liars(10.0, 1.0, 1);
        RunResult robust = new ClusterSim(
                new Config(N, 1, R, BURST, 0.1, 2.0, 10.0, true, SharePolicy.GOSSIP_NAIVE, robustBus, trace)).run();

        double honestNaive = naive.admittedPerNode()[0];
        double honestRobust = robust.admittedPerNode()[0];
        // Robust aggregation (bounded per-node contribution) restores the honest gateway's share substantially.
        assertTrue(honestRobust > 2.0 * honestNaive,
                "robust aggregation should protect the honest gateway (naive=" + honestNaive
                        + ", robust=" + honestRobust + ")");
        // Both keep the global invariant — shares still sum to R, so neither over-admits beyond burst-order.
        // This is the point: inflating demand steals fairness, it does not break the global budget the way a
        // sustained partition does (contrast the ~500 debt in durationIndependenceContrast).
        assertTrue(naive.maxAbsDebt() <= N * BURST + 2.0 && robust.maxAbsDebt() <= N * BURST + 2.0,
                "a demand liar steals fairness, not the global budget");
    }

    // ---- Determinism ----------------------------------------------------------------------------

    @Test
    @DisplayName("a fixed scenario replays identically (deterministic, reproducible)")
    void runsAreDeterministic() {
        assertEquals(partition(SharePolicy.TIDE, 5.0).finalDebt(),
                partition(SharePolicy.TIDE, 5.0).finalDebt(),
                "the same scenario must produce the same result");
    }
}
