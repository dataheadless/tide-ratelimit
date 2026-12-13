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
package io.github.dataheadless.tide.gossip;

import io.github.dataheadless.tide.ResizableLimiter;
import io.github.dataheadless.tide.ShareController;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.DoubleAdder;

/**
 * One fleet member's share of a single coordination target (tenant/policy) — the production counterpart of a
 * row in the multi-node simulator. It ties together the three pieces the design has validated separately:
 *
 * <ol>
 *   <li>a local {@link ResizableLimiter} on the <em>request path</em> (zero network I/O per request);</li>
 *   <li>the sim-validated {@link ShareController} that turns what this node can see of the fleet into the rate
 *       that limiter should run at;</li>
 *   <li>a {@link Transport} over which nodes gossip their {@link GossipState} once per control epoch.</li>
 * </ol>
 *
 * <h2>The two-phase tick</h2>
 *
 * <p>A control epoch is driven in two phases so that, however nodes are scheduled, each recomputes from a
 * consistent snapshot of what its peers published this round:
 *
 * <ul>
 *   <li>{@link #publish(long)} — measure the epoch just finished, stamp a fresh {@link GossipState}, and
 *       broadcast it;</li>
 *   <li>{@link #recompute(long)} — age out peers no longer heard from, ask the {@link ShareController} for the
 *       next rate from the current view, and resize the limiter.</li>
 * </ul>
 *
 * <p>{@link #tickAt(long)} runs both in order for the single-node or tick-one-at-a-time case. A deterministic
 * multi-node test runs {@code publish} on every node, then {@code recompute} on every node — reproducing the
 * simulator's lockstep epochs against this <em>real</em> coordinator code.
 *
 * <h2>Partition behaviour falls out of aging</h2>
 *
 * <p>There is no explicit "am I partitioned?" flag. When gossip from a peer stops arriving (a dropped datagram,
 * or a partition), its {@link GossipState} ages past {@link Builder#peerTtlNanos(long)} and is evicted, so the
 * node's visible set narrows to what it can still reach — exactly the input the simulator feeds the controller.
 * Under naive demand-proportional shares an isolated node then normalizes its own demand to the full target and
 * over-admits; under the ledger-corrected (Tide) policy, once the view is whole again the reconstructed
 * over-admission is subtracted back out and the node throttles to repay.
 *
 * <h2>Trust</h2>
 *
 * <p>Within one cooperative trust domain (M2 Phase 1–3) peer reports are taken at face value; the controller's
 * {@code BOUNDED} aggregation is the only in-band defence against an inflated demand. Signed, sequence-gap-
 * checked gossip is M2 Phase 4. Do not run this across a trust boundary yet.
 *
 * <p><strong>Thread safety.</strong> The request path ({@link #allowAt}) and inbound gossip ({@link #onFrame},
 * wired to the transport) are concurrent-safe. A tick should be driven from a single scheduler thread.
 */
public final class GossipNode implements AutoCloseable {

    private static final double NANOS_PER_SECOND = 1_000_000_000.0;

    private final String nodeId;
    private final double epochSeconds;
    private final long peerTtlNanos;
    private final ShareController controller;
    private final ResizableLimiter limiter;
    private final Transport transport;
    private final long startNanos;

    /** Latest state heard from each node, including this node's own. Resolved by {@code sequence}. */
    private final Map<String, GossipState> view = new ConcurrentHashMap<>();

    private final DoubleAdder epochDemandUnits = new DoubleAdder();
    private final DoubleAdder cumulativeAdmitted = new DoubleAdder();
    private final DoubleAdder rejectedCount = new DoubleAdder();

    private long epoch;
    private long sequence;

    private ScheduledExecutorService ticker;

    private GossipNode(Builder b) {
        this.nodeId = b.nodeId;
        this.epochSeconds = b.epochSeconds;
        this.peerTtlNanos = b.peerTtlNanos;
        this.controller = b.controller;
        this.limiter = new ResizableLimiter(b.initialRate, b.burst);
        this.transport = b.transport;
        this.startNanos = b.startNanos;
        this.transport.onReceive(this::onFrame);
    }

    public String nodeId() {
        return nodeId;
    }

    // ---- Request path (hot) ---------------------------------------------------------------------

    /** Attempts to admit a request of the given cost at an explicit clock reading. */
    public boolean allowAt(double cost, long now) {
        epochDemandUnits.add(cost);
        boolean admitted = limiter.allowAt(cost, now);
        if (admitted) {
            cumulativeAdmitted.add(cost);
        } else {
            rejectedCount.add(1.0);
        }
        return admitted;
    }

    /** Attempts to admit a request of the given cost using the system clock. */
    public boolean allow(double cost) {
        return allowAt(cost, System.nanoTime());
    }

    // ---- Control plane (epoch tick) -------------------------------------------------------------

    /** Publishes then recomputes, for the single-node or tick-one-at-a-time case. */
    public void tickAt(long now) {
        publish(now);
        recompute(now);
    }

    /**
     * Starts a real epoch clock: a daemon thread ticks this node (publish then recompute) every
     * {@code epochSeconds} against {@link System#nanoTime()}. This is the production drive mode — each node
     * ticks on its own timer and acts on whatever gossip it has received, no cross-node lockstep. Idempotent.
     *
     * @return this node, for chaining
     */
    public synchronized GossipNode start() {
        if (ticker != null) {
            return this;
        }
        ticker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tide-gossip-tick-" + nodeId);
            t.setDaemon(true);
            return t;
        });
        long periodNanos = (long) (epochSeconds * NANOS_PER_SECOND);
        ticker.scheduleAtFixedRate(() -> {
            try {
                tickAt(System.nanoTime());
            } catch (RuntimeException ignored) {
                // A tick must never let the scheduler die; the next tick recovers.
            }
        }, periodNanos, periodNanos, TimeUnit.NANOSECONDS);
        return this;
    }

    /** Stops the epoch clock started by {@link #start()}. Idempotent; the request path stays usable. */
    public synchronized void stop() {
        if (ticker != null) {
            ticker.shutdownNow();
            ticker = null;
        }
    }

    /**
     * Phase 1 of a tick: snapshot the epoch just finished into a fresh {@link GossipState} and broadcast it.
     * Resets the per-epoch demand accumulator.
     */
    public void publish(long now) {
        double demandPerSecond = epochDemandUnits.sumThenReset() / epochSeconds;
        double cumAdmitted = cumulativeAdmitted.sum();
        GossipState mine = new GossipState(nodeId, ++epoch, ++sequence, demandPerSecond, cumAdmitted, now);
        view.put(nodeId, mine);
        transport.broadcast(MessageCodec.encode(mine));
    }

    /**
     * Phase 2 of a tick: evict peers not heard from within the TTL, compute the next rate from the current
     * view via the {@link ShareController}, and resize the local limiter.
     */
    public void recompute(long now) {
        evictStale(now);

        GossipState mine = view.get(nodeId);
        double myDemand = mine != null ? mine.demandPerSecond() : 0.0;

        List<GossipState> visible = new ArrayList<>(view.values());
        double[] demands = new double[visible.size()];
        double visibleCumAdmitted = 0.0;
        for (int i = 0; i < visible.size(); i++) {
            demands[i] = visible.get(i).demandPerSecond();
            visibleCumAdmitted += visible.get(i).cumulativeAdmitted();
        }

        double elapsedSeconds = Math.max(0.0, (now - startNanos) / NANOS_PER_SECOND);
        double rate = controller.correctedRate(myDemand, demands, visibleCumAdmitted, elapsedSeconds);
        limiter.resizeAt(rate, now);
    }

    /** Inbound gossip handler, wired to the {@link Transport}. A malformed or stale frame is dropped. */
    void onFrame(byte[] frame) {
        GossipState incoming;
        try {
            incoming = MessageCodec.decode(frame);
        } catch (MessageCodec.MalformedMessageException drop) {
            return;
        }
        if (incoming.nodeId().equals(nodeId)) {
            return; // never let an echo overwrite our own freshly-published state
        }
        view.merge(incoming.nodeId(), incoming,
                (existing, fresh) -> fresh.sequence() > existing.sequence() ? fresh : existing);
    }

    private void evictStale(long now) {
        for (Iterator<Map.Entry<String, GossipState>> it = view.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, GossipState> e = it.next();
            if (e.getKey().equals(nodeId)) {
                continue; // our own entry never ages out
            }
            if (now - e.getValue().sentAtNanos() > peerTtlNanos) {
                it.remove();
            }
        }
    }

    // ---- Observability --------------------------------------------------------------------------

    /** The rate the local limiter is currently admitting at (cost units/s); {@code 0} while throttling to repay. */
    public double currentRate() {
        return limiter.rate();
    }

    /** Total cost admitted by this node since it started. */
    public double admittedTotal() {
        return cumulativeAdmitted.sum();
    }

    /** Number of requests this node has rejected since it started. */
    public long rejectedTotal() {
        return (long) rejectedCount.sum();
    }

    /** The number of nodes currently in this node's view, including itself (its reachable fleet size). */
    public int visibleNodeCount() {
        return view.size();
    }

    @Override
    public void close() {
        stop();
        transport.close();
    }

    public static Builder builder(String nodeId, double target, double burst, ShareController controller) {
        return new Builder(nodeId, target, burst, controller);
    }

    /** Fluent configuration for a {@link GossipNode}. */
    public static final class Builder {
        private final String nodeId;
        private final double target;
        private final double burst;
        private final ShareController controller;
        private Transport transport;
        private double epochSeconds = 0.1;
        private double initialRate;
        private long peerTtlNanos = (long) (0.25 * NANOS_PER_SECOND); // ~2.5 epochs at the default epoch
        private long startNanos;
        private boolean startNanosSet;

        private Builder(String nodeId, double target, double burst, ShareController controller) {
            this.nodeId = Objects.requireNonNull(nodeId, "nodeId");
            if (!(target > 0)) {
                throw new IllegalArgumentException("target must be > 0");
            }
            if (!(burst >= 1)) {
                throw new IllegalArgumentException("burst must be >= 1");
            }
            this.target = target;
            this.burst = burst;
            this.controller = Objects.requireNonNull(controller, "controller");
            this.initialRate = target; // optimistic start; the first tick corrects it to the fair share
        }

        /** The transport this node gossips over (required). */
        public Builder transport(Transport transport) {
            this.transport = Objects.requireNonNull(transport, "transport");
            return this;
        }

        /** Control-epoch length in seconds (default 0.1). */
        public Builder epochSeconds(double epochSeconds) {
            if (!(epochSeconds > 0)) {
                throw new IllegalArgumentException("epochSeconds must be > 0");
            }
            this.epochSeconds = epochSeconds;
            return this;
        }

        /** Rate the limiter admits at before the first tick (default = target). */
        public Builder initialRate(double initialRate) {
            this.initialRate = initialRate;
            return this;
        }

        /** How long a peer's gossip stays in the view after its last message before it is aged out. */
        public Builder peerTtlNanos(long peerTtlNanos) {
            if (peerTtlNanos <= 0) {
                throw new IllegalArgumentException("peerTtlNanos must be > 0");
            }
            this.peerTtlNanos = peerTtlNanos;
            return this;
        }

        /** The monotonic clock reading at which this node began admitting (for the ledger's {@code R·elapsed}). */
        public Builder startNanos(long startNanos) {
            this.startNanos = startNanos;
            this.startNanosSet = true;
            return this;
        }

        public GossipNode build() {
            if (transport == null) {
                throw new IllegalStateException("transport is required");
            }
            if (!startNanosSet) {
                throw new IllegalStateException("startNanos is required (the epoch clock origin)");
            }
            return new GossipNode(this);
        }
    }
}
