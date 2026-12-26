/*-
 * ========================LICENSE_START=================================
 * Bucket4j
 * %%
 * Copyright (C) 2015 - 2026 Vladimir Bukhtoyarov
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * 
 *      http://www.apache.org/licenses/LICENSE-2.0
 * 
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * =========================LICENSE_END==================================
 */
package io.github.bucket4j.onenio;

import java.nio.ByteBuffer;

/**
 * Prefixes a Bucket4j state with its length and pads the value to a fixed size.
 * The file must always be opened with the same maximum state size.
 */
final class FixedSizeBucketStateCodec {

    private static final int PREFIX_BYTES = Integer.BYTES;

    private final int maxStateBytes;
    private final int slotBytes;

    FixedSizeBucketStateCodec(int maxStateBytes) {
        if (maxStateBytes <= 0 || maxStateBytes > Integer.MAX_VALUE - PREFIX_BYTES) {
            throw new IllegalArgumentException("Invalid maximum serialized bucket state size: " + maxStateBytes);
        }
        this.maxStateBytes = maxStateBytes;
        this.slotBytes = PREFIX_BYTES + maxStateBytes;
    }

    byte[] encode(byte[] state) {
        if (state.length == 0 || state.length > maxStateBytes) {
            throw new IllegalArgumentException("Serialized bucket state size " + state.length
                + " is outside the configured limit of " + maxStateBytes + " bytes");
        }
        byte[] slot = new byte[slotBytes];
        ByteBuffer.wrap(slot).putInt(state.length).put(state);
        return slot;
    }

    byte[] decode(byte[] slot) {
        if (slot.length != slotBytes) {
            throw new IllegalStateException("Stored bucket slot size " + slot.length
                + " does not match the configured size of " + slotBytes + " bytes");
        }
        ByteBuffer buffer = ByteBuffer.wrap(slot);
        int stateLength = buffer.getInt();
        if (stateLength <= 0 || stateLength > maxStateBytes) {
            throw new IllegalStateException("Invalid stored bucket state size: " + stateLength);
        }
        byte[] state = new byte[stateLength];
        buffer.get(state);
        return state;
    }
}
