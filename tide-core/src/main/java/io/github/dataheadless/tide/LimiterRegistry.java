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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;

/**
 * A keyed collection of {@link Gcra} limiters — one per tenant, API key, client IP, or any other identity —
 * with a bounded footprint and idle eviction, so a long-tail of keys cannot leak memory.
 *
 * <p>This is the type most applications use directly: a single registry enforces a per-key rate across all
 * request threads. Lookups are lock-free ({@link ConcurrentHashMap}); the per-key admission is the same
 * allocation-free CAS as {@link Gcra}. Admitted/rejected totals are tracked with {@link LongAdder} for cheap,
 * contention-friendly metrics.
 *
 * <p><strong>Footprint.</strong> Two bounds keep the map small: entries idle for longer than {@code idleTtl}
 * are removed, and the map never retains more than {@code maxKeys} entries (the least-recently-used are
 * evicted when it would). Evicting a key discards its limiter state, so a key seen again after eviction starts
 * with a full burst — which is correct, because an evicted key was idle long enough to have refilled anyway.
 *
 * <p><strong>Thread safety.</strong> Fully concurrent. Cleanup is single-flighted (one thread at a time) and
 * runs opportunistically on the calling thread, so there is no background executor to manage.
 *
 * <pre>{@code
 * LimiterRegistry<String> limits = LimiterRegistry.perSecond(100.0, 20.0)   // 100 units/s, burst 20, per key
 *         .maxKeys(100_000)
 *         .idleTtl(Duration.ofMinutes(10))
 *         .build();
 *
 * if (limits.allow(tenantId)) {
 *     // serve
 * } else {
 *     // reject (429); limits.retryAfter(tenantId) gives a hint
 * }
 * }</pre>
 *
 * @param <K> the key type (must have a sound {@code equals}/{@code hashCode})
 */
public final class LimiterRegistry<K> {

    private static final class Holder {
        final Gcra gcra;
        volatile long lastAccessNanos;

        Holder(Gcra gcra, long now) {
            this.gcra = gcra;
            this.lastAccessNanos = now;
        }
    }

    private final double ratePerSecond;
    private final double burst;
    private final int maxKeys;
    private final long idleTtlNanos;
    private final long cleanupIntervalNanos;
    private final LongSupplier clock;

    private final ConcurrentHashMap<K, Holder> map = new ConcurrentHashMap<>();
    private final LongAdder admitted = new LongAdder();
    private final LongAdder rejected = new LongAdder();
    private final AtomicBoolean cleaning = new AtomicBoolean(false);
    private final AtomicLong lastCleanupNanos;

    private LimiterRegistry(Builder<K> b) {
        this.ratePerSecond = b.ratePerSecond;
        this.burst = b.burst;
        this.maxKeys = b.maxKeys;
        this.idleTtlNanos = b.idleTtl.toNanos();
        this.cleanupIntervalNanos = Math.max(1L, b.idleTtl.toNanos() / 8);
        this.clock = b.clock;
        this.lastCleanupNanos = new AtomicLong(clock.getAsLong());
    }

    /** Attempts to admit a unit-cost request for {@code key} using the current clock. */
    public boolean allow(K key) {
        return allow(key, 1.0);
    }

    /** Attempts to admit a request of the given cost for {@code key} using the current clock. */
    public boolean allow(K key, double cost) {
        return allowAt(key, cost, clock.getAsLong());
    }

    /**
     * Deterministic core of {@link #allow(Object, double)}, taking an explicit clock reading (for tests and
     * simulators). {@code now} must be monotonic across calls.
     */
    public boolean allowAt(K key, double cost, long now) {
        Holder h = map.computeIfAbsent(key, k -> new Holder(new Gcra(ratePerSecond, burst), now));
        h.lastAccessNanos = now;
        boolean ok = h.gcra.allowAt(cost, now);
        if (ok) {
            admitted.increment();
        } else {
            rejected.increment();
        }
        maybeCleanup(now);
        return ok;
    }

    /** A {@code Retry-After} hint in nanoseconds for {@code key}, or {@code 0} if it would be admitted now. */
    public long retryAfterNanos(K key, long now) {
        Holder h = map.get(key);
        return h == null ? 0L : h.gcra.retryAfterNanos(now);
    }

    /** The number of keys currently held. */
    public int keyCount() {
        return map.size();
    }

    /** Total requests admitted since construction. */
    public long admittedCount() {
        return admitted.sum();
    }

    /** Total requests rejected since construction. */
    public long rejectedCount() {
        return rejected.sum();
    }

    /** Removes idle entries now and enforces {@code maxKeys}, regardless of the cleanup interval. */
    public void cleanUp() {
        runCleanup(clock.getAsLong());
    }

    private void maybeCleanup(long now) {
        boolean due = now - lastCleanupNanos.get() >= cleanupIntervalNanos || map.size() > maxKeys;
        if (due) {
            runCleanup(now);
        }
    }

    private void runCleanup(long now) {
        if (!cleaning.compareAndSet(false, true)) {
            return; // another thread is cleaning; best-effort is fine
        }
        try {
            lastCleanupNanos.set(now);
            map.entrySet().removeIf(e -> now - e.getValue().lastAccessNanos > idleTtlNanos);
            int overflow = map.size() - maxKeys;
            if (overflow > 0) {
                evictOldest(overflow);
            }
        } finally {
            cleaning.set(false);
        }
    }

    private void evictOldest(int count) {
        List<Map.Entry<K, Holder>> entries = new ArrayList<>(map.entrySet());
        entries.sort((a, b) -> Long.compare(a.getValue().lastAccessNanos, b.getValue().lastAccessNanos));
        for (int i = 0; i < count && i < entries.size(); i++) {
            Map.Entry<K, Holder> victim = entries.get(i);
            // Remove only if still the same (idle) holder, so we never drop a freshly-updated entry.
            map.remove(victim.getKey(), victim.getValue());
        }
    }

    // ---- Builder --------------------------------------------------------------------------------

    /** Starts a builder for a registry admitting {@code ratePerSecond} cost units per second per key. */
    public static <K> Builder<K> perSecond(double ratePerSecond, double burst) {
        return new Builder<>(ratePerSecond, burst);
    }

    /** Fluent configuration for {@link LimiterRegistry}. */
    public static final class Builder<K> {
        private final double ratePerSecond;
        private final double burst;
        private int maxKeys = 1_000_000;
        private Duration idleTtl = Duration.ofMinutes(10);
        private LongSupplier clock = System::nanoTime;

        private Builder(double ratePerSecond, double burst) {
            this.ratePerSecond = ratePerSecond;
            this.burst = burst;
        }

        /** Hard cap on retained keys; the least-recently-used are evicted beyond it. Must be &ge; 1. */
        public Builder<K> maxKeys(int maxKeys) {
            if (maxKeys < 1) {
                throw new IllegalArgumentException("maxKeys must be >= 1");
            }
            this.maxKeys = maxKeys;
            return this;
        }

        /** Entries untouched for longer than this are evicted. Must be positive. */
        public Builder<K> idleTtl(Duration idleTtl) {
            if (idleTtl == null || idleTtl.isNegative() || idleTtl.isZero()) {
                throw new IllegalArgumentException("idleTtl must be positive");
            }
            this.idleTtl = idleTtl;
            return this;
        }

        /** Overrides the clock (nanoseconds, monotonic) — mainly for tests and simulators. */
        public Builder<K> clock(LongSupplier clock) {
            this.clock = clock;
            return this;
        }

        public LimiterRegistry<K> build() {
            return new LimiterRegistry<>(this);
        }
    }
}
