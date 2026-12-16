package io.github.bucket4j.onenio;

import io.github.bucket4j.tck.AbstractDistributedBucketTest;
import io.github.bucket4j.tck.BackwardCompatibilityStateCheckHelper;
import io.github.bucket4j.tck.ProxyManagerSpec;
import one.nio.mem.OffheapBlobMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

public class OneNioCompatibilityTest extends AbstractDistributedBucketTest {
    private static final OffheapBlobMap MAP = new OffheapBlobMap(65536);

    @BeforeAll
    static void configure() {
        specs = List.of(new ProxyManagerSpec<>("OneNioOffHeapProxyManager",
            () -> UUID.randomUUID().toString().getBytes(UTF_8),
            () -> Bucket4jOneNio.builderFor(MAP))
            .checkStateBackwardCompatibility(new BackwardCompatibilityStateCheckHelper<byte[]>() {
                @Override
                public byte[] getRawState(byte[] key) {
                    return MAP.get(key);
                }

                @Override
                public void setRawState(byte[] key, byte[] state) {
                    MAP.put(key, state);
                }
            })
            .withoutBackwardCompatibilityRequestChecker());
    }

    @AfterAll
    static void cleanup() {
        MAP.clear();
        MAP.close();
    }
}
