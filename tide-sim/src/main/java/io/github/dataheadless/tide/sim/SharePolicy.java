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
 * The admission strategies the simulator compares on identical traces (SIMULATION.md §3). They are points on a
 * spectrum from exact-but-slow to fast-but-approximate, plus the two that buy a hard envelope.
 */
public enum SharePolicy {

    /** Single exact global counter; one authority, unaffected by gateway partitions. The accuracy upper bound. */
    CENTRAL,

    /** Fixed local quota {@code R/N} per node, no gossip. Strands capacity under demand skew. */
    LOCAL_STATIC,

    /** Demand-proportional shares from gossip, <b>no</b> ledger repayment. Drift that is never repaid. */
    GOSSIP_NAIVE,

    /** GCRA + demand shares + repayable ledger. Repays after reconciliation; bound only with frozen shares/escrow. */
    TIDE,

    /** Conserved quota rights partitioned across nodes. A hard, duration-independent envelope. */
    ESCROW
}
