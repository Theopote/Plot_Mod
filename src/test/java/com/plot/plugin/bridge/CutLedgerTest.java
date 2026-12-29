package com.plot.plugin.bridge;

import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.api.world.IBlockPlacementService;
import java.util.function.Consumer;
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

    @Test void rejectedSubmissionCannotReportLateSuccess() {
        class RejectingQueue implements IBlockPlacementService {
            Consumer<ExecutionResult> callback;
            WriteGuard guard;
            List<BlockWrite> wave;
            public boolean isBusy() { return false; }
            public boolean cancelAll() { return false; }
            public boolean supportsCheckedWrites() { return true; }
            public ProgressSnapshot getProgressSnapshot() { return null; }
            public void enqueue(List<BlockWrite> writes, Consumer<ExecutionResult> done) { fail(); }
            public void enqueueChecked(List<BlockWrite> writes, WriteGuard check, Consumer<ExecutionResult> done) {
                callback = done;
                guard = check;
                wave = writes;
                throw new IllegalStateException("rejected before dispatch");
            }
        }
        var rejecting = new RejectingQueue();
        var rejected = new BridgeBuild(rejecting, ApproachChecks.approachAccess(plan, site, site.blocks),
            plan.key(), "rejected");
        var original = Map.copyOf(site.blocks);
        CutLifecycleFixture.start(rejected, plan, plan.job(), command -> fail("unexpected history"));
        var result = rejected.result();
        assertTrue(result.cancelled());
        assertEquals(0, result.success());
        int size = rejecting.wave.size();
        rejecting.callback.accept(new IBlockPlacementService.ExecutionResult(size, 0, size, false,
            java.util.stream.IntStream.range(0, size).boxed().toList(), Collections.nCopies(size, "minecraft:dirt")));
        assertSame(result, rejected.result());
        assertTrue(rejecting.guard.cancelled());
        assertFalse(rejecting.guard.beforeBatch(rejecting.wave));
        assertEquals(original, site.blocks);
    }

    @Test void mixedAbutmentAndPavingRequireOwnDispatch() {
        var design = ApproachChecks.withAbut(ApproachChecks.cutDesign(true),
            new BridgeProject.AbutmentSpec(BridgeProject.AbutmentPlacement.START,
                BridgeProject.AbutmentType.STRAIGHT_WALL, 7, 2, "minecraft:stone_bricks"));
        for (var target : List.of(Optional.<BridgeProject.Role>empty(),
                Optional.of(BridgeProject.Role.ABUTMENT_BODY), Optional.of(BridgeProject.Role.APPROACH_SURFACE))) {
            var terrain = new ApproachChecks.WorldBackedApproachSite();
            terrain.height = c -> c.x() <= -3 ? 67 : 58;
            terrain.topSolid = terrain.height;
            var mixed = BridgePlanner.plan(design, SlabChecks.key(design), SlabChecks.JOB, terrain);
            terrain.seedFromPlan(mixed);
            mixed.terrain().abutments().ground().forEach((cell, ground) ->
                terrain.blocks.put(new BlockPos(cell.x(), ground.y(), cell.z()), ground.state()));
            for (var write : BridgeBuild.writes(mixed)) terrain.blocks.putIfAbsent(write.pos(), "minecraft:air");
            var original = Map.copyOf(terrain.blocks);
            var scheduler = new BlockPlacementScheduler();
            var build = new BridgeBuild(scheduler, ApproachChecks.approachAccess(mixed, terrain, terrain.blocks),
                mixed.key(), "mixed");
            var dispatched = new HashSet<BlockPos>();
            scheduler.setBlockWriterForTest((pos, value) -> {
                dispatched.add(pos);
                terrain.blocks.put(pos, value);
                return true;
            });
            CutLifecycleFixture.start(build, mixed, mixed.job(), command -> {});
            scheduler.tickForTest();
            assertFalse(dispatched.isEmpty());
            if (target.isEmpty()) {
                ApproachChecks.drain(build, scheduler);
                assertTrue(build.result().isFullSuccess());
                build.undo();
                ApproachChecks.drain(build, scheduler);
                assertTrue(build.result().isFullSuccess());
                assertEquals(original, terrain.blocks);
            } else {
                var role = target.orElseThrow();
                var w = mixed.writes().stream().filter(v -> mixed.roles().get(v) == role)
                    .filter(v -> !dispatched.contains(new BlockPos(v.x(), v.y(), v.z()))).findFirst().orElseThrow();
                var pos = new BlockPos(w.x(), w.y(), w.z());
                assertNotEquals(w.state(), terrain.blocks.put(pos, w.state()));
                ApproachChecks.drain(build, scheduler);
                assertFalse(build.result().isFullSuccess());
                assertFalse(dispatched.contains(pos));
                assertEquals(0, build.result().unchanged());
            }
        }
    }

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
        rejectPendingChange("minecraft:air");
    }

    @Test void pendingReplacementCannotBeCleared() {
        rejectPendingChange("minecraft:stone");
    }

    @Test void unavailablePendingCellCannotBeCleared() {
        // Access.before returns null for an unavailable world cell.
        rejectPendingChange(null);
    }

    private void rejectPendingChange(String replacement) {
        start();
        site.blocks.put(top, replacement);
        drain();
        assertFalse(job.result().isFullSuccess());
        assertFalse(sent.contains(top));
        assertEquals(replacement, site.blocks.get(top));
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
        var restarted = new BridgeRecovery(directory);
        assertEquals("review_writes", assertThrows(IllegalStateException.class,
            () -> restarted.check(plan.key(), BridgeBuild.writes(plan))).getMessage());
        assertTrue(sent.isEmpty());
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
            var files = paths.filter(pth -> pth.toString().endsWith(".json")).toList();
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
