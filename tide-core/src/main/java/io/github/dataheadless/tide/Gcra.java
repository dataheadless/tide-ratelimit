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

import java.util.concurrent.atomic.AtomicLong;

/**
 * Single-node GCRA (Generic Cell Rate Algorithm) rate-limiter kernel — "Loop A" of the Tide design.
 *
 * <p>GCRA is the virtual-scheduling algorithm from ATM networks. It enforces a sustained rate with a
 * bounded burst using a single piece of state: one {@code long} timestamp (the <em>theoretical arrival
 * time</em>, or TAT). It is exact, O(1), allocation-free on the hot path, and can express fixed-window,
 * sliding-window, and token-bucket behaviour purely through its burst parameter.
 *
 * <p>This class is the foundation Tide builds on. On its own it is a correct, thread-safe, single-process
 * limiter. The distributed behaviour (demand-proportional shares across nodes, the amortized credit ledger,
 * and the AIMD health governor) lives in higher layers and feeds this kernel a debt-corrected refill rate.
 *
 * <p><strong>Cost units.</strong> Every admission is measured in cost units, not request count. A cheap call
 * might cost {@code 1.0}; an expensive one {@code 25.0}. {@code rate} and {@code burst} are both expressed in
 * those same units ({@code rate} = units per second, {@code burst} = units that may arrive at once).
 *
 * <p><strong>Thread safety.</strong> A single instance may be shared across threads; admission uses a
 * lock-free compare-and-set loop and allocates nothing.
 *
 * <pre>{@code
 * Gcra limiter = new Gcra(100.0, 20.0);   // 100 cost-units/sec, tolerate a burst of 20
 * if (limiter.allow(1.0)) {
 *     // serve the request
 * } else {
 *     // reject: 429 Too Many Requests
 * }
 * }</pre>
 */
public final class Gcra {

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    /**
     * Sentinel for "no arrival has been seen yet", used by {@link #tatNanos()} and accepted by the
     * state-carrying constructor {@link #Gcra(double, double, long)}.
     */
    public static final long UNINITIALIZED = Long.MIN_VALUE;

    /** Nanoseconds required to "earn" one cost unit (the emission interval, scaled per unit). */
    private final double nanosPerUnit;

    /** Burst tolerance L, in nanoseconds: how far ahead of now the TAT may run. */
    private final long toleranceNanos;

    /** Theoretical arrival time, in {@link System#nanoTime()} units. {@link #UNINITIALIZED} until first use. */
    private final AtomicLong tat = new AtomicLong(UNINITIALIZED);

    /**
     * Creates a limiter.
     *
     * @param ratePerSecond sustained admission rate in cost units per second; must be &gt; 0
     * @param burst          burst tolerance in cost units; must be &ge; 1
     * @throws IllegalArgumentException if either argument is out of range
     */
    public Gcra(double ratePerSecond, double burst) {
        if (!(ratePerSecond > 0) || Double.isInfinite(ratePerSecond)) {
            throw new IllegalArgumentException("ratePerSecond must be a finite value > 0, was " + ratePerSecond);
        }
        if (!(burst >= 1)) {
            throw new IllegalArgumentException("burst must be >= 1, was " + burst);
        }
        this.nanosPerUnit = NANOS_PER_SECOND / ratePerSecond;
        this.toleranceNanos = (long) (burst * nanosPerUnit);
    }

    /**
     * Creates a limiter that resumes from a previously captured virtual-scheduler state.
     *
     * <p>The theoretical arrival time (TAT) is an absolute point on the monotonic clock, independent of the
     * rate, so it carries over cleanly when a node <em>resizes</em> its allocation — for example when a
     * distributed share or a debt-corrected refill rate changes between control epochs. Passing
     * {@link #UNINITIALIZED} is equivalent to the two-argument constructor (start fresh).
     *
     * @param ratePerSecond  sustained admission rate in cost units per second; must be &gt; 0
     * @param burst          burst tolerance in cost units; must be &ge; 1
     * @param initialTatNanos a TAT captured from {@link #tatNanos()}, or {@link #UNINITIALIZED} to start fresh
     * @throws IllegalArgumentException if {@code ratePerSecond} or {@code burst} is out of range
     */
    public Gcra(double ratePerSecond, double burst, long initialTatNanos) {
        this(ratePerSecond, burst);
        this.tat.set(initialTatNanos);
    }

    /**
     * Returns the current theoretical arrival time in {@link System#nanoTime()} units, or
     * {@link #UNINITIALIZED} if no arrival has been admitted yet. Feed it to
     * {@link #Gcra(double, double, long)} to resume an equivalent limiter at a different rate or burst.
     *
     * @return the TAT, or {@link #UNINITIALIZED}
     */
    public long tatNanos() {
        return tat.get();
    }

    /**
     * Attempts to admit a request of the given cost, using the current clock.
     *
     * @param cost the request's cost in units; must be &gt; 0
     * @return {@code true} if admitted, {@code false} if it would exceed the limit
     */
    public boolean allow(double cost) {
        return allowAt(cost, System.nanoTime());
    }

    /**
     * Deterministic core of {@link #allow(double)}, taking an explicit clock reading.
     *
     * <p>Exposed so tests (and the simulator) can drive admission against a virtual clock without
     * depending on wall time. {@code now} must be monotonic across calls on the same instance, exactly
     * as {@link System#nanoTime()} guarantees.
     *
     * @param cost the request's cost in units; must be &gt; 0
     * @param now  a monotonic nanosecond clock reading (as from {@link System#nanoTime()})
     * @return {@code true} if admitted, {@code false} if it would exceed the limit
     */
    public boolean allowAt(double cost, long now) {
        if (!(cost > 0) || Double.isInfinite(cost)) {
            throw new IllegalArgumentException("cost must be a finite value > 0, was " + cost);
        }
        long increment = (long) (cost * nanosPerUnit);
        for (;;) {
            long prev = tat.get();
            long base = (prev == UNINITIALIZED) ? now : Math.max(prev, now);
            // If the virtual clock has run too far ahead of real time, the burst budget is spent.
            if (base - now > toleranceNanos) {
                return false;
            }
            long next = base + increment;
            if (tat.compareAndSet(prev, next)) {
                return true;
            }
            // Another thread advanced the TAT first; retry with the fresh value.
        }
    }

    /**
     * Returns the number of nanoseconds a caller should wait before a unit-cost request would be admitted,
     * or {@code 0} if one would be admitted now. Useful for a {@code Retry-After} hint.
     *
     * @param now a monotonic nanosecond clock reading
     * @return non-negative nanoseconds to wait
     */
    public long retryAfterNanos(long now) {
        long prev = tat.get();
        if (prev == UNINITIALIZED) {
            return 0L;
        }
        long waitNanos = (prev - now) - toleranceNanos;
        return Math.max(0L, waitNanos);
    }
}
