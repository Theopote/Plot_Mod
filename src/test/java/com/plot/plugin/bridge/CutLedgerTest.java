package com.plot.plugin.bridge;

import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

final class CutLedgerTest {
    private final ApproachChecks.WorldBackedApproachSite site = new ApproachChecks.WorldBackedApproachSite();
    private final BlockPlacementScheduler queue = new BlockPlacementScheduler();
    private final BridgePlacementPlan plan;
    private final BridgeBuild job;
    private final List<BlockPos> sent = new ArrayList<>();
    private final BlockPos top;

    CutLedgerTest() {
        site.height = c -> 67;
        site.topSolid = site.height;
        var design = ApproachChecks.cutDesign(true);
        plan = BridgePlanner.plan(design, SlabChecks.key(design), SlabChecks.JOB, site);
        site.seedFromPlan(plan);
        var c = plan.terrain().approach().cutColumns().getFirst().cell();
        top = new BlockPos(c.x(), 67, c.z());
        job = new BridgeBuild(queue, ApproachChecks.approachAccess(plan, site, site.blocks), plan.key(), "cut");
        queue.setBlockWriterForTest((pos, value) -> {
            sent.add(pos);
            site.blocks.put(pos, value);
            return true;
        });
    }

    private void start() { CutLifecycleFixture.start(job, plan, plan.job(), command -> {}); }
    private void drain() { ApproachChecks.drain(job, queue); }

    @Test void phaseRequiresExactConfirmationAndRechecksSupports() {
        var ap = plan.terrain().approach();
        var phase = BridgeApproachPlanner.ApproachPhase.IN_PROGRESS;
        var v = ap.cutColumns().getFirst().clears().getLast();
        var pos = new BlockPos(v.x(), v.y(), v.z());
        var confirmed = Set.of(v.key());
        assertThrows(BridgeSupports.Problem.class,
            () -> BridgeApproachPlanner.approachVerify(ap, site, phase, confirmed));
        site.blocks.put(pos, "minecraft:air");
        assertThrows(BridgeSupports.Problem.class,
            () -> BridgeApproachPlanner.approachVerify(ap, site, phase, Set.of()));
        BridgeApproachPlanner.approachVerify(ap, site, phase, confirmed);
        site.blocks.put(top.down(5), "minecraft:air");
        assertThrows(BridgeSupports.Problem.class,
            () -> BridgeApproachPlanner.approachVerify(ap, site, phase, confirmed));
    }

    @Test void postBuildChecksRetainedFoundationAndNeighbors() {
        start();
        drain();
        assertTrue(job.result().isFullSuccess());
        var ap = plan.terrain().approach();
        var phase = BridgeApproachPlanner.ApproachPhase.POST_BUILD;
        BridgeApproachPlanner.approachVerify(ap, site, phase, Set.of());
        for (var pos : List.of(top.down(5), top.down(4), top.up())) {
            String original = site.blocks.put(pos, "minecraft:gold_block");
            assertThrows(BridgeSupports.Problem.class,
                () -> BridgeApproachPlanner.approachVerify(ap, site, phase, Set.of()));
            site.blocks.put(pos, original);
        }
    }

    @Test void pendingAirCannotBecomeUnchangedOrConfirmed() {
        start();
        site.blocks.put(top, "minecraft:air");
        drain();
        assertFalse(job.result().isFullSuccess());
        assertFalse(sent.contains(top));
        assertEquals(0, job.result().unchanged());
        assertTrue(sent.stream().allMatch(p -> p.getY() == 67));
    }

    @Test void confirmedLayerTamperedBeforeNextAcknowledgementStopsDependents() {
        start();
        queue.tickForTest();
        assertFalse(sent.isEmpty());
        assertTrue(sent.stream().allMatch(p -> p.getY() == 67));
        queue.tickForTest();
        site.blocks.put(top, "minecraft:stone");
        drain();
        assertFalse(job.result().isFullSuccess());
        assertTrue(sent.stream().noneMatch(p -> p.getY() < 66));
        assertThrows(IllegalStateException.class, job::undo);
    }

    @Test void cancelledLayerOnlyReplaysConfirmedHistory() {
        var originals = Map.copyOf(site.blocks);
        start();
        queue.tickForTest();
        job.cancel();
        drain();
        assertTrue(job.result().cancelled());
        assertTrue(job.result().success() > 0);
        assertEquals(sent.size(), job.result().success());
        var partial = Map.copyOf(site.blocks);
        job.undo();
        drain();
        assertTrue(job.result().isFullSuccess());
        assertEquals(originals, site.blocks);
        job.redo();
        drain();
        assertTrue(job.result().isFullSuccess());
        assertEquals(partial, site.blocks);
        assertTrue(sent.stream().allMatch(p -> p.getY() == 67));
    }

    @Test void failedSecondLayerJournalsOnlyConfirmedPlanIndices(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws java.io.IOException {
        var originals = Map.copyOf(site.blocks);
        var journal = new BridgeRecovery(directory);
        job.withJournal(journal);
        queue.setBlockWriterForTest((pos, value) -> {
            sent.add(pos);
            if (pos.equals(top.down())) return false;
            site.blocks.put(pos, value);
            return true;
        });
        start();
        queue.tickForTest();
        var progress = job.progress();
        assertEquals(plan.writes().size(), progress.total());
        assertEquals(sent.size(), progress.processed());
        assertEquals(0, progress.failed());
        drain();
        assertTrue(sent.contains(top.down()));
        assertTrue(sent.stream().noneMatch(p -> p.getY() < 66));
        assertFalse(job.result().isFullSuccess());
        assertFalse(job.journalFailed());
        var expected = new HashSet<>(sent);
        expected.remove(top.down());
        assertFalse(expected.isEmpty());
        assertEquals(expected.size(), job.result().success());
        var writes = BridgeBuild.writes(plan);
        var indices = job.result().successfulWriteIndices();
        assertEquals(expected, indices.stream().map(i -> writes.get(i).pos())
            .collect(java.util.stream.Collectors.toSet()));
        try (var paths = java.nio.file.Files.list(directory)) {
            var files = paths.toList();
            assertEquals(1, files.size());
            var entry = journal.read(files.getFirst());
            assertEquals("INTERRUPTED", entry.recoveryStatus());
            assertTrue(entry.unconfirmedWrites().isEmpty());
            assertEquals(indices.size(), entry.confirmedWrites().size());
            for (int i = 0; i < indices.size(); i++) {
                var change = entry.confirmedWrites().get(i);
                var write = writes.get(indices.get(i));
                assertEquals(write.pos(), change.position());
                assertEquals(originals.get(write.pos()), change.before());
                assertEquals(write.blockId(), change.target());
            }
        }
        var partial = Map.copyOf(site.blocks);
        job.undo();
        drain();
        assertTrue(job.result().isFullSuccess());
        assertEquals(originals, site.blocks);
        job.redo();
        drain();
        assertTrue(job.result().isFullSuccess());
        assertEquals(partial, site.blocks);
    }

    @Test void neverObservedDispatchBlocksFurtherLayersAndReplay() {
        queue.setBlockWriterForTest((pos, value) -> {
            sent.add(pos);
            return true;
        });
        start();
        drain();
        assertFalse(job.result().isFullSuccess());
        assertFalse(job.result().unconfirmedIndices().isEmpty());
        assertTrue(sent.stream().allMatch(p -> p.getY() == 67));
        assertEquals(0, job.result().success());
        assertThrows(IllegalStateException.class, job::redo);
    }
}
