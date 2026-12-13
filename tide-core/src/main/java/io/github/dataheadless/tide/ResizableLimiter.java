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

/**
 * A {@link Gcra} whose admission rate can change between control epochs without granting a spurious burst — the
 * primitive a distributed node needs when its {@link ShareController}-computed share rises or falls each tick.
 *
 * <h2>Why a plain resize is wrong</h2>
 *
 * <p>GCRA's state is one absolute timestamp, the theoretical arrival time (TAT), which sits up to one burst
 * tolerance {@code L = burst / rate} ahead of now. {@code L} is <em>rate-relative</em>: halving the rate
 * doubles it. So carrying the raw TAT across a rate change silently rescales the remaining burst — and at a
 * tiny rate the tolerance balloons to seconds, letting a node bank enormous phantom credit (the "runaway debt"
 * failure the simulator hit). Starting fresh each epoch is the opposite error: it hands back a full burst on
 * every resize.
 *
 * <p>This class carries the <strong>burst fill fraction</strong> instead — how far the TAT sits through the
 * tolerance window, from {@code 0.0} (full burst available) to {@code 1.0} (burst spent). That fraction is
 * dimensionless, so it survives an arbitrary rate change: the new TAT is placed the same fraction through the
 * <em>new</em> tolerance. When the rate is unchanged, the exact TAT is carried so a long run of constant shares
 * is perfectly conservative (no per-epoch rounding leak). This is exactly the resize the multi-node simulator
 * uses and its partition/repayment tests validate.
 *
 * <h2>Throttling</h2>
 *
 * <p>A non-positive rate means "admit nothing this epoch" — the {@link ShareController} returns one when a node
 * in debt must fully throttle to repay. In that state {@link #allowAt} rejects everything and the burst is
 * recorded as spent, so the next positive resize does not hand back a free burst.
 *
 * <p><strong>Thread safety.</strong> The request path ({@link #allowAt}) is lock-free against a volatile kernel
 * reference; {@link #resizeAt} is synchronized. A resize concurrent with admissions may lose at most the sub-
 * epoch burst motion between the fill capture and the swap, which is immaterial at epoch granularity.
 */
public final class ResizableLimiter {

    private static final double NANOS_PER_SECOND = 1_000_000_000.0;

    private final double burst;

    /** The live kernel, or {@code null} while throttled (rate &le; 0). Volatile for the lock-free read path. */
    private volatile Gcra gcra;

    /** The rate the live kernel runs at, or {@code 0} while throttled. */
    private double currentRate;

    /** Burst fill at the last resize: {@code 0} = full burst available, {@code 1} = spent. */
    private double spentFraction;

    /**
     * Creates a limiter at an initial rate.
     *
     * @param initialRate starting admission rate in cost units per second; a non-positive value starts throttled
     * @param burst       burst tolerance in cost units; must be &ge; 1
     * @throws IllegalArgumentException if {@code burst < 1}
     */
    public ResizableLimiter(double initialRate, double burst) {
        if (!(burst >= 1)) {
            throw new IllegalArgumentException("burst must be >= 1, was " + burst);
        }
        this.burst = burst;
        if (initialRate > 0) {
            this.gcra = new Gcra(initialRate, burst);
            this.currentRate = initialRate;
            this.spentFraction = 0.0;
        } else {
            this.gcra = null;
            this.currentRate = 0.0;
            this.spentFraction = 1.0;
        }
    }

    /**
     * Attempts to admit a request at an explicit clock reading.
     *
     * @param cost the request's cost in units; must be &gt; 0
     * @param now  a monotonic nanosecond clock reading (as from {@link System#nanoTime()})
     * @return {@code true} if admitted, {@code false} if throttled or over the limit
     */
    public boolean allowAt(double cost, long now) {
        Gcra k = gcra;
        return k != null && k.allowAt(cost, now);
    }

    /** Attempts to admit a request of the given cost using the system clock. */
    public boolean allow(double cost) {
        return allowAt(cost, System.nanoTime());
    }

    /**
     * Changes the admission rate for the next epoch, preserving the current burst fill. Captures how spent the
     * burst is at {@code nowNanos} under the old rate, then rebuilds the kernel so the TAT sits the same
     * fraction through the new tolerance window.
     *
     * @param newRate  the new admission rate in cost units per second; non-positive fully throttles this epoch
     * @param nowNanos the epoch boundary clock reading, in {@link System#nanoTime()} units
     */
    public synchronized void resizeAt(double newRate, long nowNanos) {
        long carriedTat = captureFill(nowNanos);

        if (newRate > 0) {
            long newTat;
            if (currentRate > 0 && Math.abs(newRate - currentRate) <= 1e-9 * Math.max(1.0, newRate)) {
                // Rate unchanged: carry the exact scheduler state (no rounding leak over a constant stretch).
                newTat = carriedTat;
            } else {
                long newToleranceNanos = (long) (burst * NANOS_PER_SECOND / newRate);
                newTat = nowNanos + (long) (spentFraction * newToleranceNanos);
            }
            this.gcra = new Gcra(newRate, burst, newTat);
            this.currentRate = newRate;
        } else {
            // Throttle: admit nothing, and record the burst as fully spent so no free burst is handed back.
            this.gcra = null;
            this.currentRate = 0.0;
            this.spentFraction = 1.0;
        }
    }

    /** Captures the live kernel's burst fill at {@code nowNanos}, updating {@link #spentFraction}; returns its TAT. */
    private long captureFill(long nowNanos) {
        Gcra k = gcra;
        if (k == null || currentRate <= 0) {
            this.spentFraction = 1.0;
            return Gcra.UNINITIALIZED;
        }
        long tat = k.tatNanos();
        double toleranceNanos = burst * NANOS_PER_SECOND / currentRate;
        double ahead = tat == Gcra.UNINITIALIZED ? 0.0 : (tat - nowNanos);
        this.spentFraction = Math.max(0.0, Math.min(1.0, ahead / toleranceNanos));
        return tat;
    }

    /** The rate the limiter is currently admitting at; {@code 0} while throttled. */
    public double rate() {
        return currentRate;
    }

    /** Whether the limiter is currently throttled (admitting nothing). */
    public boolean isThrottled() {
        return gcra == null;
    }
}
