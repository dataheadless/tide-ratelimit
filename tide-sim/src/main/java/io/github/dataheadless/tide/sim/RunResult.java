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

import java.util.List;

/**
 * The time series and summary of one simulator run (SIMULATION.md §6). {@code debt} is the ground-truth global
 * accounting error measured by the simulator: {@code (total admitted cost) − R·t}. It is what every guarantee
 * in the project is about, so the simulator measures it directly rather than trusting any node's estimate.
 */
public final class RunResult {

    /** One control-epoch sample. {@code admittedRate} is the aggregate admitted cost rate over the epoch. */
    public record Sample(double tSeconds, double debt, double admittedRate, boolean partitioned) {
    }

    private final SharePolicy policy;
    private final List<Sample> samples;
    private final double[] admittedPerTenant;
    private final double[] admittedPerNode;

    public RunResult(SharePolicy policy, List<Sample> samples, double[] admittedPerTenant,
            double[] admittedPerNode) {
        this.policy = policy;
        this.samples = List.copyOf(samples);
        this.admittedPerTenant = admittedPerTenant.clone();
        this.admittedPerNode = admittedPerNode.clone();
    }

    /** Total admitted cost at each gateway over the run (used by the fairness-under-attack scenario). */
    public double[] admittedPerNode() {
        return admittedPerNode.clone();
    }

    public SharePolicy policy() {
        return policy;
    }

    public List<Sample> samples() {
        return samples;
    }

    /** The peak absolute debt over the whole run — the measured overshoot. */
    public double maxAbsDebt() {
        double peak = 0.0;
        for (Sample s : samples) {
            peak = Math.max(peak, Math.abs(s.debt()));
        }
        return peak;
    }

    /** The debt at the end of the run (≈ 0 means fully repaid). */
    public double finalDebt() {
        return samples.isEmpty() ? 0.0 : samples.get(samples.size() - 1).debt();
    }

    /**
     * Seconds from the moment partitions clear until the debt falls to {@code tolerance · peak} and stays
     * there, or {@code -1} if it never does (e.g. a policy that never repays). Measures repayment speed.
     */
    public double repaymentTimeSeconds(double tolerance) {
        double peak = maxAbsDebt();
        if (peak == 0.0) {
            return 0.0;
        }
        double healTime = -1.0;
        for (Sample s : samples) {
            if (s.partitioned()) {
                healTime = s.tSeconds();
            }
        }
        double threshold = tolerance * peak;
        for (Sample s : samples) {
            if (s.tSeconds() >= healTime && Math.abs(s.debt()) <= threshold) {
                return s.tSeconds() - healTime;
            }
        }
        return -1.0;
    }

    /**
     * Jain's fairness index over per-tenant admitted cost: {@code (Σx)² / (n·Σx²)}, in {@code (0, 1]}; 1.0 is
     * perfectly equal shares. Meaningful for the multi-tenant fairness scenarios.
     */
    public double jainFairness() {
        double sum = 0.0;
        double sumSq = 0.0;
        for (double x : admittedPerTenant) {
            sum += x;
            sumSq += x * x;
        }
        if (sumSq == 0.0) {
            return 1.0;
        }
        return (sum * sum) / (admittedPerTenant.length * sumSq);
    }
}
