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

import io.github.dataheadless.tide.sim.PartitionModel.Policy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PartitionModelTest {

    private static final double R = 100.0;
    private static final double EPS = 1e-9;

    @Test
    @DisplayName("naive shares: two isolated gateways admit ~2R, so debt grows linearly without bound")
    void naiveIsUnbounded() {
        assertEquals(2 * R, PartitionModel.aggregateRate(2, R, Policy.NAIVE), EPS);

        double d10 = PartitionModel.debtAfterIsolation(2, R, 10, Policy.NAIVE);
        double d20 = PartitionModel.debtAfterIsolation(2, R, 20, Policy.NAIVE);
        double d100 = PartitionModel.debtAfterIsolation(2, R, 100, Policy.NAIVE);

        assertEquals(1000.0, d10, EPS);     // (2R - R) * 10
        assertEquals(2000.0, d20, EPS);
        assertEquals(10000.0, d100, EPS);
        // Doubling the partition duration doubles the debt: no duration-independent bound.
        assertEquals(2.0, d20 / d10, EPS);
    }

    @Test
    @DisplayName("frozen shares and escrow hold the aggregate at R, so over-admission debt stays zero")
    void frozenAndEscrowAreBounded() {
        for (Policy policy : new Policy[] {Policy.FROZEN, Policy.ESCROW}) {
            assertEquals(R, PartitionModel.aggregateRate(2, R, policy), EPS, policy + " aggregate");
            // Independent of how long the partition lasts.
            assertEquals(0.0, PartitionModel.debtAfterIsolation(2, R, 10, policy), EPS);
            assertEquals(0.0, PartitionModel.debtAfterIsolation(2, R, 100_000, policy), EPS);
        }
    }

    @Test
    @DisplayName("naive debt scales with the gateway count (n-1)")
    void naiveScalesWithFanout() {
        double tau = 10;
        assertEquals(0.0, PartitionModel.debtAfterIsolation(1, R, tau, Policy.NAIVE), EPS);
        assertEquals(1000.0, PartitionModel.debtAfterIsolation(2, R, tau, Policy.NAIVE), EPS);
        assertEquals(2000.0, PartitionModel.debtAfterIsolation(3, R, tau, Policy.NAIVE), EPS);
        assertTrue(PartitionModel.debtAfterIsolation(5, R, tau, Policy.NAIVE)
                > PartitionModel.debtAfterIsolation(3, R, tau, Policy.NAIVE));
    }
}
