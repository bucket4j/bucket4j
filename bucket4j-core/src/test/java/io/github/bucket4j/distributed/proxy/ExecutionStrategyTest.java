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

package io.github.bucket4j.distributed.proxy;

import io.github.bucket4j.BucketExceptions.BucketExecutionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ExecutionStrategyTest {

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    public void tearDown() {
        Thread.interrupted();
        release.countDown();
        executor.shutdownNow();
    }

    @Test
    public void testBackgroundKeepsInterruptStatus() {
        ExecutionStrategy strategy = ExecutionStrategy.background(executor);
        assertInterruptStatusKept(strategy);
    }

    @Test
    public void testBackgroundTimeBoundedKeepsInterruptStatus() {
        ExecutionStrategy strategy = ExecutionStrategy.backgroundTimeBounded(executor, Duration.ofMinutes(1));
        assertInterruptStatusKept(strategy);
    }

    private void assertInterruptStatusKept(ExecutionStrategy strategy) {
        Thread.currentThread().interrupt();
        BucketExecutionException e = assertThrows(BucketExecutionException.class, () -> strategy.execute(() -> {
            awaitRelease();
            return 42;
        }));
        assertInstanceOf(InterruptedException.class, e.getCause());
        assertTrue(Thread.interrupted(), "the interrupt status of the calling thread is lost");
    }

    private void awaitRelease() {
        try {
            release.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

}
