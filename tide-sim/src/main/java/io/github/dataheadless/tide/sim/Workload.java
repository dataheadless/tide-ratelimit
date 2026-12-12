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

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Deterministic trace generators (SIMULATION.md §2, §4). Every generator is seeded, so a fixed seed replays
 * the exact same arrival sequence — a reviewer reproduces every figure with one command.
 *
 * <p>Two arrival processes are offered:
 *
 * <ul>
 *   <li>{@link #uniform} — evenly spaced arrivals. Admission through GCRA is then free of sampling noise, so
 *       the debt curves are clean enough to assert against in tests.</li>
 *   <li>{@link #poisson} — exponential inter-arrival gaps, for realistic burstiness in the plotted datasets.</li>
 * </ul>
 *
 * <p>Both spread load symmetrically across the gateways (round-robin by request), each tenant offering the
 * requested per-node cost rate. Offering <em>more</em> than the target rate is what saturates a gateway, which
 * is the precondition for the partition counterexample: a saturated, isolated gateway normalizes its demand to
 * the full target and over-admits.
 */
public final class Workload {

    private Workload() {
    }

    /** Evenly spaced, noise-free arrivals at {@code perNodeRate} cost units/s on each of {@code nodes} nodes. */
    public static List<Arrival> uniform(int nodes, int tenants, double perNodeRate, double cost,
            double durationSeconds) {
        List<Arrival> out = new ArrayList<>();
        long gapNanos = (long) (1e9 * cost / perNodeRate); // time to offer one request's worth of cost
        long horizon = (long) (durationSeconds * 1e9);
        for (int node = 0; node < nodes; node++) {
            for (int tenant = 0; tenant < tenants; tenant++) {
                for (long t = 0; t < horizon; t += gapNanos) {
                    out.add(new Arrival(t, node, tenant, cost));
                }
            }
        }
        out.sort((a, b) -> Long.compare(a.tNanos(), b.tNanos()));
        return out;
    }

    /** Poisson arrivals (exponential gaps) at {@code perNodeRate} cost units/s on each node, seeded. */
    public static List<Arrival> poisson(long seed, int nodes, int tenants, double perNodeRate, double cost,
            double durationSeconds) {
        Random rng = new Random(seed);
        List<Arrival> out = new ArrayList<>();
        long horizon = (long) (durationSeconds * 1e9);
        double meanGapNanos = 1e9 * cost / perNodeRate;
        for (int node = 0; node < nodes; node++) {
            for (int tenant = 0; tenant < tenants; tenant++) {
                double t = 0;
                while (t < horizon) {
                    out.add(new Arrival((long) t, node, tenant, cost));
                    t += -Math.log(1 - rng.nextDouble()) * meanGapNanos; // exponential inter-arrival
                }
            }
        }
        out.sort((a, b) -> Long.compare(a.tNanos(), b.tNanos()));
        return out;
    }
}
