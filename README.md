# Tide

[![CI](https://github.com/dataheadless/tide-ratelimit/actions/workflows/ci.yml/badge.svg)](https://github.com/dataheadless/tide-ratelimit/actions/workflows/ci.yml)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Java 21](https://img.shields.io/badge/Java-21-orange.svg)](https://adoptium.net/)

**A decentralized, cost-aware rate limiter that is fast like a local limiter and accurate like a central one — because it treats admitted traffic as a conserved quantity and repays its own overshoot.**

> ⚠️ **Status: v0.x, experimental.** The single-node kernel works and is tested. The distributed layers and the overshoot bound are in design and simulation. The bound is currently a proof *sketch*, not a verified theorem. See the [roadmap](#roadmap). Not yet ready for production.

## The problem

Every distributed rate limiter forces the same trade:

- **Central store** (one Redis): accurate, but every request pays a network round-trip and the store is a latency floor and a single point of failure.
- **Gossip / local**: no request-path network call, but during a network partition the fleet over-admits — and that error is silently lost forever.

Tide does neither. It enforces locally with **zero network calls on the request path**, and keeps a running **debt ledger** of how much the fleet has over- or under-admitted. After a disturbance, every node gently corrects its refill rate to repay the debt, so Tide is approximately right in the moment and *exactly* right over any window longer than its repayment horizon — with a bound on how far it can ever drift.

## Quickstart

The single-node kernel ([`Gcra`](tide-core/src/main/java/io/github/dataheadless/tide/Gcra.java)) is usable today:

```java
import io.github.dataheadless.tide.Gcra;

// 100 cost-units per second, tolerate a burst of 20 units.
Gcra limiter = new Gcra(100.0, 20.0);

// Requests are charged in *cost units*, not count — a cheap call is 1.0, an expensive one maybe 25.0.
if (limiter.allow(1.0)) {
    // serve the request
} else {
    // reject: 429 Too Many Requests
}
```

It is exact, O(1), thread-safe, and allocates nothing on the hot path, so garbage collection never touches an admission decision.

## Why not Bucket4j or Resilience4j?

They're excellent, and Tide builds on the same foundations. The difference: **they give you the counter; Tide gives you a _bounded_ distributed counter that repays its own drift.** If you run a single node, use them (or Tide's kernel — it's just GCRA). Tide earns its keep across a fleet, where the question is not "is this request under the limit?" but "has the whole fleet stayed under the limit, and if it drifted, is it correcting?"

## How it works

Three loops over one shared kernel:

1. **Request path (hot):** local GCRA in cost units, no I/O.
2. **Gossip tick:** nodes exchange demand and admission counts; each takes a demand-proportional share of the global limit, and the fleet reconstructs the **credit ledger** `E = admitted − target`.
3. **Health governor (slow):** the global limit itself breathes via AIMD on a backend-latency signal; tenant weights split it fairly.

The ledger is the new idea — an explicit, repayable error term that gives a local-first limiter long-run accuracy a plain gossip limiter never recovers. The engineering design is in **[docs/DESIGN.md](docs/DESIGN.md)**; the formal analysis — the ledger, the *conditional* partition bound, the repayment result, and a reproducible fluid experiment — is in the **[technical preprint](docs/TIDE-Research-Paper.md)**. A second preprint, **[TIDE-BQ](docs/papers/tide-bq/README.md)** ([PDF](docs/papers/tide-bq/TIDE-BQ-Research-Paper.pdf)), develops a Byzantine-resilient, post-quantum variant whose escrow gate gives a *duration-independent* overshoot bound (`A ≤ G + B + Δ`), trading some availability for a hard budget. Both papers' figures are reproduced as CI tests in `tide-sim`.

## Security

A rate limiter is a security control, so Tide is designed adversarially. The key idea: an attacker who can *sustain* an induced partition drives **unbounded** over-admission under the naive policy, so a finite bound `Δ_max` is a *design choice* (bounded duration, frozen shares, or escrow), not a free property — reaching it is the security goal (*conditional* Byzantine-bounded overshoot). The coordination layer resists a lying node with **signed gossip + robust (trimmed-mean) aggregation**, and a future quantum adversary with **post-quantum signatures (ML-DSA)**. Quantum offers no speedup to the limiter itself; that's stated plainly, not hyped.

- [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md) — attackers, assets, threats, mitigations
- [docs/GOSSIP_SECURITY.md](docs/GOSSIP_SECURITY.md) — signed, robust, post-quantum gossip (M2 design)
- [docs/SIMULATION.md](docs/SIMULATION.md) — adversarial validation harness

## Build

Requires JDK 21+ and Maven.

```bash
mvn -B verify      # compile + run tests
```

## Roadmap

- [x] **M0** — single-node GCRA kernel + tests
- [~] **M1** — `tide-sim`: **fluid model shipped** — reproduces the preprint's Table 1 in CI and demonstrates the conditional bound (naive = unbounded, escrow/frozen = bounded) ([design](docs/SIMULATION.md)). Next: the discrete, per-request multi-node + adversarial simulator.
- [ ] **M2** — `tide-gossip`: SWIM membership + signed, robust, post-quantum gossip ([design](docs/GOSSIP_SECURITY.md))
- [ ] **M3** — integrations: Spring Cloud Gateway filter, servlet filter, gRPC interceptor; Grafana dashboard of the ledger
- [ ] **M4** — formalize the bound as a theorem; benchmark vs. central-Redis and plain-gossip; write-up

Progress is tracked in [issues](https://github.com/dataheadless/tide-ratelimit/issues).

## Contributing

Contributions are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md) and the [Code of Conduct](CODE_OF_CONDUCT.md). Security issues: see [SECURITY.md](SECURITY.md).

## License

[Apache License 2.0](LICENSE) © 2026 The Tide Authors.
