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

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic fluid model of the repayable error ledger — the repayment half of the guarantee
 * (see {@code docs/TIDE-Research-Paper.md} §3.2 and §4, and {@code docs/SIMULATION.md}).
 *
 * <p>This is a faithful Java port of the preprint's reference experiment (Appendix A). It omits discrete
 * admissions and bursts and tracks only the aggregate debt {@code E = admitted − target}. A disturbance
 * injects excess admission for a window; after reconciliation, the integral controller reduces admission by
 * {@code gain · max(0, debt)}, optionally capped by available demand and clipped at zero.
 *
 * <p>In the unclipped operating region this reduces to the recurrence {@code E_{j+1} = (1 − gain·Δ)·E_j}
 * (with Δ = 1 tick here), which converges for {@code 0 < gain·Δ < 2} and decays monotonically for
 * {@code 0 < gain·Δ < 1}.
 *
 * <p>The guarantee this model illustrates is <em>conditional</em>: it describes repayment <em>after</em> an
 * exact reconciliation. It says nothing about how much debt accrues <em>during</em> isolation — that is the
 * separate concern modelled by {@link PartitionModel}.
 */
public final class FluidLedger {

    private FluidLedger() {
    }

    /** One tick of the model. {@code admittedPrevTick} is the admission over the interval ending at {@code time}. */
    public record Tick(int time, double debt, double admittedPrevTick) {
    }

    /**
     * Parameters of a run. Defaults match the preprint: target 100, a disturbance of 160 over ticks [5, 15),
     * 45 ticks total, demand after reconciliation effectively unlimited (200).
     */
    public record Params(
            double target,
            double disturbanceRate,
            int disturbanceStart,
            int disturbanceEnd,
            int ticks,
            double gain,
            double demandAfter) {

        /** The preprint's experiment defaults. */
        public static Params preprint(double gain, double demandAfter) {
            return new Params(100.0, 160.0, 5, 15, 45, gain, demandAfter);
        }
    }

    /**
     * Runs the model and returns the full series, starting with {@code (time=0, debt=0)}.
     *
     * @param p the run parameters
     * @return the tick-by-tick series
     */
    public static List<Tick> run(Params p) {
        List<Tick> out = new ArrayList<>(p.ticks() + 1);
        double debt = 0.0;
        out.add(new Tick(0, debt, Double.NaN));
        for (int tick = 0; tick < p.ticks(); tick++) {
            double admitted;
            if (tick < p.disturbanceStart()) {
                admitted = p.target();
            } else if (tick < p.disturbanceEnd()) {
                admitted = p.disturbanceRate();
            } else {
                double corrected = Math.max(0.0, p.target() - p.gain() * Math.max(0.0, debt));
                admitted = Math.min(p.demandAfter(), corrected);
            }
            debt += admitted - p.target();
            out.add(new Tick(tick + 1, debt, admitted));
        }
        return out;
    }

    /** Convenience: the debt at a given number of seconds after reconciliation (the disturbance end). */
    public static double debtAfterReconciliation(List<Tick> series, Params p, int secondsAfter) {
        int time = p.disturbanceEnd() + secondsAfter;
        return series.get(time).debt();
    }

    /** The maximum debt reached across the run (the peak overshoot). */
    public static double peakDebt(List<Tick> series) {
        double peak = 0.0;
        for (Tick t : series) {
            peak = Math.max(peak, t.debt());
        }
        return peak;
    }
}
