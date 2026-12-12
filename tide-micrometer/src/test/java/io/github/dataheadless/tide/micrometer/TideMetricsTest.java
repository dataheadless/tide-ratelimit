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
package io.github.dataheadless.tide.micrometer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.dataheadless.tide.LimiterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TideMetricsTest {

    @Test
    @DisplayName("publishes admitted, rejected, and key-count meters that track the registry")
    void publishesMeters() {
        LimiterRegistry<String> limits = LimiterRegistry.<String>perSecond(10.0, 5.0).build();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        new TideMetrics(limits).bindTo(meters);

        long now = 0L;
        for (int i = 0; i < 6; i++) {
            limits.allowAt("A", 1.0, now); // burst + 1 admitted
        }
        limits.allowAt("A", 1.0, now); // 1 rejected

        assertEquals(6.0, meters.get("tide.limiter.admitted").functionCounter().count());
        assertEquals(1.0, meters.get("tide.limiter.rejected").functionCounter().count());
        assertEquals(1.0, meters.get("tide.limiter.keys").gauge().value());
    }

    @Test
    @DisplayName("honours a custom prefix and tags")
    void honoursPrefixAndTags() {
        LimiterRegistry<String> limits = LimiterRegistry.<String>perSecond(10.0, 5.0).build();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        new TideMetrics(limits, "api.rl", Tags.of("tier", "public")).bindTo(meters);

        assertEquals(0.0, meters.get("api.rl.admitted").tags("tier", "public").functionCounter().count());
    }
}
