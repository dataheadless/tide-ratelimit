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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Serializes a {@link GossipState} to a compact, self-describing byte frame and back — the one place the wire
 * format lives, so the {@link Transport} layer only ever moves opaque bytes.
 *
 * <p>The frame is a 4-byte magic, a 1-byte version, then the fields in a fixed order. It is deliberately a
 * hand-rolled binary format with no third-party dependency, matching {@code tide-core}'s zero-dependency ethos.
 * A single datagram comfortably holds one node's state, which is why coordination is scoped per tenant/policy
 * rather than per key — the payload stays bounded.
 *
 * <p>Message authentication (a signature or MAC over these bytes) is an M2 Phase 4 concern; this codec defines
 * the body a {@code MessageSigner} will later wrap. {@link #decode} validates the header and rejects malformed
 * or truncated input, so a corrupt datagram is dropped rather than misread.
 */
public final class MessageCodec {

    /** ASCII "TIDE". */
    private static final int MAGIC = 0x54_49_44_45;
    private static final byte VERSION = 1;
    /** Longest nodeId the codec will encode or accept, to bound a frame's size. */
    public static final int MAX_NODE_ID_LENGTH = 253;

    private MessageCodec() {
    }

    /** Encodes one state frame. */
    public static byte[] encode(GossipState state) {
        if (state.nodeId().length() > MAX_NODE_ID_LENGTH) {
            throw new IllegalArgumentException("nodeId longer than " + MAX_NODE_ID_LENGTH + " chars");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeByte(VERSION);
            out.writeUTF(state.nodeId());
            out.writeLong(state.epoch());
            out.writeLong(state.sequence());
            out.writeDouble(state.demandPerSecond());
            out.writeDouble(state.cumulativeAdmitted());
            out.writeLong(state.sentAtNanos());
        } catch (IOException e) {
            throw new UncheckedIOException("encoding GossipState", e); // unreachable for a byte-array sink
        }
        return bytes.toByteArray();
    }

    /**
     * Decodes one state frame.
     *
     * @throws MalformedMessageException if the magic/version is wrong or the frame is truncated or trailing
     */
    public static GossipState decode(byte[] frame) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(frame))) {
            if (in.readInt() != MAGIC) {
                throw new MalformedMessageException("bad magic");
            }
            byte version = in.readByte();
            if (version != VERSION) {
                throw new MalformedMessageException("unsupported version " + version);
            }
            String nodeId = in.readUTF();
            long epoch = in.readLong();
            long sequence = in.readLong();
            double demand = in.readDouble();
            double cumAdmitted = in.readDouble();
            long sentAt = in.readLong();
            if (in.read() != -1) {
                throw new MalformedMessageException("trailing bytes after frame");
            }
            try {
                return new GossipState(nodeId, epoch, sequence, demand, cumAdmitted, sentAt);
            } catch (IllegalArgumentException invalid) {
                throw new MalformedMessageException("invalid field: " + invalid.getMessage());
            }
        } catch (IOException truncated) {
            throw new MalformedMessageException("truncated frame");
        }
    }

    /** Thrown when a byte frame is not a valid, current-version {@link GossipState}. */
    public static final class MalformedMessageException extends RuntimeException {
        public MalformedMessageException(String message) {
            super(message);
        }
    }
}
