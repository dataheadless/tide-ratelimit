# Tide — Simulator Design (`tide-sim`, M1)

> Status: **implemented.** The simulator is the single highest-leverage artifact: it turns the overshoot bound
> from a sketch (DESIGN.md §4) into a measured graph, and it is where every adversarial claim in
> [THREAT_MODEL.md](THREAT_MODEL.md) is validated **before** any networking is written.

## 0. What is built

The discrete, per-request, multi-node event simulator lives in `tide-sim` and drives the **real**
[`Gcra`](../tide-core/src/main/java/io/github/dataheadless/tide/Gcra.java) kernel — resized each control epoch
at its current burst fill level — across a modelled gossip bus. Reproduce every dataset as CSV:

```
mvn -q -pl tide-sim -am package
java -cp tide-sim/target/classes:tide-core/target/classes io.github.dataheadless.tide.sim.SimMain

# or, via the configured exec plugin (needs network for the plugin on first run):
mvn -q -pl tide-sim -am exec:java
```

| Concept (this doc) | Class |
|---|---|
| Trace / arrivals | [`Arrival`](../tide-sim/src/main/java/io/github/dataheadless/tide/sim/Arrival.java), [`Workload`](../tide-sim/src/main/java/io/github/dataheadless/tide/sim/Workload.java) (uniform + Poisson, seeded) |
| Gossip bus (partition, liars) | [`GossipBus`](../tide-sim/src/main/java/io/github/dataheadless/tide/sim/GossipBus.java) |
| Baselines | [`SharePolicy`](../tide-sim/src/main/java/io/github/dataheadless/tide/sim/SharePolicy.java) = `CENTRAL`, `LOCAL_STATIC`, `GOSSIP_NAIVE`, `TIDE`, `ESCROW` |
| Scheduler + nodes + metrics | [`ClusterSim`](../tide-sim/src/main/java/io/github/dataheadless/tide/sim/ClusterSim.java), [`RunResult`](../tide-sim/src/main/java/io/github/dataheadless/tide/sim/RunResult.java) |
| Scenario assertions (S1, S3, A1, A2) | [`ClusterSimTest`](../tide-sim/src/test/java/io/github/dataheadless/tide/sim/ClusterSimTest.java) |
| Kernel fuzz (A5) | [`GcraTest`](../tide-core/src/test/java/io/github/dataheadless/tide/GcraTest.java) |

The headline run (2 gateways, `R`=100, burst 20, a 5 s split) measures exactly the shape §3 predicts:

| policy | max \|E\| | final debt | repayment |
|---|---|---|---|
| `central` | 20 (one burst) | 20 | — (flat) |
| `local_static` | 40 | 40 | — (flat) |
| `gossip_naive` | 540 | 540 | **never repays** |
| `tide` | 502 (accrues like naive) | **0** | 4.6 s |
| `escrow` | 0 | 0 | — (hard envelope) |

`A1`/duration-independence is a sweep: naive `max|E|` grows 540 → 1040 → 2040 as the split goes 5 → 10 → 20 s
(no finite bound), while escrow stays flat regardless of duration.

## 1. Goals

- Deterministic and reproducible: a fixed seed replays the exact same run.
- No real time, no real network: a **virtual clock** drives everything, so a multi-hour trace runs in seconds.
- Measures the quantities the guarantee is about: `max |E_k|`, repayment time, per-tenant fairness, and
  request-path admit/reject decisions.
- Compares Tide against baselines on identical traces: **central-Redis** (exact, with a round-trip cost model)
  and **plain-gossip** (no ledger correction).

## 2. Architecture

```
Trace ──▶ Scheduler (virtual clock) ──▶ [ Node_1 ... Node_N ] ──▶ Metrics
                                              │
                                        Gossip bus (modelled: delay, loss, partition, liars)
```

- **Trace:** a sequence of `(timestamp, tenant, cost)` arrivals, loaded or generated (Poisson, bursty,
  diurnal, adversarial).
- **Scheduler:** advances the virtual clock, delivers arrivals to nodes, and fires gossip/health ticks. The
  same `allowAt(cost, now)` entry point the real kernel uses (so the simulator tests the real code).
- **Gossip bus:** an in-memory model of the network with configurable delay, loss, partition windows, and
  injected malicious messages.
- **Metrics:** records per-tick `A(t)`, `A*(t)`, `E_k`, admits/rejects per tenant, and derived
  `max |E_k|` and repayment time.

## 3. Baselines (so results mean something)

| Baseline | Behaviour | What it shows |
|---|---|---|
| `central` | Single exact counter; every admit pays a modelled RTT | Upper bound on accuracy, lower bound on latency |
| `local-static` | Fixed local quotas, no sharing | Stranded capacity under demand skew |
| `gossip-naive` | Demand-proportional shares, **no** ledger repayment | Drift that is never repaid |
| `escrow` | Conserved quota rights partitioned across nodes | A hard, duration-independent envelope — at the cost of stranded or denied rights |
| `tide` | GCRA + demand shares + repayable ledger (+ optional frozen-shares/escrow) | Repayment after reconciliation; a hard envelope **only** with frozen shares or escrow |

The headline deliverable is a plot of `E_k` over time through a partition: `central` flat at ~0,
`gossip-naive` stepping up and staying up, `tide` repaying the debt back toward 0 after heal, and `escrow`
holding a hard envelope throughout. Crucially, the plot must also show that **naive-share `tide` does *not*
hold a bound during a sustained split** — the honest result from the paper's §3.1, not a result to hide.

## 4. Scenarios

- **S1 — Steady state:** uniform load; assert all three stay near target, Tide adds no steady-state error.
- **S2 — Burst:** a tenant bursts within budget; assert the burst is absorbed and repaid.
- **S3 — Partition:** split the fleet for a window. Under the naive share policy, confirm debt grows ~`R_k`/s
  with **no** duration-independent bound (reproducing the paper's §3.1 counterexample — an expected, honest
  result). Under **frozen shares** or **escrow**, assert `max |E_k| ≤ Δ_max`. In all cases, assert that
  post-heal repayment matches the `E_{j+1} = (1 − KΔ)·E_j` model within the unclipped region. **This is the
  core result.**
- **S4 — Capacity loss:** nodes drop out; assert shares re-proportion and no tenant is over-throttled.
- **S5 — Many tenants:** fairness under contention; assert work-conserving weighted shares.

## 5. Adversarial mode (validates THREAT_MODEL §6)

The gossip bus can be told to misbehave, turning the simulator into a red-team harness:

- **A1 — Timed partition:** attacker-chosen partition duration and timing, searching for the worst-case
  `max |E_k|`; assert it never exceeds `Δ_max`.
- **A2 — Lying nodes:** up to `f` nodes emit adversarial demand (inflated to steal quota) and admission counts
  (deflated to forge credit). Assert:
  - with **robust aggregation** (trimmed mean), the invariant holds within the degraded bound;
  - with **naive sum**, it is violated — proving the mitigation is load-bearing, not decoration.
- **A3 — Replay:** stale signed messages are re-injected; assert they are rejected and shares are unmoved.
- **A4 — Fairness under attack:** one hostile tenant floods; assert honest tenants retain their shares.
- **A5 — Kernel fuzz:** property-based tests on `Gcra` under random costs, clocks, and concurrency; assert it
  never admits above rate+burst.

An adversarial run reports the attacker's achieved gain (extra admitted cost) against `Δ_max`, so the
"`Δ_max` is the attacker's budget" claim (THREAT_MODEL §5) is shown empirically, not just asserted.

## 6. Output

- CSV / JSON time series per run (for plotting and for the paper's artifact evaluation).
- A summary line per run: `max|E_k|`, repayment time, p50/p99 admit latency, fairness (Jain's index),
  attacker gain vs. `Δ_max`.
- Everything seeded and scripted so a reviewer can reproduce every figure with one command.
