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
