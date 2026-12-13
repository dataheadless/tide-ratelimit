# M2 — `tide-gossip`: the real coordination layer

> Status: Phases 1–3 landed. M2 turns N independent single-node limiters into one coordinated fleet —
> moving the control law the simulator validates onto a real network. The guarantee analysis is in
> [DESIGN.md](DESIGN.md) §4 and the preprints; the security design is in [GOSSIP_SECURITY.md](GOSSIP_SECURITY.md);
> this document is the engineering plan.

## The de-risking idea

The share/ledger control law is already written and CI-validated inside the simulator. Rather than
re-implement it for production, we **extracted it into a pure, tested component** —
[`ShareController`](../tide-core/src/main/java/io/github/dataheadless/tide/ShareController.java) in `tide-core`
— that both the simulator and the production coordinator call. The simulator's modelled `GossipBus` is then
just an in-memory implementation of the real transport interface, so the deterministic partition/repayment
and adversarial tests keep guarding the code that actually ships.

## Settled decisions

| Decision | Choice | Why |
|---|---|---|
| Transport & membership | **Minimal UDP + static peer list** first; SWIM failure detection later | No heavy dependency, full control, fits the zero-dependency-core ethos |
| Trust model | **Cooperative-trust first** (unauthenticated, single trust domain), sign later | Matches THREAT_MODEL v1; a working fleet soonest, honestly scoped |
| Coordination granularity | **Per tenant/policy**, not per key | Bounded gossip payload; matches how real quota systems work |

## Module layout (`tide-gossip`)

| Piece | Job | Status |
|---|---|---|
| `ShareController` (`tide-core`) | Pure control law: visible peer demand + admissions → this node's rate | **done (Phase 1)** |
| `ResizableLimiter` (`tide-core`) | Fill-preserving dynamic-rate GCRA: resize per epoch with no spurious burst | **done (Phase 2)** |
| `GossipState` | Per-node record: demand, cumulative admissions, epoch, sequence number | **done (Phase 2)** |
| `MessageCodec` | Binary (de)serialization of a state frame; rejects malformed/truncated input | **done (Phase 2)** |
| `Transport` (SPI) | Send/receive bytes to peers; `InMemoryTransport` + `UdpTransport` | **done (Phase 2/3)** |
| `GossipNode` | Ties the limiter + `ShareController` + `Transport` + an epoch tick together | **done (Phase 2; real clock Phase 3)** |
| `Membership` | Static/config peer list (`StaticMembership`); SWIM failure detection later | **done (static, Phase 3)** |
| `MessageSigner` | Signing is a no-op SPI first (cooperative trust) | Phase 4 |

## Phases

1. **Extract `ShareController`** — pure control law in `tide-core`, with the simulator refactored to use it.
   **Landed.**
2. **In-memory coordinator** — `GossipNode` over an `InMemoryTransport`; multi-node in-process integration
   tests that replay the simulator's partition scenarios against the *real* coordinator code path. **Landed.**
   The two-node partition test drives the real coordinator and measures, deterministically: fully connected,
   fleet debt stays at the aggregate burst allowance `N·B` (40, no drift); under a partition, naive gossip
   ends **+230** over target and never repays, while Tide over-admits then repays back to **exactly 0** — the
   simulator's result, reproduced by the code that will run over a socket.
3. **Real transport** — UDP gossip + static peer list + an epoch clock; a runnable multi-process demo.
   **Landed.** `UdpTransport` (one frame = one datagram, best-effort, loss/reorder tolerant), `StaticMembership`
   behind a `Membership` SPI, `GossipNode.start()` ticking on `System.nanoTime()`, and
   [`GossipDemo`](../tide-gossip/src/main/java/io/github/dataheadless/tide/gossip/demo/GossipDemo.java). Two
   independent JVMs over loopback UDP discover each other and settle at ~50/s each for a 100/s target; kill one
   and the survivor reclaims the whole target once its peer ages out. See [GOSSIP_DEMO.md](GOSSIP_DEMO.md).
4. **Hardening** — SWIM membership; signed, sequence-numbered gossip; then the robust-aggregation and
   post-quantum (ML-DSA/ML-KEM) work already designed in [GOSSIP_SECURITY.md](GOSSIP_SECURITY.md).

## Risks, stated up front

- **Clock skew.** The ledger target is `R·t`, so nodes need roughly-aligned epoch clocks. We will state a
  bounded-skew assumption explicitly and have each node use its own monotonic clock within an epoch.
- **Coordination granularity at scale.** Coordinating per key does not scale to millions of keys; per
  tenant/policy keeps the gossip payload bounded. Hot-key coordination is a possible later extension.
- **Async correctness.** Real loss, reordering, and concurrency are harder than the simulator's lockstep
  epochs. The `InMemoryTransport` integration tests (Phase 2) are the bridge: same logic, injected adversity,
  still deterministic.
- **Cooperative trust is a real limitation, not a TODO we hide.** Until Phase 4, `tide-gossip` is safe only
  within a single trust domain (one service's own fleet on a trusted network). This is stated in the README
  and in code, exactly as the threat model requires.
