# TIDE: Local-First, Cost-Weighted Admission Control with a Repayable Error Ledger

Ali Adnan · 11 December 2026

**Technical preprint · Version 0.1**

## Abstract

Distributed services need to enforce a shared request budget without putting a remote quota store on every request path. TIDE proposes a cost-weighted admission limiter that makes decisions at each gateway and tracks cumulative fleet-wide deviation from a shared target. When a gateway fleet learns that it has admitted too much work, a feedback controller reduces subsequent refill rates to repay the excess. We formalize the ledger, derive a conditional partition bound and a post-reconciliation convergence result, and identify where those results cease to apply. A deterministic fluid experiment illustrates the tradeoff between peak overshoot and recovery time. The public Java implementation provides the single-process Generic Cell Rate Algorithm (GCRA) kernel. Gossip, failure reconciliation, health adaptation, and the distributed evaluation remain proposed.

**Keywords** · distributed rate limiting, GCRA, admission control, integral feedback, inference gateways

## 1. Introduction

A quota service can serialize decisions against a shared budget. If every admitted request checks that service, network round trips and quota-service availability become part of the request path. A gateway can instead admit requests against a local allocation. That approach moves coordination off the request path, while stale allocations can leave capacity unused or make aggregate admissions exceed the intended envelope.

TIDE makes cumulative deviation an input to quota allocation. Each gateway records the cost it admits. In the proposed design, gateways exchange those counts asynchronously and use excess admissions to reduce future refill. A separate controller can update the target based on backend health. The motivating setting is a service whose requests have materially different costs, such as an inference gateway handling short prompts, long prefills, and large generation budgets.

This paper contributes a system design, a conditional analysis, and a reproducible fluid-model experiment. Its central questions are how much excess can accumulate during a disturbance and how quickly subsequent admissions can bring the cumulative total back toward the target. Those are different properties. Feedback applied after healing cannot constrain what happened before healing.

## 2. System model and architecture

### 2.1 The ledger

For tenant $k$, let $a_{i,k}(t)$ be the cumulative cost admitted at gateway $i$ since an accounting epoch with time origin zero. Let $R_k(t)$ be the tenant's target rate in cost units per second. Define

$$
A_k(t)=\sum_i a_{i,k}(t),\qquad
Q_k(t)=\int_0^t R_k(u)\,du,\qquad
E_k(t)=A_k(t)-Q_k(t).
$$

A positive $E_k$ is admission debt. A negative $E_k$ is a deficit relative to the target. If the rate changes, the implementation must preserve the accumulated target by adding each rate times its effective duration. Recomputing the entire past using the latest rate creates a fictitious change in debt. Gateways can use monotonic clocks for local durations, but still need a consistent policy for target versioning and epoch transitions.

For a window $(s,t]$, the admitted cost minus its target equals $E_k(t)-E_k(s)$. Repaying an epoch's cumulative debt can make the average over that epoch approach its target. Windows spanning the disturbance or repayment can still deviate substantially.

### 2.2 Gateway and control paths

```mermaid
flowchart TB
    Health["Health governor (proposed)"] -->|Tenant targets| Control["Asynchronous allocation (proposed)"]
    Peers["Peer gateways (proposed)"] -->|Demand and admission summaries| Control
    Kernel["Local GCRA (implemented)"] -->|Cost counters| Control
    Control -->|Corrected rates| Kernel
```

*Figure 1. Local admission and the proposed asynchronous control path.*

**Local admission.** A gateway charges a positive cost $c$ per request. The Java GCRA implementation uses one atomic theoretical arrival timestamp $T$. At a request timestamp $t$, it computes $x=\max(T,t)$, treating an uninitialized timestamp as $t$. Admission checks $x-t\le B/r$, then advances $T$ to $x+c/r$, with conversion to integer nanoseconds in code. The successful atomic compare-and-set commits the state transition. A contended caller can retry, so the state and work per attempt are constant while the number of attempts can vary. Construction fixes $r$ and $B$ at this revision.

The check uses the timestamp *before* charging the request. Under ideal arithmetic, an idle limiter can admit up to $B+c_{\max}$ at one instant, given a finite maximum request cost $c_{\max}$. In the repository test with unit requests and $B=5$, six simultaneous requests pass. A strict cost-cap variant would check the post-charge timestamp against the intended cap and define how to handle a request larger than the available burst. Such a variant would change current admission semantics. Integer quantization also matters. If a positive cost yields a zero nanosecond increment, the virtual timestamp does not advance. A distributed bound stated in cost units must specify the supported cost and rate range or account for rounding separately.

**Asynchronous allocation.** Each gateway estimates offered demand $d_{i,k}$ in cost units, including rejected demand where observable, and exchanges recent summaries and cumulative admissions. Under a common demand view and positive total demand, a nominal share is $s_{i,k}=R_k d_{i,k}/\sum_j d_{j,k}$. Inconsistent views need not sum to $R_k$. A clipped local correction can be written as

$$
r_{i,k}=\max\bigl(0,\;s_{i,k}-K\,\widehat E_{i,k}/N\bigr),
$$

where $N$ is the assumed gateway count, $K$ has units of inverse seconds, and $\widehat E_{i,k}$ is the gateway's estimate of the same ledger. A production design needs counter identities across process restarts, versioned membership, and merge semantics so late or duplicate summaries cannot inflate counts. Cumulative counters merged by maximum per stable origin and incarnation are one option if lifecycle and replay rules preserve previously recorded admissions. Reconfiguration also needs a way to carry virtual scheduling debt forward across rate changes. Recreating an empty limiter can mint new burst capacity.

**Health and tenant policy.** The design proposes a slower additive-increase, multiplicative-decrease (AIMD) governor that uses backend latency to update a shared rate. It can split capacity among active tenants by weight. This specifies nominal weighted shares. A guarantee of work conservation or weighted fairness also requires a demand model, a redistribution rule for unused shares, and convergence under changing membership. The raw ledger remains useful for accounting even when the controller clamps its debt input or limits how much credit a tenant can spend.

## 3. Conditional guarantees

### 3.1 Bounding accumulation during isolation

Let a partition start at $t_p$ and heal after $\tau$ seconds. Suppose each gateway over the interval $(t_p,t_p+\tau]$ admits at most $b_i + \int_{t_p}^{t_p+\tau} r_i(u)\,du$, where $b_i$ covers its effective burst and all other transient allowances assigned to that gateway. Assume that the aggregate excess configured rate satisfies $\sum_i r_i(u)-R_k(u)\le\sigma(u)$ throughout isolation, with $\sigma(u)\ge0$. Then

$$
E_k(t_p+\tau)\le E_k(t_p)+\sum_i b_i+
\int_{t_p}^{t_p+\tau}\sigma(u)\,du.
$$

This follows by summing the per-gateway envelopes and subtracting the integrated target. For constant $R_k$ and a verified bound $\sigma\le\epsilon R_k$, the last term is at most $\epsilon R_k\tau$. A bound on a single gateway's estimation error does not establish that fleet-wide premise. Outstanding observation delay affects when controllers react and how much additional error can accrue before reconciliation. It needs its own bounded interval and rate envelope if included in a guarantee.

Consider two saturated components that each normalize their own demand against a target $R_k$. Together they admit about $2R_k$ in the fluid model. Debt grows at about $R_k$ per second until policy changes or connectivity returns. With an unbounded partition duration this policy has no finite, duration-independent overshoot bound. Freezing one collectively valid set of shares would bound that component of error if the target stays fixed. Allocating conserved quota rights can also preserve a hard envelope, at the cost of stranding rights where demand disappears or restricting service when rights run out.

### 3.2 Repaying debt after reconciliation

Consider a constant target $R>0$, a fixed set of gateways, and $\Delta$-second control ticks. Suppose the gateways agree on the exact ledger at each tick, nominal rates sum to $R$, offered load saturates each allocation, and the realized rates are in the unclipped operating region. Consider the fluid model, which omits discrete admissions and bursts. Then total admitted rate is $R-KE_j$ during tick $j$ and

$$
E_{j+1}=(1-K\Delta)E_j.
$$

For $0<K\Delta<2$, this recurrence converges in magnitude in its linear operating region. For $0<K\Delta<1$ it decays monotonically. For a positive initial debt in that monotonic case, the first tick within tolerance $\eta$ for $0<\eta<E_0$ is

$$
j_\eta=\left\lceil
\frac{\log(\eta/E_0)}{\log(1-K\Delta)}
\right\rceil.
$$

This is a time to tolerance. The geometric recurrence generally never hits exact zero in finite time. Clipping changes the initial trajectory. For an equivalent aggregate limiter clipped at zero, while $KE_j\ge R$ the most debt it can repay in a tick is $R\Delta$, and it does so by admitting nothing under the model. Per-gateway clipping can behave differently because some gateways may keep admitting while others have reached zero. In the unclipped linear model a uniform one-tick observation delay yields $E_{j+1}=E_j-K\Delta E_{j-1}$. The two roots of $z^2-z+K\Delta$ lie strictly inside the unit circle only for $0<K\Delta<1$. Mixed delays, reassignment, and interaction with the slower governor require a separate stability analysis.

A cap on spendable credit does not cap the magnitude of the accounting error. If sustained offered demand remains below the configured rate, raw negative error can grow indefinitely. Keeping measured debt, spendable credit, and any compensation ceilings explicit allows operators to distinguish undersubscription from an allocation or measurement fault.

## 4. Reproducible fluid experiment

A deterministic model uses a single tenant, a constant target of 100 cost units per second, and one-second control ticks. It injects admissions of 160 units per second on $[5,15)$ to represent an aggregate excess of 60. The injected excess is an input and no network partition is simulated. At $t=15$ the controller sees exact debt and demand thereafter can saturate the available rate. Repayment uses $K=0.2\,\mathrm{s}^{-1}$ and aggregate clipping at zero. The comparison returns to 100 units per second without a feedback correction. Both start with zero debt.

*Table 1. Cumulative error in cost units after the ten-second disturbance.*

| Seconds after reconciliation | No repayment | With repayment |
| ---: | ---: | ---: |
| 0 | 600.00 | 600.00 |
| 5 | 600.00 | 204.80 |
| 10 | 600.00 | 67.11 |
| 20 | 600.00 | 7.21 |
| 21 | 600.00 | 5.76 |

Peak debt is 600 in both runs. The feedback controller initially admits no work for two ticks under the chosen parameters. It first falls below 1% of the peak after 21 seconds. By the end of the first 10 post-reconciliation seconds, the feedback run has admitted about 533.11 units versus 1,000 without feedback. The 466.89-unit difference exactly matches the debt repaid over that interval before rounding. With post-heal offered demand capped at 50, in a separate run the raw debt crosses below zero by $t=25$ and keeps decreasing. These results describe a fluid model with an exact observation at recovery. They provide no measurements of Java throughput, network traffic, request latency, or distributed correctness.

## 5. Related work and positioning

GCRA was standardized for ATM traffic conformance [1]. Token-bucket models similarly express a sustained rate and a burst envelope [2]. TIDE's implemented kernel adapts the virtual scheduling formulation to weighted requests. It inherits the need to define whether conformity is checked before or after charging a variable-cost arrival.

Raghavan et al. studied coordinated enforcement of an aggregate rate across sites, including demand-sensitive allocation [3]. Doorman apportions shared capacity to distributed clients through a quota service [4]. These are relevant comparisons for allocation and coordination. Escrow techniques partition update rights among sites or transactions [5]. A rights-based limiter is an appropriate comparator when a hard service envelope takes priority over admitting requests through a partition. SWIM offers a failure detection and membership approach [6], but membership knowledge alone does not enforce a budget.

AIMD has established results under specific network feedback models [7]. Deficit Round Robin uses size-based quanta to schedule queued work [8]. TIDE applies debt feedback to an admission budget, where earlier excess and later throttling can affect different requests. The contribution here is the specified composition and its conditional analysis. Establishing priority for the mechanism would require a broader review of quota reconciliation, traffic policing, and admission-control literature.

## 6. Deployment implications and evaluation agenda

For an inference gateway, initial charge can combine estimated prompt tokens and a reserved generation budget. Long-lived streams introduce a mismatch between admission and realized work. A settlement protocol would need to define cancellation, completion, and idempotent refunds. The backend may have several constrained resources, including GPU time and KV-cache memory. Compressing those into a single additive cost is a modeling choice that should be checked against overload telemetry.

A distributed evaluation should compare a centralized atomic weighted limiter, static local quotas, demand-based quota sharing with feedback disabled, and a conserved-rights baseline under identical workloads and budget envelopes. Tests should vary outage length, demand skew, node churn, rolling target changes, packet loss, and telemetry delay. Report cumulative error and worst sliding-window overshoot, utilization, time to repay, rejections by tenant, request-path latency, and control traffic separately. A hard backend protection claim requires an independent instantaneous or windowed guardrail. The proposed ledger can govern repayment after an excess has occurred.

## 7. Conclusion

TIDE uses cumulative admission error to connect local, cost-weighted admission decisions to fleet-wide rate correction. An explicit aggregate rate envelope bounds debt during isolation. An exact, timely ledger makes repayment analyzable after reconciliation. The current Java artifact supplies the first component. The next experimental milestone is to test reconciliation, burst allocation, and controller stability together under realistic failures.

## Artifact availability

The Apache-2.0 Java kernel and original design are available in the [TIDE repository](https://github.com/dataheadless/tide-ratelimit). The revision examined here is [d648f4c](https://github.com/dataheadless/tide-ratelimit/tree/d648f4c7bce219e50ee4d421762c911892fa04e7). All six repository kernel tests passed on OpenJDK 21 after compilation with Eclipse ECJ 3.38.0. Tests cover burst admission, refill, sustained traffic, weighted cost, retry hints, and invalid inputs. Appendix A reproduces the fluid experiment with Python 3 and no external dependencies. Generative AI assisted with drafting, analytical exposition, and preparation of the fluid experiment.

## References

1. ITU-T. *Traffic control and congestion control in B-ISDN*. Recommendation I.371, 2004. [ITU-T](https://www.itu.int/rec/T-REC-I.371/en).
2. Y. Bernet, S. Blake, D. Grossman, and A. Smith. *An Informal Management Model for Diffserv Routers*. RFC 3290, 2002, Appendix A. [RFC Editor](https://www.rfc-editor.org/rfc/rfc3290).
3. B. Raghavan, K. Vishwanath, S. Ramabhadran, K. Yocum, and A. C. Snoeren. *Cloud Control with Distributed Rate Limiting*. ACM SIGCOMM, 337–348, 2007. [DOI](https://doi.org/10.1145/1282380.1282419).
4. J. Visser and R. Szopa. *Doorman: Global Distributed Client-Side Rate Limiting*. Open-source design document. [Project documentation](https://github.com/youtube/doorman/blob/master/doc/design.md).
5. P. E. O'Neil. *The Escrow Transactional Method*. ACM Transactions on Database Systems 11(4), 405–430, 1986. [DOI](https://doi.org/10.1145/7239.7265).
6. A. Das, I. Gupta, and A. Motivala. *SWIM: Scalable Weakly-consistent Infection-style Process Group Membership Protocol*. DSN, 303–312, 2002. [DOI](https://doi.org/10.1109/DSN.2002.1028914).
7. D.-M. Chiu and R. Jain. *Analysis of the Increase and Decrease Algorithms for Congestion Avoidance in Computer Networks*. Computer Networks and ISDN Systems 17(1), 1–14, 1989. [DOI](https://doi.org/10.1016/0169-7552(89)90019-6).
8. M. Shreedhar and G. Varghese. *Efficient Fair Queueing Using Deficit Round Robin*. ACM SIGCOMM, 231–242, 1995. [DOI](https://doi.org/10.1145/217382.217453).

## Appendix A. Experiment source

Times in the output denote tick boundaries. The reported admission is for the immediately preceding interval.

```python
"""Deterministic fluid model for the TIDE technical preprint. Python 3."""
import csv
import sys


def run(gain, demand_after=200):
    debt = 0.0
    yield 0, debt, None
    for tick in range(45):
        if tick < 5:
            admitted = 100
        elif tick < 15:
            admitted = 160
        else:
            admitted = min(demand_after, max(0, 100 - gain * max(0, debt)))
        debt += admitted - 100
        yield tick + 1, debt, admitted


if __name__ == "__main__":
    output = csv.writer(sys.stdout)
    output.writerow(["scenario", "time_s", "debt", "admitted_previous_tick"])
    for name, gain, demand in (("no_feedback", 0, 200),
                               ("feedback", 0.2, 200),
                               ("low_demand", 0.2, 50)):
        for tick, debt, admitted in run(gain, demand):
            output.writerow([name, tick, debt, admitted])
```
