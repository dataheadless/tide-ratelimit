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
package io.github.dataheadless.tide.bench;

import io.github.dataheadless.tide.Gcra;
import io.github.dataheadless.tide.LimiterRegistry;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/**
 * Microbenchmarks that turn the kernel's "O(1), allocation-free" claim from an assertion into a number.
 *
 * <p>Run:
 * <pre>{@code
 *   mvn -q -pl tide-bench -am package
 *   java -jar tide-bench/target/benchmarks.jar -prof gc
 * }</pre>
 *
 * <p>The {@code -prof gc} profiler reports allocation rate; the hot path should show {@code ~0 B/op}.
 * {@link #gcraAllow} measures the single-node kernel; {@link #registryAllow} adds the concurrent map lookup
 * under contention (set via {@link Threads}).
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
@State(Scope.Benchmark)
public class LimiterBenchmark {

    private Gcra gcra;
    private LimiterRegistry<Integer> registry;

    /** Number of distinct keys exercised in the registry benchmark. */
    @Param({"1000"})
    private int keys;

    @Setup
    public void setup() {
        // Rate far above the benchmark's call rate, so admission is the common (admit) path, not throttling.
        gcra = new Gcra(1e9, 1000.0);
        registry = LimiterRegistry.<Integer>perSecond(1e9, 1000.0).maxKeys(keys * 2).build();
    }

    @Benchmark
    @Threads(1)
    public boolean gcraAllow() {
        return gcra.allow(1.0);
    }

    @Benchmark
    @Threads(4)
    public void registryAllow(Blackhole bh) {
        // Spread across keys using a cheap per-invocation pseudo-identity.
        int key = (int) (System.nanoTime() % keys);
        bh.consume(registry.allow(key));
    }
}
