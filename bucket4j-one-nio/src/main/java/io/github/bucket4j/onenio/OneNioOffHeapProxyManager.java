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
package io.github.bucket4j.onenio;

import io.github.bucket4j.distributed.proxy.AbstractProxyManager;
import io.github.bucket4j.distributed.remote.CommandResult;
import io.github.bucket4j.distributed.remote.MutableBucketEntry;
import io.github.bucket4j.distributed.remote.Request;
import io.github.bucket4j.distributed.versioning.BackwardCompatibilityException;
import one.nio.mem.OffheapBlobMap;
import one.nio.mem.OffheapMap.WritableRecord;

import java.util.concurrent.CompletableFuture;

/**
 * Stores serialized bucket state in a caller-owned {@link OffheapBlobMap}.
 * Managers sharing the map synchronize updates through one-nio's write locks.
 * Asynchronous operations run on the calling thread and report failures through
 * the returned future.
 */
public final class OneNioOffHeapProxyManager extends AbstractProxyManager<byte[]> {

    private final OffheapBlobMap map;

    OneNioOffHeapProxyManager(Bucket4jOneNio.OffHeapBuilder builder, OffheapBlobMap map) {
        super(builder.getClientSideConfig());
        this.map = map;
    }

    @Override
    @SuppressWarnings("unchecked")
    protected <T> CommandResult<T> execute(byte[] key, Request<T> request) {
        WritableRecord<byte[], byte[]> record = map.lockRecordForWrite(key, true);
        try {
            // Accessing value() on an empty record would dereference a null native address.
            byte[] previous = record.isNull() ? null : record.value();
            MutableBucketEntry entry = new MutableBucketEntry(previous);
            Long clientTime = request.getClientSideTime();
            long now = clientTime == null ? currentTimeNanos() : clientTime;
            CommandResult<T> result = request.getCommand().execute(entry, now);
            if (entry.isStateModified()) {
                record.setValue(entry.getStateBytes(request.getBackwardCompatibilityVersion()));
            }
            return result;
        } catch (BackwardCompatibilityException incompatibleState) {
            return (CommandResult<T>) incompatibleState.toResult();
        } finally {
            record.release();
        }
    }

    @Override
    public void removeProxy(byte[] key) {
        map.remove(key);
    }

    @Override
    public boolean isAsyncModeSupported() {
        return true;
    }

    @Override
    protected <T> CompletableFuture<CommandResult<T>> executeAsync(byte[] key, Request<T> request) {
        try {
            return CompletableFuture.completedFuture(execute(key, request));
        } catch (Throwable failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    @Override
    protected CompletableFuture<Void> removeAsync(byte[] key) {
        try {
            removeProxy(key);
            return CompletableFuture.completedFuture(null);
        } catch (Throwable failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }
}
