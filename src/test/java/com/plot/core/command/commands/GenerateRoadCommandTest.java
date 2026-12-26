package com.plot.core.command.commands;

import com.plot.core.command.BlockRecord;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GenerateRoadCommandTest {

    private BlockPlacementScheduler scheduler;

    @BeforeEach
    void setUpScheduler() {
        scheduler = BlockPlacementScheduler.getInstance();
        scheduler.resetForTest();
    }

    @Test
    void executeThenUndoRestoresOriginalBlockIds() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos road = new BlockPos(10, 64, 20);
        BlockPos sidewalk = new BlockPos(11, 64, 20);
        writer.seed(road, "minecraft:grass_block");
        writer.seed(sidewalk, "minecraft:dirt");

        List<BlockRecord> records = List.of(
            new BlockRecord(road, "minecraft:grass_block", "minecraft:stone"),
            new BlockRecord(sidewalk, "minecraft:dirt", "minecraft:oak_planks")
        );

        GenerateRoadCommand command = new GenerateRoadCommand(records, writer);
        command.execute();

        assertEquals("minecraft:stone", writer.get(road));
        assertEquals("minecraft:oak_planks", writer.get(sidewalk));
        assertEquals(2, command.getAppliedRecordCount());

        command.undo();

        assertEquals("minecraft:grass_block", writer.get(road));
        assertEquals("minecraft:dirt", writer.get(sidewalk));
    }

    @Test
    void redoReappliesNewBlockIds() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos pos = new BlockPos(0, 70, 0);
        writer.seed(pos, "minecraft:air");

        GenerateRoadCommand command = new GenerateRoadCommand(
            List.of(new BlockRecord(pos, "minecraft:air", "minecraft:gravel")),
            writer
        );

        command.execute();
        command.undo();
        command.redo();

        assertEquals("minecraft:gravel", writer.get(pos));
    }

    @Test
    void undoRestoresAppliedRecordsInReverseOrder() {
        List<String> writes = new ArrayList<>();
        GenerateRoadCommand.BlockWriter writer = (pos, blockId) -> {
            writes.add(pos.getX() + ":" + blockId);
            return true;
        };

        List<BlockRecord> records = List.of(
            new BlockRecord(new BlockPos(0, 64, 0), "minecraft:a", "minecraft:new_a"),
            new BlockRecord(new BlockPos(1, 64, 0), "minecraft:b", "minecraft:new_b"),
            new BlockRecord(new BlockPos(2, 64, 0), "minecraft:c", "minecraft:new_c")
        );

        GenerateRoadCommand command = new GenerateRoadCommand(records, writer);
        command.execute();
        writes.clear();
        command.undo();

        assertEquals(List.of(
            "2:minecraft:c",
            "1:minecraft:b",
            "0:minecraft:a"
        ), writes);
    }

    @Test
    void duplicatePositionsInRecordListUndoLeavesLastRestoredState() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos overlap = new BlockPos(5, 64, 5);
        writer.seed(overlap, "minecraft:grass_block");

        List<BlockRecord> records = List.of(
            new BlockRecord(overlap, "minecraft:grass_block", "minecraft:stone"),
            new BlockRecord(overlap, "minecraft:dirt", "minecraft:gravel")
        );

        GenerateRoadCommand command = new GenerateRoadCommand(records, writer);
        command.execute();
        assertEquals("minecraft:gravel", writer.get(overlap));

        command.undo();
        assertEquals("minecraft:grass_block", writer.get(overlap),
            "undo should end on the first record's previousBlockId when duplicate positions exist in the list");
    }

    @Test
    void dedupedPlacementRecordsRoundTripRestoresOriginalWorld() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos overlap = new BlockPos(8, 64, 8);
        writer.seed(overlap, "minecraft:grass_block");

        List<BlockRecord> records = List.of(
            new BlockRecord(overlap, "minecraft:grass_block", "minecraft:stone")
        );

        GenerateRoadCommand command = new GenerateRoadCommand(records, writer);
        command.execute();
        assertEquals("minecraft:stone", writer.get(overlap));

        command.undo();
        assertEquals("minecraft:grass_block", writer.get(overlap));
    }

    @Test
    void partialFailureCapturesOnlyAppliedRecordsForUndo() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos first = new BlockPos(0, 64, 0);
        BlockPos second = new BlockPos(1, 64, 0);
        BlockPos third = new BlockPos(2, 64, 0);
        writer.seed(first, "minecraft:grass_block");
        writer.seed(second, "minecraft:grass_block");
        writer.seed(third, "minecraft:grass_block");
        writer.failOn(second);

        List<BlockRecord> records = List.of(
            new BlockRecord(first, "minecraft:grass_block", "minecraft:stone"),
            new BlockRecord(second, "minecraft:grass_block", "minecraft:gravel"),
            new BlockRecord(third, "minecraft:grass_block", "minecraft:dirt")
        );

        GenerateRoadCommand command = new GenerateRoadCommand(records, writer);
        command.execute();

        assertEquals(3, command.getRecordCount());
        assertEquals(2, command.getAppliedRecordCount());
        assertTrue(command.hasAppliedRecords());
        assertEquals("minecraft:stone", writer.get(first));
        assertEquals("minecraft:grass_block", writer.get(second));
        assertEquals("minecraft:dirt", writer.get(third));

        // 失败格期间被其他系统改掉：undo 不应覆盖它
        writer.seed(second, "minecraft:gold_block");
        command.undo();

        assertEquals("minecraft:grass_block", writer.get(first));
        assertEquals("minecraft:gold_block", writer.get(second),
            "failed write must not be restored by undo");
        assertEquals("minecraft:grass_block", writer.get(third));
    }

    @Test
    void undoRestoresExecuteTimeBaselineNotPreviewBaseline() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos pos = new BlockPos(0, 64, 0);
        writer.seed(pos, "minecraft:grass_block");

        List<BlockRecord> records = List.of(
            new BlockRecord(pos, "minecraft:dirt", "minecraft:stone"));
        GenerateRoadCommand command = new GenerateRoadCommand(
            records,
                writer,
            writer::get,
            false,
            null);

        writer.seed(pos, "minecraft:gold_block");
        command.execute();

        assertEquals("minecraft:stone", writer.get(pos));
        command.undo();
        assertEquals("minecraft:gold_block", writer.get(pos),
            "undo must restore execute-time world state, not preview previousBlockId");
    }

    @Test
    void failedRedoKeepsOriginalAppliedScope() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos first = new BlockPos(0, 64, 0);
        BlockPos second = new BlockPos(1, 64, 0);
        writer.seed(first, "minecraft:grass_block");
        writer.seed(second, "minecraft:grass_block");

        GenerateRoadCommand command = new GenerateRoadCommand(
            List.of(
                new BlockRecord(first, "minecraft:grass_block", "minecraft:stone"),
                new BlockRecord(second, "minecraft:grass_block", "minecraft:gravel")),
            writer);

        command.execute();
        assertEquals(2, command.getOriginalAppliedRecords().size());

        command.undo();
        writer.failOn(second);
        command.redo();
        assertEquals(1, command.getAppliedRecordCount());
        assertEquals(2, command.getOriginalAppliedRecords().size());

        writer.failOn(second);
        command.redo();
        assertEquals(2, command.getOriginalAppliedRecords().size(),
            "redo scope must stay on originally applied records");
    }

    @Test
    void undoRestoresFullBlockStateNotJustBlockId() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos pos = new BlockPos(0, 64, 0);
        String originalState = "minecraft:oak_stairs[facing=east,half=bottom]";
        writer.seed(pos, originalState);

        GenerateRoadCommand command = new GenerateRoadCommand(
            List.of(new BlockRecord(pos, "minecraft:oak_stairs", "minecraft:stone")),
                writer,
            writer::get,
            false,
            null);
        command.execute();
        assertEquals("minecraft:stone", writer.get(pos));

        command.undo();
        assertEquals(originalState, writer.get(pos));
    }

    @Test
    void partialUndoRetryOnlyRemainingRecords() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos first = new BlockPos(0, 64, 0);
        BlockPos second = new BlockPos(1, 64, 0);
        writer.seed(first, "minecraft:grass_block");
        writer.seed(second, "minecraft:grass_block");

        GenerateRoadCommand command = new GenerateRoadCommand(
            List.of(
                new BlockRecord(first, "minecraft:grass_block", "minecraft:stone"),
                new BlockRecord(second, "minecraft:grass_block", "minecraft:gravel")),
            writer);

        command.execute();
        assertEquals(2, command.getAppliedRecordCount());

        writer.failOn(first);
        command.undo();
        assertEquals(1, command.getAppliedRecordCount(),
            "failed undo positions must remain in appliedRecords for retry");
        assertEquals("minecraft:grass_block", writer.get(second));
        assertEquals("minecraft:stone", writer.get(first));

        writer.failOn(first);
        command.undo();
        assertEquals(1, command.getAppliedRecordCount());

        writer.clearFailOn(first);
        writer.seed(first, "minecraft:stone");
        command.undo();
        assertEquals(0, command.getAppliedRecordCount());
        assertEquals(GenerateRoadCommand.BuildCommandState.UNDONE, command.buildStateForTest());
        assertEquals("minecraft:grass_block", writer.get(first));
    }

    @Test
    void repeatedUndoAfterFullUndoDoesNotTouchWorld() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos pos = new BlockPos(4, 64, 0);
        writer.seed(pos, "minecraft:grass_block");

        GenerateRoadCommand command = new GenerateRoadCommand(
            List.of(new BlockRecord(pos, "minecraft:grass_block", "minecraft:stone")),
            writer);
        command.execute();
        command.undo();

        assertEquals(GenerateRoadCommand.BuildCommandState.UNDONE, command.buildStateForTest());
        writer.seed(pos, "minecraft:player_build");
        command.undo();

        assertEquals("minecraft:player_build", writer.get(pos));
        assertEquals(GenerateRoadCommand.BuildCommandState.UNDONE, command.buildStateForTest());
    }

    @Test
    void cancellationDuringSecondBaselineOnlyUndoesTheFirstWrite() {
        var writer = new InMemoryBlockWriter();
        var a = new BlockPos(0, 64, 0);
        var b = new BlockPos(1, 64, 0);
        writer.seed(a, "minecraft:dirt");
        writer.seed(b, "minecraft:grass_block");
        scheduler.setBlockWriterForTest(writer::setBlockAt);
        var command = new GenerateRoadCommand(List.of(
            new BlockRecord(a, "minecraft:air", "minecraft:stone"),
            new BlockRecord(b, "minecraft:air", "minecraft:stone")), writer, p -> {
                if (p.equals(b)) scheduler.cancelAll();
                return writer.get(p);
            }, true, scheduler);
        command.execute();
        drainScheduler();
        assertTrue(command.getLastExecutionResult().cancelled());
        assertEquals(1, command.getAppliedRecordCount());
        assertEquals("minecraft:stone", writer.get(a));
        assertEquals("minecraft:grass_block", writer.get(b));
        writer.seed(b, "minecraft:gold_block");
        command.undo();
        drainScheduler();
        assertEquals("minecraft:dirt", writer.get(a));
        assertEquals("minecraft:gold_block", writer.get(b));
    }

    @Test
    void asyncPartialUndoMapsReverseWriteIndicesToRemainingRecords() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos a = new BlockPos(0, 64, 0);
        BlockPos b = new BlockPos(1, 64, 0);
        BlockPos c = new BlockPos(2, 64, 0);
        writer.seed(a, "minecraft:grass_a");
        writer.seed(b, "minecraft:grass_b");
        writer.seed(c, "minecraft:grass_c");

        List<BlockRecord> records = List.of(
            new BlockRecord(a, "minecraft:grass_a", "minecraft:road_a"),
            new BlockRecord(b, "minecraft:grass_b", "minecraft:road_b"),
            new BlockRecord(c, "minecraft:grass_c", "minecraft:road_c"));

        scheduler.setBlockWriterForTest(writer::setBlockAt);
        GenerateRoadCommand command = new GenerateRoadCommand(
            records, writer, writer::get, true, scheduler);

        command.execute();
        drainScheduler();

        writer.failOn(a);
        writer.failOn(b);
        command.undo();
        drainScheduler();

        assertEquals(GenerateRoadCommand.BuildCommandState.PARTIALLY_UNDONE, command.buildStateForTest());
        assertEquals(2, command.getAppliedRecordCount());
        assertEquals("minecraft:grass_c", writer.get(c));
        assertEquals("minecraft:road_a", writer.get(a));
        assertEquals("minecraft:road_b", writer.get(b));
        assertTrue(command.getAppliedRecords().stream().anyMatch(record -> record.pos.equals(a)));
        assertTrue(command.getAppliedRecords().stream().anyMatch(record -> record.pos.equals(b)));
        assertFalse(command.getAppliedRecords().stream().anyMatch(record -> record.pos.equals(c)));
    }

    @Test
    void mapReverseWriteIndicesToSourceIndices() {
        assertEquals(
            List.of(2),
            GenerateRoadCommand.mapReverseWriteIndicesToSourceIndices(3, List.of(0)));
        assertEquals(
            List.of(1, 0),
            GenerateRoadCommand.mapReverseWriteIndicesToSourceIndices(3, List.of(1, 2)));
    }

    @Test
    void excavationRemovesUpperBlocksBeforeTheirSupports() {
        var lower = new BlockRecord(new BlockPos(0, 65, 0), "minecraft:sand", "minecraft:air");
        var upper = new BlockRecord(new BlockPos(0, 80, 0), "minecraft:gravel", "minecraft:air");
        var roof = new BlockRecord(new BlockPos(0, 81, 0), "minecraft:gravel", "minecraft:stone_bricks");
        assertEquals(List.of(roof, upper, lower),
            GenerateRoadCommand.orderForWorldConstruction(List.of(lower, upper, roof)));
    }

    @Test
    void orderForWorldConstructionPlacesNonAirBeforeExcavationAir() {
        BlockPos lining = new BlockPos(0, 70, 0);
        BlockPos cavity = new BlockPos(0, 68, 0);
        BlockPos pavement = new BlockPos(0, 64, 0);
        List<BlockRecord> ordered = GenerateRoadCommand.orderForWorldConstruction(List.of(
            new BlockRecord(cavity, "minecraft:stone", "minecraft:air"),
            new BlockRecord(lining, "minecraft:gravel", "minecraft:stone_bricks"),
            new BlockRecord(pavement, "minecraft:dirt", "minecraft:dirt_path")));
        assertEquals("minecraft:stone_bricks", ordered.get(0).newBlockId);
        assertEquals("minecraft:dirt_path", ordered.get(1).newBlockId);
        assertEquals("minecraft:air", ordered.get(2).newBlockId);
    }

    @Test
    void executeWritesSupportBlocksBeforeCavityAir() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos lining = new BlockPos(5, 70, 5);
        BlockPos cavity = new BlockPos(5, 68, 5);
        writer.seed(lining, "minecraft:gravel");
        writer.seed(cavity, "minecraft:stone");
        List<BlockPos> writeOrder = new ArrayList<>();
        GenerateRoadCommand.BlockWriter tracking = (pos, blockId) -> {
            writeOrder.add(pos);
            return writer.setBlockAt(pos, blockId);
        };
        GenerateRoadCommand command = new GenerateRoadCommand(List.of(
            new BlockRecord(cavity, "minecraft:stone", "minecraft:air"),
            new BlockRecord(lining, "minecraft:gravel", "minecraft:stone_bricks")), tracking);
        command.execute();
        assertEquals(List.of(lining, cavity), writeOrder,
            "roof/lining support must be written before cavity excavation air");
    }

    @Test
    void totalFailureLeavesNoAppliedRecords() {
        InMemoryBlockWriter writer = new InMemoryBlockWriter();
        BlockPos pos = new BlockPos(0, 64, 0);
        writer.seed(pos, "minecraft:grass_block");
        writer.failOn(pos);

        GenerateRoadCommand command = new GenerateRoadCommand(
            List.of(new BlockRecord(pos, "minecraft:grass_block", "minecraft:stone")),
            writer
        );
        command.execute();

        assertFalse(command.hasAppliedRecords());
        assertEquals(0, command.getAppliedRecordCount());
        assertEquals("minecraft:grass_block", writer.get(pos));

        command.undo();
        assertEquals("minecraft:grass_block", writer.get(pos));
    }

    private void drainScheduler() {
        while (scheduler.isBusy()) {
            scheduler.tickForTest();
        }
    }

    private static final class InMemoryBlockWriter implements GenerateRoadCommand.BlockWriter {
        private final Map<BlockPos, String> blocks = new LinkedHashMap<>();
        private final Set<BlockPos> failPositions = new java.util.HashSet<>();

        void seed(BlockPos pos, String blockId) {
            blocks.put(pos, blockId);
        }

        void failOn(BlockPos pos) {
            failPositions.add(pos);
        }

        void clearFailOn(BlockPos pos) {
            failPositions.remove(pos);
        }

        String get(BlockPos pos) {
            return blocks.get(pos);
        }

        @Override
        public boolean setBlockAt(BlockPos pos, String blockId) {
            if (failPositions.contains(pos)) {
                return false;
            }
            blocks.put(pos, blockId);
            return true;
        }
    }
}
