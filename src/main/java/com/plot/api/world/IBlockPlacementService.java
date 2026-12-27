package com.plot.api.world;

import net.minecraft.util.math.BlockPos;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 分帧世界落地调度（无 MinecraftClient 类型暴露）。
 */
public interface IBlockPlacementService {
    record BlockWrite(BlockPos pos, String blockId) {
    }

    record ExecutionResult(
            int success,
            int failed,
            int total,
            boolean cancelled,
            List<Integer> successfulWriteIndices,
            List<String> capturedBaselinesAtWriteTime,
            int unchanged,
            List<Integer> unconfirmedIndices) {
        public ExecutionResult(int success, int failed, int total, boolean cancelled, List<Integer> indices,
                               List<String> baselines) {
            this(success, failed, total, cancelled, indices, baselines, 0, List.of());
        }

        public int sent() { return success + unconfirmedIndices.size(); }
        public int unexecuted() { return total - sent() - unchanged - failed; }

        public ExecutionResult(int success, int failed, int total) {
            this(success, failed, total, false, List.of(), List.of());
        }

        public ExecutionResult(int success, int failed, int total, boolean cancelled) {
            this(success, failed, total, cancelled, List.of(), List.of());
        }

        public ExecutionResult(int success, int failed, int total, boolean cancelled, List<Integer> successfulWriteIndices) {
            this(success, failed, total, cancelled, successfulWriteIndices, List.of());
        }

        public static ExecutionResult cancelled(int success, int failed, int total) {
            return new ExecutionResult(success, failed, total, true, List.of(), List.of());
        }

        public static ExecutionResult cancelled(int success, int failed, int total, List<Integer> successfulWriteIndices) {
            return new ExecutionResult(
                success,
                failed,
                total,
                true,
                successfulWriteIndices != null ? List.copyOf(successfulWriteIndices) : List.of(),
                List.of());
        }

        public boolean hasTrackedSuccessfulWrites() {
            return !successfulWriteIndices.isEmpty();
        }

        public boolean isFullSuccess() {
            return !cancelled && total > 0 && failed == 0 && success + unchanged == total;
        }

        public boolean isTotalFailure() {
            return !cancelled && total > 0 && failed == total;
        }
    }

    record ProgressSnapshot(int processed, int total, int success, int failed, int unchanged, int awaiting) {
        public ProgressSnapshot(int processed, int total, int success, int failed) {
            this(processed, total, success, failed, 0, 0);
        }
        public int sent() { return success + awaiting; }
    }

    /** Optional client-tick readback. Null baseline vetoes a write. Cancellation is job-local. */
    interface WriteGuard {
        boolean cancelled();
        /** Select a nonempty prefix. Remaining writes wait for the next tick and readback. */
        default int batchSize(List<BlockWrite> upcoming) { return upcoming.size(); }
        /** Called after prior readback and before any send in this tick. False stops the job. */
        default boolean beforeBatch(List<BlockWrite> upcoming) { return true; }
        String baseline(BlockWrite write);
        boolean observed(BlockWrite write);
    }

    default boolean supportsCheckedWrites() { return false; }

    default void enqueueChecked(List<BlockWrite> writes, WriteGuard guard, Consumer<ExecutionResult> done) {
        throw new UnsupportedOperationException("Checked placement unavailable");
    }

    boolean isBusy();

    ProgressSnapshot getProgressSnapshot();

    /**
     * @return 是否取消了至少一个任务
     */
    boolean cancelAll();

    void enqueue(List<BlockWrite> writes, Consumer<ExecutionResult> onComplete);

    /**
     * @param baselineReaderBeforeWrite 非 null 时在每次实际写入前读取该位置的完整 /setblock 参数
     */
    default void enqueue(
            List<BlockWrite> writes,
            Function<BlockPos, String> baselineReaderBeforeWrite,
            Consumer<ExecutionResult> onComplete) {
        enqueue(writes, onComplete);
    }
}
