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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Reproduces the analytical results of the TIDE-BQ preprint (docs/papers/tide-bq/README.md):
 * the Figure 2 recovery curves (§6, Theorem 4) and the §4.2/§5 escrow sizing example.
 */
class TideBqTest {

    // Figure 2 / sizing parameters, from the paper.
    private static final double R = 10_000.0;
    private static final double B = 20_000.0;
    private static final double DELTA = 10_000.0;
    private static final double MU = 2_000.0;
    private static final double D0 = 100_000.0;
    private static final double H = 10.0;
    private static final double RHO = 0.2;
    private static final double OUTSTANDING = 20_000.0; // L_τ + μ_r

    private static double round2(double x) {
        return Math.round(x * 100.0) / 100.0;
    }

    @Test
    @DisplayName("escrow sizing: stock cap 28,000; window overshoot 5% @ 60s, 0.5% @ 600s")
    void escrowSizingExample() {
        EscrowBudget budget = new EscrowBudget(R, B, DELTA, MU);
        assertEquals(28_000.0, budget.outstandingStockCap(), 1e-9);
        assertEquals(30_000.0, budget.windowOvershootCeiling(), 1e-9); // B + Δ
        assertEquals(0.05, budget.windowOvershootFraction(60), 1e-12);
        assertEquals(0.005, budget.windowOvershootFraction(600), 1e-12);
    }

    @Test
    @DisplayName("Figure 2: proportional control reaches 1% of peak at 10*ln(100) ≈ 46.05 s")
    void proportionalReachesOnePercentAt46s() {
        double t = RecoveryModel.proportionalToleranceTime(H, 0.01);
        assertEquals(46.05, round2(t), 1e-9);
        // At that time the debt is 1% of D0.
        assertEquals(0.01 * D0, RecoveryModel.proportionalDebt(D0, H, t), 1e-6);
        // Precondition for the unclipped closed form: D0 <= R*H (here exactly at the boundary).
        assertTrue(D0 <= R * H + 1e-9);
    }

    @Test
    @DisplayName("Figure 2: fixed withholding clears exactly at 50 s")
    void fixedWithholdingClearsAt50s() {
        assertEquals(50.0, RecoveryModel.fixedWithholdingClearTime(D0, RHO, R), 1e-9);
        assertTrue(RecoveryModel.fixedWithholdingDebt(D0, RHO, R, 49) > 0.0);
        assertEquals(0.0, RecoveryModel.fixedWithholdingDebt(D0, RHO, R, 50), 1e-9);
        assertEquals(0.0, RecoveryModel.fixedWithholdingDebt(D0, RHO, R, 51), 1e-9); // clamped
    }

    @Test
    @DisplayName("Figure 2: robust envelope starts at 120,000 and clears by 60 s")
    void robustEnvelopeClearsAt60s() {
        assertEquals(120_000.0, RecoveryModel.robustEnvelope(D0, OUTSTANDING, RHO, R, 0), 1e-9);
        assertEquals(60.0, RecoveryModel.robustEnvelopeClearTime(D0, OUTSTANDING, RHO, R), 1e-9);
        assertEquals(0.0, RecoveryModel.robustEnvelope(D0, OUTSTANDING, RHO, R, 60), 1e-9);
    }

    @Test
    @DisplayName("the three curves rank as the paper states: 46.05 s < 50 s < 60 s")
    void curvesRankAsPublished() {
        double proportional = RecoveryModel.proportionalToleranceTime(H, 0.01);
        double fixed = RecoveryModel.fixedWithholdingClearTime(D0, RHO, R);
        double robust = RecoveryModel.robustEnvelopeClearTime(D0, OUTSTANDING, RHO, R);
        assertTrue(proportional < fixed, "proportional tolerance before fixed clearance");
        assertTrue(fixed < robust, "fixed clearance before robust bound");
    }
}
