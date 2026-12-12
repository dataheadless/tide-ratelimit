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
package io.github.dataheadless.tide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dataheadless.tide.ShareController.Aggregation;
import io.github.dataheadless.tide.ShareController.Policy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ShareControllerTest {

    @Test
    @DisplayName("local-static ignores gossip and returns R/nodes")
    void localStatic() {
        ShareController c = ShareController.builder(100.0, Policy.LOCAL_STATIC).nodes(4).build();
        assertEquals(25.0, c.correctedRate(999.0, new double[] {999.0}, 0.0, 0.0), 1e-9);
    }

    @Test
    @DisplayName("demand-proportional splits the target by visible demand")
    void demandProportional() {
        ShareController c = ShareController.builder(100.0, Policy.DEMAND_PROPORTIONAL).build();
        // Two equal-demand peers each get half.
        assertEquals(50.0, c.correctedRate(30.0, new double[] {30.0, 30.0}, 0.0, 0.0), 1e-9);
        // A single isolated peer normalizes to the full target — the partition over-admission mechanism.
        assertEquals(100.0, c.correctedRate(30.0, new double[] {30.0}, 0.0, 0.0), 1e-9);
    }

    @Test
    @DisplayName("ledger correction is subtract-only: debt throttles, credit never boosts above the share")
    void ledgerCorrectionIsSubtractOnly() {
        ShareController c = ShareController.builder(100.0, Policy.LEDGER_CORRECTED).gainK(2.0).build();
        double share = 50.0; // two equal peers

        // In debt (admitted 110 over 1s vs target 100 => E=10): rate = 50 - 2*10/2 = 40.
        assertEquals(40.0, c.correctedRate(30.0, new double[] {30.0, 30.0}, 110.0, 1.0), 1e-9);
        // In credit (E<0): correction clamped to 0, so the node keeps its fair share, never more.
        assertEquals(share, c.correctedRate(30.0, new double[] {30.0, 30.0}, 50.0, 1.0), 1e-9);
    }

    @Test
    @DisplayName("bounded aggregation caps a liar's inflated demand at the target")
    void boundedAggregationResistsInflation() {
        // Both nodes truly demand 100, but node 1 lies and reports 1000 to grab quota.
        double honestDemand = 100.0;
        double[] demands = {100.0, 1000.0};
        ShareController naive = ShareController.builder(100.0, Policy.DEMAND_PROPORTIONAL)
                .aggregation(Aggregation.SUM).build();
        ShareController robust = ShareController.builder(100.0, Policy.DEMAND_PROPORTIONAL)
                .aggregation(Aggregation.BOUNDED).build();

        double honestNaive = naive.correctedRate(honestDemand, demands, 0.0, 0.0);   // 100*100/1100 ≈ 9.09
        double honestRobust = robust.correctedRate(honestDemand, demands, 0.0, 0.0); // clamp both to 100 => 50
        assertTrue(honestRobust > 3.0 * honestNaive,
                "bounded aggregation should protect the honest node (naive=" + honestNaive
                        + ", robust=" + honestRobust + ")");
        assertEquals(50.0, honestRobust, 1e-9);
    }
}
