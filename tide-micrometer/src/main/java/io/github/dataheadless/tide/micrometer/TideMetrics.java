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

import io.github.dataheadless.tide.LimiterRegistry;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.Objects;

/**
 * Binds a Tide {@link LimiterRegistry} to Micrometer, so admission behaviour shows up in Prometheus, Datadog,
 * CloudWatch, or any other Micrometer backend without touching the hot path.
 *
 * <p>The design treats "how much the limiter is rejecting" and "how many keys it tracks" as first-class
 * operational signals, so three meters are published:
 *
 * <ul>
 *   <li>{@code tide.limiter.admitted} — counter, total admitted requests;</li>
 *   <li>{@code tide.limiter.rejected} — counter, total rejected requests;</li>
 *   <li>{@code tide.limiter.keys} — gauge, keys currently tracked (watch it against {@code maxKeys}).</li>
 * </ul>
 *
 * <p>Register it once, after building the registry:
 *
 * <pre>{@code
 * LimiterRegistry<String> limits = LimiterRegistry.perSecond(100.0, 20.0).build();
 * new TideMetrics(limits).bindTo(meterRegistry);
 * }</pre>
 */
public final class TideMetrics implements MeterBinder {

    private final LimiterRegistry<?> registry;
    private final String prefix;
    private final Tags tags;

    /** Binds the given registry with the default {@code tide.limiter} prefix and no extra tags. */
    public TideMetrics(LimiterRegistry<?> registry) {
        this(registry, "tide.limiter", Tags.empty());
    }

    /**
     * Binds the given registry with a custom meter-name prefix and tags (for example a {@code limiter} tag
     * distinguishing several registries in one process).
     */
    public TideMetrics(LimiterRegistry<?> registry, String prefix, Tags tags) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.prefix = Objects.requireNonNull(prefix, "prefix");
        this.tags = Objects.requireNonNull(tags, "tags");
    }

    @Override
    public void bindTo(MeterRegistry meterRegistry) {
        FunctionCounter.builder(prefix + ".admitted", registry, r -> r.admittedCount())
                .description("Requests admitted by the limiter")
                .tags(tags)
                .register(meterRegistry);
        FunctionCounter.builder(prefix + ".rejected", registry, r -> r.rejectedCount())
                .description("Requests rejected by the limiter")
                .tags(tags)
                .register(meterRegistry);
        Gauge.builder(prefix + ".keys", registry, LimiterRegistry::keyCount)
                .description("Keys currently tracked by the limiter")
                .tags(tags)
                .register(meterRegistry);
    }
}
