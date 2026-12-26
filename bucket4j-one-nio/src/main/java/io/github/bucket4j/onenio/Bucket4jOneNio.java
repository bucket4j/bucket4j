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

import io.github.bucket4j.distributed.proxy.AbstractProxyManagerBuilder;
import one.nio.mem.OffheapBlobMap;
import one.nio.mem.SharedMemoryBlobMap;

import java.util.Objects;

public final class Bucket4jOneNio {

    private Bucket4jOneNio() {
    }

    /** The caller owns the map and must clear it after all managers have stopped using it. */
    public static OffHeapBuilder builderFor(OffheapBlobMap map) {
        return new OffHeapBuilder(map);
    }

    public static final class OffHeapBuilder extends AbstractProxyManagerBuilder<byte[], OneNioOffHeapProxyManager, OffHeapBuilder> {
        private final OffheapBlobMap map;

        private OffHeapBuilder(OffheapBlobMap map) {
            this.map = Objects.requireNonNull(map);
            if (map.getCapacity() <= 0) {
                throw new IllegalArgumentException("Map capacity must be positive");
            }
        }

        @Override
        public OneNioOffHeapProxyManager build() {
            return new OneNioOffHeapProxyManager(this, map);
        }
    }

    /**
     * The caller owns the map and must close it after all managers have stopped using it.
     * Use the same maximum serialized state size for every manager and every reopen of the map.
     */
    public static MmfBuilder builderFor(SharedMemoryBlobMap map, int maxStateBytes) {
        return new MmfBuilder(map, maxStateBytes);
    }

    public static final class MmfBuilder extends AbstractProxyManagerBuilder<Long, OneNioMmfProxyManager, MmfBuilder> {
        private final SharedMemoryBlobMap map;
        private final FixedSizeBucketStateCodec codec;

        private MmfBuilder(SharedMemoryBlobMap map, int maxStateBytes) {
            this.map = Objects.requireNonNull(map);
            if (map.getCapacity() <= 0) {
                throw new IllegalArgumentException("Map capacity must be positive");
            }
            this.codec = new FixedSizeBucketStateCodec(maxStateBytes);
        }

        @Override
        public OneNioMmfProxyManager build() {
            return new OneNioMmfProxyManager(this, map, codec);
        }
    }
}
