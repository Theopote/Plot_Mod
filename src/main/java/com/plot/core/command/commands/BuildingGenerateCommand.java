package com.plot.core.command.commands;

import com.plot.api.world.IBlockPlacementService;
import com.plot.api.world.IBlockProjectionService;
import com.plot.core.command.BlockRecord;
import com.plot.core.command.Command;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.utils.PlotI18n;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * 建筑落地命令（支持撤销/重做）
 */
public class BuildingGenerateCommand implements Command {
    private static final Logger LOGGER = LoggerFactory.getLogger(BuildingGenerateCommand.class);

    public record ExecutionResult(int success, int failed, int total, boolean cancelled) {
        public ExecutionResult(int success, int failed, int total) {
            this(success, failed, total, false);
        }

        public boolean isFullSuccess() {
            return !cancelled && total > 0 && failed == 0 && success == total;
        }

        public boolean isTotalFailure() {
            return !cancelled && total > 0 && success == 0;
        }
    }

    @FunctionalInterface
    interface BlockWriter {
        boolean setBlockAt(net.minecraft.util.math.BlockPos pos, String blockId);
    }

    private final List<BlockRecord> records;
    private final Date timestamp;
    private final BlockWriter blockWriter;
    private final boolean schedulePlacement;

    @Override public boolean supportsHistoryJump() { return !schedulePlacement; }
    private final IBlockPlacementService placementScheduler;
    private ExecutionResult lastExecutionResult;

    public BuildingGenerateCommand(List<BlockRecord> records) {
        this(records, BlockProjectionHandler.getInstance(), BlockPlacementScheduler.getInstance());
    }

    /** 插件经 PluginContext 注入世界服务时使用。 */
    public BuildingGenerateCommand(
            List<BlockRecord> records,
            IBlockProjectionService projectionHandler,
            IBlockPlacementService placementScheduler) {
        this(records, projectionHandler::setBlockAt, true, placementScheduler);
    }

    BuildingGenerateCommand(List<BlockRecord> records, BlockWriter blockWriter) {
        this(records, blockWriter, false, BlockPlacementScheduler.getInstance());
    }

    BuildingGenerateCommand(List<BlockRecord> records, BlockWriter blockWriter, boolean schedulePlacement) {
        this(records, blockWriter, schedulePlacement, BlockPlacementScheduler.getInstance());
    }

    private BuildingGenerateCommand(
            List<BlockRecord> records,
            BlockWriter blockWriter,
            boolean schedulePlacement,
            IBlockPlacementService placementScheduler) {
        this.records = records != null ? new ArrayList<>(records) : new ArrayList<>();
        this.timestamp = new Date();
        this.blockWriter = blockWriter;
        this.schedulePlacement = schedulePlacement;
        this.placementScheduler = placementScheduler != null
            ? placementScheduler
            : BlockPlacementScheduler.getInstance();
    }

    public void executeScheduled(Runnable onComplete) {
        enqueueWrites(records, true, result -> {
            if (onComplete != null) {
                onComplete.run();
            }
        });
    }

    public void undoScheduled(Runnable onComplete) {
        enqueueWritesReverse(records, result -> {
            if (onComplete != null) {
                onComplete.run();
            }
        });
    }

    @Override
    public void execute() {
        if (schedulePlacement) {
            enqueueWrites(records, true, result -> { });
            return;
        }
        lastExecutionResult = applySync(records, true);
        LOGGER.info("建筑落地完成: {}/{}", lastExecutionResult.success(), lastExecutionResult.total());
    }

    @Override
    public void undo() {
        if (schedulePlacement) {
            enqueueWritesReverse(records, result -> { });
            return;
        }
        lastExecutionResult = applySyncUndo(records);
        LOGGER.info("建筑撤销完成: {}/{}", lastExecutionResult.success(), lastExecutionResult.total());
    }

    @Override
    public void redo() {
        execute();
    }

    @Override
    public String getDescription() {
        return PlotI18n.tr("plugin.building.history.generate", records.size());
    }

    @Override
    public String getDetailedDescription() {
        return PlotI18n.tr("plugin.building.history.generate.detail", records.size());
    }

    @Override
    public Date getTimestamp() {
        return timestamp;
    }

    public int getRecordCount() {
        return records.size();
    }

    public ExecutionResult getLastExecutionResult() {
        return lastExecutionResult;
    }

    private void enqueueWrites(
            List<BlockRecord> source,
            boolean applyNewBlocks,
            java.util.function.Consumer<ExecutionResult> onComplete) {
        List<com.plot.api.world.IBlockPlacementService.BlockWrite> writes = new ArrayList<>(source.size());
        for (BlockRecord record : source) {
            String blockId = applyNewBlocks ? record.newBlockId : record.previousBlockId;
            writes.add(new com.plot.api.world.IBlockPlacementService.BlockWrite(record.pos, blockId));
        }

        if (schedulePlacement) {
            placementScheduler.enqueue(writes, result -> {
                lastExecutionResult = toExecutionResult(result);
                LOGGER.info("建筑{}完成: {}/{} 成功, {} 失败",
                    applyNewBlocks ? "落地" : "撤销",
                    lastExecutionResult.success(),
                    lastExecutionResult.total(),
                    lastExecutionResult.failed());
                if (onComplete != null) {
                    onComplete.accept(lastExecutionResult);
                }
            });
            return;
        }

        lastExecutionResult = applySync(records, applyNewBlocks);
        if (onComplete != null) {
            onComplete.accept(lastExecutionResult);
        }
    }

    private void enqueueWritesReverse(
            List<BlockRecord> source,
            java.util.function.Consumer<ExecutionResult> onComplete) {
        List<com.plot.api.world.IBlockPlacementService.BlockWrite> writes = new ArrayList<>(source.size());
        for (int i = source.size() - 1; i >= 0; i--) {
            BlockRecord record = source.get(i);
            writes.add(new com.plot.api.world.IBlockPlacementService.BlockWrite(record.pos, record.previousBlockId));
        }

        if (schedulePlacement) {
            placementScheduler.enqueue(writes, result -> {
                lastExecutionResult = toExecutionResult(result);
                LOGGER.info("建筑撤销完成: {}/{} 成功, {} 失败",
                    lastExecutionResult.success(),
                    lastExecutionResult.total(),
                    lastExecutionResult.failed());
                if (onComplete != null) {
                    onComplete.accept(lastExecutionResult);
                }
            });
            return;
        }

        lastExecutionResult = applySyncUndo(source);
        if (onComplete != null) {
            onComplete.accept(lastExecutionResult);
        }
    }

    private ExecutionResult applySync(List<BlockRecord> source, boolean applyNewBlocks) {
        int success = 0;
        for (BlockRecord record : source) {
            String blockId = applyNewBlocks ? record.newBlockId : record.previousBlockId;
            if (blockWriter.setBlockAt(record.pos, blockId)) {
                success++;
            }
        }
        return new ExecutionResult(success, source.size() - success, source.size());
    }

    private ExecutionResult applySyncUndo(List<BlockRecord> source) {
        int success = 0;
        for (int i = source.size() - 1; i >= 0; i--) {
            BlockRecord record = source.get(i);
            if (blockWriter.setBlockAt(record.pos, record.previousBlockId)) {
                success++;
            }
        }
        return new ExecutionResult(success, source.size() - success, source.size());
    }

    private static ExecutionResult toExecutionResult(com.plot.api.world.IBlockPlacementService.ExecutionResult result) {
        return new ExecutionResult(
            result.success(),
            result.failed(),
            result.total(),
            result.cancelled()
        );
    }
}
