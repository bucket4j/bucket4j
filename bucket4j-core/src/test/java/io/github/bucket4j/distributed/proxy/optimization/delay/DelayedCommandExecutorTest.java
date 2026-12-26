package io.github.bucket4j.distributed.proxy.optimization.delay;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.proxy.optimization.DefaultOptimizationListener;
import io.github.bucket4j.distributed.proxy.optimization.DelayParameters;
import io.github.bucket4j.distributed.proxy.optimization.Optimization;
import io.github.bucket4j.mock.ProxyManagerMock;
import io.github.bucket4j.mock.TimeMeterMock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("DelayedCommandExecutor Specification")
class DelayedCommandExecutorTest {

    private final TimeMeterMock clock = new TimeMeterMock();
    private final ProxyManagerMock proxyManager = new ProxyManagerMock(clock);
    private final DefaultOptimizationListener listener = new DefaultOptimizationListener();
    private final BucketConfiguration configuration = BucketConfiguration.builder()
        .addLimit(Bandwidth.simple(100, Duration.ofMillis(1000)))
        .build();
    private final DelayParameters parameters = new DelayParameters(20, Duration.ofMillis(500));
    private final Optimization optimization = new DelayOptimization(parameters, listener, clock);
    private final Bucket optimizedBucket = proxyManager.builder()
        .withOptimization(optimization)
        .build(1L, configuration);
    private final Bucket notOptimizedBucket = proxyManager.builder()
        .build(1L, configuration);

    @Test
    void shouldDelaySyncConsumption() throws Exception {
        // first tryAcquire(1) happened
        boolean consumed = optimizedBucket.tryConsume(1);
        // token was consumed
        assertThat(consumed).isTrue();
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(99);
        // request propagated to proxyManager
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(99);
        // metrics correctly counted
        assertThat(listener.getMergeCount()).isEqualTo(0);
        assertThat(listener.getSkipCount()).isEqualTo(1); // getAvailableTokens increments this counter

        // next tryAcquire(1) happened after 9 millis
        clock.addMillis(9); // 9
        consumed = optimizedBucket.tryConsume(1);
        // token was consumed
        assertThat(consumed).isTrue();
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(98);
        // request not propagated to proxyManager because
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(99);
        // metrics correctly counted
        assertThat(listener.getMergeCount()).isEqualTo(0);
        assertThat(listener.getSkipCount()).isEqualTo(3);

        // next tryAcquire(1) happened after 1 millis
        clock.addMillis(1); // 10
        consumed = optimizedBucket.tryConsume(1);
        // token was consumed
        assertThat(consumed).isTrue();
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(98); // one token was refilled
        // request not propagated to proxyManager
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(100); // one token was refilled
        // metrics correctly counted
        assertThat(listener.getMergeCount()).isEqualTo(0);
        assertThat(listener.getSkipCount()).isEqualTo(5);

        // next tryAcquire(19) happened after 10 millis
        clock.addMillis(10); // 20
        consumed = optimizedBucket.tryConsume(19);
        // token was consumed
        assertThat(consumed).isTrue();
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(79);
        // request propagated to proxyManager because of overflow of delay threshold
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(79); // one token was refilled
        // metrics correctly counted
        assertThat(listener.getMergeCount()).isEqualTo(0);
        assertThat(listener.getSkipCount()).isEqualTo(6);

        // all tokens consumed from remote bucket
        notOptimizedBucket.tryConsumeAsMuchAsPossible();
        // it is possible to consume from local bucket because sync timeout is not exceeded
        assertThat(optimizedBucket.tryConsume(1)).isTrue();
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(78);
        assertThat(optimizedBucket.tryConsumeAsMuchAsPossible(15)).isEqualTo(15);
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(63);

        // 500 millis passed
        clock.addMillis(500); // 500
        // request not propogated to proxyManager
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(100);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(50);

        // 1 millis passed
        clock.addMillis(1); // 501
        // request propogated to proxyManager
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(34);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(34);

        // too many optimized bucket overconsumed the bucket
        List<Bucket> buckets = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            buckets.add(proxyManager.builder().withOptimization(optimization).build(1L, configuration));
        }
        for (int i = 0; i < 10; i++) {
            buckets.get(i).getAvailableTokens(); // just request needed to sync bucket with proxyManager
            buckets.get(i).tryConsume(20);
        }
        // amount of token in the proxyManager become negative
        for (int i = 0; i < 10; i++) {
            buckets.get(i).tryConsume(1);
        }
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(-167);
    }

    @Test
    void shouldSyncTokensConsumedLocallyByBlockingConsumption() throws Exception {
        // first request synchronizes local state with proxyManager
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(100);

        // 5 tokens consumed via blocking API without waiting, request not propagated to proxyManager
        assertThat(optimizedBucket.asBlocking().tryConsume(5, Duration.ofSeconds(1))).isTrue();
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(95);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(100);

        // explicit synchronization request
        ((BucketProxy) optimizedBucket).getOptimizationController().syncImmediately();

        // tokens consumed locally have been propagated to proxyManager
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(95);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(95);
    }

    @Test
    void shouldServeRejectedBlockingConsumptionLocally() throws Exception {
        // first request synchronizes local state with proxyManager
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(100);

        // when: bucket becomes empty
        assertThat(optimizedBucket.tryConsume(100)).isTrue();
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(0);
        long skipCountBefore = listener.getSkipCount();

        // and: 11 tokens can not be refilled within 100 millis (1 token per 10 millis), blocking consumption is rejected
        assertThat(optimizedBucket.asBlocking().tryConsume(11, Duration.ofMillis(100))).isFalse();

        // then: rejection is served from the local copy without synchronization with proxyManager
        assertThat(listener.getSkipCount()).isEqualTo(skipCountBefore + 1);
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(0);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(0);
    }

    @Test
    void shouldSyncTokensConsumedLocallyByBlockingConsumptionThatRequiredWait() throws Exception {
        // first request synchronizes local state with proxyManager
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(100);

        // when: bucket becomes empty
        assertThat(optimizedBucket.tryConsume(100)).isTrue();
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(0);

        // and: 10 tokens are not available instantly, blocking consumption waits 100 millis (1 token per 10 millis)
        assertThat(optimizedBucket.asBlocking().tryConsume(10, Duration.ofMillis(100))).isTrue();

        // then: consumption became visible in the local copy as deficit, storage is not updated yet
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(-10);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(0);

        // explicit synchronization request
        ((BucketProxy) optimizedBucket).getOptimizationController().syncImmediately();

        // exactly 10 consumed tokens have been propagated to proxyManager
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(-10);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(-10);
    }

    @Test
    void testSynchronizationByRequirement() throws Exception {
        // one token consumed without synchronization
        optimizedBucket.getAvailableTokens();
        optimizedBucket.tryConsume(1);

        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(99);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(100);

        // explicit synchronization request
        ((BucketProxy) optimizedBucket).getOptimizationController().syncImmediately();

        // synchronization performed
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(99);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(99);
    }

    @Test
    void testSynchronizationByConditionalRequirement() throws Exception {
        // 10 tokens consumed without synchronization
        optimizedBucket.getAvailableTokens();
        optimizedBucket.tryConsume(10);

        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(90);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(100);

        // synchronization requested with thresholds 20 tokens
        ((BucketProxy) optimizedBucket).getOptimizationController().syncByCondition(20, Duration.ZERO);
        // synchronization have not performed
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(90);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(100);

        // synchronization requested with thresholds 10 tokens
        ((BucketProxy) optimizedBucket).getOptimizationController().syncByCondition(10, Duration.ZERO);
        // synchronization have not performed
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(90);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(90);

        // synchronization requested with thresholds 10 tokens
        ((BucketProxy) optimizedBucket).getOptimizationController().syncByCondition(10, Duration.ZERO);
        // synchronization have performed
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(90);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(90);

        // synchronization requested with thresholds 10 tokens
        ((BucketProxy) optimizedBucket).getOptimizationController().syncByCondition(10, Duration.ZERO);
        // synchronization have performed
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(90);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(90);

        // 9 millis passed 10 tokens consumed and synchronization requested with 20 millis limit
        clock.addMillis(9);
        optimizedBucket.tryConsume(10);
        ((BucketProxy) optimizedBucket).getOptimizationController().syncByCondition(10, Duration.ofMillis(20));
        // synchronization have not performed
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(80);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(90);

        // synchronization requested with limit 10 millis + 9 tokens
        ((BucketProxy) optimizedBucket).getOptimizationController().syncByCondition(9, Duration.ofMillis(10));
        // synchronization have not performed
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(80);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(90);

        // synchronization requested with limit 9 millis + 10 tokens
        ((BucketProxy) optimizedBucket).getOptimizationController().syncByCondition(10, Duration.ofMillis(9));
        // synchronization have performed
        assertThat(optimizedBucket.getAvailableTokens()).isEqualTo(80);
        assertThat(notOptimizedBucket.getAvailableTokens()).isEqualTo(80);
    }

}
