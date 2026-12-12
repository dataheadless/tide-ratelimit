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

### Changed
- Reconciled the design docs with the preprint and **corrected an overclaim**: the overshoot bound is *conditional*, not absolute. Under the naive demand-proportional policy a sustained partition yields unbounded over-admission; a finite `Δ_max` requires a bounded-duration assumption, frozen shares, or conserved quota rights (escrow). Updated `DESIGN.md §4/§8`, `THREAT_MODEL.md §5` and the README Security section accordingly.

[Unreleased]: https://github.com/dataheadless/tide-ratelimit/commits/main
