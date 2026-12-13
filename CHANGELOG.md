# Changelog

All notable changes to this project are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
- `tide-core`: single-node `Gcra` kernel — exact, O(1), thread-safe, allocation-free on the hot path,
  charging admissions in cost units with a configurable burst tolerance.
- Project scaffolding: Maven multi-module build, CI, contribution and security policies, and the full
  design document in `docs/DESIGN.md`.
- Security design: `docs/THREAT_MODEL.md` (attackers, assets, threat/mitigation table), `docs/GOSSIP_SECURITY.md` (signed gossip, robust trimmed-mean aggregation, and post-quantum ML-DSA/ML-KEM authentication for M2), and `docs/SIMULATION.md` (the `tide-sim` design including an adversarial red-team mode). Added a Security section to the README and design doc.
- `docs/TIDE-Research-Paper.md`: technical preprint with the formal ledger, the *conditional* partition bound, the post-reconciliation repayment result, and a reproducible fluid experiment.
- `tide-sim` module (M1, fluid layer): `FluidLedger` reproduces the preprint's repayment experiment — a CI test asserts Table 1 to the published digits — and `PartitionModel` encodes the conditional-bound counterexample (naive demand-proportional shares grow debt without bound; escrow/frozen shares hold a flat envelope). `SimMain` emits both datasets as CSV for plotting. A cross-check also surfaced a prose slip in the preprint §4 (admitted vs. repaid figures are swapped; Table 1 is correct).
- `docs/TIDE-BQ-Research-Paper.pdf`: second preprint — a Byzantine-resilient, post-quantum variant whose escrow gate gives a duration-independent bound `A ≤ G + B + Δ` (Theorem 3) plus a recovery bound with outstanding rights (Theorem 4).
- `tide-sim`: `EscrowBudget` and `RecoveryModel` reproduce TIDE-BQ's §5 sizing example (stock cap 28,000; 5% overshoot over 60 s, 0.5% over 600 s) and its Figure 2 recovery curves (1% at ≈46.05 s proportional, 50 s fixed-withholding clearance, 60 s robust envelope) as CI-asserted tests.
- `tide-sim` (M1, event layer): the discrete, per-request **multi-node event simulator** (`ClusterSim`, `GossipBus`, `Workload`, `SharePolicy`, `RunResult`) drives the real `Gcra` kernel across a modelled gossip bus with partitions and Byzantine liars. CI assertions (`ClusterSimTest`) show, from individual admission decisions: naive shares over-admit during a split and never repay; Tide accrues the same debt then repays it to zero after heal; naive debt grows without bound in partition duration while escrow holds a duration-independent envelope; and robust aggregation resists a demand-inflation liar. Adds a GCRA property/fuzz test (A5).
- `tide-core`: `LimiterRegistry<K>` — a keyed collection of per-tenant/per-key limiters with a bounded footprint (idle-TTL + `maxKeys` LRU eviction) and admitted/rejected/keys counters; zero external dependencies. `Gcra` gains a state-carrying constructor and `tatNanos()` so a limiter can be resized while preserving its burst fill level.
- `tide-micrometer`: a Micrometer `MeterBinder` (`TideMetrics`) publishing `tide.limiter.{admitted,rejected,keys}`.
- `tide-servlet`: a `jakarta.servlet` `RateLimitFilter` (429 + `Retry-After`, pluggable key/cost resolvers) for any Jakarta servlet container and Spring MVC.
- `tide-bench`: JMH microbenchmarks for the kernel and the registry (hot path ≈ 0 B/op), packaged as a runnable `benchmarks.jar`.
- Release plumbing: Maven Central POM metadata (developers, SCM, issue management), a `release` profile (sources + javadoc jars, GPG signing, Central Portal publishing), and `RELEASING.md`. Published libraries are `tide-core`, `tide-micrometer`, `tide-servlet`; `tide-sim` and `tide-bench` are not published.
- `tide-core`: `ShareController` — the share/ledger control law extracted as a pure, stateless function (local-static, demand-proportional, and ledger-corrected policies; SUM/BOUNDED aggregation). The multi-node simulator now delegates its rate decision to it, so the simulation validates the exact code the production coordinator runs.
- `tide-core`: `ResizableLimiter` — a dynamic-rate GCRA that resizes between control epochs while preserving the burst *fill fraction* (not the raw TAT), so a rate change grants no spurious burst and a tiny rate books no phantom credit.
- `tide-gossip` module (M2 Phase 2, experimental): the real distributed coordinator. `GossipNode` ties a local `ResizableLimiter`, the `ShareController`, and a `Transport` SPI together with a two-phase epoch tick; `GossipState` + `MessageCodec` are the on-the-wire unit (binary, zero-dependency, rejects malformed frames); `InMemoryTransport` is a deterministic, partition-injectable in-process transport. A multi-node integration test replays the simulator's partition scenario against the real coordinator: fully connected the fleet holds the aggregate burst allowance with no drift, under a partition naive gossip ends well over target and never repays, and Tide over-admits then repays to zero. Cooperative-trust only (single trust domain).
- `tide-gossip` (M2 Phase 3, experimental): the coordinator now runs over the wire. `UdpTransport` sends one state frame per datagram (best-effort, loss/reorder tolerant, with a receive daemon that drops undecodable frames); `Membership`/`StaticMembership` is a config-supplied peer list; `GossipNode.start()` ticks on a real `System.nanoTime()` epoch clock. `GossipDemo` is a runnable multi-process demo — two independent JVMs over loopback UDP discover each other and converge to a fair split of one target, and a killed gateway's share is reclaimed once it ages out (see `docs/GOSSIP_DEMO.md`). Tests cover a real-socket frame round-trip and a two-node convergence over UDP. The gossip port is unauthenticated until Phase 4.

### Changed
- Reconciled the design docs with the preprint and **corrected an overclaim**: the overshoot bound is *conditional*, not absolute. Under the naive demand-proportional policy a sustained partition yields unbounded over-admission; a finite `Δ_max` requires a bounded-duration assumption, frozen shares, or conserved quota rights (escrow). Updated `DESIGN.md §4/§8`, `THREAT_MODEL.md §5` and the README Security section accordingly.

[Unreleased]: https://github.com/dataheadless/tide-ratelimit/commits/main
