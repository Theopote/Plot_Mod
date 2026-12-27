package com.plot.infrastructure.event.block;

import com.plot.api.world.IBlockPlacementService;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 分帧发送 setblock 指令，避免单帧内堆积大量网络包。
 */
public final class BlockPlacementScheduler implements IBlockPlacementService {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/BlockPlacementScheduler");
    private static final int BLOCKS_PER_TICK = 40;

    private static BlockPlacementScheduler instance;

    @FunctionalInterface
    public interface BlockWriter {
        boolean setBlockAt(BlockPos pos, String blockId);
    }

    private final Deque<PlacementJob> jobQueue = new ArrayDeque<>();
    private PlacementJob activeJob;
    private boolean ticking;
    private boolean tickRegistered;
    private BlockWriter blockWriter = (pos, blockId) -> BlockProjectionHandler.getInstance().setBlockAt(pos, blockId);

    public static BlockPlacementScheduler getInstance() {
        if (instance == null) {
            instance = new BlockPlacementScheduler();
        }
        return instance;
    }

    @Override
    public boolean isBusy() {
        return activeJob != null || !jobQueue.isEmpty();
    }

    @Override
    public ProgressSnapshot getProgressSnapshot() {
        if (activeJob != null) {
            return new ProgressSnapshot(
                activeJob.index,
                activeJob.writes.size(),
                activeJob.success,
                activeJob.failed, activeJob.unchanged, activeJob.awaiting.size()
            );
        }
        PlacementJob queued = jobQueue.peekFirst();
        if (queued != null) {
            return new ProgressSnapshot(0, queued.writes.size(), 0, 0);
        }
        return null;
    }

    @Override
    public void enqueue(List<BlockWrite> writes, Consumer<ExecutionResult> onComplete) {
        enqueue(writes, null, onComplete);
    }

    @Override
    public void enqueue(
            List<BlockWrite> writes,
            Function<BlockPos, String> baselineReaderBeforeWrite,
            Consumer<ExecutionResult> onComplete) {
        if (writes == null || writes.isEmpty()) {
            if (onComplete != null) {
                onComplete.accept(new ExecutionResult(0, 0, 0));
            }
            return;
        }

        jobQueue.addLast(new PlacementJob(
            new ArrayList<>(writes),
            baselineReaderBeforeWrite,
            null, onComplete));
        ensureTickRegistered();
    }

    /**
     * 取消当前任务及队列中所有待处理任务。
     *
     * @return 是否取消了至少一个任务
     */
    @Override
    public boolean cancelAll() {
        if (!isBusy()) {
            return false;
        }

        // Only cancel jobs present at entry. Completion callbacks may enqueue new work.
        var queued = new ArrayList<>(jobQueue);
        jobQueue.clear();
        int cancelledJobs = 0;
        if (activeJob != null) {
            if (ticking || !activeJob.awaiting.isEmpty()) {
                activeJob.stopped = true; // Keep ticking for readback, never send another batch.
            } else {
                var cancelled = activeJob;
                activeJob = null;
                completeJob(cancelled, true);
            }
            cancelledJobs++;
        }

        for (var pending : queued) {
            completeJob(pending, true);
            cancelledJobs++;
        }

        LOGGER.info("已取消 {} 个方块放置任务", cancelledJobs);
        return cancelledJobs > 0;
    }

    @Override
    public boolean supportsCheckedWrites() { return true; }

    @Override
    public void enqueueChecked(List<BlockWrite> writes, WriteGuard guard, Consumer<ExecutionResult> done) {
        if (isBusy() || writes.isEmpty()) throw new IllegalStateException("busy");
        PlacementJob job = new PlacementJob(List.copyOf(writes), null, java.util.Objects.requireNonNull(guard), done);
        jobQueue.addLast(job);
        ensureTickRegistered();
    }

    private void ensureTickRegistered() {
        if (tickRegistered) {
            return;
        }
        tickRegistered = true;
        ClientTickEvents.END_CLIENT_TICK.register(client -> tick());
    }

    private void tick() {
        if (ticking) return;
        ticking = true;
        try {
            dispatchTick();
        } finally {
            ticking = false;
        }
    }

    private void dispatchTick() {
        if (activeJob == null) {
            activeJob = jobQueue.pollFirst();
            if (activeJob == null) {
                return;
            }
        }

        if (activeJob.guard != null && !readyForNextBatch(activeJob)) return;
        int budget = activeJob.guard == null ? BLOCKS_PER_TICK : activeJob.batchSize;
        while (budget > 0 && !activeJob.stopped && activeJob.hasNext()) {
            int writeIndex = activeJob.index;
            BlockWrite write = activeJob.next();
            if (activeJob.guard != null) {
                submitChecked(activeJob, writeIndex, write);
                if (activeJob.stopped) break;
                budget--;
                continue;
            }
            activeJob.captureBaselineBeforeWrite(writeIndex, write.pos());
            if (activeJob.stopped) break;
            if (blockWriter.setBlockAt(write.pos(), write.blockId())) {
                activeJob.success++;
                activeJob.successfulWriteIndices.add(writeIndex);
            } else {
                activeJob.failed++;
            }
            budget--;
        }

        if ((activeJob.stopped || !activeJob.hasNext()) && activeJob.awaiting.isEmpty()) {
            PlacementJob completed = activeJob;
            activeJob = null;
            completeJob(completed, completed.stopped);
        }
    }

    private void submitChecked(PlacementJob job, int index, BlockWrite write) {
        try {
            String before = job.guard.baseline(write);
            if (job.stopped) return;
            if (before != null && before.equals(write.blockId())) {
                job.unchanged++;
                return;
            }
            if (before != null) {
                job.capturedBaselines.set(index, before);
                // A writer that throws after dispatch cannot prove that no packet was sent.
                job.awaiting.add(index);
                try {
                    if (blockWriter.setBlockAt(write.pos(), write.blockId())) return;
                    job.awaiting.removeLast();
                } catch (RuntimeException uncertain) {
                    LOGGER.warn("Checked send requires readback at {}", write.pos(), uncertain);
                    job.stopped = true;
                    return;
                }
            }
        } catch (RuntimeException error) {
            LOGGER.warn("Checked placement failed at {}", write.pos(), error);
        }
        job.failed++;
    }

    // Wait for the client to observe the last batch before issuing any more commands.
    private boolean readyForNextBatch(PlacementJob job) {
        try {
            if (job.guard.cancelled()) job.stopped = true;
        } catch (RuntimeException unavailable) {
            job.stopped = true;
        }
        for (var it = job.awaiting.iterator(); it.hasNext();) {
            int i = it.next();
            boolean observed;
            try {
                observed = job.guard.observed(job.writes.get(i));
            } catch (RuntimeException unavailable) {
                job.stopped = true;
                continue;
            }
            if (observed) {
                job.successfulWriteIndices.add(i);
                job.success++;
                it.remove();
            }
        }
        if (!job.awaiting.isEmpty()) {
            if (++job.waitTicks < 100) return false;
            // A timed-out send may still arrive. Retain its index and baseline.
            job.stopped = true;
        }
        job.waitTicks = 0;
        if (!job.stopped && job.hasNext()) {
            int end = job.index + Math.min(BLOCKS_PER_TICK, job.writes.size() - job.index);
            try {
                var upcoming = job.writes.subList(job.index, end);
                job.batchSize = job.guard.batchSize(upcoming);
                if (job.batchSize <= 0 || job.batchSize > upcoming.size() || job.stopped
                        || !job.guard.beforeBatch(upcoming.subList(0, job.batchSize)) || job.guard.cancelled())
                    job.stopped = true;
            } catch (RuntimeException unavailable) {
                job.stopped = true;
            }
        }
        if (!job.stopped) return true;
        activeJob = null;
        completeJob(job, true);
        return false;
    }

    private void completeJob(PlacementJob job, boolean cancelled) {
        List<String> capturedBaselines = sanitizeCapturedBaselines(job.capturedBaselines);
        ExecutionResult result = new ExecutionResult(job.success, job.failed, job.writes.size(), cancelled,
            List.copyOf(job.successfulWriteIndices), capturedBaselines, job.unchanged, List.copyOf(job.awaiting));
        if (job.guard != null) {
            LOGGER.info("Checked placement total={} sent={} observed={} unchanged={} failed={} unconfirmed={} remaining={} cancelled={}",
                result.total(), result.sent(), result.success(), result.unchanged(), result.failed(),
                result.unconfirmedIndices().size(), result.unexecuted(), cancelled);
        } else if (!cancelled) {
            LOGGER.info("方块放置批次完成: {}/{} 成功, {} 失败",
                result.success(), result.total(), result.failed());
        } else {
            LOGGER.info("方块放置批次已取消: 已发送 {}/{}，失败 {}",
                result.success(), result.total(), result.failed());
        }
        if (job.onComplete != null) {
            job.onComplete.accept(result);
        }
    }

    public void setBlockWriterForTest(BlockWriter writer) {
        this.blockWriter = writer != null
            ? writer
            : (pos, blockId) -> BlockProjectionHandler.getInstance().setBlockAt(pos, blockId);
    }

    public void resetForTest() {
        activeJob = null;
        jobQueue.clear();
        blockWriter = (pos, blockId) -> BlockProjectionHandler.getInstance().setBlockAt(pos, blockId);
    }

    public void tickForTest() {
        tick();
    }

    private static List<String> sanitizeCapturedBaselines(List<String> capturedBaselines) {
        if (capturedBaselines == null || capturedBaselines.isEmpty()) {
            return List.of();
        }
        List<String> sanitized = new ArrayList<>(capturedBaselines.size());
        for (String captured : capturedBaselines) {
            sanitized.add(captured != null ? captured : "");
        }
        return List.copyOf(sanitized);
    }

    private static final class PlacementJob {
        private final List<BlockWrite> writes;
        private final Function<BlockPos, String> baselineReaderBeforeWrite;
        private final Consumer<ExecutionResult> onComplete;
        private final WriteGuard guard;
        private final List<Integer> awaiting = new ArrayList<>();
        private boolean stopped;
        private int batchSize;
        private int unchanged;
        private int waitTicks;
        private int index;
        private int success;
        private int failed;
        private final List<Integer> successfulWriteIndices = new ArrayList<>();
        private final List<String> capturedBaselines;

        private PlacementJob(
                List<BlockWrite> writes,
                Function<BlockPos, String> baselineReaderBeforeWrite,
                WriteGuard guard, Consumer<ExecutionResult> onComplete) {
            this.guard = guard;
            this.writes = writes;
            this.baselineReaderBeforeWrite = baselineReaderBeforeWrite;
            this.onComplete = onComplete;
            this.capturedBaselines = guard != null || baselineReaderBeforeWrite != null
                ? new ArrayList<>(java.util.Collections.nCopies(writes.size(), null))
                : List.of();
        }

        private void captureBaselineBeforeWrite(int writeIndex, BlockPos pos) {
            if (baselineReaderBeforeWrite == null || writeIndex < 0 || writeIndex >= capturedBaselines.size()) {
                return;
            }
            String captured = baselineReaderBeforeWrite.apply(pos);
            capturedBaselines.set(writeIndex, captured != null ? captured : "");
        }

        private boolean hasNext() {
            return index < writes.size();
        }

        private BlockWrite next() {
            return writes.get(index++);
        }
    }
}
