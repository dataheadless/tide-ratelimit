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
package io.github.dataheadless.tide.gossip;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dataheadless.tide.ShareController;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Exercises the real UDP wire on loopback: a frame round-trip, and two live coordinators converging. */
class UdpTransportTest {

    private static InetSocketAddress loopback(int port) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }

    @Test
    @Timeout(10)
    @DisplayName("a frame broadcast over UDP is received and decodes to the same state")
    void frameRoundTrip() throws Exception {
        StaticMembership mA = new StaticMembership();
        StaticMembership mB = new StaticMembership();
        try (UdpTransport a = new UdpTransport(0, mA);
                UdpTransport b = new UdpTransport(0, mB)) {
            mA.add(loopback(b.localPort()));

            CountDownLatch received = new CountDownLatch(1);
            AtomicReference<GossipState> got = new AtomicReference<>();
            b.onReceive(frame -> {
                got.set(MessageCodec.decode(frame));
                received.countDown();
            });

            GossipState sent = new GossipState("gw-a", 7L, 11L, 123.0, 456.0, 789L);
            a.broadcast(MessageCodec.encode(sent));

            assertTrue(received.await(5, TimeUnit.SECONDS), "frame should arrive over loopback UDP");
            assertEquals(sent, got.get());
        }
    }

    @Test
    @Timeout(30)
    @DisplayName("two nodes over real UDP discover each other and coordinate down to a fair split")
    void twoNodesConvergeOverUdp() throws Exception {
        double target = 100.0;
        double burst = 20.0;
        double epoch = 0.05;

        StaticMembership mA = new StaticMembership();
        StaticMembership mB = new StaticMembership();
        UdpTransport tA = new UdpTransport(0, mA);
        UdpTransport tB = new UdpTransport(0, mB);
        mA.add(loopback(tB.localPort()));
        mB.add(loopback(tA.localPort()));

        // Each node starts believing it owns the WHOLE target (initialRate = target). Only by hearing its peer
        // over UDP can it back down to a fair share — so a converged fleet rate proves the gossip worked.
        GossipNode a = GossipNode.builder("gw-a", target, burst,
                        ShareController.builder(target, ShareController.Policy.DEMAND_PROPORTIONAL).build())
                .transport(tA).epochSeconds(epoch).initialRate(target).startNanos(System.nanoTime()).build();
        GossipNode b = GossipNode.builder("gw-b", target, burst,
                        ShareController.builder(target, ShareController.Policy.DEMAND_PROPORTIONAL).build())
                .transport(tB).epochSeconds(epoch).initialRate(target).startNanos(System.nanoTime()).build();

        final boolean[] running = {true};
        Thread load = new Thread(() -> {
            while (running[0]) {
                a.allow(1.0);
                b.allow(1.0);
                java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L); // ~500 pairs/s, well over the share
            }
        }, "udp-load");
        load.setDaemon(true);

        a.start();
        b.start();
        load.start();

        Thread.sleep(1500); // warm up: let gossip propagate and shares settle
        double a1 = a.admittedTotal();
        double b1 = b.admittedTotal();
        long t1 = System.nanoTime();
        Thread.sleep(1500); // measurement window
        double a2 = a.admittedTotal();
        double b2 = b.admittedTotal();
        long t2 = System.nanoTime();

        int visibleA = a.visibleNodeCount();
        int visibleB = b.visibleNodeCount();

        running[0] = false;
        a.close();
        b.close();

        double seconds = (t2 - t1) / 1e9;
        double rateA = (a2 - a1) / seconds;
        double rateB = (b2 - b1) / seconds;
        double fleet = rateA + rateB;

        assertEquals(2, visibleA, "gw-a should have heard gw-b over UDP");
        assertEquals(2, visibleB, "gw-b should have heard gw-a over UDP");
        assertTrue(fleet > 60.0 && fleet < 150.0,
                "coordinated fleet rate should sit near the target " + target + " (not ~2× it), was " + fleet);
        assertTrue(rateA < 90.0 && rateB < 90.0,
                "each node should back down from owning the whole target (a=" + rateA + ", b=" + rateB + ")");
        assertTrue(rateA > 10.0 && rateB > 10.0,
                "neither node should be starved (a=" + rateA + ", b=" + rateB + ")");
    }
}
