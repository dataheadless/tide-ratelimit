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
 * Fluid model of debt <em>accrual during isolation</em> — the half of the guarantee that is
 * <strong>conditional</strong> (see {@code docs/TIDE-Research-Paper.md} §3.1 and {@code docs/DESIGN.md} §4).
 *
 * <p>This encodes the counterexample that corrected the project's earlier overclaim. During a partition, each
 * of {@code n} saturated gateways enforces an allocation. The question is what the <em>aggregate</em> admitted
 * rate is relative to the target {@code R}:
 *
 * <ul>
 *   <li><b>NAIVE</b> demand-proportional shares: each isolated gateway normalizes its own demand against the
 *       full target and admits ~{@code R}. The aggregate is {@code n·R}, so debt grows at {@code (n−1)·R} per
 *       second — <em>unbounded</em> as the partition duration grows. There is no finite, duration-independent
 *       bound.</li>
 *   <li><b>FROZEN</b> shares (a collectively-valid split held fixed) or <b>ESCROW</b> (conserved quota rights
 *       partitioned across gateways): the aggregate admitted rate stays at {@code R}, so debt does not grow
 *       from over-admission at all. This buys a hard, duration-independent envelope — at the cost of stranding
 *       rights where demand disappears.</li>
 * </ul>
 */
public final class PartitionModel {

    private PartitionModel() {
    }

    /** Allocation policy during isolation. */
    public enum Policy {
        /** Each isolated gateway normalizes to the full target; aggregate is {@code n·R}. No finite bound. */
        NAIVE,
        /** A collectively-valid share set is frozen; aggregate stays at {@code R}. */
        FROZEN,
        /** Conserved quota rights sum to {@code R}; aggregate stays at {@code R}. */
        ESCROW
    }

    /** The aggregate admitted rate across {@code n} gateways under the given policy. */
    public static double aggregateRate(int nGateways, double target, Policy policy) {
        if (nGateways < 1) {
            throw new IllegalArgumentException("nGateways must be >= 1");
        }
        return switch (policy) {
            case NAIVE -> nGateways * target;
            case FROZEN, ESCROW -> target;
        };
    }

    /**
     * Debt accumulated over a partition of {@code tau} seconds, in the fluid model with constant target.
     *
     * @return {@code (aggregateRate − target) · tau}; zero for FROZEN/ESCROW, {@code (n−1)·target·tau} for NAIVE
     */
    public static double debtAfterIsolation(int nGateways, double target, double tau, Policy policy) {
        if (tau < 0) {
            throw new IllegalArgumentException("tau must be >= 0");
        }
        return (aggregateRate(nGateways, target, policy) - target) * tau;
    }
}
