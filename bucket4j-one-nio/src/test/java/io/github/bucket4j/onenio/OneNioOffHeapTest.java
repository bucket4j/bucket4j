package io.github.bucket4j.onenio;

import io.github.bucket4j.BucketConfiguration;
import one.nio.mem.OffheapBlobMap;
import one.nio.mem.OffheapMap.WritableRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class OneNioOffHeapTest {
    private final OffheapBlobMap map = new OffheapBlobMap(65536);
    private final OneNioOffHeapProxyManager first = Bucket4jOneNio.builderFor(map).build();
    private final OneNioOffHeapProxyManager second = Bucket4jOneNio.builderFor(map).build();
    private final BucketConfiguration configuration = BucketConfiguration.builder()
        .addLimit(limit -> limit.capacity(100).refillIntervally(100, Duration.ofDays(1))).build();

    @AfterEach
    void cleanup() {
        map.clear();
        map.close();
    }

    @Test
    void sharedKeyCannotBeOverdrawn() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (int index = 0; index < 300; index++) {
                OneNioOffHeapProxyManager manager = index % 2 == 0 ? first : second;
                results.add(workers.submit(() -> {
                    start.await();
                    return manager.builder().build(new byte[]{1}, () -> configuration).tryConsume(1);
                }));
            }
            start.countDown();
            int consumed = 0;
            for (Future<Boolean> result : results) {
                if (result.get(10, TimeUnit.SECONDS)) {
                    consumed++;
                }
            }
            assertEquals(100, consumed);
            assertEquals(1, map.getCount());
        } finally {
            workers.shutdownNow();
            workers.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void corruptEntryRemainsRemovableAfterFailure() {
        byte[] key = {1};
        byte[] malformed = {0};
        map.put(key, malformed);
        assertThrows(RuntimeException.class, () -> first.getProxyConfiguration(key));
        assertArrayEquals(malformed, map.get(key));
        second.removeProxy(key);
        assertTrue(first.getProxyConfiguration(key).isEmpty());
        assertEquals(0, map.getCount());
    }

    @Test
    void asyncRemovalOnlyAffectsTheSelectedKey() {
        for (byte key : new byte[]{1, 2}) {
            assertTrue(first.builder().build(new byte[]{key}, () -> configuration).tryConsume(1));
        }
        second.asAsync().removeProxy(new byte[]{1}).join();
        assertTrue(first.getProxyConfiguration(new byte[]{1}).isEmpty());
        assertEquals(99, second.builder().build(new byte[]{2}, () -> configuration).getAvailableTokens());
    }

    @Test
    void asyncConfigurationReadReportsCorruptStateThroughFuture() {
        byte[] key = {1};
        map.put(key, new byte[]{0});
        CompletableFuture<?> read = first.asAsync().getProxyConfiguration(key);
        assertThrows(CompletionException.class, read::join);
    }

    @Test
    void asyncConsumptionReportsCorruptStateThroughFuture() {
        byte[] key = {1};
        map.put(key, new byte[]{0});
        CompletableFuture<Boolean> consumption = first.asAsync().builder()
            .build(key, () -> CompletableFuture.completedFuture(configuration)).tryConsume(1);
        assertThrows(CompletionException.class, consumption::join);
    }

    @Test
    void asyncRemovalPreservesFailureCause() {
        IllegalStateException failure = new IllegalStateException("Removal failed");
        OffheapBlobMap failingMap = new OffheapBlobMap(65536) {
            @Override
            public boolean remove(byte[] key) {
                throw failure;
            }
        };
        try {
            CompletableFuture<Void> removal = Bucket4jOneNio.builderFor(failingMap).build()
                .asAsync().removeProxy(new byte[]{1});
            assertSame(failure, assertThrows(CompletionException.class, removal::join).getCause());
        } finally {
            failingMap.close();
        }
    }

    @Test
    void asyncOperationsPreserveErrorsAsFutureCauses() {
        Error allocationFailure = new AssertionError("Simulated allocation failure");
        Error removalFailure = new LinkageError("Simulated removal failure");
        OffheapBlobMap failingMap = new OffheapBlobMap(65536) {
            @Override
            public WritableRecord<byte[], byte[]> lockRecordForWrite(byte[] key, boolean create) {
                throw allocationFailure;
            }

            @Override
            public boolean remove(byte[] key) {
                throw removalFailure;
            }
        };
        try {
            OneNioOffHeapProxyManager manager = Bucket4jOneNio.builderFor(failingMap).build();
            byte[] key = {1};
            assertAll(
                () -> {
                    CompletableFuture<?> read = manager.asAsync().getProxyConfiguration(key);
                    assertSame(allocationFailure, assertThrows(CompletionException.class, read::join).getCause());
                },
                () -> {
                    CompletableFuture<Void> removal = manager.asAsync().removeProxy(key);
                    assertSame(removalFailure, assertThrows(CompletionException.class, removal::join).getCause());
                }
            );
        } finally {
            failingMap.close();
        }
    }
}
