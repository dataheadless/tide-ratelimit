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

/**
 * An in-memory model of the control-plane network (SIMULATION.md §2): which gateways can exchange gossip at a
 * given virtual time, and which of them lie. It is deliberately simple — the point is to reproduce the
 * partition counterexample and the Byzantine bound, not to model TCP.
 *
 * <p><b>Partitions.</b> Each {@link Partition} window assigns every node a group id for a time interval; two
 * nodes can gossip iff they share a group. Outside every window the fleet is fully connected (one group).
 *
 * <p><b>Liars.</b> A node marked as a liar (A2 in the threat model) reports adversarial values: demand
 * inflated by {@code demandInflation} (to steal quota) and admission counts deflated by {@code admitDeflation}
 * (to forge credit). The cluster decides whether that poison survives aggregation, which is the whole point of
 * robust vs. naive aggregation.
 */
public final class GossipBus {

    /** A partition window: during {@code [startNanos, endNanos)}, node {@code i} belongs to {@code groupOf[i]}. */
    public record Partition(long startNanos, long endNanos, int[] groupOf) {
    }

    private final int nodes;
    private final List<Partition> partitions = new ArrayList<>();
    private boolean[] liar;
    private double demandInflation = 1.0;
    private double admitDeflation = 1.0;

    public GossipBus(int nodes) {
        if (nodes < 1) {
            throw new IllegalArgumentException("nodes must be >= 1");
        }
        this.nodes = nodes;
        this.liar = new boolean[nodes];
    }

    /** Adds a partition window. {@code groupOf} must have one entry per node. */
    public GossipBus partition(long startNanos, long endNanos, int... groupOf) {
        if (groupOf.length != nodes) {
            throw new IllegalArgumentException("groupOf must have one entry per node");
        }
        partitions.add(new Partition(startNanos, endNanos, groupOf.clone()));
        return this;
    }

    /** Convenience: split {@code nodes} into two halves (even/odd by index) for {@code [start, end)}. */
    public GossipBus splitInHalf(long startNanos, long endNanos) {
        int[] groupOf = new int[nodes];
        for (int i = 0; i < nodes; i++) {
            groupOf[i] = i % 2;
        }
        return partition(startNanos, endNanos, groupOf);
    }

    /** Marks nodes as Byzantine liars with the given inflation/deflation factors. */
    public GossipBus liars(double demandInflation, double admitDeflation, int... liarNodes) {
        this.demandInflation = demandInflation;
        this.admitDeflation = admitDeflation;
        for (int n : liarNodes) {
            this.liar[n] = true;
        }
        return this;
    }

    /** The partition group of {@code node} at {@code now} (0 when fully connected). */
    public int groupOf(int node, long now) {
        for (Partition p : partitions) {
            if (now >= p.startNanos() && now < p.endNanos()) {
                return p.groupOf()[node];
            }
        }
        return 0;
    }

    /** The set of nodes {@code observer} can see at {@code now} (its own partition group, including itself). */
    public int[] visibleTo(int observer, long now) {
        int g = groupOf(observer, now);
        List<Integer> vis = new ArrayList<>();
        for (int i = 0; i < nodes; i++) {
            if (groupOf(i, now) == g) {
                vis.add(i);
            }
        }
        int[] out = new int[vis.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = vis.get(i);
        }
        return out;
    }

    public boolean isLiar(int node) {
        return liar[node];
    }

    public double demandInflation() {
        return demandInflation;
    }

    public double admitDeflation() {
        return admitDeflation;
    }

    public int nodes() {
        return nodes;
    }
}
