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

/**
 * One request in a simulator trace: it arrives at gateway {@code node} at virtual time {@code tNanos},
 * belongs to {@code tenant}, and costs {@code cost} units of work.
 *
 * <p>A trace is just a time-ordered sequence of these. The scheduler replays it against the real
 * {@link io.github.dataheadless.tide.Gcra} kernel through {@code allowAt(cost, now)}, so the simulator
 * exercises the shipping code, not a reimplementation of it.
 *
 * @param tNanos virtual arrival time in nanoseconds (monotonic, non-negative)
 * @param node   the gateway that receives this request
 * @param tenant the tenant the request belongs to
 * @param cost   the work cost in units ({@code > 0})
 */
public record Arrival(long tNanos, int node, int tenant, double cost) {

    public Arrival {
        if (tNanos < 0) {
            throw new IllegalArgumentException("tNanos must be >= 0");
        }
        if (node < 0) {
            throw new IllegalArgumentException("node must be >= 0");
        }
        if (tenant < 0) {
            throw new IllegalArgumentException("tenant must be >= 0");
        }
        if (!(cost > 0)) {
            throw new IllegalArgumentException("cost must be > 0");
        }
    }
}
