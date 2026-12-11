# Tide — Threat Model

> Status: v0.1. Tide is a security control, so it has an explicit threat model. This document states what
> Tide protects, who the attacker is, and how each threat is handled. It also defines the adversarial tests
> that must pass before any "Byzantine-bounded" claim is made.

A rate limiter exists to stop abuse, so the adversarial frame is native, not a bolt-on. The decentralized
design (gossip + ledger) buys low latency and availability but **adds attack surface** — that surface is the
subject of this document.

## 1. Assets (what we protect)

| Asset | Why it matters |
|---|---|
| **The global-limit invariant** | The whole point: the fleet must not admit more than `R_k` per tenant over a horizon. |
| **Per-tenant fairness** | One tenant must not be able to starve others (blast-radius containment). |
| **Ledger integrity** | `E_k` drives throttling and credit; corrupting it forges burst allowance or denies service. |
| **Availability of the limiter itself** | A limiter that can be knocked over becomes a DoS amplifier. |
| **Confidentiality of limit state** | Leaking `Retry-After` / shares reveals which tenants are active and how close they are to their cap. |

## 2. Trust model

- **v1 (today): cooperative trust.** All enforcement nodes are assumed honest; gossip is unauthenticated.
  Suitable for a single trust domain (one service's own fleet) on a private network. **Not** safe across trust
  boundaries. This is stated plainly in the README and in code.
- **v2 (designed, see [GOSSIP_SECURITY.md](GOSSIP_SECURITY.md)): Byzantine-tolerant.** Gossip is authenticated
  and signed, demand is aggregated robustly, and a bounded number of lying nodes cannot break the invariant by
  more than the stated bound.

## 3. Attackers

| Attacker | Capability |
|---|---|
| **Abusive client** | Sends floods, retry storms, or deliberately expensive requests. No special access. |
| **Network adversary** | Can delay, drop, reorder, or **partition** traffic between nodes (on-path). |
| **Malicious tenant** | A legitimate but hostile tenant trying to exceed its share or starve neighbours. |
| **Compromised node** | An enforcement node that has been taken over and lies in gossip (Byzantine). |
| **Passive observer** | Watches responses/timing to infer limit state (side channel). |
| **Future quantum adversary** | Records traffic now to break classical signatures later ("harvest-now, decrypt-later"). |

## 4. Threats and mitigations

| # | Threat | Vector | Mitigation |
|---|---|---|---|
| T1 | **Resource-exhaustion / algorithmic-complexity attack** | One request costing 100–1000× normal | **Cost-unit charging** — limit *work*, not request count. Expensive calls are weighted. |
| T2 | **Tenant starvation** | Hostile tenant floods to crowd out others | Work-conserving weighted fairness; a tenant can only ever consume its weighted share of `R`. |
| T3 | **Partition-induction for a free burst** | Network adversary splits the fleet so each side over-admits | Over-admission is bounded by `Δ_max` and **repaid** on heal. See §5 — this bound *is* the attacker's max gain. |
| T4 | **Byzantine gossip (demand inflation)** | Compromised node reports huge demand to grab quota | **Robust aggregation** (trimmed mean / median, bounded per-node contribution) instead of a sum; see GOSSIP_SECURITY.md. |
| T5 | **Ledger forgery (credit inflation)** | Node fakes low admission counts to bank negative `E_k` (burst credit) | Signed, sequence-numbered admission reports; credit is clamped to `B_k`; epochs are tamper-evident. |
| T6 | **Gossip replay / spoofing** | Replaying or forging old gossip to rewind shares | Per-message signatures + monotonic sequence numbers + short epochs; reject stale. |
| T7 | **Eclipse attack on membership** | Isolate a node by controlling its SWIM peers | Authenticated membership; diverse, pinned seed peers; minimum peer diversity before trusting shares. |
| T8 | **Side-channel limit disclosure** | Timing / precise `Retry-After` leaks active tenants and headroom | Add jitter to `Retry-After`; avoid per-tenant-distinguishable timing; coarse-grained hints only. |
| T9 | **Limiter-as-amplifier DoS** | Flood the gossip/control plane to knock out enforcement | Gossip is off the request path; on gossip failure a node **fails safe** to its last-known local shares (keeps enforcing, never opens up). |
| T10 | **Harvest-now-decrypt-later** | Record signed gossip to forge it once classical crypto breaks | **Post-quantum signatures** (ML-DSA) on gossip; see GOSSIP_SECURITY.md §4. |

## 5. The central insight: `Δ_max` is the adversary's budget

Tide's local-first design admits extra traffic during a partition, bounded by `Δ_max` (DESIGN.md §4). From a
security standpoint this is not just a correctness bound — it is the **maximum gain available to an attacker
who can induce a partition.** Therefore:

- Minimizing and *proving* `Δ_max` is a security objective, not only a performance one.
- The guarantee we aim to publish is stronger than "approximately correct": it is **"over-admission is bounded
  by `Δ_max` and repaid within `O(1/K_I)`, even in the presence of up to `f` Byzantine nodes."** That is the
  "Byzantine-bounded overshoot" claim, and it is what makes Tide a security contribution and not just a
  systems one.

## 6. Validation — adversarial testing (gates the claim)

No "Byzantine-bounded" or "attack-resistant" language ships until these pass, implemented as an adversarial
mode in the simulator (see [SIMULATION.md](SIMULATION.md)):

- **A1 — Timed partition.** Inject partitions of chosen duration/timing; assert `max |E_k| ≤ Δ_max` and that
  `E_k → 0` within the repayment horizon after heal.
- **A2 — Lying nodes.** Up to `f` nodes report adversarial demand/admission values; assert the invariant holds
  within the degraded bound under robust aggregation, and fails loudly under naive summation (to prove the
  mitigation matters).
- **A3 — Replay / stale gossip.** Replay old signed messages; assert they are rejected and shares are unmoved.
- **A4 — Fairness under attack.** One hostile tenant floods; assert honest tenants keep their shares.
- **A5 — Kernel fuzzing.** Property-based / fuzz tests on `Gcra` (random costs, clocks, concurrency) asserting
  it never admits above rate+burst and never throws on valid input.

## 7. Non-goals (stated honestly)

- Tide is **not** a WAF, IDS, or DDoS scrubber; it is an admission control. Volumetric L3/L4 floods are
  upstream's job.
- v1 does **not** defend across trust boundaries (cooperative trust only).
- Tide does not authenticate *end users* — it enforces limits on identities your auth layer already
  established.
