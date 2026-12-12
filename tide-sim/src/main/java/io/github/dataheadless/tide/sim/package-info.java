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

/**
 * Tide simulator (M1): deterministic fluid models that make the project's guarantee measurable and honest.
 *
 * <ul>
 *   <li>{@link io.github.dataheadless.tide.sim.FluidLedger} — repayment after reconciliation; reproduces the
 *       preprint's reference experiment ({@code docs/TIDE-Research-Paper.md} Table 1).</li>
 *   <li>{@link io.github.dataheadless.tide.sim.PartitionModel} — debt accrual during isolation; encodes the
 *       conditional-bound counterexample (naive is unbounded; escrow/frozen is bounded).</li>
 *   <li>{@link io.github.dataheadless.tide.sim.EscrowBudget} — the TIDE-BQ hard-envelope sizing
 *       ({@code A ≤ G + B + Δ}); reproduces the paper's §5 sizing example.</li>
 *   <li>{@link io.github.dataheadless.tide.sim.RecoveryModel} — the TIDE-BQ consumption-debt recovery curves;
 *       reproduces Figure 2 (proportional, fixed-withholding, and robust-envelope).</li>
 *   <li>{@link io.github.dataheadless.tide.sim.SimMain} — emits all datasets as CSV for plotting.</li>
 * </ul>
 *
 * <p>This is the fluid (aggregate) layer. The discrete, per-request multi-node event simulator that drives the
 * real {@code tide-core} GCRA kernel across a gossip bus with injected partitions and adversarial nodes (see
 * {@code docs/SIMULATION.md} §2 and §5) is the next increment of M1.
 */
package io.github.dataheadless.tide.sim;
