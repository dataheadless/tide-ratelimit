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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ResizableLimiterTest {

    /** Admits unit-cost requests at a fixed instant until the first rejection; returns how many were admitted. */
    private static int drainBurst(ResizableLimiter lim, long now) {
        int admitted = 0;
        while (lim.allowAt(1.0, now) && admitted < 1000) {
            admitted++;
        }
        return admitted;
    }

    @Test
    @DisplayName("a non-positive initial rate starts throttled and admits nothing")
    void throttledStart() {
        ResizableLimiter lim = new ResizableLimiter(0.0, 20.0);
        assertTrue(lim.isThrottled());
        assertFalse(lim.allowAt(1.0, 0L));
        assertEquals(0.0, lim.rate());
    }

    @Test
    @DisplayName("resizing to a non-positive rate throttles; resizing back restores admission")
    void throttleThenRestore() {
        ResizableLimiter lim = new ResizableLimiter(100.0, 20.0);
        lim.resizeAt(0.0, 0L);
        assertTrue(lim.isThrottled());
        assertFalse(lim.allowAt(1.0, 0L));

        lim.resizeAt(100.0, 1_000_000_000L);
        assertFalse(lim.isThrottled());
        assertTrue(lim.allowAt(1.0, 1_000_000_000L));
    }

    @Test
    @DisplayName("a resize does not hand back a burst: a spent limiter stays spent across a rate change")
    void resizePreservesSpentBurst() {
        long t0 = 0L;
        ResizableLimiter spent = new ResizableLimiter(10.0, 20.0);
        drainBurst(spent, t0); // fully spend the burst at t0

        // A fresh limiter at the new rate would admit a full burst; the resized-from-spent one must not.
        ResizableLimiter fresh = new ResizableLimiter(100.0, 20.0);
        int freshAdmits = drainBurst(fresh, t0);

        spent.resizeAt(100.0, t0);
        int resizedAdmits = drainBurst(spent, t0);

        assertTrue(freshAdmits >= 15, "fresh limiter should grant ~the full burst, got " + freshAdmits);
        assertTrue(resizedAdmits <= 1, "spent limiter must not regain a burst on resize, got " + resizedAdmits);
    }

    @Test
    @DisplayName("resizing DOWN to a tiny rate does not create phantom credit (the runaway-debt guard)")
    void resizeDownDoesNotCreatePhantomBurst() {
        long t0 = 0L;
        ResizableLimiter lim = new ResizableLimiter(100.0, 20.0);
        drainBurst(lim, t0); // spent

        // A tiny rate means a huge tolerance window; carrying the raw TAT would bank seconds of phantom credit.
        lim.resizeAt(0.001, t0);
        int admits = drainBurst(lim, t0);
        assertTrue(admits <= 1, "tiny-rate resize must not grant a phantom burst, got " + admits);
    }

    @Test
    @DisplayName("a full burst is preserved across a rate change when the limiter was idle")
    void resizePreservesFullBurst() {
        long t0 = 0L;
        ResizableLimiter idle = new ResizableLimiter(10.0, 20.0); // never used ⇒ full burst available
        idle.resizeAt(100.0, t0);
        int admits = drainBurst(idle, t0);
        assertTrue(admits >= 15, "an idle limiter should keep its full burst across a resize, got " + admits);
    }
}
