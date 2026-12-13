# Running the distributed coordinator (M2 Phase 3)

`tide-gossip` ships a real UDP coordinator and a runnable demo
([`GossipDemo`](../tide-gossip/src/main/java/io/github/dataheadless/tide/gossip/demo/GossipDemo.java)). Each
process is one gateway that offers itself a steady over-the-share load and prints, once per second, what its
local limiter is admitting. Point two at each other and watch two independent JVMs converge, over real UDP, to
a fair split of one shared target — with **zero network calls on the request path**; the sockets carry only the
once-per-epoch gossip.

> ⚠️ Experimental, cooperative-trust only. The gossip port is unauthenticated until M2 Phase 4 — bind it to a
> private interface and run it only within a single trust domain (one service's own fleet).

## Build

```bash
mvn -q -B -pl tide-gossip -am package -DskipTests
CP="tide-gossip/target/classes:tide-core/target/classes"
```

## Two gateways, one target

Target 100 units/s shared across the fleet; each gateway is offered 150/s, so each *wants* more than its fair
half and only backs off because it hears the other.

```bash
# terminal 1
java -cp "$CP" io.github.dataheadless.tide.gossip.demo.GossipDemo \
  --id gw-a --port 9401 --peers 127.0.0.1:9402

# terminal 2
java -cp "$CP" io.github.dataheadless.tide.gossip.demo.GossipDemo \
  --id gw-b --port 9402 --peers 127.0.0.1:9401
```

Real captured output — both discover each other (`visible=2`) and settle at ~50/s each (fleet ~100/s = target):

```
[gw-a] listening on udp/9401, target=100/s, offering=150/s
[gw-a] visible=2  rate=  35.7/s  admitted≈  61.0/s  rejected=63
[gw-a] visible=2  rate=  44.8/s  admitted≈  46.0/s  rejected=143
[gw-a] visible=2  rate=  48.6/s  admitted≈  50.0/s  rejected=220
[gw-a] visible=2  rate=  48.4/s  admitted≈  51.0/s  rejected=294
```

(The first line is the pre-gossip startup burst, before each side has heard the other and halved its share.)

## Failover: kill a gateway, the survivor reclaims

Stop `gw-b` (Ctrl-C). Within about one epoch its gossip stops arriving, it ages out of `gw-a`'s view
(`visible` drops to `1`), and `gw-a` reclaims the whole target — the honest un-coordinated fallback, not a
guarantee:

```
[gw-a] visible=2  rate=  47.3/s  admitted≈  50.0/s  rejected=219
[gw-a] visible=1  rate= 100.0/s  admitted≈  87.0/s  rejected=257
[gw-a] visible=1  rate= 100.0/s  admitted≈ 100.0/s  rejected=281
[gw-a] visible=1  rate= 100.0/s  admitted≈ 101.0/s  rejected=303
```

## Options

| flag | meaning | default |
|---|---|---|
| `--id` | node id gossiped to peers | random |
| `--port` | local UDP port to bind (0 = ephemeral) | 9401 |
| `--peers` | comma-separated `host:port` peer list | none |
| `--target` | fleet-wide per-tenant target, units/s | 100 |
| `--burst` | burst tolerance, units | 20 |
| `--load` | offered request rate, units/s | 1.5 × target |
| `--epoch` | control-epoch length, seconds | 0.1 |
| `--seconds` | run duration (0 = until Ctrl-C) | 0 |

## What this does and does not show

It shows the **real** coordinator — the same `GossipNode` + `ShareController` the simulator validates — running
over a real datagram socket with real timing, loss tolerance, and peer failure detection by aging. It does
**not** yet show Byzantine resistance (signed/robust gossip is Phase 4) or the formal overshoot bound; the
cross-fleet guarantee remains a proof *sketch*. See [M2_PLAN.md](M2_PLAN.md).
