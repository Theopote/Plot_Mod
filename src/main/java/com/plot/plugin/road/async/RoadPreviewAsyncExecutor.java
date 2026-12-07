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
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * APA06 / APB04 / APB07: 单后台工作线程 + 统一序号源 + 原子状态转移（Latest-Request-Wins）有界执行器。
 * <p>
 * APB07 关键修复：
 * <ul>
 *   <li>在统一 {@code stateLock} 保护下原子完成 {@code pendingSlot -> activeSlot} 的所有权转移，
 *       并重新校验 {@code shutdown}、{@code requestSeq} 与 {@code cancellationToken}，消除取消遗漏窗口；</li>
 *   <li>在统一 {@code stateLock} 保护下原子完成 {@code activeSlot -> latestDelivery} 的完成交接，
 *       消除 {@link #hasPendingOrActiveWork()} 的短暂错误空闲状态；</li>
 *   <li>{@code shutdown} 与 {@code submitLatest} 共享同一临界区，绝不在锁内执行耗时计算；</li>
 *   <li><b>APB13 控制线程契约</b>：{@link #submitLatest}、{@link #cancelAll}、{@link #shutdown} 与
 *       {@link #drainMainThreadDeliveries} 由客户端控制线程协调；后台工作线程仅执行纯计算与交付槽位写入；
 *       来自服务端/其他线程的地形或世界失效事件必须通过独立的 {@code WORLD_TERRAIN_EPOCH} /
 *       {@code RoadPreviewRequestValidity} 门禁在控制线程拦截发布，避免任意线程并发驱动取消与交付。</li>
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
        final Runnable onTerminalCleanup;
        private final AtomicBoolean cleanupInvoked = new AtomicBoolean(false);

        SlotTask(
                long requestSeq,
                RoadPreviewCancellationToken token,
                Function<RoadPreviewCancellationToken, T> work,
                Consumer<CompletedTask<T>> mainThreadCallback,
                Runnable onTerminalCleanup) {
            this.requestSeq = requestSeq;
            this.submittedAtNanos = System.nanoTime();
            this.token = token;
            this.work = work;
            this.mainThreadCallback = mainThreadCallback;
            this.onTerminalCleanup = onTerminalCleanup;
        }

        void runCleanupOnce() {
            if (onTerminalCleanup != null && cleanupInvoked.compareAndSet(false, true)) {
                try {
                    onTerminalCleanup.run();
                } catch (Throwable t) {
                    LOGGER.warn("后台预览子任务终端清理回调异常 requestSeq={}", requestSeq, t);
                }
            }
        }
    }

    private record DeliverySlot(long requestSeq, RoadPreviewCancellationToken token, Runnable action) { }

    /** APB07: 统一状态锁，原子保护 shutdown / pendingSlot / activeSlot / latestDelivery / latestAcceptedSeq。 */
    private final Object stateLock = new Object();
    private final AtomicLong seqGenerator = new AtomicLong(0L);
    private long latestAcceptedSeq = 0L;
    private SlotTask<?> pendingSlot;
    private SlotTask<?> activeSlot;
    private DeliverySlot latestDelivery;
    private boolean shutdown = false;
    private long supersededCount = 0L;
    private long staleDroppedCount = 0L;
    private long lastWorkerStopLatencyNanos = 0L;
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
     * 同一 {@code requestSeq} 允许按阶段顺序提交（Topology → Aggregation → Ghost Prep）；
     * 若 {@code requestSeq < latestAcceptedSeq} 或已取消/关闭，直接拒绝并丢弃。
     */
    public <T> boolean submitLatest(
            long requestSeq,
            RoadPreviewCancellationToken token,
            Function<RoadPreviewCancellationToken, T> work,
            Consumer<CompletedTask<T>> mainThreadCallback) {
        return submitLatest(requestSeq, token, work, mainThreadCallback, null);
    }

    /**
     * BEP03: 带终端清理回调的提交重载。凡本方法返回 {@code true} 接受的任务，无论是在待办槽被替换/取消/丢弃，
     * 还是由 Worker 线程执行完毕/取消/异常退出，都保证在锁外恰好执行一次 {@code onTerminalCleanup}。
     */
    public <T> boolean submitLatest(
            long requestSeq,
            RoadPreviewCancellationToken token,
            Function<RoadPreviewCancellationToken, T> work,
            Consumer<CompletedTask<T>> mainThreadCallback,
            Runnable onTerminalCleanup) {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(work, "work");
        SlotTask<?> supersededPending = null;
        synchronized (stateLock) {
            if (shutdown || token.isCancelled()) {
                token.cancel("executor-shutdown-or-cancelled");
                staleDroppedCount++;
                return false;
            }
            seqGenerator.accumulateAndGet(requestSeq, Math::max);
            if (requestSeq < latestAcceptedSeq) {
                token.cancel("stale-submission-" + requestSeq + "-behind-" + latestAcceptedSeq);
                staleDroppedCount++;
                return false;
            }
            latestAcceptedSeq = requestSeq;
            SlotTask<T> next = new SlotTask<>(requestSeq, token, work, mainThreadCallback, onTerminalCleanup);
            if (pendingSlot != null) {
                pendingSlot.token.cancel("superseded-by-" + requestSeq);
                supersededPending = pendingSlot;
                supersededCount++;
            }
            pendingSlot = next;
            if (activeSlot != null && activeSlot.requestSeq < requestSeq) {
                activeSlot.token.cancel("superseded-by-" + requestSeq);
            }
            if (latestDelivery != null && latestDelivery.requestSeq() < requestSeq) {
                latestDelivery = null;
                staleDroppedCount++;
            }
            ensureWorkerStartedLocked();
            stateLock.notifyAll();
        }
        if (supersededPending != null) {
            supersededPending.runCleanupOnce();
        }
        return true;
    }

    /**
     * APB04 / APB07: 原子取消当前待办与在途任务，并清空待交付槽位。
     */
    public void cancelAll(String reason) {
        SlotTask<?> cancelledPending = null;
        synchronized (stateLock) {
            long cancelWatermark = seqGenerator.incrementAndGet();
            if (cancelWatermark > latestAcceptedSeq) {
                latestAcceptedSeq = cancelWatermark;
            }
            String msg = reason != null ? reason : "cancelled-" + cancelWatermark;
            if (pendingSlot != null) {
                pendingSlot.token.cancel(msg);
                cancelledPending = pendingSlot;
                pendingSlot = null;
            }
            if (activeSlot != null) {
                activeSlot.token.cancel(msg);
            }
            if (latestDelivery != null) {
                latestDelivery.token().cancel(msg);
                latestDelivery = null;
                staleDroppedCount++;
            }
        }
        if (cancelledPending != null) {
            cancelledPending.runCleanupOnce();
        }
    }

    /**
     * 在客户端主线程非阻塞消费最新已完成交付回调（至多 1 条，严格有界）。
     */
    public int drainMainThreadDeliveries() {
        DeliverySlot slot;
        synchronized (stateLock) {
            slot = latestDelivery;
            latestDelivery = null;
            if (slot == null) {
                return 0;
            }
            if (shutdown || slot.requestSeq() < latestAcceptedSeq || slot.token().isCancelled()) {
                staleDroppedCount++;
                return 0;
            }
        }
        slot.action().run();
        return 1;
    }

    public long latestRequestSeq() {
        synchronized (stateLock) {
            return latestAcceptedSeq;
        }
    }

    public long supersededCount() {
        synchronized (stateLock) {
            return supersededCount;
        }
    }

    public long staleDroppedCount() {
        synchronized (stateLock) {
            return staleDroppedCount;
        }
    }

    /** APB09: 最近一次被取消的后台任务从发出取消信号到 Worker 实际停止计算的延迟（纳秒）。 */
    public long lastWorkerStopLatencyNanos() {
        synchronized (stateLock) {
            return lastWorkerStopLatencyNanos;
        }
    }

    /** APB07: 原子查询是否存在待办、执行中或待主线程消费的交付任务（无 active -> delivery 空窗）。 */
    public boolean hasPendingOrActiveWork() {
        synchronized (stateLock) {
            return pendingSlot != null || activeSlot != null || latestDelivery != null;
        }
    }

    public boolean isShutdown() {
        synchronized (stateLock) {
            return shutdown;
        }
    }

    public void shutdown() {
        SlotTask<?> cancelledPending = null;
        synchronized (stateLock) {
            if (shutdown) {
                return;
            }
            shutdown = true;
            long cancelWatermark = seqGenerator.incrementAndGet();
            if (cancelWatermark > latestAcceptedSeq) {
                latestAcceptedSeq = cancelWatermark;
            }
            if (pendingSlot != null) {
                pendingSlot.token.cancel("executor-shutdown");
                cancelledPending = pendingSlot;
                pendingSlot = null;
            }
            if (activeSlot != null) {
                activeSlot.token.cancel("executor-shutdown");
            }
            if (latestDelivery != null) {
                latestDelivery.token().cancel("executor-shutdown");
                latestDelivery = null;
                staleDroppedCount++;
            }
            stateLock.notifyAll();
        }
        if (cancelledPending != null) {
            cancelledPending.runCleanupOnce();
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
        while (true) {
            SlotTask<?> task = claimNextTaskAtomically();
            if (task == null) {
                return;
            }
            executeClaimedTask(task);
        }
    }

    /**
     * APB07: 在 stateLock 内原子完成 pendingSlot -> activeSlot 所有权转移，并重检 shutdown / requestSeq / cancel。
     */
    private SlotTask<?> claimNextTaskAtomically() {
        while (true) {
            SlotTask<?> droppedCandidate = null;
            synchronized (stateLock) {
                if (shutdown) {
                    return null;
                }
                if (pendingSlot == null) {
                    try {
                        stateLock.wait(250L);
                    } catch (InterruptedException ignored) {
                        if (shutdown) {
                            return null;
                        }
                    }
                    continue;
                }
                SlotTask<?> candidate = pendingSlot;
                pendingSlot = null;
                if (candidate.token.isCancelled() || candidate.requestSeq < latestAcceptedSeq) {
                    staleDroppedCount++;
                    droppedCandidate = candidate;
                } else {
                    activeSlot = candidate;
                    return candidate;
                }
            }
            if (droppedCandidate != null) {
                droppedCandidate.runCleanupOnce();
            }
        }
    }

    private <T> void executeClaimedTask(SlotTask<T> task) {
        try {
            long startNanos = System.nanoTime();
            long queueNanos = Math.max(0L, startNanos - task.submittedAtNanos);
            T result = null;
            Throwable failure = null;
            boolean cancelled = false;
            try {
                task.token.throwIfCancelled();
                result = task.work.apply(task.token);
                if (task.token.isCancelled()) {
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
                // BEP03: 在发布 latestDelivery 给主线程之前先触发终端清理，确保交付回调执行时 inflightWorkerTasks 已归零
                task.runCleanupOnce();
            }
            long finishedNanos = System.nanoTime();
            long computeNanos = finishedNanos - startNanos;

            // APB07: 在同一 stateLock 临界区内原子完成 activeSlot 清空 -> latestDelivery 写入，消除错误空闲空窗
            synchronized (stateLock) {
                if (activeSlot == task) {
                    activeSlot = null;
                }
                if (cancelled || task.token.isCancelled()) {
                    long cancelAt = task.token.cancelledAtNanos();
                    if (cancelAt > 0L) {
                        lastWorkerStopLatencyNanos = Math.max(0L, finishedNanos - cancelAt);
                    }
                    staleDroppedCount++;
                    return;
                }
                if (shutdown || task.requestSeq < latestAcceptedSeq) {
                    staleDroppedCount++;
                    return;
                }
                if (task.mainThreadCallback != null) {
                    CompletedTask<T> completed = new CompletedTask<>(
                        task.requestSeq, task.token, result, failure, false, queueNanos, computeNanos);
                    DeliverySlot nextDelivery = new DeliverySlot(task.requestSeq, task.token, () -> {
                        synchronized (stateLock) {
                            if (shutdown || completed.requestSeq() < latestAcceptedSeq || completed.token().isCancelled()) {
                                staleDroppedCount++;
                                return;
                            }
                        }
                        task.mainThreadCallback.accept(completed);
                    });
                    if (latestDelivery != null) {
                        staleDroppedCount++;
                    }
                    latestDelivery = nextDelivery;
                }
            }
        } finally {
            task.runCleanupOnce();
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
