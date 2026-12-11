# Tide — Design

> Status: v0.1 design proposal. The single-node kernel is implemented; the distributed layers and the
> overshoot bound are design + simulation. The bound below is a **proof sketch**, not a verified theorem.

## The honest claim

You cannot invent a new rate-limiting *primitive* that beats the classics on their own terms. Token bucket,
leaky bucket, GCRA, and the sliding-window family are decades of settled theory. What is genuinely unclaimed
is a *property*: a limiter that is simultaneously local-first, cost-aware, fair across tenants,
health-adaptive, **and** carries a formal bound on how far it can ever drift from the true global limit.

Tide's contribution is one new invariant — an amortized error ledger — plus the composition that makes the
rest fall out of it.

## 1. Landscape

Rate limiting answers four questions that the literature usually treats separately.

### A. Counting (single enforcement point)

| Algorithm | State/request | Accuracy | Bursts | Weakness |
|---|---|---|---|---|
| Fixed window | 1 counter | Approximate | 2× at edges | Boundary spikes |
| Sliding-window log | N timestamps | Exact | Exact | Memory grows with traffic |
| Sliding-window counter | 2 counters | Near-exact | Smoothed | Two keys → hash-slot pinning |
| Token bucket | 2 floats | Exact | Controlled | Burst and rate are one knob |
| Leaky bucket | 1 counter | Exact | None | No burst tolerance |
| **GCRA** | **1 timestamp** | **Exact** | **Tunable** | Underused; expresses all of the above |

GCRA (the ATM virtual-scheduling algorithm) is the kernel Tide uses: one timestamp, O(1), and it emulates
the others through its burst parameter. See [`Gcra.java`](../tide-core/src/main/java/io/github/dataheadless/tide/Gcra.java).

### B. Distributing the count

Two camps, no free lunch:

- **Central store** (one Redis; GitHub's sharded/replicated limiter): exact, but a request-path round-trip
  and a failure domain.
- **Local / gossip** (rateguard, peerlimit, Google Doorman, Raghavan et al. DRL): no request-path hop, but
  over-admits during partitions and never corrects the error.

Stripe (four limiter types) and Netflix both live in these camps. None of them ever pays the inaccuracy back.

### C. Adapting the limit

- **AIMD** — Netflix `concurrency-limits`: additive-increase when healthy, multiplicative-decrease on distress.
- **Gradient / Gradient2** — `RTT_noload / RTT_actual` drives the limit (Netflix, Uber Cinnamon, Gitaly).
- **PID / PI-ES** — classic control applied to a throttle threshold.
- **Deep RL** — the 2025 frontier (arXiv 2511.03279) frames it as an MDP; strong results, but a model to
  train, trust, and explain.

### D. Fairness

Weighted Fair Queuing and Deficit Round Robin decide *who* gets served when demand exceeds supply. DRR is
O(1) and its quantum is measured in size units, so it already supports cost-based charging. But fairness
schedulers are blind to backend health, and health controllers are blind to fairness.

## 2. The gap

| Capability | Central Redis | Gossip/local | AIMD/Gradient | DRR/WFQ | **Tide** |
|---|:---:|:---:|:---:|:---:|:---:|
| No request-path hop | ✗ | ✓ | ✓ | ✓ | ✓ |
| Cost / weight as the unit | manual | ✗ | ✗ | ✓ | ✓ |
| Fair across tenants | ✗ | ✗ | ✗ | ✓ | ✓ |
| Adapts to backend health | ✗ | ✗ | ✓ | ✗ | ✓ |
| **Bounded cumulative overshoot** | ✓ | ✗ | ✗ | ✗ | ✓ |

The last row is the point. A central store gets it by being exact every step and paying a round-trip.
Everyone who escapes the round-trip loses the guarantee. **Tide keeps the guarantee without the round-trip by
trading instantaneous accuracy for accuracy over a horizon.**

## 3. The idea: admissions as a conserved quantity

Per tenant `k`, define the ideal cumulative admitted cost as a line in time, and the real one as the sum over
nodes:

```
A*(t) = R_k · t            (target)
A(t)  = Σ_n a_n,k(t)       (actual)
E_k(t) = A(t) − A*(t)      (the debt ledger)
```

`E_k` is how much the fleet has over-admitted (positive) or under-admitted (negative), as a running total. A
classic gossip limiter lets `E_k` wander and forgets it. Tide feeds it back into the refill rate as an
integral correction:

```
rate_n,k = max(0, s_n,k − K_I · E_k / N)
```

If the fleet over-admitted during a partition (`E_k > 0`), every node throttles afterward until the debt is
repaid. If it under-admitted, `E_k < 0` becomes a **credit** funding a controlled catch-up burst — capped at
the burst budget `B_k` so no tenant banks infinite savings.

**Why this is new:** sloppy counters, CRDT counters, and demand-gossip all let the count drift. None treat
the drift as a *debt with a repayment schedule*. Borrowing the integral term from PI control is old; applying
it to a *conserved admission count* rather than an instantaneous threshold is what turns "approximately right,
sometimes" into "exactly right, eventually, with a bounded gap."

### The three loops

1. **Loop A — request path (hot):** local GCRA in cost units, zero network, O(1). Implemented today.
2. **Loop B — gossip tick:** nodes exchange demand (EWMA) and admission counts; each sets its share
   `s_n,k ∝` its own demand; the fleet reconstructs `E_k`.
3. **Loop C — health governor (slow):** global `R(t)` breathes via AIMD on a latency-gradient signal; tenant
   weights split `R` across *active* tenants (work-conserving).

## 4. The guarantee (sketch)

The claim is not "Tide never over-admits." It will, briefly, during a partition. The claim is that total
over-admission is bounded and then erased.

1. During a partition of duration `τ`, disconnected nodes enforce their last-known shares (summing to ≤ `R_k`).
   Excess accrues only from stale demand estimates, bounded by `τ · R_k · ε` where `ε` is the max
   share-estimate error. So `E_k ≤ Δ_max = τ·R_k·ε + N·g`, with `g` one gossip period of in-flight admissions.
2. On reconnect, the integral term drains `E_k` at rate `K_I·E_k` — exponential decay, time constant `1/K_I`.
3. Therefore `|A(t) − A*(t)| ≤ Δ_max` for all `t`, decaying to 0 within `O(1/K_I)` after any disturbance. Over
   any window longer than the horizon, Tide is rate-exact.

**Tradeoff, stated plainly:** a tenant that got a free burst during a partition is throttled slightly below
its limit just afterward. That is correct (the average is preserved) but must be *visible* or it reads as a
bug — so `E_k` and "currently repaying" are first-class metrics. Stability needs `K_I` tuned against the
gossip period; too aggressive and the fleet oscillates (integral windup). Tide clamps the correction and caps
credit to prevent it.

Turning this sketch into a theorem, and validating it in `tide-sim`, is milestone M1/M4.

## 5. Reference pseudocode

```
# Loop A: request path (hot, zero network)
fn allow(node, tenant k, cost c) -> bool:
    now = monotonic()
    st  = node.local[k]              # GCRA: one 'tat' (theoretical arrival time)
    inc = c / st.rate                # rate from Loop B, already debt-corrected
    tat = max(st.tat, now)
    if tat - now > st.burst / st.rate:
        return false
    st.tat = tat + inc
    node.admitted[k] += c
    return true

# Loop B: gossip tick (off the hot path)
fn on_gossip_tick(node):
    broadcast({ demand: node.demand_ewma, admitted: node.admitted })
    peers = collect_recent_gossip()
    for k in tenants:
        total = sum(p.demand[k] for p in peers) + node.demand_ewma[k]
        share = R[k] * node.demand_ewma[k] / max(total, eps)
        A_actual = sum(p.admitted[k] for p in peers) + node.admitted[k]
        A_target = R[k] * (now() - epoch[k])
        E_k = clamp(A_actual - A_target, -B[k], B_debt_max[k])
        node.local[k].rate  = max(0, share - K_I * E_k / N)   # the novel line
        node.local[k].burst = B[k]

# Loop C: health governor (slow)
fn on_health_tick():
    g = rtt_noload / rtt_observed
    if g > 0.9: R_global += alpha        # additive increase
    else:       R_global *= beta         # multiplicative decrease
    for k in active_tenants:
        R[k] = R_global * w[k] / sum(w[j] for j in active_tenants)
```

## 6. Failure modes

| Scenario | What happens | Mitigation |
|---|---|---|
| Full partition | Each side over-admits up to `Δ_max` | Ledger repays on heal; bound is alertable |
| Integral windup | Debt spikes → over-throttle → oscillation | Clamp correction, cap credit, tune `K_I` |
| Clock skew | Target line drifts per node | Monotonic deltas, epoch sync on gossip |
| Gossip storm at high N | O(N²) chatter | SWIM membership + subset fan-out |
| Byzantine gossip | A node lies to grab quota | Signed gossip (v1 is cooperative-trust, stated plainly) |
| Single tenant/node | Ledger adds nothing | Collapses to plain GCRA; no overhead |

## 7. Is it actually novel?

Prior art Tide builds on:

- Demand-proportional gossip shares — **not new** (Raghavan et al. SIGCOMM '07, Doorman, rateguard, peerlimit).
- AIMD / Gradient health adaptation — **not new** (Netflix `concurrency-limits`, Uber Cinnamon).
- Cost-as-quantum fairness — **not new** (DRR since 1995).
- Integral control of a throttle — **not new** (PI/PI-ES).
- **The amortized conserved-quantity ledger** — a bounded, self-repaying admission debt giving a local-first
  limiter a provable long-run overshoot bound — **not found in prior art as a named mechanism**, nor is the
  five-way composition into one O(1) request path.

So: not "no one thought of any piece," but "no one assembled these pieces around this invariant and shipped it
open-source." A defensible, truthful claim — a better footing than an overclaim a reviewer can puncture.

## 8. Security

A rate limiter is a security control, so Tide has an explicit adversarial design. The headline idea connects
directly to §4: **`Δ_max` is not only a correctness bound, it is the maximum gain available to an attacker who
can induce a partition.** Minimizing and proving it is therefore a security objective, and the guarantee we
aim to publish is the stronger **"over-admission is bounded by `Δ_max` and repaid, even with up to `f`
Byzantine nodes"** — the *Byzantine-bounded overshoot* claim.

The coordination layer defends against a lying node with **signed gossip** and **robust aggregation** (trimmed
mean, not a sum, so one liar's influence is bounded), and against a future quantum adversary with
**post-quantum signatures** (ML-DSA). Quantum gives no speedup to the admission decision itself; the only
honest quantum angle is protecting the long-lived integrity of coordination.

- Attackers, assets, and threat/mitigation table: [THREAT_MODEL.md](THREAT_MODEL.md)
- Signed + robust + post-quantum gossip (the M2 design): [GOSSIP_SECURITY.md](GOSSIP_SECURITY.md)
- Adversarial validation (lying nodes, timed partitions, replay): [SIMULATION.md](SIMULATION.md) §5

## References

- Netflix — *Performance Under Load* / `concurrency-limits`
- Stripe — *Scaling your API with rate limiters*
- Google — Doorman; Raghavan et al., *Cloud Control with Distributed Rate Limiting* (SIGCOMM '07)
- GitHub — *How we scaled the GitHub API with a sharded, replicated rate limiter in Redis*
- Monzo — *Cooperative distributed rate limiting*
- rateguard, peerlimit, tower-acc (Gradient2/AIMD)
- Shreedhar & Varghese — *Deficit Round Robin*; AWS Builders' Library — *Fairness in multi-tenant systems*
- arXiv 2511.03279 — *Multi-Objective Adaptive Rate Limiting in Microservices Using Deep RL* (2025)
