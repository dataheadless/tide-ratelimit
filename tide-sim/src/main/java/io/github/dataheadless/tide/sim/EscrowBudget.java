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

/**
 * The TIDE-BQ hard-envelope sizing model (see {@code docs/papers/tide-bq/README.md} §4.2 and §5).
 *
 * <p>TIDE-BQ gets a <em>duration-independent</em> overshoot bound not from the feedback controller but from
 * <strong>escrow</strong>: conserved spending rights are minted at a paced rate and debited at a resource
 * gate, so charged work over any window obeys {@code A(s,t) ≤ G(s,t) + B + Δ} (Theorem 3), regardless of how
 * long a partition lasts and regardless of whether accounting messages are authenticated.
 *
 * <p>This model captures the sizing relationships:
 * <ul>
 *   <li>{@code B} — normal burst allowance (cost units).</li>
 *   <li>{@code Δ} — optional emergency allowance (cost units).</li>
 *   <li>{@code μ} — maximum mint batch size (the pacing allowance).</li>
 *   <li>Outstanding-stock cap {@code C = B + Δ − μ}: issuance is denied once accounted stock would exceed it.</li>
 *   <li>Window overshoot ceiling {@code C + μ = B + Δ}: the most charged work can exceed the integrated
 *       target over any window.</li>
 * </ul>
 *
 * <p>The paper's worked example: {@code R = 10,000} units/s, {@code B = 20,000}, {@code Δ = 10,000},
 * {@code μ = 2,000} gives a stock cap of 28,000 and a 60 s window overshoot of 5% (0.5% over 600 s).
 */
public record EscrowBudget(double ratePerSecond, double burst, double emergency, double mintBatch) {

    public EscrowBudget {
        if (!(ratePerSecond > 0)) {
            throw new IllegalArgumentException("ratePerSecond must be > 0");
        }
        if (burst < 0 || emergency < 0 || mintBatch < 0) {
            throw new IllegalArgumentException("burst, emergency, and mintBatch must be >= 0");
        }
        if (mintBatch > burst + emergency) {
            throw new IllegalArgumentException("mintBatch μ must not exceed B + Δ");
        }
    }

    /** The outstanding-stock cap {@code C = B + Δ − μ}. */
    public double outstandingStockCap() {
        return burst + emergency - mintBatch;
    }

    /** The additive window overshoot ceiling {@code C + μ = B + Δ} (Theorem 3's {@code B + Δ}). */
    public double windowOvershootCeiling() {
        return burst + emergency;
    }

    /**
     * The worst-case fractional overshoot over a window of the given length: {@code (B + Δ) / (R · window)}.
     * It shrinks as the window grows, because the additive ceiling is amortized over more target budget.
     *
     * @param windowSeconds the window length in seconds; must be &gt; 0
     */
    public double windowOvershootFraction(double windowSeconds) {
        if (!(windowSeconds > 0)) {
            throw new IllegalArgumentException("windowSeconds must be > 0");
        }
        return windowOvershootCeiling() / (ratePerSecond * windowSeconds);
    }
}
