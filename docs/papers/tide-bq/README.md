# TIDE: Byzantine-Resilient and Post-Quantum Secure Distributed Rate Limiting with Bounded Adversarial Overshoot

**Ali Adnan** · Research preprint v0.1 · 12 December 2026

**Abstract.** A distributed rate limiter can admit requests during a network partition using local allocations, but a feedback controller can only repay excess consumption after it occurs. We propose TIDE-BQ, a permissioned extension of TIDE that puts conserved spending rights at an independently enforced resource boundary. A Byzantine fault-tolerant committee commits allocations in batches, while resource gates debit rights locally. For every real-time interval $(s,t]$, we prove that charged work is at most the integrated policy rate plus the outstanding-stock cap and a single mint-batch allowance. The allowance can be included in the configured normal burst, yielding a total additive ceiling of $B+\Delta$ even when the partition has no known end. We also derive a finite-time debt-repayment bound that includes rights outstanding at recovery. A proposed post-quantum profile uses ML-DSA for authorization and ML-KEM for session key establishment. The public Java artifact contains a local GCRA kernel and a fluid simulator. The certified escrow protocol, enforcement gates, and cryptographic profile remain proposed. The evaluation in this preprint consists of proofs and analytical examples.

**Keywords.** Distributed rate limiting, Byzantine fault tolerance, escrow, post-quantum authentication, admission control, inference infrastructure.

## Introduction

Requests to a shared service can vary widely in cost. A short inference call and a long generation may consume very different amounts of GPU time and output tokens. A centralized quota check can serialize admission to a common budget. A local check can avoid a wide-area round trip, but its decisions depend on the rights and policy visible at its site. A network partition leaves different sites making decisions from different information.

TIDE models fleet-wide deviation from the target as a repayable accounting error [1](#ref-1), [2](#ref-2). If excess work is detected, the controller reduces future admission. This improves cumulative accounting under appropriate recovery conditions. During isolation, however, demand estimates can diverge, and a signed report from a compromised process can still contain false demand or consumption. A safety guarantee must limit resource access even when the control feedback is delayed or false.

TIDE-BQ assigns permission to consume through an escrow ledger. It uses two distinct mechanisms: a hard safety envelope that controls how much work can execute and a debt controller that shapes future issuance when the fleet has already exceeded its nominal target. This paper contributes (1) a protocol and trust model that accounts for outstanding rights through partitions and reconfiguration, (2) a sliding-window bound with explicit mint quantization, (3) a recovery bound that accounts for old grants, and (4) a cryptographic profile and evaluation plan. The conservation proof is independent of the accuracy of demand estimates.

## Related work

Raghavan et al. studied distributed enforcement of aggregate service limits and evaluated the trade-off between estimation error and communication [3](#ref-3). Escrow transactions reserve portions of a shared quantity to permit concurrent local updates [4](#ref-4). Balegas et al. apply that principle to numeric invariants in eventually consistent databases [5](#ref-5). TIDE-BQ uses the same conservation principle and assigns enforcement to trusted gates under a Byzantine application and committee fault model. Albouy et al. study resource bounds on Byzantine influence in open CRDT systems [6](#ref-6). Our model is permissioned and bounds resource expenditure over real-time intervals.

PBFT and HotStuff provide examples of authenticated Byzantine replication [7](#ref-7), [8](#ref-8). Here, replicated agreement protects the grant ledger, while the gate protects actual execution. The original TIDE simulator represents an optimistic policy and an idealized frozen or escrow split. In its escrow case the aggregate is set to the nominal target by construction. It provides a baseline for the fluid algebra. Executable grants, metered resource access, and cryptographic consensus are outside that simulator.

## System and threat model

Consider one resource scope, such as an inference tenant’s output-token budget. A scope has a nonnegative, locally integrable policy rate $R(u)$ in cost units per second, set by versioned policy. For $s<t$ define

$$
G(s,t)=\int_s^t R(u)\,du,\qquad
E(t)=A(0,t)-G(0,t),
$$

where $A(s,t)$ is the sum of charges committed at the resource boundary in $(s,t]$. The model counts physical consumption at its metered accounting event when charges are atomic at the chosen resource granularity. Section [5.1](#reservations-and-actual-physical-use) covers work that can remain in flight between accounting and physical use. We use $B$ for the normal burst allowance and $\Delta$ for the optional emergency allowance. The service objective is

<a name="eq-target"></a>

$$
A(s,t)\le G(s,t)+B+\Delta\quad\text{for all }s<t. \tag{1}
$$

The signed ledger $E(t)$ expresses deviation from a fixed accounting origin. Its positive part is debt. Negative ledger values convey historical underuse and confer no spending rights.

#### Adversary.

The network may delay, drop, duplicate, or reorder messages and partition for arbitrary durations. Arbitrarily many clients and admission applications may act maliciously, and at most $f$ of the $n=3f+1$ active allocation replicas are Byzantine. The fault bound applies throughout each committee epoch, including to signing keys accepted for that epoch. The adversary may have quantum computation subject to the security assumptions of the authentication profile.

#### Trusted boundary.

Every path to the scoped resource passes through a gate that controls execution, measures cost conservatively, and maintains durable, nonforkable spending state. A crash can leave rights stranded. On uncertain state recovery, the gate stops spending until state continuity or safe fencing is established. Committee replication preserves safety under the stated fault bound. Liveness needs eventual communication and the chosen consensus protocol’s timing assumptions. The model requires a trusted conservative source of elapsed budget at minting, and authenticated gate evidence or an authoritative resource fence for retiring outstanding liabilities. Network synchrony is unnecessary for the bound itself.

<a name="prop-limits"></a>

**Proposition 1** (Partition and enforcement limits). *If $k\ge2$ isolated components each sustain an independent allocation of the full constant rate $R>0$, excess during a partition of length $T$ is $(k-1)RT$. If protected work can bypass all constrained enforcement and can be consumed in arbitrary quantities, no finite protocol-level overshoot cap applies to that work.*



*Proof.* Summing the component rates gives $kR$, so subtracting $RT$ yields the first claim. For the second, an arbitrary quantity of work outside the gate’s accounting can exceed any finite allowance in a window. Both conclusions hold regardless of the authentication of accounting messages. ◻


## Protocol design

<a name="fig-architecture"></a>

```mermaid
flowchart LR
  P["Policy and pacing"] --> L["BFT grant ledger"]
  L <-->|Allocation feedback| C["Recovery controller"]
  L -->|Certified rights| G["Resource gate"]
  G -.->|Spend evidence| L
  A["Application and GCRA"] --> G
  G -->|Metered execution| R["Protected resource"]
```

*Figure 1. The committee authorizes batches. The resource gate debits them on the local path. Dashed arrows indicate asynchronous accounting and allocation feedback.*

### Grant state and conservative liabilities

A right is a fixed-point cost unit. It can appear in the committee reserve, a gate’s unspent balance, or a reservation that remains available only to its owning gate and execution. These states are disjoint. A committed but undelivered grant already belongs to the gate. The committee initially accounts for its full face value.

Each grant carries the protocol purpose and version, cluster, resource and tenant scope, policy and committee epoch, ledger position, unique grant ID, gate identity and incarnation, class and amount, and a digest binding the grant to the committed state. A gate verifies the committed decision under its current trust policy before crediting the grant. It persists import and spending state across restarts. A grant retransmission is an idempotent delivery of the same balance. The consensus protocol serializes reserve changes and provides a committed decision, with its prescribed locking and view-change rules. A set of $2f+1$ signatures on a proposal alone is insufficient to establish finality.

Let $V$ be committee reserve and $U_g$ a conservative bound on the amount of grant $g$ that can still be debited. The committee tracks

$$
\widehat S=V+\sum_g U_g .
$$

For every live grant, the initial $U_g$ is its face value. The committee lowers $U_g$ only on authenticated, monotone evidence of an irreversible debit or burn. A report on a durable cumulative debit watermark replaces the prior watermark only when it advances it. Settlement of unused reservations moves rights back within the same grant. An amount already credited as consumed or destroyed never becomes a refund. The gate may produce spend evidence asynchronously, so the actual unspent stock $S$ satisfies $S\le \widehat S$. Stale evidence shrinks available headroom and can reduce throughput. It cannot enlarge the budget.

| **Transition**         | Preconditions                                                                               | Effect on unspent rights                                            |
|:-----------------------|:--------------------------------------------------------------------------------------------|:--------------------------------------------------------------------|
| **Mint**               | Certified pacing and stock headroom                                                         | Create paced units in reserve.                                      |
| **Grant**              | Committed debit from reserve, one gate incarnation                                          | Move units from reserve to one grant, even if delivery is delayed.  |
| **Reserve or release** | Durable exclusive hold, or evidence that the unused hold cannot execute                     | Move units within the grant, with the same stock.                   |
| **Debit**              | Gate covers the cost before metered work executes                                           | Permanently remove charged units.                                   |
| **Close**              | Durable revocation or equivalent resource fence, with final balance evidence for any return | Return proven unspent units once or burn proven unspendable rights. |

Abstract rights transitions. The ledger cannot credit a returned balance until the previous grant has lost the ability to spend it.

### Mint pacing and emergency credit

The committee maintains a cap $C$ on $\widehat S$. An issuance that would exceed it is reduced or denied. Each successful mint batch $j$ creates $m_j>0$ units at its committed activation time $\theta_j$. In a paced implementation choose a maximum batch size $\mu$, strictly ordered activation times, and require

<a name="eq-pace"></a>

$$
m_j\le \mu,\qquad m_j\le G(\theta_{j-1},\theta_j). \tag{2}
$$

The second condition uses a conservative lower bound on the integral, verified across the ordering of activations and the relevant policy epochs. Initial state is allocated within $C$ and uses a preceding time anchor for later mints. Unused generation between successful activations is discarded. A stalled mint cannot accumulate a queue of ready-to-spend batches. Logical consensus rounds alone establish ordering and need a separate conservative time or budget source for rate enforcement. One possible implementation uses a trusted monotone time source with a certified lower bound on elapsed real time across failover, and stops minting when the bound cannot be established. Designing and validating that source is an implementation requirement.

Choose $0\le\mu\le B$ and $C=B+\Delta-\mu$. If emergency rights are tracked separately, normal stock is capped at $B-\mu$ and emergency stock at $\Delta$. Both classes draw from the same paced budget. Emergency rights are prefunded and allocated to gates before isolation when desired. Local demand, a recovery tick, and a membership change cannot replenish them. A committee may prefer normal replenishment or withhold emergency replenishment until debt is repaid. These choices affect availability while preserving Eq. [(1)](#eq-target). With an ideal fluid mint, the mint allowance vanishes and $C=B+\Delta$.

### Placement, recovery, and reconfiguration

On the request path, the application may use GCRA to shape its offered work. At the gate, a durable transaction checks the authorized grant balance, scope, and operation identifier, and debits or reserves a conservative cost before admitting execution. The resource accepts an operation identifier at most once. If storage and execution cannot share a transaction, a durable dispatch record and an idempotent resource consumer can implement the boundary. If dispatch status is ambiguous and the resource cannot prove the work stopped, the hold stays unavailable. A retry after response loss must recover the previous result or the pending operation. Local durability, contention, and metering still affect latency.

The committee keeps any unfenced grant live in its liabilities even if the gate is disconnected. A close can return a verified remaining balance only after the old spend path has been disabled durably. Closing consumes the outstanding liability once, and the amount returned cannot exceed that liability. Expiry can serve as a fence only with an enforcement guarantee about the clock and the protected operation; the proposed baseline uses explicit fencing and does not depend on wall-clock expiry. A committee transition commits the successor configuration and hands off a unique certified checkpoint preserving all old liabilities, the mint cursor, policy history, and replay state. A successor can issue only from that checkpoint. Membership changes use a reconfiguration protocol with an authenticated handoff. The same-epoch quorum argument alone does not establish safety between disjoint committees. When continuity cannot be verified, new issuance halts.

Applications may report demand to improve allocation. A constrained scheduler can project demand-weighted shares onto policy ceilings and available reserve. Consistent measurements from redundant observers may support robust estimators. Per-gate spend is additive across distinct scopes, and robust trimming of those heterogeneous counts can undercount legitimate work. The grant ledger accepts independent gate evidence for accounting. Demand manipulation may still cause unfair allocation or stranded rights.

For example, with a cap of eight units, a grant of six leaves two in reserve. A disconnected gate spends four, leaving true stock four while the committee still records eight. On receipt of the four-unit debit watermark, the accounted stock drops to four. If the gate then durably closes and returns the two remaining units, reserve rises from two to four while the old liability falls from two to zero. Neither delayed delivery nor a duplicate close increases the available stock.

## Sliding-window safety

<a name="lem-mint"></a>

**Lemma 2** (Mint envelope). *Let $M(s,t)$ count rights minted in $(s,t]$. Under Eq. [(2)](#eq-pace), $M(s,t)\le G(s,t)+\mu$.*



*Proof.* An interval with no mints is immediate. Otherwise let $a$ and $b$ be the first and last activation indices in the interval. Bound $m_a$ by $\mu$. For $j>a$, each interval $(\theta_{j-1},\theta_j]$ lies within $(s,t]$ and these intervals are disjoint. Summing their integrated budgets gives at most $G(s,t)$. The allowance covers the batch whose earning interval can cross the left endpoint. ◻


<a name="thm-main"></a>

**Theorem 3** (Duration-independent overshoot). *Assume the trust conditions of Section [3](#system-and-threat-model), the rights transitions of Section [4](#protocol-design), a certified mint envelope $M(s,t)\le G(s,t)+\mu$, and the stock bound $\widehat S(t)\le C$. Then every interval $(s,t]$ satisfies

$$
A(s,t)-G(s,t)\le C+\mu.
$$

In particular, setting $C=B+\Delta-\mu$ gives Eq. [(1)](#eq-target).*



*Proof.* Initially, each unspent unit belongs to exactly one stock location, and $0\le S(0)\le\widehat S(0)\le C$. In the abstract transition order, grants and reservation moves preserve total stock. A close can preserve or decrease it: a return moves only proven unspent units and prevents future local use. A mint increases true and conservatively accounted stock by the same amount and is subject to the cap. A metered debit or burn lowers true stock. An authenticated update to $\widehat S$ cannot lower it below remaining true stock because only irreversible, nonduplicated transitions reduce a liability. This establishes $0\le S\le\widehat S\le C$ at every cut.

Let $X(s,t)\ge0$ count rights irrevocably retired unspent in the window. Each charged unit removes one right. Conservation gives

$$
S(t)=S(s)+M(s,t)-A(s,t)-X(s,t).
$$

Thus $A(s,t)\le S(s)+M(s,t)\le C+G(s,t)+\mu$. Events at the endpoints follow the half-open convention. The argument is independent of partition duration and of demand or reconciliation messages from untrusted processes. ◻


#### Tightness and availability.

For a fluid mint, start a window with stock $C$, spend it, and spend new rights as they accrue under saturated demand. Then $A(s,t)=G(s,t)+C$. With paced batches, a window can start just before a batch earned before its left endpoint. For $0<\mu\le C$, a schedule can spend stock $C$ just after the window starts and then admit a due batch of $\mu$ after spend evidence reaches the committee. If that exchange is arbitrarily fast in the model, excess approaches $C+\mu$ as the time between those events tends to zero. A particular implementation can realize smaller excess. When no committee quorum or usable mint source remains, a gate may continue only until its currently valid rights are consumed. A region with no rights can reject work even while another region has unused rights.

#### Sizing example.

For $R=10{,}000$ cost units/s, $B=20{,}000$, $\Delta=10{,}000$, and $\mu=2{,}000$, the outstanding-stock cap is $28{,}000$. A 60-second window permits at most $630{,}000$ charged units, 5% above the nominal $600{,}000$. The same additive ceiling is 0.5% over a 600-second window. Two unrestricted isolated regions at the full rate would exceed the nominal budget by $600{,}000$ after 60 seconds. These amounts are analytical bounds and illustrations. During an outage of the minting quorum, preissued gate balances can be substantially below the allowance of the fleet-wide rate envelope.

### Reservations and actual physical use

For an output-token budget, one design reserves a maximum generation size, debits token quanta at the gate as they become irrevocable for execution, and returns unused rights only after termination. Unused reservations remain part of $S$ and confer no additional capacity. If a backend only measures the full request after completion, preauthorization cannot use that completion timestamp as evidence for a real-time usage theorem. Let $P(s,t)$ denote physical consumption and $H(s)$ the maximum physical work after $s$ backed by debits committed at or before $s$. If new debits conservatively cover their eventual work and each debit funds execution once, then $P(s,t)\le H(s)+A(s,t)$. A known in-flight cap $H_{\max}$ adds that amount to the physical-use envelope. A gate that can meter at the actual execution boundary, or keeps unexecuted reservations in the stock until that boundary, can account for work at the theorem’s stated granularity. Rate or volume metrics also cannot bound point-in-time occupancy such as KV cache bytes. That resource needs a separate occupancy guard. A deployment can maintain distinct rate budgets for prompt tokens, output tokens, and metered GPU work. When a request draws on several budgets, the gate must commit every required hold before dispatch.

## Consumption-debt recovery

Conservation bounds overshoot without needing a timely debt estimate. The recovery controller reduces future issuance to bring $E$ back toward the nominal target. Let $\tau$ be the start of a certified recovery epoch. Assume a reconciliation cut provides an upper bound $D_\tau\ge\left[E(\tau)\right]_{+}$ and $L_\tau\ge S(\tau)$. The former can be built by combining a consistent accounting cut with worst-case spend for unresolved grants. The latter may use $\widehat S(\tau)$. A safe overestimate can oversuppress admission. Both bounds must include the effects of asynchronous cut construction.

<a name="thm-recovery"></a>

**Theorem 4** (Repayment with outstanding rights). *Let $0<\rho\le1$. While the recovery policy stays active, mint against budget $(1-\rho)R(u)$ with batch allowance $\mu_{\mathrm r}$, without catch-up or background issuance from the previous policy. Then

$$
E(t)\le D_\tau+L_\tau+\mu_{\mathrm r}-\rho G(\tau,t),\qquad t\ge\tau .
$$

For constant $R>0$, positive debt is zero by

$$
T=\frac{D_\tau+L_\tau+\mu_{\mathrm r}}{\rho R}
$$

seconds after $\tau$, provided recovery remains active through that time.*



*Proof.* Conservation gives $A(\tau,t)\le S(\tau)+M(\tau,t)$. Apply the reduced mint envelope, use $E(t)=E(\tau)+A(\tau,t)-G(\tau,t)$ and substitute the upper bounds. The resulting right-hand side is nonpositive as soon as the withheld nominal budget covers the numerator. ◻


This bounds positive cumulative deviation from the chosen origin. Short windows still use the burst allowance, and admission during recovery depends on available grants. Old grants may all remain spendable while future issuance is suppressed. Suppression need not be lifted before the certified deadline unless a reconciled cut proves that the debt has cleared. A change in demand may let debt clear earlier. If the nominal rate is zero throughout recovery, no positive nominal budget accrues to repay debt. When policy varies, repayment depends on the integral in Theorem [4](#thm-recovery).

For comparison, in the ideal fluid feedback model, with immediate fleet-wide enforcement, exact observations, saturated demand, and no outstanding-rights transient, the controller sets admission rate to $\max(0,R-D/H)$ for debt $D>0$ and time constant $H$. In the unclipped regime $D_0\le RH$, debt is $D(t)=D_0e^{-t/H}$. Above that regime, admission starts at zero until $D$ reaches $RH$. Exponential recovery reaches a positive tolerance in finite time and approaches zero asymptotically. A constant withheld fraction gives the ideal fluid trajectory $D(t)=\max(0,D_0-\rho Rt)$ when the realized admission rate equals the reduced ceiling until clearance.

<a name="fig-recovery"></a>

| Seconds | Proportional fluid debt | Fixed withholding | Upper bound with residual rights |
| ---: | ---: | ---: | ---: |
| 0 | 100,000 | 100,000 | 120,000 |
| 10 | 36,788 | 80,000 | 100,000 |
| 20 | 13,534 | 60,000 | 80,000 |
| 40 | 1,832 | 20,000 | 40,000 |
| 50 | 674 | 0 | 20,000 |
| 60 | 248 | 0 | 0 |

*Figure 2. Analytical recovery at <span class="math inline"><em>R</em> = 10, 000</span> units/s with <span class="math inline"><em>D</em><sub>0</sub> = 100, 000</span>, <span class="math inline"><em>H</em> = 10</span> s, and <span class="math inline"><em>ρ</em> = 0.2</span>. The upper bound clears by 60 s when <span class="math inline"><em>L</em><sub><em>τ</em></sub> + <em>μ</em><sub>r</sub> = 20, 000</span>.*

For the parameters in Figure [2](#fig-recovery), ideal fixed withholding clears in 50 seconds, while proportional control reaches 1% of initial debt at $10\ln(100)\approx 46.1$ seconds. The robust upper bound with $20{,}000$ additional units of inherited liability and batch allowance is 60 seconds. Those metrics compare time to exact clearance and time to a tolerance, respectively.

## Post-quantum authorization

#### Committee decisions.

Use ordinary ML-DSA-65 signatures for the proposed authenticity profile [9](#ref-9). An authorizing proof carries the signatures on the decision or certificate required by the selected consensus implementation. The verifier checks distinct authorized signers, the signed consensus stage and view or round, the epoch, the decision digest, and required evidence of commitment. For $q=2f+1$ signers, two quorums intersect in at least $2q-n=f+1$ replicas. At least one of them is honest, but excluding conflicting commits depends on how the consensus protocol constrains honest votes across views. The example uses independent signatures. Five ML-DSA-65 signatures take $5\times3{,}309=16{,}545$ bytes before signer identifiers, payload, framing, and additional protocol evidence. Caching verified grants can amortize verification across local debits.

#### Sessions and trust.

ML-KEM-768 is a candidate for establishing keys on control channels [10](#ref-10). The KEM alone provides no peer authentication. An authenticated transport profile must bind peer identities, roles, selected algorithms and the session transcript, derive session keys, and provide authenticated encryption. Authorization votes, grants, gate receipts, and reconfiguration checkpoints use canonical, domain-separated encodings to prevent cross-context acceptance. When a vote signs a state digest in place of the full state, the digest must use a collision-resistant hash appropriate for the target threat model. SHA-384 is a candidate. Gate credentials and trust-root updates require the same scrutiny as committee votes. Migration binds algorithm requirements to a signed policy, while monotone accepted epochs and grant state protect against replay and rollback across restarts.

#### Scope of the security claim.

The accounting proof is deterministic given valid state transitions. Its use against a quantum-capable adversary is conditional on the unforgeability and integrity of the chosen authorization primitives, the authenticated transport where required, durable state, and correct key and endpoint handling. If a real execution maps to the authenticated protocol model, its admitted-work trace obeys Theorem [3](#thm-main). A protocol-level cryptographic reduction and transport validation remain open. Compromised gates or trust roots beyond the model and ingress exhaustion before metering are outside the stated guarantee.

## Implementation status and evaluation

| Component                  | Public TIDE at `db1a9fa`                              | Evidence in this preprint                                               |
|:---------------------------|:------------------------------------------------------|:------------------------------------------------------------------------|
| Local shaping              | Java cost-weighted GCRA with CAS and nanosecond state | Source reviewed. The stock invariant does not depend on the shaper.     |
| Fluid analysis             | Java `tide-sim` with repayment and isolation models   | Baseline model reviewed. Paper examples are analytical.                 |
| Distributed enforcement    | Design documents for allocation, gossip and threats   | Proposed grant lifecycle and conditional overshoot and recovery proofs. |
| Cryptography and consensus | Post-quantum gossip discussed in design documents     | Proposed authorization profile. No end-to-end prototype or benchmark.   |

Implementation and evidence status at the reviewed repository revision.

The Java kernel checks existing virtual scheduling debt before charging the next request. For a finite maximum cost $c_{\max}$ in ideal arithmetic, admitted burst cost at one instant can approach the configured burst plus $c_{\max}$. Integer nanosecond rounding can also affect the local envelope. TIDE-BQ’s independent fixed-point debit is the safety check, so the local shaper can retain its existing semantics. Replacing a shaper at a new rate does not reset the grant balance.

#### Cost and availability.

For average admitted cost $\bar c$, admission throughput $\lambda$, and average grant amount $g$, steady-state issuance requires approximately $\lambda\bar c/g$ grants per second when issued balances are used fully. The committee can commit several grants in one log entry. Larger grants reduce coordination frequency but may strand capacity and increase the outstanding liability at recovery. Smaller mint batches tighten the pacing allowance but increase issuance pressure. With no quorum and finite preallocated stock, the service has a finite consumption horizon. At offered local load $r_i>0$, grant balance $g_i$ supports up to $g_i/r_i$ seconds of uninterrupted fluid admission if that load stays constant and other policy checks pass.

#### Prototype and comparisons.

Implement the ledger and gate as a discrete-event model, then deploy a replicated committee with independent enforcement and measured storage operations. Compare a centralized atomic weighted limiter, static local quotas with equal aggregate envelope, optimistic TIDE-style gossip and recovery, certified escrow with recovery disabled, and per-request BFT admission. Match the configured target, burst, costs, deployment topology and offered traffic. Replay both uniform and skewed tenant traffic with weighted costs. Vary partition duration, batch and grant size, acknowledgment delays, and the number of unavailable or Byzantine committee members within the model.

#### Measurement and verification.

Check the conservation and cap invariant after each modeled transition. Include duplicated deliveries, delayed or missing evidence, reconfiguration with live grants, restart with uncertain dispatch, and monotone accounting across recovery. For an observed trace and interval, record $A(s,t)-G(s,t)$ and compare its maximum to $B+\Delta$; report charged and physically metered traces separately. In finite traces, for nonnegative $R$ and point charges the worst positive excursion can be computed by scanning cumulative error at the cuts just before and after charges, maintaining the preceding minimum. Report p50 and p99 gate latency, utilization, rejected demand, stranded rights, debt clearance, signature verification and consensus traffic. Measure ingress and resource latency separately. A finite-state model should check unique ownership, preservation of liabilities through handoffs, reserve conservation, and at-most-once charging before fault-injection tests of the implementation. The design remains limited by the trusted metering and pacing assumptions. Computational cost, fairness under deceptive demand, and the availability loss during partitions remain empirical questions.

## Conclusion

A repayable error ledger controls how a distributed limiter reacts after excess consumption. TIDE-BQ adds a separate source of spending authority to control how much excess can occur in the first place. Under its enforcement, timing, and conservation assumptions, the fleet’s sliding-window excess is bounded by outstanding stock plus one mint batch. During recovery the controller can withhold future issuance and obtain a clearance bound that explicitly includes previously issued rights. The remaining systems work is to implement and verify the transition from certified rights to physically metered execution.

**Artifact and disclosure.** The Apache-2.0 [TIDE repository](https://github.com/dataheadless/tide-ratelimit) was reviewed at revision [`db1a9fa`](https://github.com/dataheadless/tide-ratelimit/tree/db1a9faa5137a8df4840b9be9fd367924e540f05). Generative AI assisted with drafting and analytical exposition.

## References

<a name="ref-1"></a>

**[1]** The Tide Authors. *TIDE: Decentralized, Cost-Aware Rate Limiting*. Apache-2.0 source repository. [TIDE repository](https://github.com/dataheadless/tide-ratelimit).

<a name="ref-2"></a>

**[2]** A. Adnan. *TIDE: Local-First, Cost-Weighted Admission Control with a Repayable Error Ledger*. Technical preprint, version 0.1, 2026. [Repository manuscript](https://github.com/dataheadless/tide-ratelimit/blob/db1a9faa5137a8df4840b9be9fd367924e540f05/docs/TIDE-Research-Paper.md).

<a name="ref-3"></a>

**[3]** B. Raghavan, K. Vishwanath, S. Ramabhadran, K. Yocum, and A. C. Snoeren. Cloud Control with Distributed Rate Limiting. *ACM SIGCOMM*, pp. 337–348, 2007. [doi:10.1145/1282427.1282419](https://doi.org/10.1145/1282427.1282419).

<a name="ref-4"></a>

**[4]** P. E. O’Neil. The Escrow Transactional Method. *ACM Transactions on Database Systems*, 11(4):405–430, 1986. [Author copy](https://www.cs.umb.edu/~poneil/EscrowTM.pdf).

<a name="ref-5"></a>

**[5]** V. Balegas, D. Serra, S. Duarte, C. Ferreira, R. Rodrigues, N. Preguiça, M. Shapiro, and M. Najafzadeh. Extending Eventually Consistent Cloud Databases for Enforcing Numeric Invariants. *IEEE SRDS*, 2015. [arXiv:1503.09052](https://arxiv.org/abs/1503.09052).

<a name="ref-6"></a>

**[6]** T. Albouy, C. Baquero, A. Dantas, A. Fernández Anta, D. Frey, F. Almeida Maia, and C. Sánchez. Bounding Byzantine Impact in Open CRDT Systems. Preprint, 2026. [doi:10.5281/zenodo.19368001](https://doi.org/10.5281/zenodo.19368001).

<a name="ref-7"></a>

**[7]** M. Castro and B. Liskov. Practical Byzantine Fault Tolerance. *USENIX OSDI*, 1999. [USENIX proceedings](https://www.usenix.org/conference/osdi-99/practical-byzantine-fault-tolerance).

<a name="ref-8"></a>

**[8]** M. Yin, D. Malkhi, M. K. Reiter, G. G. Gueta, and I. Abraham. HotStuff: BFT Consensus with Linearity and Responsiveness. *ACM PODC*, pp. 347–356, 2019. [doi:10.1145/3293611.3331591](https://doi.org/10.1145/3293611.3331591).

<a name="ref-9"></a>

**[9]** National Institute of Standards and Technology. *Module-Lattice-Based Digital Signature Standard*. FIPS 204, 2024. [doi:10.6028/NIST.FIPS.204](https://doi.org/10.6028/NIST.FIPS.204).

<a name="ref-10"></a>

**[10]** National Institute of Standards and Technology. *Module-Lattice-Based Key-Encapsulation Mechanism Standard*. FIPS 203, 2024. [doi:10.6028/NIST.FIPS.203](https://doi.org/10.6028/NIST.FIPS.203).
