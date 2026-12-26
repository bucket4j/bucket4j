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
import one.nio.mem.OffheapMap.WritableRecord;
import one.nio.mem.SharedMemoryBlobMap;

import java.util.concurrent.CompletableFuture;

/**
 * Stores bucket state in a caller-owned one-nio map with fixed-size entries.
 * A file-backed map preserves state across graceful close and reopen.
 * Only one process may open the file at a time. Crash recovery is not supported.
 */
public final class OneNioMmfProxyManager extends AbstractProxyManager<Long> {

    private final SharedMemoryBlobMap map;
    private final FixedSizeBucketStateCodec codec;

    OneNioMmfProxyManager(Bucket4jOneNio.MmfBuilder builder, SharedMemoryBlobMap map, FixedSizeBucketStateCodec codec) {
        super(builder.getClientSideConfig());
        this.map = map;
        this.codec = codec;
    }

    @Override
    @SuppressWarnings("unchecked")
    protected <T> CommandResult<T> execute(Long key, Request<T> request) {
        WritableRecord<Long, byte[]> record = map.lockRecordForWrite(key, true);
        try {
            byte[] previous = record.isNull() ? null : codec.decode(record.value());
            MutableBucketEntry entry = new MutableBucketEntry(previous);
            Long clientTime = request.getClientSideTime();
            long now = clientTime == null ? currentTimeNanos() : clientTime;
            CommandResult<T> result = request.getCommand().execute(entry, now);
            if (entry.isStateModified()) {
                // Check the serialized size before touching the record. A fixed-size value
                // lets one-nio reuse the existing allocation even when the file is full.
                record.setValue(codec.encode(entry.getStateBytes(request.getBackwardCompatibilityVersion())));
            }
            return result;
        } catch (BackwardCompatibilityException incompatibleState) {
            return (CommandResult<T>) incompatibleState.toResult();
        } finally {
            record.release();
        }
    }

    @Override
    public void removeProxy(Long key) {
        map.remove(key);
    }

    @Override
    public boolean isAsyncModeSupported() {
        return true;
    }

    @Override
    protected <T> CompletableFuture<CommandResult<T>> executeAsync(Long key, Request<T> request) {
        try {
            return CompletableFuture.completedFuture(execute(key, request));
        } catch (Throwable failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    @Override
    protected CompletableFuture<Void> removeAsync(Long key) {
        try {
            removeProxy(key);
            return CompletableFuture.completedFuture(null);
        } catch (Throwable failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }
}
