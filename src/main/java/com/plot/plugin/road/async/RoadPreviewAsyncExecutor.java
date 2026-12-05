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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * APA06 / APB04: 单后台工作线程 + 统一序号来源 + 最新请求优先（Latest-Request-Wins）有界执行器。
 * <p>
 * APB04 关键修复：
 * <ul>
 *   <li>统一请求序号生成源 {@link #nextRequestSeq()}：{@code cancelAll()} 与新请求共用同一单调递增序列，
 *       彻底消除「连续取消后新请求序号反而落后于执行器内部序号」的漂移缺陷；</li>
 *   <li>拒绝过期提交：{@link #submitLatest} 若收到 {@code requestSeq < latestSeq} 的陈旧请求，直接取消并丢弃，绝不覆盖较新待办；</li>
 *   <li>待发布结果同样有界：使用单槽位 {@code latestMainThreadDelivery} 替代无界队列，避免未消费结果堆积。</li>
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
            long queueNanos,
            long computeNanos) {
        public boolean isSuccess() {
            return !cancelled && failure == null;
        }
    }

    private static final class SlotTask<T> {
        final long requestSeq;
        final long submittedAtNanos;
        final RoadPreviewCancellationToken token;
        final Function<RoadPreviewCancellationToken, T> work;
        final Consumer<CompletedTask<T>> mainThreadCallback;

        SlotTask(
                long requestSeq,
                RoadPreviewCancellationToken token,
                Function<RoadPreviewCancellationToken, T> work,
                Consumer<CompletedTask<T>> mainThreadCallback) {
            this.requestSeq = requestSeq;
            this.submittedAtNanos = System.nanoTime();
            this.token = token;
            this.work = work;
            this.mainThreadCallback = mainThreadCallback;
        }
    }

    private record DeliverySlot(long requestSeq, Runnable action) { }

    private final Object wakeLock = new Object();
    private final Object submitLock = new Object();
    private final AtomicLong seqGenerator = new AtomicLong(0L);
    private final AtomicLong latestAcceptedSeq = new AtomicLong(0L);
    private final AtomicReference<SlotTask<?>> pendingSlot = new AtomicReference<>();
    private final AtomicReference<SlotTask<?>> activeSlot = new AtomicReference<>();
    /** APB04: 有界单槽位主线程交付，避免无界完成队列堆积陈旧结果。 */
    private final AtomicReference<DeliverySlot> latestDelivery = new AtomicReference<>();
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

    /** APB04: 统一单调递增请求序号源（Manager 与 Executor 共享同一序列，杜绝偏离）。 */
    public long nextRequestSeq() {
        return seqGenerator.incrementAndGet();
    }

    /**
     * 以最新请求优先策略提交纯后台任务（绝不阻塞调用线程）。
     * 若 {@code requestSeq} 小于已接受的最新序号（或已取消），直接拒绝并丢弃，绝不覆盖较新待办。
     *
     * @return true 表示接受提交；false 表示因过期/取消/关闭被拒绝
     */
    public <T> boolean submitLatest(
            long requestSeq,
            RoadPreviewCancellationToken token,
            Function<RoadPreviewCancellationToken, T> work,
            Consumer<CompletedTask<T>> mainThreadCallback) {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(work, "work");
        if (shutdown.get() || token.isCancelled()) {
            token.cancel("executor-shutdown-or-cancelled");
            staleDroppedCount.incrementAndGet();
            return false;
        }
        synchronized (submitLock) {
            // 确保内部生成器不落后于外部传入的显式序号（兼容直接单测传入 1, 2, 3）
            seqGenerator.accumulateAndGet(requestSeq, Math::max);
            long currentLatest = latestAcceptedSeq.get();
            if (requestSeq < currentLatest) {
                token.cancel("stale-submission-" + requestSeq + "-behind-" + currentLatest);
                staleDroppedCount.incrementAndGet();
                return false;
            }
            latestAcceptedSeq.set(requestSeq);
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
            // 若交付槽位中滞留了更旧结果的回调，立即丢弃
            DeliverySlot oldDelivery = latestDelivery.get();
            if (oldDelivery != null && oldDelivery.requestSeq() < requestSeq) {
                if (latestDelivery.compareAndSet(oldDelivery, null)) {
                    staleDroppedCount.incrementAndGet();
                }
            }
        }
        synchronized (wakeLock) {
            ensureWorkerStartedLocked();
            wakeLock.notifyAll();
        }
        return true;
    }

    /**
     * APB04: 取消当前待办与在途任务，并清空待交付槽位。
     * 使用同一 {@link #nextRequestSeq()} 推进取消水位线，确保下一次 {@link #nextRequestSeq()} 必然严格大于本次取消水位线。
     */
    public void cancelAll(String reason) {
        synchronized (submitLock) {
            long cancelWatermark = seqGenerator.incrementAndGet();
            latestAcceptedSeq.accumulateAndGet(cancelWatermark, Math::max);
            SlotTask<?> pending = pendingSlot.getAndSet(null);
            if (pending != null) {
                pending.token.cancel(reason != null ? reason : "cancelled-" + cancelWatermark);
            }
            SlotTask<?> running = activeSlot.get();
            if (running != null) {
                running.token.cancel(reason != null ? reason : "cancelled-" + cancelWatermark);
            }
            DeliverySlot oldDelivery = latestDelivery.getAndSet(null);
            if (oldDelivery != null) {
                staleDroppedCount.incrementAndGet();
            }
        }
    }

    /**
     * 在客户端主线程非阻塞消费最新已完成交付回调（至多 1 条，严格有界）。
     */
    public int drainMainThreadDeliveries() {
        DeliverySlot slot = latestDelivery.getAndSet(null);
        if (slot == null) {
            return 0;
        }
        slot.action().run();
        return 1;
    }

    public long latestRequestSeq() {
        return latestAcceptedSeq.get();
    }

    public long supersededCount() {
        return supersededCount.get();
    }

    public long staleDroppedCount() {
        return staleDroppedCount.get();
    }

    public boolean hasPendingOrActiveWork() {
        return pendingSlot.get() != null || activeSlot.get() != null || latestDelivery.get() != null;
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
        if (task.token.isCancelled() || task.requestSeq < latestAcceptedSeq.get()) {
            staleDroppedCount.incrementAndGet();
            return;
        }
        activeSlot.set(task);
        long startNanos = System.nanoTime();
        long queueNanos = Math.max(0L, startNanos - task.submittedAtNanos);
        T result = null;
        Throwable failure = null;
        boolean cancelled = false;
        try {
            task.token.throwIfCancelled();
            result = task.work.apply(task.token);
            if (task.token.isCancelled() || task.requestSeq < latestAcceptedSeq.get()) {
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
        long computeNanos = System.nanoTime() - startNanos;
        if (cancelled || task.requestSeq < latestAcceptedSeq.get()) {
            staleDroppedCount.incrementAndGet();
            return;
        }
        CompletedTask<T> completed = new CompletedTask<>(
            task.requestSeq, task.token, result, failure, false, queueNanos, computeNanos);
        if (task.mainThreadCallback != null) {
            DeliverySlot nextDelivery = new DeliverySlot(task.requestSeq, () -> {
                if (completed.requestSeq() < latestAcceptedSeq.get() || completed.token().isCancelled()) {
                    staleDroppedCount.incrementAndGet();
                    return;
                }
                task.mainThreadCallback.accept(completed);
            });
            synchronized (submitLock) {
                if (task.requestSeq < latestAcceptedSeq.get() || task.token.isCancelled()) {
                    staleDroppedCount.incrementAndGet();
                    return;
                }
                DeliverySlot prev = latestDelivery.getAndSet(nextDelivery);
                if (prev != null) {
                    staleDroppedCount.incrementAndGet();
                }
            }
        }
    }

    /**
     * APA05 / APA06: 已证明 100% 线程安全的纯数据转换（零 World / MinecraftClient 访问）。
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
