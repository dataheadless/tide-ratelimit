# Tide — Simulator Design (`tide-sim`, M1)

> Status: design for the `tide-sim` module. The simulator is the single highest-leverage artifact: it turns
> the overshoot bound from a sketch (DESIGN.md §4) into a measured graph, and it is where every adversarial
> claim in [THREAT_MODEL.md](THREAT_MODEL.md) is validated **before** any networking is written.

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
| `gossip-naive` | Demand-proportional shares, **no** ledger correction | Shows the unbounded, never-repaid drift Tide fixes |
| `tide` | Full design: GCRA + shares + ledger + health | The thing under test |

The headline deliverable is a plot of `E_k` over time through a partition for all three: `central` flat at ~0,
`gossip-naive` stepping up and staying up, `tide` spiking to ≤ `Δ_max` then decaying back to 0.

## 4. Scenarios

- **S1 — Steady state:** uniform load; assert all three stay near target, Tide adds no steady-state error.
- **S2 — Burst:** a tenant bursts within budget; assert the burst is absorbed and repaid.
- **S3 — Partition:** split the fleet for a window; assert `max |E_k| ≤ Δ_max` and repayment within
  `O(1/K_I)` after heal. **This is the core result.**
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
