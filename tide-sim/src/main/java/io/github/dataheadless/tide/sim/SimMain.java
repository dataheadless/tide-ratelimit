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

import io.github.dataheadless.tide.sim.FluidLedger.Params;
import io.github.dataheadless.tide.sim.FluidLedger.Tick;
import io.github.dataheadless.tide.sim.PartitionModel.Policy;
import java.util.List;

/**
 * Emits the simulator's results as CSV on stdout, for plotting and for the paper's artifact evaluation.
 *
 * <pre>{@code
 *   mvn -q -pl tide-sim exec:java -Dexec.mainClass=io.github.dataheadless.tide.sim.SimMain
 *   # or, after `mvn package`:
 *   java -cp tide-sim/target/classes io.github.dataheadless.tide.sim.SimMain
 * }</pre>
 *
 * <p>The datasets: <b>repayment</b> and <b>isolation</b> reproduce the first preprint's fluid experiments;
 * <b>recovery</b> reproduces TIDE-BQ's Figure 2; and <b>partition_eventsim</b> is the headline M1 result — the
 * measured debt through a partition for every policy, produced by the discrete per-request {@link ClusterSim}
 * driving the real {@link io.github.dataheadless.tide.Gcra} kernel across a modelled gossip bus — followed by
 * a per-run summary.
 */
public final class SimMain {

    private SimMain() {
    }

    public static void main(String[] args) {
        System.out.println("# dataset=repayment (preprint fluid experiment)");
        System.out.println("scenario,time_s,debt,admitted_prev_tick");
        emitFluid("no_feedback", Params.preprint(0.0, 200.0));
        emitFluid("feedback", Params.preprint(0.2, 200.0));
        emitFluid("demand_limited", Params.preprint(0.2, 50.0));

        System.out.println();
        System.out.println("# dataset=isolation (debt accrual vs partition duration, 2 gateways, R=100)");
        System.out.println("policy,tau_s,debt");
        for (Policy policy : Policy.values()) {
            for (int tau = 0; tau <= 60; tau += 5) {
                double debt = PartitionModel.debtAfterIsolation(2, 100.0, tau, policy);
                System.out.printf("%s,%d,%.2f%n", policy.name().toLowerCase(), tau, debt);
            }
        }

        // TIDE-BQ Figure 2: recovery curves. R=10000, D0=100000, H=10, rho=0.2, outstanding=20000.
        System.out.println();
        System.out.println("# dataset=recovery (TIDE-BQ Figure 2)");
        System.out.println("curve,t_s,debt");
        double r = 10_000.0;
        double d0 = 100_000.0;
        double h = 10.0;
        double rho = 0.2;
        double outstanding = 20_000.0;
        for (int t = 0; t <= 65; t++) {
            System.out.printf("proportional,%d,%.2f%n", t, RecoveryModel.proportionalDebt(d0, h, t));
            System.out.printf("fixed_withholding,%d,%.2f%n", t, RecoveryModel.fixedWithholdingDebt(d0, rho, r, t));
            System.out.printf("robust_envelope,%d,%.2f%n", t, RecoveryModel.robustEnvelope(d0, outstanding, rho, r, t));
        }

        emitPartitionEventSim();
    }

    /**
     * The headline M1 deliverable (SIMULATION.md §3): the measured debt {@code E(t)} through a partition,
     * for every policy, produced by the discrete per-request {@link ClusterSim} driving the real GCRA kernel.
     * Central stays flat near zero; naive steps up and stays up; Tide repays after heal; escrow holds a hard
     * envelope. A summary line per run follows (§6).
     */
    private static void emitPartitionEventSim() {
        double rk = 100.0;
        double burst = 20.0;
        double tau = 5.0;
        double start = 2.0;
        double duration = start + tau + 13.0;

        System.out.println();
        System.out.println("# dataset=partition_eventsim (ClusterSim: real GCRA across 2 gateways, R=100, "
                + "split [" + start + "," + (start + tau) + ")s)");
        System.out.println("policy,t_s,debt,admitted_rate,partitioned");
        for (SharePolicy policy : SharePolicy.values()) {
            RunResult res = new ClusterSim(
                    ClusterSim.Config.partitionScenario(policy, 2, rk, burst, start, start + tau, duration)).run();
            for (RunResult.Sample s : res.samples()) {
                System.out.printf("%s,%.1f,%.2f,%.2f,%d%n", policy.name().toLowerCase(), s.tSeconds(),
                        s.debt(), s.admittedRate(), s.partitioned() ? 1 : 0);
            }
        }

        System.out.println();
        System.out.println("# dataset=partition_summary (per-run summary, SIMULATION.md §6)");
        System.out.println("policy,max_abs_debt,final_debt,repayment_s");
        for (SharePolicy policy : SharePolicy.values()) {
            RunResult res = new ClusterSim(
                    ClusterSim.Config.partitionScenario(policy, 2, rk, burst, start, start + tau, duration)).run();
            System.out.printf("%s,%.2f,%.2f,%.2f%n", policy.name().toLowerCase(), res.maxAbsDebt(),
                    res.finalDebt(), res.repaymentTimeSeconds(0.10));
        }
    }

    private static void emitFluid(String scenario, Params p) {
        List<Tick> series = FluidLedger.run(p);
        for (Tick t : series) {
            String admitted = Double.isNaN(t.admittedPrevTick()) ? "" : String.format("%.4f", t.admittedPrevTick());
            System.out.printf("%s,%d,%.4f,%s%n", scenario, t.time(), t.debt(), admitted);
        }
    }
}
