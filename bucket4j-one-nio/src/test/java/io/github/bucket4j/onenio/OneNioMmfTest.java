package io.github.bucket4j.onenio;

import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConfigurationBuilder;
import io.github.bucket4j.TokensInheritanceStrategy;
import one.nio.mem.OffheapMap.WritableRecord;
import one.nio.mem.OutOfMemoryException;
import one.nio.mem.SharedMemoryBlobMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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

class OneNioMmfTest {

    private static final long FILE_SIZE = 16L * 1024 * 1024;
    private static final int MAP_CAPACITY = 65536;
    private static final int MAX_STATE_BYTES = 4096;
    private static final BucketConfiguration CONFIGURATION = BucketConfiguration.builder()
        .addLimit(limit -> limit.capacity(100).refillIntervally(100, Duration.ofDays(1)).id("primary")).build();

    @TempDir
    Path directory;

    private static class TestMap extends SharedMemoryBlobMap implements AutoCloseable {
        TestMap(Path file) throws IOException {
            super(MAP_CAPACITY, file.toString(), FILE_SIZE);
        }
    }

    private TestMap openMap() throws IOException {
        return new TestMap(directory.resolve("buckets.map"));
    }

    private OneNioMmfProxyManager manager(SharedMemoryBlobMap map) {
        return Bucket4jOneNio.builderFor(map, MAX_STATE_BYTES).build();
    }

    @Test
    void consumedTokensAndRemovalSurviveGracefulReopen() throws IOException {
        try (TestMap map = openMap()) {
            OneNioMmfProxyManager manager = manager(map);
            assertTrue(manager.builder().build(42L, () -> CONFIGURATION).tryConsume(25));
            assertTrue(manager.builder().build(43L, () -> CONFIGURATION).tryConsume(1));
            manager.asAsync().removeProxy(43L).join();
        }
        try (TestMap map = openMap()) {
            OneNioMmfProxyManager manager = manager(map);
            assertEquals(75, manager.builder().build(42L, () -> CONFIGURATION).getAvailableTokens());
            assertEquals(CONFIGURATION, manager.getProxyConfiguration(42L).orElseThrow());
            assertTrue(manager.getProxyConfiguration(43L).isEmpty());
            assertEquals(1, map.getCount());
        }
    }

    @Test
    void consumedTokensSurviveOpeningInAnotherJvm() throws Exception {
        Path file = directory.resolve("buckets.map");
        try (TestMap map = openMap()) {
            assertTrue(manager(map).builder().build(42L, () -> CONFIGURATION).tryConsume(25));
        }

        Path output = directory.resolve("child.log");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", classpath, RestartProcess.class.getName(), file.toString())
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start();
        try {
            assertTrue(child.waitFor(30, TimeUnit.SECONDS), "Child JVM did not exit");
            assertEquals(0, child.exitValue(), Files.readString(output));
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                assertTrue(child.waitFor(10, TimeUnit.SECONDS));
            }
        }

        try (TestMap map = openMap()) {
            assertEquals(74, manager(map).builder().build(42L, () -> CONFIGURATION).getAvailableTokens());
        }
    }

    public static final class RestartProcess {
        public static void main(String[] args) throws IOException {
            try (TestMap map = new TestMap(Path.of(args[0]))) {
                OneNioMmfProxyManager manager = Bucket4jOneNio.builderFor(map, MAX_STATE_BYTES).build();
                Bucket bucket = manager.builder().build(42L, () -> CONFIGURATION);
                if (bucket.getAvailableTokens() != 75 || !bucket.tryConsume(1)) {
                    throw new AssertionError("Persisted state was not recovered");
                }
            }
        }
    }

    @Test
    void managersSharingTheMapCannotOverdrawTheSameKey() throws Exception {
        try (TestMap map = openMap()) {
            OneNioMmfProxyManager first = manager(map);
            OneNioMmfProxyManager second = manager(map);
            assertTrue(first.getProxyConfiguration(99L).isEmpty());
            assertEquals(0, map.getCount());

            ExecutorService workers = Executors.newFixedThreadPool(8);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            try {
                for (int index = 0; index < 300; index++) {
                    OneNioMmfProxyManager manager = index % 2 == 0 ? first : second;
                    results.add(workers.submit(() -> {
                        start.await();
                        return manager.builder().build(99L, () -> CONFIGURATION).tryConsume(1);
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
                assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void configurationGrowthWithinLimitPreservesTokensAcrossReopen() throws IOException {
        BucketConfiguration expanded = BucketConfiguration.builder()
            .addLimit(limit -> limit.capacity(100).refillIntervally(100, Duration.ofDays(1)).id("primary"))
            .addLimit(limit -> limit.capacity(200).refillIntervally(200, Duration.ofDays(1)).id("secondary"))
            .build();

        try (TestMap map = openMap()) {
            Bucket bucket = manager(map).builder().build(42L, () -> CONFIGURATION);
            assertTrue(bucket.tryConsume(25));
            bucket.replaceConfiguration(expanded, TokensInheritanceStrategy.AS_IS);
            assertEquals(75, bucket.getAvailableTokens());
            assertEquals(MAX_STATE_BYTES + Integer.BYTES, map.get(42L).length);
        }
        try (TestMap map = openMap()) {
            assertEquals(expanded, manager(map).getProxyConfiguration(42L).orElseThrow());
            assertEquals(75, manager(map).builder().build(42L, () -> expanded).getAvailableTokens());
        }
    }

    @Test
    void oversizedConfigurationCannotDeleteOrModifyExistingState() throws IOException {
        ConfigurationBuilder configurationBuilder = BucketConfiguration.builder();
        for (int index = 0; index < 100; index++) {
            configurationBuilder.addLimit(limit -> limit.capacity(100).refillIntervally(100, Duration.ofDays(1)));
        }
        BucketConfiguration oversized = configurationBuilder.build();

        try (TestMap map = openMap()) {
            OneNioMmfProxyManager manager = Bucket4jOneNio.builderFor(map, 512).build();
            Bucket bucket = manager.builder().build(42L, () -> CONFIGURATION);
            assertTrue(bucket.tryConsume(25));
            byte[] previous = map.get(42L);

            assertThrows(IllegalArgumentException.class, () -> bucket.replaceConfiguration(oversized, TokensInheritanceStrategy.AS_IS));
            assertArrayEquals(previous, map.get(42L));
            assertEquals(75, bucket.getAvailableTokens());
            assertEquals(CONFIGURATION, manager.getProxyConfiguration(42L).orElseThrow());

            assertThrows(IllegalArgumentException.class, () -> manager.builder().build(43L, () -> oversized).tryConsume(1));
            assertTrue(manager.getProxyConfiguration(43L).isEmpty());
            assertEquals(1, map.getCount());
        }
    }

    @Test
    void fullMapRejectsNewKeysButAllowsExistingBucketUpdates() throws IOException {
        try (TestMap map = openMap()) {
            OneNioMmfProxyManager manager = manager(map);
            Bucket existing = manager.builder().build(42L, () -> CONFIGURATION);
            assertTrue(existing.tryConsume(1));
            byte[] placeholder = new FixedSizeBucketStateCodec(MAX_STATE_BYTES).encode(new byte[]{1});
            Long failedKey = null;
            // Each value occupies at least MAX_STATE_BYTES, so this bounded loop must fill the file.
            for (long key = 100; key < 100 + FILE_SIZE / MAX_STATE_BYTES + 1; key++) {
                try {
                    map.put(key, placeholder);
                } catch (OutOfMemoryException full) {
                    failedKey = key;
                    break;
                }
            }
            assertNotNull(failedKey);
            long rejectedKey = failedKey;
            int count = map.getCount();
            assertThrows(OutOfMemoryException.class, () -> manager.builder().build(rejectedKey, () -> CONFIGURATION).tryConsume(1));
            assertTrue(manager.getProxyConfiguration(rejectedKey).isEmpty());
            assertEquals(count, map.getCount());
            assertTrue(existing.tryConsume(1));
            assertEquals(98, existing.getAvailableTokens());

            BucketConfiguration expanded = BucketConfiguration.builder()
                .addLimit(limit -> limit.capacity(100).refillIntervally(100, Duration.ofDays(1)).id("primary"))
                .addLimit(limit -> limit.capacity(200).refillIntervally(200, Duration.ofDays(1)).id("secondary"))
                .build();
            existing.replaceConfiguration(expanded, TokensInheritanceStrategy.AS_IS);
            assertEquals(98, existing.getAvailableTokens());
            assertEquals(expanded, manager.getProxyConfiguration(42L).orElseThrow());
        }
    }

    @Test
    void invalidSlotSizeOrMalformedStateIsReportedWithoutChangingTheRecord() throws IOException {
        try (TestMap map = openMap()) {
            assertThrows(IllegalArgumentException.class, () -> Bucket4jOneNio.builderFor(map, 0));
            assertTrue(manager(map).builder().build(42L, () -> CONFIGURATION).tryConsume(1));
            byte[] previous = map.get(42L);
            OneNioMmfProxyManager wrongSize = Bucket4jOneNio.builderFor(map, 512).build();
            assertThrows(IllegalStateException.class, () -> wrongSize.getProxyConfiguration(42L));
            assertArrayEquals(previous, map.get(42L));

            byte[] malformed = new byte[MAX_STATE_BYTES + Integer.BYTES];
            map.put(43L, malformed);
            CompletableFuture<?> read = manager(map).asAsync().getProxyConfiguration(43L);
            assertInstanceOf(IllegalStateException.class, assertThrows(CompletionException.class, read::join).getCause());
            assertArrayEquals(malformed, map.get(43L));
            manager(map).asAsync().removeProxy(43L).join();
            assertTrue(manager(map).getProxyConfiguration(43L).isEmpty());
        }
    }

    @Test
    void asyncOperationsPreserveErrorsAsFutureCauses() throws IOException {
        Error allocationFailure = new AssertionError("Simulated allocation failure");
        Error removalFailure = new LinkageError("Simulated removal failure");
        try (TestMap map = new TestMap(directory.resolve("failing.map")) {
            @Override
            public WritableRecord<Long, byte[]> lockRecordForWrite(Long key, boolean create) {
                throw allocationFailure;
            }

            @Override
            public boolean remove(Long key) {
                throw removalFailure;
            }
        }) {
            OneNioMmfProxyManager manager = manager(map);
            CompletableFuture<?> read = manager.asAsync().getProxyConfiguration(42L);
            assertSame(allocationFailure, assertThrows(CompletionException.class, read::join).getCause());
            CompletableFuture<Void> removal = manager.asAsync().removeProxy(42L);
            assertSame(removalFailure, assertThrows(CompletionException.class, removal::join).getCause());
        }
    }
}
