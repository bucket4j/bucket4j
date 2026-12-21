# Local off-heap buckets

Add `com.bucket4j:bucket4j_jdk17-one-nio` at the same version as Core.
Declare `ru.odnoklassniki:one-nio:2.5.1` with Maven's default `compile` scope.
The module marks one-nio as `provided`, and the example uses `OffheapBlobMap`
at both compile time and runtime.

Create a dedicated map for the lifetime
of the application and share it across managers that should enforce the same limits.

```java
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.onenio.Bucket4jOneNio;
import one.nio.mem.OffheapBlobMap;

import java.time.Duration;
import static java.nio.charset.StandardCharsets.UTF_8;

class LocalLimits {
    public static void main(String[] args) {
        OffheapBlobMap map = new OffheapBlobMap(65536);
        try {
            ProxyManager<String> manager = Bucket4jOneNio.builderFor(map).build()
                .withMapper(key -> key.getBytes(UTF_8));
            BucketConfiguration limit = BucketConfiguration.builder()
                .addLimit(b -> b.capacity(10).refillGreedy(10, Duration.ofMinutes(1)))
                .build();
            System.out.println(manager.builder().build("alice", () -> limit).tryConsume(1));
        } finally {
            map.clear();
            map.close();
        }
    }
}
```

The map compares key bytes by content. Keep raw keys immutable for the lifetime
of the proxy. The caller owns the map. Stop requests before clearing it because
`close()` alone does not free individual entries in one-nio 2.5.1.

The constructor argument sizes the hash table. Entries can grow beyond that count.
Use a bounded key space or explicitly call `removeProxy` when a key can safely
be forgotten. Removing a key resets its quota. This backend has no automatic
expiration or restart recovery.

Operations execute on the caller thread, including async calls. A one-nio write
lock covers reading, executing and saving a command. Keys in the same segment
can contend. Compared with Caffeine, serialized entries reduce retained Java
objects but copying and decoding add work on reads. Measure latency and native
memory with representative keys before choosing a backend.
