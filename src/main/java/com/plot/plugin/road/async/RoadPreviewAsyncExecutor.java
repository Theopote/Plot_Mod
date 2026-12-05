package com.plot.plugin.road.async;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * APA06 / APA07: 单后台工作线程 + 最新请求优先（Latest-Request-Wins）有界执行器。
 * <p>
 * 设计约束：
 * <ul>
 *   <li>仅维护一个后台守护线程，绝不创建无界任务队列；</li>
 *   <li>新请求提交时立即覆盖并取消尚未执行的旧待办任务与在途旧任务；</li>
 *   <li>主线程禁止 {@code Future.get()} 或 {@code join()} 阻塞等待，仅通过 {@link #pollCompleted()} 非阻塞消费；</li>
 *   <li>过期的或已取消的任务结果自动丢弃，绝不发布给调用方。</li>
 * </ul>
 */
public final class RoadPreviewAsyncExecutor {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadPreviewAsync");

    public record CompletedTask<T>(
            long requestSeq,
            RoadPreviewCancellationToken token,
            T result,
            Throwable failure,
            boolean cancelled,
            long computeNanos) {
        public boolean isSuccess() {
            return !cancelled && failure == null;
        }
    }

    private static final class SlotTask<T> {
        final long requestSeq;
        final RoadPreviewCancellationToken token;
        final Function<RoadPreviewCancellationToken, T> work;
        final Consumer<CompletedTask<T>> mainThreadCallback;

        SlotTask(
                long requestSeq,
                RoadPreviewCancellationToken token,
                Function<RoadPreviewCancellationToken, T> work,
                Consumer<CompletedTask<T>> mainThreadCallback) {
            this.requestSeq = requestSeq;
            this.token = token;
            this.work = work;
            this.mainThreadCallback = mainThreadCallback;
        }
    }

    private final Object wakeLock = new Object();
    private final AtomicReference<SlotTask<?>> pendingSlot = new AtomicReference<>();
    private final AtomicReference<SlotTask<?>> activeSlot = new AtomicReference<>();
    private final ConcurrentLinkedQueue<Runnable> mainThreadDeliveries = new ConcurrentLinkedQueue<>();
    private final AtomicLong latestSeq = new AtomicLong(0L);
    private final AtomicLong supersededCount = new AtomicLong(0L);
    private final AtomicLong staleDroppedCount = new AtomicLong(0L);
    private final AtomicBoolean shutdown = new AtomicBoolean(false);
    private final String threadName;
    private Thread workerThread;

    public RoadPreviewAsyncExecutor(String threadName) {
        this.threadName = threadName != null && !threadName.isBlank()
            ? threadName
            : "Plot-RoadPreview-Worker";
    }

    /**
     * 以最新请求优先策略提交纯后台任务（绝不阻塞调用线程）。
     * 旧待办任务与旧在途任务会被立即标记取消。
     */
    public <T> void submitLatest(
            long requestSeq,
            RoadPreviewCancellationToken token,
            Function<RoadPreviewCancellationToken, T> work,
            Consumer<CompletedTask<T>> mainThreadCallback) {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(work, "work");
        if (shutdown.get()) {
            token.cancel("executor-shutdown");
            return;
        }
        latestSeq.accumulateAndGet(requestSeq, Math::max);
        SlotTask<T> next = new SlotTask<>(requestSeq, token, work, mainThreadCallback);
        SlotTask<?> replaced = pendingSlot.getAndSet(next);
        if (replaced != null) {
            replaced.token.cancel("superseded-by-" + requestSeq);
            supersededCount.incrementAndGet();
        }
        SlotTask<?> running = activeSlot.get();
        if (running != null && running.requestSeq < requestSeq) {
            running.token.cancel("superseded-by-" + requestSeq);
        }
        synchronized (wakeLock) {
            ensureWorkerStartedLocked();
            wakeLock.notifyAll();
        }
    }

    /** 取消当前待办与在途任务，并丢弃所有未发布的旧完成回调。 */
    public void cancelAll(String reason) {
        long seq = latestSeq.incrementAndGet();
        SlotTask<?> pending = pendingSlot.getAndSet(null);
        if (pending != null) {
            pending.token.cancel(reason != null ? reason : "cancelled-" + seq);
        }
        SlotTask<?> running = activeSlot.get();
        if (running != null) {
            running.token.cancel(reason != null ? reason : "cancelled-" + seq);
        }
        mainThreadDeliveries.clear();
    }

    /**
     * 在客户端主线程非阻塞排空已完成任务回调。
     *
     * @return 本次排空的回调数量
     */
    public int drainMainThreadDeliveries() {
        int count = 0;
        Runnable r;
        while ((r = mainThreadDeliveries.poll()) != null) {
            r.run();
            count++;
        }
        return count;
    }

    public long latestRequestSeq() {
        return latestSeq.get();
    }

    public long supersededCount() {
        return supersededCount.get();
    }

    public long staleDroppedCount() {
        return staleDroppedCount.get();
    }

    public boolean hasPendingOrActiveWork() {
        return pendingSlot.get() != null || activeSlot.get() != null || !mainThreadDeliveries.isEmpty();
    }

    public void shutdown() {
        if (!shutdown.compareAndSet(false, true)) {
            return;
        }
        cancelAll("executor-shutdown");
        synchronized (wakeLock) {
            wakeLock.notifyAll();
        }
    }

    private void ensureWorkerStartedLocked() {
        if (workerThread != null && workerThread.isAlive()) {
            return;
        }
        Thread t = new Thread(this::workerLoop, threadName);
        t.setDaemon(true);
        t.start();
        workerThread = t;
    }

    private void workerLoop() {
        while (!shutdown.get()) {
            SlotTask<?> task = pendingSlot.getAndSet(null);
            if (task == null) {
                synchronized (wakeLock) {
                    if (pendingSlot.get() == null && !shutdown.get()) {
                        try {
                            wakeLock.wait(250L);
                        } catch (InterruptedException ignored) {
                            if (shutdown.get()) {
                                break;
                            }
                        }
                    }
                }
                continue;
            }
            executeTask(task);
        }
    }

    private <T> void executeTask(SlotTask<T> task) {
        if (task.token.isCancelled() || task.requestSeq < latestSeq.get()) {
            staleDroppedCount.incrementAndGet();
            return;
        }
        activeSlot.set(task);
        long t0 = System.nanoTime();
        T result = null;
        Throwable failure = null;
        boolean cancelled = false;
        try {
            task.token.throwIfCancelled();
            result = task.work.apply(task.token);
            if (task.token.isCancelled() || task.requestSeq < latestSeq.get()) {
                cancelled = true;
                result = null;
            }
        } catch (CancellationException ce) {
            cancelled = true;
            result = null;
        } catch (Throwable t) {
            if (task.token.isCancelled()) {
                cancelled = true;
            } else {
                failure = t;
                LOGGER.warn("后台预览子任务失败 requestSeq={}", task.requestSeq, t);
            }
        } finally {
            activeSlot.compareAndSet(task, null);
        }
        long elapsed = System.nanoTime() - t0;
        if (cancelled || task.requestSeq < latestSeq.get()) {
            staleDroppedCount.incrementAndGet();
            return;
        }
        CompletedTask<T> completed = new CompletedTask<>(
            task.requestSeq, task.token, result, failure, false, elapsed);
        if (task.mainThreadCallback != null) {
            mainThreadDeliveries.add(() -> {
                // 主线程发布前再次原子校验最新序号与取消状态，确保过期结果绝不覆盖新状态
                if (completed.requestSeq() < latestSeq.get() || completed.token().isCancelled()) {
                    staleDroppedCount.incrementAndGet();
                    return;
                }
                task.mainThreadCallback.accept(completed);
            });
        }
    }

    /**
     * APA05 / APA06: 已证明 100% 线程安全的纯数据转换（零 World / MinecraftClient 访问）。
     * 将最终 {@link RoadGenerationResult#placementRecords} 预分片为不可变批次列表，
     * 供客户端主线程直接按批次提交 Ghost，消除主线程 {@code beginGhostProjection} 一次性构造大列表卡顿。
     */
    public static List<Map<BlockPos, String>> buildGhostUploadBatchesPure(
            RoadGenerationResult result,
            int batchSize,
            RoadPreviewCancellationToken token) {
        if (result == null || result.placementRecords.isEmpty()) {
            return List.of();
        }
        int safeBatch = Math.max(64, batchSize);
        List<Map<BlockPos, String>> batches = new ArrayList<>(
            Math.max(1, (result.placementRecords.size() + safeBatch - 1) / safeBatch));
        Map<BlockPos, String> current = new LinkedHashMap<>(Math.min(safeBatch, result.placementRecords.size()));
        int checked = 0;
        for (BlockRecord record : result.placementRecords.values()) {
            if ((++checked & 0x3FF) == 0 && token != null && token.isCancelled()) {
                token.throwIfCancelled();
            }
            if (record == null || record.pos == null || record.newBlockId == null) {
                continue;
            }
            current.put(record.pos, record.newBlockId);
            if (current.size() >= safeBatch) {
                batches.add(Collections.unmodifiableMap(current));
                current = new LinkedHashMap<>(safeBatch);
            }
        }
        if (!current.isEmpty()) {
            batches.add(Collections.unmodifiableMap(current));
        }
        return Collections.unmodifiableList(batches);
    }
}
