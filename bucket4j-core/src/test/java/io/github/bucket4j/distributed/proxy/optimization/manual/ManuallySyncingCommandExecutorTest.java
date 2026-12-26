package io.github.bucket4j.distributed.proxy.optimization.manual;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.proxy.optimization.DefaultOptimizationListener;
import io.github.bucket4j.distributed.proxy.optimization.Optimization;
import io.github.bucket4j.mock.ProxyManagerMock;
import io.github.bucket4j.mock.TimeMeterMock;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ManuallySyncingCommandExecutorTest {

    private final TimeMeterMock clock = new TimeMeterMock();
    private final ProxyManagerMock<Long> proxyManager = new ProxyManagerMock<>(clock);
    private final DefaultOptimizationListener listener = new DefaultOptimizationListener();
    private final BucketConfiguration configuration = BucketConfiguration.builder()
        .addLimit(Bandwidth.simple(100, Duration.ofMillis(1000)))
        .build();
    private final Optimization optimization = new ManuallySyncingOptimization(listener, clock);
    private final Bucket optimizedBucket = proxyManager.builder()
        .withOptimization(optimization)
        .build(1L, configuration);
    private final Bucket notOptimizedBucket = proxyManager.builder()
        .build(1L, configuration);

    @Test
    void shouldSyncTokensConsumedLocallyByBlockingConsumption() throws Exception {
        // first request synchronizes local state with storage
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(100);

        // 5 tokens consumed via blocking API without waiting, request is not propagated to storage until explicit sync
        assertThat(optimizedBucket.asBlocking().tryConsume(5, Duration.ofSeconds(1))).isTrue();
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(95);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(100);

        // explicit synchronization request
        ((BucketProxy) optimizedBucket).getOptimizationController().syncImmediately();

        // tokens consumed locally have been propagated to storage
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(95);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(95);
    }

    @Test
    void shouldServeRejectedBlockingConsumptionLocally() throws Exception {
        // first request synchronizes local state with storage
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(100);

        // when: bucket becomes empty
        assertThat(optimizedBucket.tryConsume(100)).isTrue();
        ((BucketProxy) optimizedBucket).getOptimizationController().syncImmediately();
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(0);
        long skipCountBefore = listener.getSkipCount();

        // and: 11 tokens can not be refilled within 100 millis (1 token per 10 millis), blocking consumption is rejected
        assertThat(optimizedBucket.asBlocking().tryConsume(11, Duration.ofMillis(100))).isFalse();

        // then: rejection is served from the local copy without synchronization with storage
        assertThat(listener.getSkipCount()).isEqualTo(skipCountBefore + 1);
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(0);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(0);
    }

}
