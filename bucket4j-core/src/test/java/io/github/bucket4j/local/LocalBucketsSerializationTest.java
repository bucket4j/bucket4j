package io.github.bucket4j.local;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.util.ComparableByContent;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;


public class LocalBucketsSerializationTest {

    @Test
    public void testBinarySerialization() throws IOException {
        for (SynchronizationStrategy strategy : SynchronizationStrategy.values()) {
            LocalBucket sourceBucket = Bucket.builder()
                    .addLimit(Bandwidth.simple(1, Duration.ofSeconds(1)))
                    .withSynchronizationStrategy(strategy)
                    .build();
            byte[] snapshot = sourceBucket.toBinarySnapshot();

            LocalBucket deserializedBucket = LocalBucket.fromBinarySnapshot(snapshot);
            assertTrue(ComparableByContent.equals(sourceBucket, deserializedBucket));
        }
    }

    @Test
    public void testJsonCompatibleSerialization() throws IOException {
        for (SynchronizationStrategy strategy : SynchronizationStrategy.values()) {
            LocalBucket sourceBucket = Bucket.builder()
                    .addLimit(Bandwidth.simple(1, Duration.ofSeconds(1)))
                    .withSynchronizationStrategy(strategy)
                    .build();
            Map<String, Object> snapshot = sourceBucket.toJsonCompatibleSnapshot();

            LocalBucket deserializedBucket = LocalBucket.fromJsonCompatibleSnapshot(snapshot);
            assertTrue(ComparableByContent.equals(sourceBucket, deserializedBucket));
        }
    }

    @Test
    public void jsonCompatibleSnapshotShouldNotBeChangedByLaterConsumption() throws IOException {
        for (SynchronizationStrategy strategy : SynchronizationStrategy.values()) {
            LocalBucket sourceBucket = createBucketWithTenTokens(strategy);
            sourceBucket.tryConsume(3);
            Map<String, Object> snapshot = sourceBucket.toJsonCompatibleSnapshot();

            sourceBucket.tryConsume(2);

            assertEquals(7, LocalBucket.fromJsonCompatibleSnapshot(snapshot).getAvailableTokens(), strategy.name());
        }
    }

    @Test
    public void bucketsRestoredFromSameJsonCompatibleSnapshotShouldBeIndependent() throws IOException {
        for (SynchronizationStrategy strategy : SynchronizationStrategy.values()) {
            Map<String, Object> snapshot = createBucketWithTenTokens(strategy).toJsonCompatibleSnapshot();
            LocalBucket first = LocalBucket.fromJsonCompatibleSnapshot(snapshot);
            LocalBucket second = LocalBucket.fromJsonCompatibleSnapshot(snapshot);

            first.tryConsume(4);

            assertEquals(6, first.getAvailableTokens(), strategy.name());
            assertEquals(10, second.getAvailableTokens(), strategy.name());
        }
    }

    @Test
    public void editingJsonCompatibleSnapshotShouldNotChangeBuckets() throws IOException {
        for (SynchronizationStrategy strategy : SynchronizationStrategy.values()) {
            LocalBucket sourceBucket = createBucketWithTenTokens(strategy);
            Map<String, Object> snapshot = sourceBucket.toJsonCompatibleSnapshot();
            LocalBucket restoredBucket = LocalBucket.fromJsonCompatibleSnapshot(snapshot);

            Map<String, Object> stateSnapshot = (Map<String, Object>) snapshot.get("state");
            ((long[]) stateSnapshot.get("stateData"))[1] = 3;

            assertEquals(10, sourceBucket.getAvailableTokens(), strategy.name());
            assertEquals(10, restoredBucket.getAvailableTokens(), strategy.name());
        }
    }

    private static LocalBucket createBucketWithTenTokens(SynchronizationStrategy strategy) {
        return Bucket.builder()
                .addLimit(limit -> limit.capacity(10).refillIntervally(10, Duration.ofDays(1)))
                .withSynchronizationStrategy(strategy)
                .build();
    }

}
