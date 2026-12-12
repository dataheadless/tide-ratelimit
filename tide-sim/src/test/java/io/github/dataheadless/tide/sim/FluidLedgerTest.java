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

import io.github.dataheadless.tide.sim.FluidLedger.Params;
import io.github.dataheadless.tide.sim.FluidLedger.Tick;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FluidLedgerTest {

    private static final double EPS = 1e-4;

    private static double round2(double x) {
        return Math.round(x * 100.0) / 100.0;
    }

    @Test
    @DisplayName("reproduces the preprint's Table 1 (feedback run) to the published digits")
    void reproducesPreprintTable1() {
        Params p = Params.preprint(0.2, 200.0);
        List<Tick> s = FluidLedger.run(p);

        // "Seconds after reconciliation" -> cumulative error, exactly as published.
        assertEquals(600.00, FluidLedger.debtAfterReconciliation(s, p, 0), EPS);
        assertEquals(204.80, FluidLedger.debtAfterReconciliation(s, p, 5), EPS);
        assertEquals(67.11, round2(FluidLedger.debtAfterReconciliation(s, p, 10)), EPS);
        assertEquals(7.21, round2(FluidLedger.debtAfterReconciliation(s, p, 20)), EPS);
        assertEquals(5.76, round2(FluidLedger.debtAfterReconciliation(s, p, 21)), EPS);
    }

    @Test
    @DisplayName("peak debt is 600 with and without feedback; no-feedback never repays")
    void peakAndNoFeedback() {
        List<Tick> feedback = FluidLedger.run(Params.preprint(0.2, 200.0));
        List<Tick> none = FluidLedger.run(Params.preprint(0.0, 200.0));

        assertEquals(600.0, FluidLedger.peakDebt(feedback), EPS);
        assertEquals(600.0, FluidLedger.peakDebt(none), EPS);

        // Without feedback the debt is stuck at the peak forever.
        Params p = Params.preprint(0.0, 200.0);
        assertEquals(600.0, FluidLedger.debtAfterReconciliation(none, p, 0), EPS);
        assertEquals(600.0, FluidLedger.debtAfterReconciliation(none, p, 10), EPS);
        assertEquals(600.0, FluidLedger.debtAfterReconciliation(none, p, 29), EPS);
    }

    @Test
    @DisplayName("feedback first falls below 1% of the peak after 21 seconds")
    void onePercentAfter21s() {
        Params p = Params.preprint(0.2, 200.0);
        List<Tick> s = FluidLedger.run(p);
        double onePercent = 0.01 * 600.0; // 6.0
        assertTrue(FluidLedger.debtAfterReconciliation(s, p, 20) > onePercent, "still above 1% at 20s");
        assertTrue(FluidLedger.debtAfterReconciliation(s, p, 21) < onePercent, "below 1% by 21s");
    }

    @Test
    @DisplayName("in the unclipped region debt decays geometrically by (1 - K*dt) = 0.8 per tick")
    void geometricDecayInUnclippedRegion() {
        Params p = Params.preprint(0.2, 200.0);
        List<Tick> s = FluidLedger.run(p);
        // From 5s after reconciliation onward the controller is unclipped; ratio should be ~0.8.
        for (int after = 5; after <= 25; after++) {
            double cur = FluidLedger.debtAfterReconciliation(s, p, after);
            double next = FluidLedger.debtAfterReconciliation(s, p, after + 1);
            assertEquals(0.8, next / cur, 1e-9, "decay ratio at " + after + "s");
        }
    }

    @Test
    @DisplayName("repayment accounting is self-consistent: under-admitted work equals debt repaid")
    void repaymentAccounting() {
        Params p = Params.preprint(0.2, 200.0);
        List<Tick> s = FluidLedger.run(p);

        // Sum admissions over the first 10 post-reconciliation ticks (times 16..25).
        double admitted = 0.0;
        for (int time = p.disturbanceEnd() + 1; time <= p.disturbanceEnd() + 10; time++) {
            admitted += s.get(time).admittedPrevTick();
        }
        double target10 = 10 * p.target(); // 1000
        double repaid = FluidLedger.debtAfterReconciliation(s, p, 0)
                - FluidLedger.debtAfterReconciliation(s, p, 10);

        // The model yields admitted = 467.11, repaid = 532.89. They must sum to the 10-tick target.
        assertEquals(467.108864, admitted, 1e-5);
        assertEquals(532.891136, repaid, 1e-5);
        assertEquals(target10, admitted + repaid, 1e-5);
        // NOTE: the preprint's prose (§4) states 533.11 admitted / 466.89 repaid for this interval, which
        // swaps the two quantities relative to its own (correct) Table 1. Flag for a prose fix in the paper.
    }

    @Test
    @DisplayName("with demand capped below the target, raw debt crosses below zero (undersubscription)")
    void demandLimitedCrossesBelowZero() {
        Params p = Params.preprint(0.2, 50.0);
        List<Tick> s = FluidLedger.run(p);
        assertTrue(FluidLedger.debtAfterReconciliation(s, p, 10) < 0.0,
                "debt should be negative by 10s after reconciliation when demand is capped at 50");
    }
}
