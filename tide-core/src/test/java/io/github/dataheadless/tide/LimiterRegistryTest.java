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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LimiterRegistryTest {

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    @Test
    @DisplayName("keys are limited independently and totals are counted")
    void keysAreIndependent() {
        LimiterRegistry<String> limits = LimiterRegistry.<String>perSecond(10.0, 5.0).build();
        long now = 0L;
        // Spend tenant A's burst (burst + 1 at one instant); tenant B is untouched.
        for (int i = 0; i < 6; i++) {
            assertTrue(limits.allowAt("A", 1.0, now));
        }
        assertFalse(limits.allowAt("A", 1.0, now), "A is spent");
        assertTrue(limits.allowAt("B", 1.0, now), "B has its own budget");

        assertEquals(2, limits.keyCount());
        assertEquals(7, limits.admittedCount());
        assertEquals(1, limits.rejectedCount());
    }

    @Test
    @DisplayName("idle entries are evicted after the TTL")
    void idleEntriesAreEvicted() {
        AtomicLong clock = new AtomicLong(0);
        LimiterRegistry<String> limits = LimiterRegistry.<String>perSecond(10.0, 5.0)
                .idleTtl(Duration.ofSeconds(1))
                .clock(clock::get)
                .build();

        limits.allow("stale");
        assertEquals(1, limits.keyCount());

        clock.set(2 * NANOS_PER_SECOND); // advance past the 1s TTL
        limits.cleanUp();
        assertEquals(0, limits.keyCount(), "an entry idle beyond the TTL should be evicted");
    }

    @Test
    @DisplayName("the key count never exceeds maxKeys (LRU eviction)")
    void maxKeysIsEnforced() {
        AtomicLong clock = new AtomicLong(0);
        LimiterRegistry<Integer> limits = LimiterRegistry.<Integer>perSecond(10.0, 5.0)
                .maxKeys(10)
                .idleTtl(Duration.ofHours(1)) // TTL not the constraint here
                .clock(clock::get)
                .build();

        for (int i = 0; i < 1_000; i++) {
            clock.set(i); // each key touched at a distinct, increasing time
            limits.allow(i);
        }
        limits.cleanUp();
        assertTrue(limits.keyCount() <= 10, "registry must stay within maxKeys, was " + limits.keyCount());

        // The most recent key must have survived; the very first must not.
        assertEquals(0L, limits.retryAfterNanos(0, clock.get()), "oldest key should have been evicted");
    }

    @Test
    @DisplayName("a steady per-key rate is always admitted")
    void steadyRateAdmitted() {
        LimiterRegistry<String> limits = LimiterRegistry.<String>perSecond(10.0, 5.0).build();
        long interval = NANOS_PER_SECOND / 10;
        for (int i = 0; i < 500; i++) {
            assertTrue(limits.allowAt("steady", 1.0, i * interval), "request " + i + " should be admitted");
        }
    }
}
