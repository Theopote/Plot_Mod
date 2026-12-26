package com.plot.infrastructure.event.block;

import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.api.world.IBlockPlacementService.ExecutionResult;
import com.plot.api.world.IBlockPlacementService.WriteGuard;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockPlacementSchedulerTest {

    private BlockPlacementScheduler scheduler;

    private static final List<BlockWrite> PAIR = List.of(new BlockWrite(new BlockPos(0, 64, 0), "minecraft:stone"),
        new BlockWrite(new BlockPos(1, 64, 0), "minecraft:stone"));

    @Test void roadCancellationDuringBaselineStopsBeforeDispatchAndKeepsReplacement() {
        var sent = new ArrayList<BlockPos>();
        var results = new ArrayList<ExecutionResult>();
        scheduler.setBlockWriterForTest((p, id) -> sent.add(p));
        scheduler.enqueue(PAIR, p -> {
            scheduler.cancelAll();
            return "minecraft:air";
        }, result -> {
            results.add(result);
            scheduler.enqueue(List.of(PAIR.getLast()), results::add);
        });
        scheduler.tickForTest();
        assertTrue(sent.isEmpty());
        assertEquals(1, results.size());
        assertTrue(results.getFirst().cancelled());
        scheduler.tickForTest();
        assertEquals(List.of(PAIR.getLast().pos()), sent);
        assertEquals(2, results.size());
        assertFalse(scheduler.isBusy());
    }

    @Test void checkedCancellationPreservesAlreadySentReadback() {
        var sent = new ArrayList<BlockPos>();
        var results = new ArrayList<ExecutionResult>();
        scheduler.setBlockWriterForTest((p, id) -> sent.add(p));
        scheduler.enqueueChecked(PAIR, new WriteGuard() {
            public boolean cancelled() { return false; }
            public String baseline(BlockWrite w) {
                if (w.equals(PAIR.getLast())) scheduler.cancelAll();
                return "minecraft:air";
            }
            public boolean observed(BlockWrite w) { return sent.contains(w.pos()); }
        }, results::add);
        scheduler.tickForTest();
        assertEquals(List.of(PAIR.getFirst().pos()), sent);
        assertTrue(results.isEmpty());
        scheduler.tickForTest();
        assertEquals(1, results.size());
        assertTrue(results.getFirst().cancelled());
        assertEquals(List.of(0), results.getFirst().successfulWriteIndices());
        assertFalse(scheduler.isBusy());
    }

    @Test void cancellationInsideRoadWriterAccountsForInFlightWriteOnce() {
        var results = new ArrayList<ExecutionResult>();
        scheduler.setBlockWriterForTest((p, id) -> {
            scheduler.cancelAll();
            return true;
        });
        scheduler.enqueue(PAIR, results::add);
        scheduler.tickForTest();
        assertEquals(1, results.size());
        assertTrue(results.getFirst().cancelled());
        assertEquals(List.of(0), results.getFirst().successfulWriteIndices());
        assertFalse(scheduler.isBusy());
    }

    @BeforeEach
    void setUp() {
        scheduler = BlockPlacementScheduler.getInstance();
        scheduler.resetForTest();
        scheduler.setBlockWriterForTest((pos, blockId) -> true);
    }

    @Test
    void cancelQueuedJobMarksResultCancelled() {
        List<com.plot.api.world.IBlockPlacementService.BlockWrite> writes = new ArrayList<>();
        writes.add(new com.plot.api.world.IBlockPlacementService.BlockWrite(new BlockPos(0, 64, 0), "minecraft:stone"));

        AtomicReference<com.plot.api.world.IBlockPlacementService.ExecutionResult> result = new AtomicReference<>();
        scheduler.enqueue(writes, result::set);

        assertTrue(scheduler.cancelAll());
        assertFalse(scheduler.isBusy());
        assertTrue(result.get().cancelled());
        assertEquals(0, result.get().success());
        assertEquals(1, result.get().total());
    }

    @Test
    void capturesBaselineAtWriteTimeWhenReaderProvided() {
        List<com.plot.api.world.IBlockPlacementService.BlockWrite> writes = new ArrayList<>();
        BlockPos pos = new BlockPos(3, 64, 0);
        writes.add(new com.plot.api.world.IBlockPlacementService.BlockWrite(pos, "minecraft:stone"));

        java.util.concurrent.atomic.AtomicReference<String> baselineAtWrite = new java.util.concurrent.atomic.AtomicReference<>();
        scheduler.setBlockWriterForTest((writePos, blockId) -> {
            baselineAtWrite.set("minecraft:gold_block[facing=north]");
            return true;
        });

        java.util.concurrent.atomic.AtomicReference<com.plot.api.world.IBlockPlacementService.ExecutionResult> result =
            new java.util.concurrent.atomic.AtomicReference<>();
        scheduler.enqueue(
            writes,
            ignored -> "minecraft:grass_block[facing=west]",
            result::set);
        scheduler.tickForTest();

        assertEquals(1, result.get().success());
        assertEquals(
            "minecraft:grass_block[facing=west]",
            result.get().capturedBaselinesAtWriteTime().getFirst());
        assertEquals("minecraft:gold_block[facing=north]", baselineAtWrite.get());
    }

    @Test
    void nullBaselineReaderCompletesWithoutCrashing() {
        List<com.plot.api.world.IBlockPlacementService.BlockWrite> writes = new ArrayList<>();
        writes.add(new com.plot.api.world.IBlockPlacementService.BlockWrite(
            new BlockPos(0, 64, 0), "minecraft:stone"));

        java.util.concurrent.atomic.AtomicReference<com.plot.api.world.IBlockPlacementService.ExecutionResult> result =
            new java.util.concurrent.atomic.AtomicReference<>();
        scheduler.enqueue(writes, ignored -> null, result::set);
        scheduler.tickForTest();

        assertEquals(1, result.get().success());
        assertEquals("", result.get().capturedBaselinesAtWriteTime().getFirst());
    }

    @Test
    void cancelActiveJobReportsPartialProgress() {
        List<com.plot.api.world.IBlockPlacementService.BlockWrite> writes = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            writes.add(new com.plot.api.world.IBlockPlacementService.BlockWrite(new BlockPos(i, 64, 0), "minecraft:stone"));
        }

        AtomicReference<com.plot.api.world.IBlockPlacementService.ExecutionResult> result = new AtomicReference<>();
        scheduler.enqueue(writes, result::set);

        scheduler.tickForTest();
        assertTrue(scheduler.isBusy());
        com.plot.api.world.IBlockPlacementService.ProgressSnapshot progress = scheduler.getProgressSnapshot();
        Assertions.assertNotNull(progress);
        assertEquals(40, progress.processed());
        assertEquals(80, progress.total());

        assertTrue(scheduler.cancelAll());
        assertTrue(result.get().cancelled());
        assertEquals(40, result.get().success());
        assertEquals(80, result.get().total());
        assertEquals(40, result.get().successfulWriteIndices().size());
        assertEquals(0, result.get().successfulWriteIndices().getFirst());
        assertEquals(39, result.get().successfulWriteIndices().getLast());
    }
}
