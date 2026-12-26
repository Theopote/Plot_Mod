package com.plot.core.command.commands;

import com.plot.api.world.IBlockPlacementService;
import com.plot.api.world.IBlockProjectionService;
import com.plot.core.command.BlockRecord;
import com.plot.core.command.Command;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.utils.PlotI18n;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * 道路落地命令（支持撤销/重做）。
 *
 * <p>区分请求集与实际写入集：
 * <ul>
 *   <li>{@code requestedRecords} — 预览阶段计划写入的全部记录</li>
 *   <li>{@code appliedRecords} — 当前仍待撤销的成功写入（undo 用；部分撤销后仅保留失败项）</li>
 *   <li>{@code originalAppliedRecords} — 首次执行成功写入的固定范围（redo 用）</li>
 * </ul>
 * Undo 写回执行时捕获的完整 /setblock 参数（含 BlockState），而非预览阶段的 previousBlockId。
 */
public class GenerateRoadCommand implements Command {
    private static final Logger LOGGER = LoggerFactory.getLogger(GenerateRoadCommand.class);

    enum BuildCommandState {
        NOT_EXECUTED,
        APPLIED,
        PARTIALLY_UNDONE,
        UNDONE
    }

    public record ExecutionResult(
            int success,
            int failed,
            int total,
            boolean cancelled,
            List<Integer> successfulWriteIndices) {
        public ExecutionResult(int success, int failed, int total) {
            this(success, failed, total, false, List.of());
        }

        public ExecutionResult(int success, int failed, int total, boolean cancelled) {
            this(success, failed, total, cancelled, List.of());
        }

        public boolean isFullSuccess() {
            return !cancelled && total > 0 && failed == 0 && success == total;
        }

        public boolean isTotalFailure() {
            return !cancelled && total > 0 && success == 0;
        }
    }

    private final List<BlockRecord> requestedRecords;
    private List<BlockRecord> appliedRecords = List.of();
    private List<BlockRecord> originalAppliedRecords = List.of();
    private BuildCommandState buildState = BuildCommandState.NOT_EXECUTED;
    private final Date timestamp;
    private final BlockWriter blockWriter;
    private final Function<BlockPos, String> blockReader;
    private final boolean schedulePlacement;

    @Override public boolean supportsHistoryJump() { return !schedulePlacement; }
    private final IBlockPlacementService placementScheduler;
    private ExecutionResult lastExecutionResult;

    @FunctionalInterface
    interface BlockWriter {
        boolean setBlockAt(BlockPos pos, String blockId);
    }

    public GenerateRoadCommand(List<BlockRecord> records) {
        this(records, BlockProjectionHandler.getInstance(), BlockPlacementScheduler.getInstance());
    }

    /** 插件经 PluginContext 注入世界服务时使用。 */
    public GenerateRoadCommand(
            List<BlockRecord> records,
            IBlockProjectionService projectionHandler,
            IBlockPlacementService placementScheduler) {
        this(
            records,
            projectionHandler::setBlockAt,
            projectionHandler::getSetBlockArgumentAt,
            true,
            placementScheduler);
    }

    GenerateRoadCommand(List<BlockRecord> records, BlockWriter blockWriter) {
        this(records, blockWriter, null, false, BlockPlacementScheduler.getInstance());
    }

    GenerateRoadCommand(List<BlockRecord> records, BlockWriter blockWriter, boolean schedulePlacement) {
        this(records, blockWriter, null, schedulePlacement, BlockPlacementScheduler.getInstance());
    }

    /** 测试：可注入 blockReader 与同步/异步模式。 */
    GenerateRoadCommand(
            List<BlockRecord> records,
            BlockWriter blockWriter,
            Function<BlockPos, String> blockReader,
            boolean schedulePlacement,
            IBlockPlacementService placementScheduler) {
        this.requestedRecords = records != null ? List.copyOf(records) : List.of();
        this.timestamp = new Date();
        this.blockWriter = blockWriter;
        this.blockReader = blockReader;
        this.schedulePlacement = schedulePlacement;
        this.placementScheduler = placementScheduler != null
            ? placementScheduler
            : BlockPlacementScheduler.getInstance();
    }

    public void executeScheduled(Runnable onComplete) {
        enqueueWrites(requestedRecords, true, result -> {
            if (onComplete != null) {
                onComplete.run();
            }
        });
    }

    public void undoScheduled(Runnable onComplete) {
        enqueueWritesReverse(recordsForUndo(), result -> {
            if (onComplete != null) {
                onComplete.run();
            }
        });
    }

    @Override
    public void execute() {
        if (schedulePlacement) {
            enqueueWrites(requestedRecords, true, result -> { });
            return;
        }
        lastExecutionResult = applySync(orderForWorldConstruction(requestedRecords), true);
        LOGGER.info("道路落地完成: {}/{}（applied {}）",
            lastExecutionResult.success(),
            lastExecutionResult.total(),
            appliedRecords.size());
    }

    @Override
    public void undo() {
        List<BlockRecord> toUndo = recordsForUndo();
        if (toUndo.isEmpty()) {
            LOGGER.debug("道路撤销跳过：state={} applied={}", buildState, appliedRecords.size());
            return;
        }
        if (schedulePlacement) {
            enqueueWritesReverse(toUndo, result -> { });
            return;
        }
        lastExecutionResult = applySyncUndo(toUndo);
        LOGGER.info("道路撤销完成: {}/{}（remaining {} state={}）",
            lastExecutionResult.success(),
            lastExecutionResult.total(),
            appliedRecords.size(),
            buildState);
    }

    @Override
    public void redo() {
        List<BlockRecord> toApply = recordsForRedo();
        if (toApply.isEmpty()) {
            LOGGER.debug("道路重做跳过：state={}", buildState);
            return;
        }
        if (schedulePlacement) {
            enqueueWrites(toApply, true, result -> { });
            return;
        }
        lastExecutionResult = applySync(orderForWorldConstruction(toApply), true);
        LOGGER.info("道路重做完成: {}/{}", lastExecutionResult.success(), lastExecutionResult.total());
    }

    @Override
    public String getDescription() {
        int count = hasAppliedRecords() ? appliedRecords.size() : requestedRecords.size();
        return PlotI18n.tr("plugin.road.history.generate", count);
    }

    @Override
    public String getDetailedDescription() {
        int count = hasAppliedRecords() ? appliedRecords.size() : requestedRecords.size();
        return PlotI18n.tr("plugin.road.history.generate.detail", count);
    }

    @Override
    public Date getTimestamp() {
        return timestamp;
    }

    /** 请求写入的记录数（预览全集）。 */
    public int getRecordCount() {
        return requestedRecords.size();
    }

    /** 当前仍待撤销的成功写入数。 */
    public int getAppliedRecordCount() {
        return appliedRecords.size();
    }

    public boolean hasAppliedRecords() {
        return buildState == BuildCommandState.APPLIED
            || buildState == BuildCommandState.PARTIALLY_UNDONE
            || !originalAppliedRecords.isEmpty();
    }

    public List<BlockRecord> getAppliedRecords() {
        return appliedRecords;
    }

    public List<BlockRecord> getOriginalAppliedRecords() {
        return originalAppliedRecords;
    }

    public List<BlockRecord> getRequestedRecords() {
        return requestedRecords;
    }

    public ExecutionResult getLastExecutionResult() {
        return lastExecutionResult;
    }

    BuildCommandState buildStateForTest() {
        return buildState;
    }

    private List<BlockRecord> recordsForUndo() {
        return switch (buildState) {
            case APPLIED, PARTIALLY_UNDONE -> appliedRecords;
            case NOT_EXECUTED, UNDONE -> List.of();
        };
    }

    private List<BlockRecord> recordsForRedo() {
        if (buildState != BuildCommandState.UNDONE) {
            return List.of();
        }
        return !originalAppliedRecords.isEmpty() ? originalAppliedRecords : requestedRecords;
    }

    private void enqueueWrites(
            List<BlockRecord> source,
            boolean applyNewBlocks,
            java.util.function.Consumer<ExecutionResult> onComplete) {
        // Structural / pavement writes before excavation air so gravity blocks keep support
        // until replacement stone (or other solids) are already in the world.
        List<BlockRecord> plans = applyNewBlocks
            ? orderForWorldConstruction(source)
            : List.copyOf(source);
        List<IBlockPlacementService.BlockWrite> writes = new ArrayList<>(plans.size());
        for (BlockRecord record : plans) {
            String blockId = applyNewBlocks ? record.newBlockId : record.previousBlockId;
            writes.add(new IBlockPlacementService.BlockWrite(record.pos, blockId));
        }

        Function<BlockPos, String> baselineReader = applyNewBlocks ? blockReader : null;

        if (schedulePlacement) {
            placementScheduler.enqueue(writes, baselineReader, result -> {
                lastExecutionResult = toExecutionResult(result);
                if (applyNewBlocks) {
                    captureAppliedFromExecution(
                        recordsWithWriteTimeBaselines(plans, result.capturedBaselinesAtWriteTime()),
                        lastExecutionResult.successfulWriteIndices());
                }
                LOGGER.info("道路{}完成: {}/{} 成功, {} 失败（applied {} state={}）",
                    applyNewBlocks ? "落地" : "撤销",
                    lastExecutionResult.success(),
                    lastExecutionResult.total(),
                    lastExecutionResult.failed(),
                    appliedRecords.size(),
                    buildState);
                if (onComplete != null) {
                    onComplete.accept(lastExecutionResult);
                }
            });
            return;
        }

        lastExecutionResult = applySync(plans, applyNewBlocks);
        if (onComplete != null) {
            onComplete.accept(lastExecutionResult);
        }
    }

    /**
     * World apply order: non-air (lining, pavement, roof stabilize) before air (excavation).
     * Final placement records alone cannot express multi-phase construction; this restores
     * a support-before-cut sequence for gravity-safe tunnel builds.
     */
    public static List<BlockRecord> orderForWorldConstruction(List<BlockRecord> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        List<BlockRecord> ordered = new ArrayList<>(source);
        ordered.sort((a, b) -> {
            int phase = Boolean.compare(isExcavationAir(a), isExcavationAir(b));
            if (phase != 0) return phase;
            // Excavation spans ticks: remove upper falling blocks before their supports.
            return isExcavationAir(a)
                ? Integer.compare(b.pos.getY(), a.pos.getY())
                : 0;
        });
        return List.copyOf(ordered);
    }

    private static boolean isExcavationAir(BlockRecord record) {
        return record != null && "minecraft:air".equals(record.newBlockId);
    }

    private void enqueueWritesReverse(
            List<BlockRecord> source,
            java.util.function.Consumer<ExecutionResult> onComplete) {
        List<BlockRecord> plans = List.copyOf(source);
        List<IBlockPlacementService.BlockWrite> writes = new ArrayList<>(plans.size());
        for (int i = plans.size() - 1; i >= 0; i--) {
            BlockRecord record = plans.get(i);
            writes.add(new IBlockPlacementService.BlockWrite(record.pos, record.previousBlockId));
        }

        if (schedulePlacement) {
            placementScheduler.enqueue(writes, null, result -> {
                lastExecutionResult = toExecutionResult(result);
                finalizeUndoAppliedRecords(
                    plans,
                    mapReverseWriteIndicesToSourceIndices(
                        plans.size(),
                        lastExecutionResult.successfulWriteIndices()));
                LOGGER.info("道路撤销完成: {}/{} 成功, {} 失败（remaining {} state={}）",
                    lastExecutionResult.success(),
                    lastExecutionResult.total(),
                    lastExecutionResult.failed(),
                    appliedRecords.size(),
                    buildState);
                if (onComplete != null) {
                    onComplete.accept(lastExecutionResult);
                }
            });
            return;
        }

        lastExecutionResult = applySyncUndo(plans);
        if (onComplete != null) {
            onComplete.accept(lastExecutionResult);
        }
    }

    static List<Integer> mapReverseWriteIndicesToSourceIndices(int sourceSize, List<Integer> writeIndices) {
        if (writeIndices == null || writeIndices.isEmpty() || sourceSize <= 0) {
            return List.of();
        }
        List<Integer> sourceIndices = new ArrayList<>(writeIndices.size());
        for (int writeIndex : writeIndices) {
            if (writeIndex < 0 || writeIndex >= sourceSize) {
                continue;
            }
            sourceIndices.add(sourceSize - 1 - writeIndex);
        }
        return List.copyOf(sourceIndices);
    }

    private List<BlockRecord> recordsWithWriteTimeBaselines(
            List<BlockRecord> plans,
            List<String> capturedBaselines) {
        if (capturedBaselines == null || capturedBaselines.isEmpty()) {
            return plans;
        }
        List<BlockRecord> resolved = new ArrayList<>(plans.size());
        for (int i = 0; i < plans.size(); i++) {
            BlockRecord plan = plans.get(i);
            String previous = i < capturedBaselines.size() ? capturedBaselines.get(i) : null;
            resolved.add(new BlockRecord(plan.pos, resolveBaseline(previous, plan.previousBlockId), plan.newBlockId));
        }
        return resolved;
    }

    private BlockRecord recordWithExecuteBaseline(BlockRecord plan) {
        if (blockReader == null) {
            return plan;
        }
        return new BlockRecord(plan.pos, resolveBaseline(blockReader.apply(plan.pos), plan.previousBlockId), plan.newBlockId);
    }

    private static String resolveBaseline(String captured, String fallback) {
        if (captured != null && !captured.isBlank()) {
            return captured;
        }
        return fallback;
    }

    private void captureAppliedFromExecution(
            List<BlockRecord> executedSource,
            List<Integer> successfulWriteIndices) {
        if (successfulWriteIndices == null || successfulWriteIndices.isEmpty() || executedSource.isEmpty()) {
            appliedRecords = List.of();
            if (originalAppliedRecords.isEmpty()) {
                buildState = BuildCommandState.NOT_EXECUTED;
            }
            return;
        }
        List<BlockRecord> applied = new ArrayList<>(successfulWriteIndices.size());
        for (int index : successfulWriteIndices) {
            if (index >= 0 && index < executedSource.size()) {
                applied.add(executedSource.get(index));
            }
        }
        appliedRecords = List.copyOf(applied);
        if (originalAppliedRecords.isEmpty() && !appliedRecords.isEmpty()) {
            originalAppliedRecords = List.copyOf(appliedRecords);
        }
        if (!appliedRecords.isEmpty()) {
            buildState = BuildCommandState.APPLIED;
        }
    }

    private void finalizeUndoAppliedRecords(List<BlockRecord> source, List<Integer> successfulSourceIndices) {
        if (source == null || source.isEmpty()) {
            appliedRecords = List.of();
            buildState = BuildCommandState.UNDONE;
            return;
        }
        if (successfulSourceIndices == null || successfulSourceIndices.isEmpty()) {
            return;
        }
        if (successfulSourceIndices.size() == source.size()) {
            appliedRecords = List.of();
            buildState = BuildCommandState.UNDONE;
            return;
        }
        Set<Integer> restored = new HashSet<>(successfulSourceIndices);
        List<BlockRecord> remaining = new ArrayList<>();
        for (int i = 0; i < source.size(); i++) {
            if (!restored.contains(i)) {
                remaining.add(source.get(i));
            }
        }
        appliedRecords = List.copyOf(remaining);
        buildState = BuildCommandState.PARTIALLY_UNDONE;
    }

    private ExecutionResult applySync(List<BlockRecord> source, boolean applyNewBlocks) {
        int success = 0;
        List<Integer> successfulWriteIndices = new ArrayList<>();
        List<BlockRecord> executedRecords = new ArrayList<>(source.size());
        for (int i = 0; i < source.size(); i++) {
            BlockRecord plan = source.get(i);
            BlockRecord executeRecord = applyNewBlocks ? recordWithExecuteBaseline(plan) : plan;
            executedRecords.add(executeRecord);
            String blockId = applyNewBlocks ? executeRecord.newBlockId : executeRecord.previousBlockId;
            if (blockWriter.setBlockAt(executeRecord.pos, blockId)) {
                success++;
                successfulWriteIndices.add(i);
            }
        }
        if (applyNewBlocks) {
            captureAppliedFromExecution(executedRecords, successfulWriteIndices);
        }
        return new ExecutionResult(success, source.size() - success, source.size(), false, successfulWriteIndices);
    }

    private ExecutionResult applySyncUndo(List<BlockRecord> source) {
        int success = 0;
        List<Integer> successfulWriteIndices = new ArrayList<>();
        for (int i = source.size() - 1; i >= 0; i--) {
            BlockRecord record = source.get(i);
            if (blockWriter.setBlockAt(record.pos, record.previousBlockId)) {
                success++;
                successfulWriteIndices.add(i);
            }
        }
        finalizeUndoAppliedRecords(source, successfulWriteIndices);
        return new ExecutionResult(success, source.size() - success, source.size(), false, successfulWriteIndices);
    }

    private static ExecutionResult toExecutionResult(IBlockPlacementService.ExecutionResult result) {
        return new ExecutionResult(
            result.success(),
            result.failed(),
            result.total(),
            result.cancelled(),
            result.successfulWriteIndices());
    }
}
