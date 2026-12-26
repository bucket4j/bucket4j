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
package io.github.bucket4j.benchmark;

import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.caffeine.Bucket4jCaffeine;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.onenio.Bucket4jOneNio;
import one.nio.mem.OffheapBlobMap;
import one.nio.mem.SharedMemoryBlobMap;
import org.openjdk.jmh.annotations.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@State(Scope.Benchmark)
public class OneNioStorageBenchmark {

    @Param({"caffeine", "offheap", "mmf"})
    public String backend;

    @Param({"1", "1024"})
    public int keyCount;

    private Bucket[] buckets;
    private OffheapBlobMap offheapMap;
    private SharedMemoryBlobMap mmfMap;
    private Path file;

    @Setup
    public void setup() throws IOException {
        ProxyManager<Long> manager;
        switch (backend) {
            case "caffeine":
                manager = Bucket4jCaffeine.<Long>builderFor(Caffeine.newBuilder().maximumSize(keyCount)).build();
                break;
            case "offheap":
                offheapMap = new OffheapBlobMap(65536);
                manager = Bucket4jOneNio.builderFor(offheapMap).build()
                    .withMapper(key -> ByteBuffer.allocate(Long.BYTES).putLong(key).array());
                break;
            case "mmf":
                file = Files.createTempFile("bucket4j-benchmark-", ".map");
                mmfMap = new SharedMemoryBlobMap(65536, file.toString(), 64L * 1024 * 1024);
                manager = Bucket4jOneNio.builderFor(mmfMap, 4096).build();
                break;
            default:
                throw new IllegalArgumentException("Unknown backend: " + backend);
        }

        BucketConfiguration configuration = BucketConfiguration.builder()
            .addLimit(limit -> limit.capacity(1_000_000_000L).refillGreedy(1_000_000_000L, Duration.ofSeconds(1)))
            .build();
        buckets = new Bucket[keyCount];
        for (int index = 0; index < keyCount; index++) {
            buckets[index] = manager.builder().build((long) index, () -> configuration);
            buckets[index].getAvailableTokens();
        }
    }

    @State(Scope.Thread)
    public static class Cursor {
        private int index;
    }

    @Benchmark
    public boolean tryConsume(Cursor cursor) {
        Bucket bucket = buckets[cursor.index];
        cursor.index = (cursor.index + 1) % keyCount;
        return bucket.tryConsume(1);
    }

    @TearDown
    public void cleanup() throws IOException {
        if (offheapMap != null) {
            offheapMap.clear();
            offheapMap.close();
        }
        try {
            if (mmfMap != null) {
                mmfMap.close();
            }
        } finally {
            if (file != null) {
                Files.deleteIfExists(file);
            }
        }
    }
}
