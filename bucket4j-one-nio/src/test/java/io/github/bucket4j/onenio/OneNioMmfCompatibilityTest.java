package io.github.bucket4j.onenio;

import io.github.bucket4j.tck.AbstractDistributedBucketTest;
import io.github.bucket4j.tck.BackwardCompatibilityStateCheckHelper;
import io.github.bucket4j.tck.ProxyManagerSpec;
import one.nio.mem.SharedMemoryBlobMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public class OneNioMmfCompatibilityTest extends AbstractDistributedBucketTest {

    @TempDir
    static Path directory;

    private static SharedMemoryBlobMap map;
    private static final int MAX_STATE_BYTES = 4096;
    private static final FixedSizeBucketStateCodec CODEC = new FixedSizeBucketStateCodec(MAX_STATE_BYTES);

    @BeforeAll
    static void configure() throws IOException {
        map = new SharedMemoryBlobMap(65536, directory.resolve("buckets.map").toString(), 32L * 1024 * 1024);
        AtomicLong keys = new AtomicLong();
        specs = List.of(new ProxyManagerSpec<>("OneNioMmfProxyManager",
            keys::incrementAndGet,
            () -> Bucket4jOneNio.builderFor(map, MAX_STATE_BYTES))
            .checkStateBackwardCompatibility(new BackwardCompatibilityStateCheckHelper<Long>() {
                @Override
                public byte[] getRawState(Long key) {
                    return CODEC.decode(map.get(key));
                }

                @Override
                public void setRawState(Long key, byte[] state) {
                    map.put(key, CODEC.encode(state));
                }
            })
            .withoutBackwardCompatibilityRequestChecker());
    }

    @AfterAll
    static void cleanup() {
        if (map != null) {
            map.close();
        }
    }
}
