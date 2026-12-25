# Local one-nio buckets

Add `com.bucket4j:bucket4j_jdk17-one-nio` at the same version as Core.
Declare `ru.odnoklassniki:one-nio:2.5.1` with Maven's default `compile` scope.
The module marks one-nio as `provided`, and the example uses `OffheapBlobMap`
at both compile time and runtime.

## Off-heap map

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

## Memory-mapped file map

Use a file-backed `SharedMemoryBlobMap` and supply the maximum serialized bucket
state size in bytes. Close the map normally after all requests have stopped to
preserve the state for the next process.

```java
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.onenio.Bucket4jOneNio;
import io.github.bucket4j.onenio.OneNioMmfProxyManager;
import one.nio.mem.SharedMemoryBlobMap;

import java.time.Duration;

class PersistentLimits {
    public static void main(String[] args) throws Exception {
        SharedMemoryBlobMap map = new SharedMemoryBlobMap(
            65536, "buckets.map", 64L * 1024 * 1024);
        try {
            OneNioMmfProxyManager manager = Bucket4jOneNio.builderFor(map, 4096).build();
            BucketConfiguration limit = BucketConfiguration.builder()
                .addLimit(b -> b.capacity(10).refillIntervally(10, Duration.ofMinutes(1)))
                .build();
            System.out.println(manager.builder().build(42L, () -> limit).tryConsume(1));
        } finally {
            map.close();
        }
    }
}
```

The map uses exact 64-bit integer keys (`Long`). If you use `withMapper`, ensure
the conversion to a long does not identify distinct quota keys as the same key.

The caller owns the map. Share the same open map between managers in one JVM,
and stop all access before closing it. Never open the same file concurrently
from separate maps or processes. The underlying map is not a distributed store
and does not acquire an exclusive file lock for you. Do not call `clear()` on
shutdown if the state should survive.

Reopen with the same file size, hash table capacity and maximum serialized
state size. Changing the native map capacity may reset the file, and resizing
a file is unsupported. In one-nio 2.5.1 a dirty image after an unclean shutdown
is reset on reopen. These files are trusted local storage. This backend does not
provide crash consistency, protection against corrupted native map metadata,
or synchronous disk flushing on every request.

Each value reserves exactly four bytes for the serialized state length plus
the configured maximum state size, in addition to the native map's entry,
hash table and allocator overhead. Choose the size using representative bucket
configurations. Oversized new or updated states are rejected before the native
record is changed. Fixed-size values let one-nio update existing records without
freeing and reallocating them when a configuration grows. New keys can fail
with a one-nio allocation exception when a segment is full. Existing entries
can still be updated within their configured limit.

Bucket4j per-entry expiration is unsupported. Do not enable one-nio cleanup
or TTL if expired entries must continue enforcing their existing quotas.
Asynchronous calls run on the calling thread, as with the off-heap integration.

Compared with the off-heap backend, the fixed-size representation copies more
bytes per command, and memory-mapped pages may incur page faults or writeback.
Caffeine retains Java objects instead of serializing on every update. These
differences make latency and memory use workload dependent.

See the `OneNioStorageBenchmark` in the benchmarks module for a warmed,
in-process comparison of the three backends. It measures token consumption,
not startup, closing the file, disk flush latency or crash recovery.

For example, after building the benchmarks module, run:

```sh
java -jar bucket4j-benchmarks/target/benchmarks.jar OneNioStorageBenchmark \
    -p keyCount=1024 -wi 3 -i 5 -w 1s -r 1s -f 2 -t 1
```
