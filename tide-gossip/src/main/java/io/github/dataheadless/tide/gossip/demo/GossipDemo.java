/*
 * Copyright 2026 The Tide Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.dataheadless.tide.gossip.demo;

import io.github.dataheadless.tide.ShareController;
import io.github.dataheadless.tide.gossip.GossipNode;
import io.github.dataheadless.tide.gossip.StaticMembership;
import io.github.dataheadless.tide.gossip.UdpTransport;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;

/**
 * A runnable two-or-more process demo of the real {@link GossipNode} coordinator over {@link UdpTransport}. Each
 * process is one gateway: it offers itself a steady, over-the-share load and, once per second, prints what its
 * local limiter is admitting. Start two of them pointed at each other and watch two independent JVMs converge,
 * over real UDP, to a fair split of one shared target — then kill one and watch the survivor reclaim the whole
 * target once its peer ages out of the view.
 *
 * <pre>{@code
 * # terminal 1
 * java -cp tide-gossip/target/classes:tide-core/target/classes \
 *   io.github.dataheadless.tide.gossip.demo.GossipDemo --id gw-a --port 9401 --peers 127.0.0.1:9402
 * # terminal 2
 * java -cp tide-gossip/target/classes:tide-core/target/classes \
 *   io.github.dataheadless.tide.gossip.demo.GossipDemo --id gw-b --port 9402 --peers 127.0.0.1:9401
 * }</pre>
 *
 * <p>With target 100/s and each side offered 150/s, both settle near an admitted rate of ~50/s (fleet ~100/s).
 * Kill {@code gw-b}; within a couple of epochs {@code gw-a}'s {@code visible} count drops to 1 and its admit
 * rate climbs toward 100/s — the honest, un-coordinated fallback, not a guarantee.
 */
public final class GossipDemo {

    private GossipDemo() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> opt = parse(args);
        String id = opt.getOrDefault("id", "gw-" + (System.nanoTime() & 0xffff));
        int port = Integer.parseInt(opt.getOrDefault("port", "9401"));
        double target = Double.parseDouble(opt.getOrDefault("target", "100"));
        double burst = Double.parseDouble(opt.getOrDefault("burst", "20"));
        double load = Double.parseDouble(opt.getOrDefault("load", String.valueOf(1.5 * target)));
        double epoch = Double.parseDouble(opt.getOrDefault("epoch", "0.1"));
        int seconds = Integer.parseInt(opt.getOrDefault("seconds", "0")); // 0 = run until interrupted

        StaticMembership membership = new StaticMembership();
        for (String peer : opt.getOrDefault("peers", "").split(",")) {
            if (!peer.isBlank()) {
                String[] hp = peer.trim().split(":");
                membership.add(new InetSocketAddress(hp[0], Integer.parseInt(hp[1])));
            }
        }

        UdpTransport transport = new UdpTransport(port, membership);
        GossipNode node = GossipNode.builder(id, target, burst,
                        ShareController.builder(target, ShareController.Policy.LEDGER_CORRECTED).gainK(2.0).build())
                .transport(transport)
                .epochSeconds(epoch)
                .initialRate(target)
                .startNanos(System.nanoTime())
                .build();

        System.out.printf("[%s] listening on udp/%d, target=%.0f/s, offering=%.0f/s%n",
                id, transport.localPort(), target, load);
        Runtime.getRuntime().addShutdownHook(new Thread(node::close));
        node.start();

        // Request-path load generator: offer unit-cost requests at `load` per second.
        long intervalNanos = (long) (1e9 / load);
        Thread offer = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                node.allow(1.0);
                LockSupport.parkNanos(intervalNanos);
            }
        }, "demo-load-" + id);
        offer.setDaemon(true);
        offer.start();

        long deadline = seconds > 0 ? System.nanoTime() + seconds * 1_000_000_000L : Long.MAX_VALUE;
        double lastAdmitted = 0;
        while (System.nanoTime() < deadline) {
            Thread.sleep(1000);
            double admitted = node.admittedTotal();
            double admitRate = admitted - lastAdmitted;
            lastAdmitted = admitted;
            System.out.printf("[%s] visible=%d  rate=%6.1f/s  admitted≈%6.1f/s  rejected=%d%n",
                    id, node.visibleNodeCount(), node.currentRate(), admitRate, node.rejectedTotal());
        }
        node.close();
    }

    private static Map<String, String> parse(String[] args) {
        Map<String, String> opt = new java.util.HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (args[i].startsWith("--")) {
                opt.put(args[i].substring(2), args[i + 1]);
            }
        }
        return opt;
    }
}
