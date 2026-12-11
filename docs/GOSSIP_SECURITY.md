# Tide — Secure Gossip Design (M2)

> Status: design for the `tide-gossip` module. This is how the coordination layer resists a Byzantine node
> and a future quantum adversary. It must be built into M2 from the start, not retrofitted — a limiter whose
> coordination can be forged is not a security control.

The request path ([`Gcra`](../tide-core/src/main/java/io/github/dataheadless/tide/Gcra.java)) touches none of
this; all of it runs on the gossip tick, off the hot path, where a few milliseconds of crypto are free.

## 1. What gossip carries, and why it is attackable

Each tick a node broadcasts, per tenant: its demand EWMA and its cumulative admission count. Peers sum/average
these to compute shares and to reconstruct the ledger `E_k`. A naive implementation trusts every message,
which means **one lying node can inflate total demand (stealing quota), deflate admission counts (forging
burst credit), or replay old values (rewinding shares).** The mitigations below close each path.

## 2. Message authentication

- Every node holds a long-lived **signing keypair**; its public key is bound to its identity in the membership
  list.
- **Every gossip datagram is signed.** Peers reject any unsigned or badly-signed message. This alone defeats
  spoofing and off-path injection.
- **Membership is authenticated** (SWIM join/leave messages are signed), so an attacker cannot inject a phantom
  node to gain extra voting weight in aggregation.

## 3. Robust aggregation (the core Byzantine defense)

Replacing the naive **sum** with a robust estimator is what bounds a liar's influence:

- **Demand:** aggregate with a **trimmed mean** (drop the top/bottom `f` reports) or **median-of-means**, and
  **cap each node's contribution** to a sane multiple of the fleet median. A single node can then move the
  aggregate by at most a bounded amount, so it cannot seize the whole limit.
- **Admission counts / ledger:** counts are monotonic per `(node, epoch)`; a node reporting a count that
  *decreased* within an epoch is dropped as faulty. Reconstructed `E_k` uses the same trimmed aggregation.
- **Tolerance parameter `f`:** the design tolerates up to `f` Byzantine nodes out of `N`; the achievable
  overshoot bound degrades gracefully with `f` and is stated as part of the guarantee (THREAT_MODEL §5).

## 4. Post-quantum authentication

Tide needs no quantum computer to run, and quantum gives **zero speedup** to the admission decision — but the
gossip signatures above are long-lived integrity anchors, exactly the kind of thing a "harvest-now,
decrypt-later" adversary targets. So the coordination layer is **post-quantum by default:**

- **Signatures:** **ML-DSA** (Dilithium, FIPS 204) for gossip and membership messages.
- **Transport key exchange:** **ML-KEM** (Kyber, FIPS 203), in a **hybrid** construction (e.g. X25519 + ML-KEM)
  during the transition, so a break of *either* primitive alone is not fatal.
- **Java options:** Bouncy Castle provides ML-KEM / ML-DSA in recent releases; the liboqs JNI bindings are an
  alternative. Pin and verify the exact provider version at implementation time — PQC APIs are still settling.
- **Cost:** an ML-DSA signature and verify are sub-millisecond and the signature is a few KB. On a gossip tick
  (not the request path) this is negligible. Honest framing: *"Tide's overshoot guarantee holds even against an
  adversary with a quantum computer, because its coordination is post-quantum-authenticated."* We claim nothing
  more than that.

## 5. Replay and freshness

- Each message carries a **monotonic sequence number** and the current **epoch id**; peers keep the last seen
  sequence per node and reject anything stale or duplicated.
- Epochs are short and advance on a schedule both sides can derive, so a replayed message from a past epoch is
  rejected even if its signature is valid.

## 6. Membership and eclipse resistance

- **Pinned, diverse seed peers** so an attacker controlling part of the network cannot fully surround
  (eclipse) a node.
- A node requires a **minimum number of distinct, authenticated peers** before it trusts computed shares;
  below that threshold it fails safe to its last-known local shares rather than acting on thin information.

## 7. Fail-safe, not fail-open

If gossip degrades or stops — attack or plain outage — a node keeps enforcing its **last-known shares**. The
limiter never opens up because coordination was disrupted; the worst case is slightly stale (and still bounded)
enforcement, never an unlimited one. This makes flooding the control plane useless as a bypass.

## 8. Deployment modes

| Mode | Auth | Aggregation | Use |
|---|---|---|---|
| `dev` | none | sum | Local testing only; prints a warning. |
| `trusted` | signed | sum | Single trust domain, private network. |
| `hardened` | signed + PQC | robust (trimmed) | Default for anything crossing a trust boundary. |

`hardened` is the recommended default once M2 lands. `dev` is never a production option.
