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
 * The TIDE-BQ consumption-debt recovery models — the three curves of the paper's Figure 2
 * (see {@code docs/papers/tide-bq/README.md} §6 and Theorem 4).
 *
 * <p>After a disturbance leaves cumulative debt {@code D0} at reconciliation time, a controller reduces future
 * issuance to repay it. Three idealizations:
 *
 * <ol>
 *   <li><b>Proportional fluid controller:</b> admission rate {@code max(0, R − D/H)} with time constant
 *       {@code H}. In the unclipped regime ({@code D0 ≤ R·H}) debt decays as {@code D(t) = D0·e^{−t/H}} and
 *       reaches a tolerance fraction in finite time, approaching zero asymptotically.</li>
 *   <li><b>Fixed withholding (ideal fluid):</b> a constant withheld fraction {@code ρ} gives
 *       {@code D(t) = max(0, D0 − ρ·R·t)}, clearing exactly at {@code D0 / (ρ·R)}.</li>
 *   <li><b>Robust upper envelope with residual rights:</b> accounting for outstanding issued rights
 *       {@code L} and a batch allowance {@code μr}, Theorem 4 bounds debt by
 *       {@code max(0, D0 + L + μr − ρ·R·t)}, clearing by {@code (D0 + L + μr) / (ρ·R)}.</li>
 * </ol>
 *
 * <p>For the paper's Figure 2 ({@code R = 10,000}, {@code D0 = 100,000}, {@code H = 10}, {@code ρ = 0.2},
 * {@code L + μr = 20,000}) these give ~46.1 s to 1%, 50 s exact clearance, and a 60 s robust bound.
 */
public final class RecoveryModel {

    private RecoveryModel() {
    }

    // ---- Proportional fluid controller ---------------------------------------------------------

    /** Debt {@code D0·e^{−t/H}} (valid in the unclipped regime {@code D0 ≤ R·H}). */
    public static double proportionalDebt(double d0, double timeConstantH, double t) {
        requirePositive(timeConstantH, "timeConstantH");
        requireNonNegative(t, "t");
        return d0 * Math.exp(-t / timeConstantH);
    }

    /** Time to reach {@code tolFraction · D0}: {@code H·ln(1/tolFraction)}. */
    public static double proportionalToleranceTime(double timeConstantH, double tolFraction) {
        requirePositive(timeConstantH, "timeConstantH");
        if (!(tolFraction > 0 && tolFraction < 1)) {
            throw new IllegalArgumentException("tolFraction must be in (0, 1)");
        }
        return timeConstantH * Math.log(1.0 / tolFraction);
    }

    // ---- Fixed withholding ----------------------------------------------------------------------

    /** Debt {@code max(0, D0 − ρ·R·t)}. */
    public static double fixedWithholdingDebt(double d0, double rho, double ratePerSecond, double t) {
        requireRho(rho);
        requirePositive(ratePerSecond, "ratePerSecond");
        requireNonNegative(t, "t");
        return Math.max(0.0, d0 - rho * ratePerSecond * t);
    }

    /** Exact clearance time {@code D0 / (ρ·R)}. */
    public static double fixedWithholdingClearTime(double d0, double rho, double ratePerSecond) {
        requireRho(rho);
        requirePositive(ratePerSecond, "ratePerSecond");
        return d0 / (rho * ratePerSecond);
    }

    // ---- Robust envelope with outstanding rights (Theorem 4) ------------------------------------

    /** Upper envelope {@code max(0, D0 + outstanding − ρ·R·t)}. */
    public static double robustEnvelope(double d0, double outstanding, double rho, double ratePerSecond, double t) {
        requireNonNegative(outstanding, "outstanding");
        requireRho(rho);
        requirePositive(ratePerSecond, "ratePerSecond");
        requireNonNegative(t, "t");
        return Math.max(0.0, d0 + outstanding - rho * ratePerSecond * t);
    }

    /** Clearance time of the robust envelope {@code (D0 + outstanding) / (ρ·R)}. */
    public static double robustEnvelopeClearTime(double d0, double outstanding, double rho, double ratePerSecond) {
        requireNonNegative(outstanding, "outstanding");
        requireRho(rho);
        requirePositive(ratePerSecond, "ratePerSecond");
        return (d0 + outstanding) / (rho * ratePerSecond);
    }

    // ---- guards ---------------------------------------------------------------------------------

    private static void requireRho(double rho) {
        if (!(rho > 0 && rho <= 1)) {
            throw new IllegalArgumentException("rho must be in (0, 1]");
        }
    }

    private static void requirePositive(double v, String name) {
        if (!(v > 0)) {
            throw new IllegalArgumentException(name + " must be > 0");
        }
    }

    private static void requireNonNegative(double v, String name) {
        if (!(v >= 0)) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
    }
}
