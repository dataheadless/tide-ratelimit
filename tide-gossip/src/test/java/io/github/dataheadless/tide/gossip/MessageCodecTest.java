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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MessageCodecTest {

    @Test
    @DisplayName("encode then decode round-trips every field")
    void roundTrip() {
        GossipState original = new GossipState("gw-east-1", 42L, 1001L, 150.5, 1234.75, 9_000_000_000L);
        GossipState decoded = MessageCodec.decode(MessageCodec.encode(original));
        assertEquals(original, decoded);
    }

    @Test
    @DisplayName("garbage bytes are rejected, not misread")
    void rejectsGarbage() {
        assertThrows(MessageCodec.MalformedMessageException.class,
                () -> MessageCodec.decode(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}));
    }

    @Test
    @DisplayName("a truncated frame is rejected")
    void rejectsTruncated() {
        byte[] full = MessageCodec.encode(new GossipState("n", 1L, 1L, 1.0, 1.0, 1L));
        byte[] cut = Arrays.copyOf(full, full.length - 4);
        assertThrows(MessageCodec.MalformedMessageException.class, () -> MessageCodec.decode(cut));
    }

    @Test
    @DisplayName("trailing bytes after a valid frame are rejected")
    void rejectsTrailingBytes() {
        byte[] full = MessageCodec.encode(new GossipState("n", 1L, 1L, 1.0, 1.0, 1L));
        byte[] padded = Arrays.copyOf(full, full.length + 1);
        assertThrows(MessageCodec.MalformedMessageException.class, () -> MessageCodec.decode(padded));
    }
}
