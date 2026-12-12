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

import io.github.dataheadless.tide.Gcra;
import io.github.dataheadless.tide.ShareController;
import java.util.ArrayList;
import java.util.List;

/**
 * The discrete, per-request, multi-node event simulator (SIMULATION.md §2) — milestone M1.
 *
 * <p>Unlike {@link FluidLedger} and {@link PartitionModel}, which evaluate the guarantee's closed form, this
 * class makes the same behaviour <em>emerge</em> from individual admission decisions taken by the real
 * {@link Gcra} kernel on each gateway, coordinated over a modelled {@link GossipBus}. If the per-request
 * simulation and the fluid math agree, the analytical bound is not an artefact of the abstraction.
 *
 * <h2>Mechanism</h2>
 *
 * <p>Virtual time advances in fixed <em>control epochs</em> of {@code epochSeconds}. At each boundary every
 * gateway (a) learns, through the bus, the demand and cumulative admissions of the gateways it can currently
 * reach, (b) recomputes its share of the per-tenant target {@code R}, and (c) <em>resizes</em> its GCRA kernel
 * to that rate — carrying the kernel's virtual-scheduler state across the resize (see
 * {@link Gcra#Gcra(double, double, long)}) so no spurious burst is granted. Within the epoch, arrivals are
 * replayed in time order against that kernel through {@code allowAt(cost, now)}.
 *
 * <p>The partition counterexample falls straight out: when the bus splits the fleet, each isolated gateway
 * sees only its own demand, normalizes it to the full target {@code R}, and admits {@code R} — so a
 * two-way split admits {@code ~2R} and debt grows with no duration-independent bound. {@link SharePolicy#TIDE}
 * adds a repayable ledger: once the split heals and the full admission history is visible again, each gateway
 * subtracts {@code K·E/|V|} from its share and the measured debt decays as {@code (1−KΔ)} per epoch in the
 * unclipped region, clipped (linear) while the debt exceeds what the rate can repay in one epoch.
 */
public final class ClusterSim {

    /** Immutable run configuration. */
    public record Config(
            int nodes,
            int tenants,
            double target,
            double burst,
            double epochSeconds,
            double gainK,
            double durationSeconds,
            boolean robustAggregation,
            SharePolicy policy,
            GossipBus bus,
            List<Arrival> trace) {

        /**
         * The headline partition scenario (SIMULATION.md §4, S3): {@code nodes} gateways, one tenant, target
         * {@code R}, each gateway offered {@code 1.5·R} of uniform load so it saturates even when it believes
         * it owns the whole target. A two-way split runs over {@code [partitionStart, partitionEnd)}.
         */
        public static Config partitionScenario(SharePolicy policy, int nodes, double r, double burst,
                double partitionStart, double partitionEnd, double durationSeconds) {
            GossipBus bus = new GossipBus(nodes).splitInHalf(
                    (long) (partitionStart * 1e9), (long) (partitionEnd * 1e9));
            List<Arrival> trace = Workload.uniform(nodes, 1, 1.5 * r, 1.0, durationSeconds);
            return new Config(nodes, 1, r, burst, 0.1, 2.0, durationSeconds, false, policy, bus, trace);
        }

        public Config withPolicy(SharePolicy p) {
            return new Config(nodes, tenants, target, burst, epochSeconds, gainK, durationSeconds,
                    robustAggregation, p, bus, trace);
        }
    }

    private final Config cfg;
    private final int n;
    private final int t;

    // Per (node, tenant) state, indexed by idx(node, tenant).
    private final Gcra[] kernels;
    private final double[] escrowBal;
    private final double[] lastEpochDemand;
    private final double[] epochDemand;
    private final double[] epochAdmitted;
    private final double[] cumAdmitted;
    // Fill-preserving resize state: the rate each kernel currently runs at, and how spent its burst is
    // (0 = full burst available, 1 = fully spent). Carrying the spent fraction — not the absolute TAT —
    // makes a resize robust to arbitrarily large rate changes.
    private final double[] lastRate;
    private final double[] spentFrac;
    private final long[] lastTat;

    // Per-tenant central authority (one exact counter, unaffected by gateway partitions).
    private final Gcra[] central;

    private final double[] admittedPerTenant;
    private final double[] admittedPerNode;

    /** The shared, sim-validated control law for the share-based policies (null for CENTRAL/ESCROW). */
    private final ShareController controller;

    public ClusterSim(Config cfg) {
        this.cfg = cfg;
        this.n = cfg.nodes();
        this.t = cfg.tenants();
        this.kernels = new Gcra[n * t];
        this.escrowBal = new double[n * t];
        this.lastEpochDemand = new double[n * t];
        this.epochDemand = new double[n * t];
        this.epochAdmitted = new double[n * t];
        this.cumAdmitted = new double[n * t];
        this.lastRate = new double[n * t];
        this.spentFrac = new double[n * t];
        this.lastTat = new long[n * t];
        java.util.Arrays.fill(this.lastTat, Gcra.UNINITIALIZED);
        this.central = new Gcra[t];
        this.admittedPerTenant = new double[t];
        this.admittedPerNode = new double[n];
        this.controller = buildController(cfg, n);
    }

    private static ShareController buildController(Config cfg, int nodes) {
        ShareController.Aggregation agg = cfg.robustAggregation()
                ? ShareController.Aggregation.BOUNDED
                : ShareController.Aggregation.SUM;
        return switch (cfg.policy()) {
            case LOCAL_STATIC -> ShareController.builder(cfg.target(), ShareController.Policy.LOCAL_STATIC)
                    .nodes(nodes).build();
            case GOSSIP_NAIVE -> ShareController.builder(cfg.target(), ShareController.Policy.DEMAND_PROPORTIONAL)
                    .aggregation(agg).build();
            case TIDE -> ShareController.builder(cfg.target(), ShareController.Policy.LEDGER_CORRECTED)
                    .gainK(cfg.gainK()).aggregation(agg).build();
            case CENTRAL, ESCROW -> null; // not share-based
        };
    }

    private int idx(int node, int tenant) {
        return node * t + tenant;
    }

    /** Runs the whole trace and returns the measured time series and summary. */
    public RunResult run() {
        List<Arrival> trace = cfg.trace();
        long epochNanos = (long) (cfg.epochSeconds() * 1e9);
        long horizon = (long) (cfg.durationSeconds() * 1e9);
        List<RunResult.Sample> samples = new ArrayList<>();

        int cursor = 0;
        for (long epochStart = 0; epochStart < horizon; epochStart += epochNanos) {
            double tNow = epochStart / 1e9;
            // Snapshot the epoch just finished, then recompute control for the epoch about to run.
            System.arraycopy(epochDemand, 0, lastEpochDemand, 0, epochDemand.length);
            recomputeControl(epochStart, tNow);
            java.util.Arrays.fill(epochDemand, 0.0);
            java.util.Arrays.fill(epochAdmitted, 0.0);

            long epochEnd = epochStart + epochNanos;
            while (cursor < trace.size() && trace.get(cursor).tNanos() < epochEnd) {
                process(trace.get(cursor));
                cursor++;
            }
            // Capture how spent each kernel's burst is, so next epoch's resize resumes at the same fill level.
            captureFill(epochEnd);

            double tEnd = epochEnd / 1e9;
            double debt = totalAdmitted() - t * cfg.target() * tEnd;
            double admittedRate = epochAdmittedTotal() / cfg.epochSeconds();
            boolean partitioned = cfg.bus().visibleTo(0, epochStart).length < n;
            samples.add(new RunResult.Sample(tEnd, debt, admittedRate, partitioned));
        }
        return new RunResult(cfg.policy(), samples, admittedPerTenant, admittedPerNode);
    }

    /** Reads each live kernel's burst fill level at {@code nowNanos}, for a fill-preserving resize next epoch. */
    private void captureFill(long nowNanos) {
        for (int i = 0; i < kernels.length; i++) {
            if (kernels[i] != null && lastRate[i] > 0) {
                double tolNanos = cfg.burst() * 1e9 / lastRate[i];
                long tat = kernels[i].tatNanos();
                lastTat[i] = tat;
                double ahead = tat == Gcra.UNINITIALIZED ? 0.0 : (tat - nowNanos);
                spentFrac[i] = Math.max(0.0, Math.min(1.0, ahead / tolNanos));
            }
        }
    }

    private void process(Arrival a) {
        int i = idx(a.node(), a.tenant());
        epochDemand[i] += a.cost();
        boolean admitted;
        if (cfg.policy() == SharePolicy.CENTRAL) {
            admitted = central[a.tenant()].allowAt(a.cost(), a.tNanos());
        } else if (cfg.policy() == SharePolicy.ESCROW) {
            admitted = escrowBal[i] >= a.cost();
            if (admitted) {
                escrowBal[i] -= a.cost();
            }
        } else {
            Gcra k = kernels[i];
            admitted = k != null && k.allowAt(a.cost(), a.tNanos());
        }
        if (admitted) {
            cumAdmitted[i] += a.cost();
            epochAdmitted[i] += a.cost();
            admittedPerTenant[a.tenant()] += a.cost();
            admittedPerNode[a.node()] += a.cost();
        }
    }

    private void recomputeControl(long epochStart, double tNow) {
        double r = cfg.target();
        double b = cfg.burst();
        if (cfg.policy() == SharePolicy.CENTRAL) {
            for (int tenant = 0; tenant < t; tenant++) {
                if (central[tenant] == null) {
                    central[tenant] = new Gcra(r, b);
                }
            }
            return;
        }
        if (cfg.policy() == SharePolicy.ESCROW) {
            // Conserved rights: each gateway mints its frozen fraction R/N of the target per epoch,
            // stock capped at the burst B. A split cannot let one side mint more, so the aggregate
            // admitted over any window is bounded by R·window + N·B — independent of partition duration.
            double mint = r * cfg.epochSeconds() / n;
            for (int node = 0; node < n; node++) {
                for (int tenant = 0; tenant < t; tenant++) {
                    int i = idx(node, tenant);
                    escrowBal[i] = Math.min(b, escrowBal[i] + mint);
                }
            }
            return;
        }

        // Share-based policies (LOCAL_STATIC, GOSSIP_NAIVE, TIDE).
        for (int tenant = 0; tenant < t; tenant++) {
            for (int node = 0; node < n; node++) {
                int[] vis = cfg.bus().visibleTo(node, epochStart);
                double rate = shareRate(node, tenant, vis, tNow);
                int i = idx(node, tenant);
                if (rate > 0) {
                    long newTat;
                    if (lastRate[i] > 0 && Math.abs(rate - lastRate[i]) <= 1e-9 * Math.max(1.0, rate)) {
                        // Rate unchanged: carry the exact scheduler state, so a long stretch of constant
                        // shares is perfectly conservative (no per-epoch rounding leak).
                        newTat = lastTat[i];
                    } else {
                        // Rate changed: resize at the same burst fill level. newTat = now + spent·newTolerance,
                        // so spentFrac 0 leaves TAT at now (full burst) and 1 puts it a full tolerance ahead.
                        double newTolNanos = b * 1e9 / rate;
                        newTat = epochStart + (long) (spentFrac[i] * newTolNanos);
                    }
                    kernels[i] = new Gcra(rate, b, newTat);
                    lastRate[i] = rate;
                } else {
                    // Throttled: admit nothing this epoch, and record the burst as fully spent.
                    kernels[i] = null;
                    spentFrac[i] = 1.0;
                }
            }
        }
    }

    /**
     * Assembles this node's view of the visible fleet and delegates the rate decision to the shared
     * {@link ShareController} — the same control law that ships in the production coordinator. The simulator's
     * only additions are the adversary distortions ({@link #reportedDemand}/{@link #reportedAdmitted}) applied
     * to the <em>inputs</em>; the controller's own {@code BOUNDED} aggregation is the defence against them.
     */
    private double shareRate(int node, int tenant, int[] vis, double tNow) {
        double[] demands = new double[vis.length];
        double visAdmitted = 0.0;
        for (int k = 0; k < vis.length; k++) {
            demands[k] = reportedDemand(vis[k], tenant);
            visAdmitted += reportedAdmitted(vis[k], tenant);
        }
        return controller.correctedRate(reportedDemand(node, tenant), demands, visAdmitted, tNow);
    }

    /** A node's reported demand rate for the last epoch, with a liar's inflation applied (an adversary input). */
    private double reportedDemand(int node, int tenant) {
        double d = lastEpochDemand[idx(node, tenant)] / cfg.epochSeconds();
        if (cfg.bus().isLiar(node)) {
            d *= cfg.bus().demandInflation();
        }
        return d;
    }

    /** A node's reported cumulative admitted cost, with a liar's credit-deflation applied. */
    private double reportedAdmitted(int node, int tenant) {
        double a = cumAdmitted[idx(node, tenant)];
        if (cfg.bus().isLiar(node)) {
            a *= cfg.bus().admitDeflation();
        }
        return a;
    }

    private double totalAdmitted() {
        double sum = 0.0;
        for (double x : cumAdmitted) {
            sum += x;
        }
        return sum;
    }

    private double epochAdmittedTotal() {
        double sum = 0.0;
        for (double x : epochAdmitted) {
            sum += x;
        }
        return sum;
    }
}
