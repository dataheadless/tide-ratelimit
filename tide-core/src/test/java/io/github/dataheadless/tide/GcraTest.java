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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GcraTest {

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    @Test
    @DisplayName("admits a burst, then rejects once the tolerance is spent")
    void admitsBurstThenRejects() {
        // 10 units/sec => one unit every 100ms; tolerate a burst of 5 units.
        Gcra limiter = new Gcra(10.0, 5.0);
        long t = 0L;

        // GCRA admits burst + 1 at a single instant: the 5 units of tolerance plus the one being emitted.
        int admitted = 0;
        for (int i = 0; i < 6; i++) {
            assertTrue(limiter.allowAt(1.0, t), "unit " + i + " at t=0 should be admitted");
            admitted++;
        }
        assertEquals(6, admitted);

        assertFalse(limiter.allowAt(1.0, t), "the 7th unit at t=0 should be rejected");
    }

    @Test
    @DisplayName("refills over time: one unit becomes available after one interval")
    void refillsOverTime() {
        Gcra limiter = new Gcra(10.0, 5.0);
        for (int i = 0; i < 6; i++) {
            assertTrue(limiter.allowAt(1.0, 0L));
        }
        assertFalse(limiter.allowAt(1.0, 0L), "bucket is spent at t=0");

        long oneInterval = NANOS_PER_SECOND / 10; // 100ms
        assertTrue(limiter.allowAt(1.0, oneInterval), "one unit should refill after one interval");
        assertFalse(limiter.allowAt(1.0, oneInterval), "but only one");
    }

    @Test
    @DisplayName("traffic exactly at the sustained rate is always admitted")
    void sustainedRateAlwaysConforms() {
        Gcra limiter = new Gcra(10.0, 5.0);
        long interval = NANOS_PER_SECOND / 10;
        for (int i = 0; i < 1_000; i++) {
            long now = i * interval;
            assertTrue(limiter.allowAt(1.0, now), "steady-rate request " + i + " should be admitted");
        }
    }

    @Test
    @DisplayName("cost is charged in units: an expensive call consumes more budget")
    void costIsChargedInUnits() {
        Gcra limiter = new Gcra(100.0, 20.0);
        // The first arrival is always admitted; a cost above the burst tolerance leaves no room after it.
        assertTrue(limiter.allowAt(21.0, 0L));
        assertFalse(limiter.allowAt(1.0, 0L), "a cost-21 call (over the 20-unit burst) leaves no budget at t=0");
    }

    @Test
    @DisplayName("retryAfterNanos reports a non-negative wait and zero when idle")
    void retryAfterIsSensible() {
        Gcra limiter = new Gcra(10.0, 5.0);
        assertEquals(0L, limiter.retryAfterNanos(0L), "idle limiter has nothing to wait for");
        for (int i = 0; i < 6; i++) {
            limiter.allowAt(1.0, 0L);
        }
        assertTrue(limiter.retryAfterNanos(0L) > 0L, "spent limiter should report a positive wait");
    }

    @Test
    @DisplayName("invalid configuration and inputs are rejected")
    void rejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> new Gcra(0.0, 5.0));
        assertThrows(IllegalArgumentException.class, () -> new Gcra(-1.0, 5.0));
        assertThrows(IllegalArgumentException.class, () -> new Gcra(10.0, 0.5));
        assertThrows(IllegalArgumentException.class, () -> new Gcra(10.0, 5.0).allowAt(0.0, 0L));
        assertThrows(IllegalArgumentException.class, () -> new Gcra(10.0, 5.0).allowAt(-2.0, 0L));
    }
}
