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

/**
 * The pure control law that turns what a node can see of the fleet — the demands and admissions its reachable
 * peers have gossiped — into the rate its local {@link Gcra} should run at for the next epoch.
 *
 * <p>This class holds <em>no</em> networking and no state: it is a deterministic function, so the same code
 * can be driven by the multi-node simulator (against a modelled bus) and by the production coordinator
 * (against a real transport). Validating it in simulation therefore validates what ships.
 *
 * <p>Three policies, in increasing order of accuracy:
 *
 * <ul>
 *   <li>{@link Policy#LOCAL_STATIC} — a fixed {@code R / nodes} share; ignores gossip. Strands capacity under
 *       skew.</li>
 *   <li>{@link Policy#DEMAND_PROPORTIONAL} — {@code R · myDemand / Σ visibleDemands}; follows load, but never
 *       repays drift accrued while the view was wrong (e.g. during a partition).</li>
 *   <li>{@link Policy#LEDGER_CORRECTED} — demand-proportional minus a repayment term
 *       {@code K · max(0, E) / visibleCount}, where {@code E = visibleAdmitted − R·elapsed} is the visible
 *       over-admission. The correction is <strong>subtract-only</strong>: a node in debt throttles to repay,
 *       but banked credit never pushes it above its fair share. This is Tide.</li>
 * </ul>
 *
 * <p><b>Aggregation.</b> {@link Aggregation#BOUNDED} clamps each peer's reported demand to at most the target
 * before summing, so one node inflating its demand cannot starve the others (the robust-aggregation mitigation
 * from the threat model). {@link Aggregation#SUM} trusts reports as-is.
 *
 * <p>The returned rate may be zero or negative when a node must fully throttle to repay; callers floor it
 * (a non-positive rate means "admit nothing this epoch").
 */
public final class ShareController {

    /** Admission-share policy. */
    public enum Policy {
        LOCAL_STATIC,
        DEMAND_PROPORTIONAL,
        LEDGER_CORRECTED
    }

    /** How peer demands are combined into the denominator of the share. */
    public enum Aggregation {
        /** Trust each report as-is. */
        SUM,
        /** Clamp each report to at most the target (bounds a single liar's influence). */
        BOUNDED
    }

    private final double target;
    private final double gainK;
    private final Policy policy;
    private final Aggregation aggregation;
    private final int nodes;

    private ShareController(Builder b) {
        this.target = b.target;
        this.gainK = b.gainK;
        this.policy = b.policy;
        this.aggregation = b.aggregation;
        this.nodes = b.nodes;
    }

    /**
     * Computes the next-epoch rate for the calling node.
     *
     * @param myDemand           this node's recent demand (cost units/s)
     * @param visibleDemands     the recent demand of every node this one can currently reach, including itself
     * @param visibleCumAdmitted the summed cumulative admitted cost across the visible nodes
     * @param elapsedSeconds     wall time since accounting began (for the ledger target {@code R·elapsed})
     * @return the rate the local limiter should run at; non-positive means "fully throttle"
     */
    public double correctedRate(double myDemand, double[] visibleDemands, double visibleCumAdmitted,
            double elapsedSeconds) {
        if (policy == Policy.LOCAL_STATIC) {
            return target / nodes;
        }
        int visibleCount = Math.max(1, visibleDemands.length);
        double sum = 0.0;
        for (double d : visibleDemands) {
            sum += aggregate(d);
        }
        double share = sum > 0 ? target * aggregate(myDemand) / sum : target / visibleCount;
        if (policy == Policy.DEMAND_PROPORTIONAL) {
            return share;
        }
        double visibleError = visibleCumAdmitted - target * elapsedSeconds;
        return share - gainK * Math.max(0.0, visibleError) / visibleCount;
    }

    private double aggregate(double demand) {
        return aggregation == Aggregation.BOUNDED ? Math.min(demand, target) : demand;
    }

    public static Builder builder(double target, Policy policy) {
        return new Builder(target, policy);
    }

    /** Fluent configuration for {@link ShareController}. */
    public static final class Builder {
        private final double target;
        private final Policy policy;
        private double gainK = 2.0;
        private Aggregation aggregation = Aggregation.SUM;
        private int nodes = 1;

        private Builder(double target, Policy policy) {
            if (!(target > 0)) {
                throw new IllegalArgumentException("target must be > 0");
            }
            this.target = target;
            this.policy = policy;
        }

        /** Repayment gain {@code K} for {@link Policy#LEDGER_CORRECTED}. */
        public Builder gainK(double gainK) {
            this.gainK = gainK;
            return this;
        }

        /** Peer-demand aggregation rule. */
        public Builder aggregation(Aggregation aggregation) {
            this.aggregation = aggregation;
            return this;
        }

        /** Node count for {@link Policy#LOCAL_STATIC}'s fixed {@code R/nodes} share. Must be &ge; 1. */
        public Builder nodes(int nodes) {
            if (nodes < 1) {
                throw new IllegalArgumentException("nodes must be >= 1");
            }
            this.nodes = nodes;
            return this;
        }

        public ShareController build() {
            return new ShareController(this);
        }
    }
}
