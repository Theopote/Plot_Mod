package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadMarkingDashResolverTest {

    @Test
    void denserSamplingDoesNotFlipDashPhaseAtSameVoxel() {
        BlockPos voxel = new BlockPos(10, 64, 3);
        // Sparse: samples near 2.8 and 3.2 — authority nearest block center (10.5, 3.5) ≈ 3.0-ish
        var sparse = List.of(
            new RoadMarkingDashResolver.Candidate(new Vec2d(10.2, 3.1), 64, 2.8, true, false, "a"),
            new RoadMarkingDashResolver.Candidate(new Vec2d(10.8, 3.4), 64, 3.2, true, false, "a"));
        // Dense: more samples inside the same voxel
        var dense = List.of(
            new RoadMarkingDashResolver.Candidate(new Vec2d(10.2, 3.1), 64, 2.8, true, false, "a"),
            new RoadMarkingDashResolver.Candidate(new Vec2d(10.4, 3.2), 64, 2.9, true, false, "a"),
            new RoadMarkingDashResolver.Candidate(new Vec2d(10.5, 3.3), 64, 3.0, true, false, "a"),
            new RoadMarkingDashResolver.Candidate(new Vec2d(10.8, 3.4), 64, 3.2, true, false, "a"));

        var sparseDecision = RoadMarkingDashResolver.resolve(voxel, sparse).orElseThrow();
        var denseDecision = RoadMarkingDashResolver.resolve(voxel, dense).orElseThrow();
        assertEquals(
            sparseDecision.skipAsGap(),
            denseDecision.skipAsGap(),
            "dash gap must not flip when sampling density changes");
    }

    @Test
    void centerSolidOutranksDashedDividerOnSameVoxel() {
        BlockPos voxel = new BlockPos(0, 64, 0);
        var group = List.of(
            new RoadMarkingDashResolver.Candidate(new Vec2d(0.4, 0.4), 64, 5.1, true, false, "divider"),
            new RoadMarkingDashResolver.Candidate(new Vec2d(0.5, 0.5), 64, 5.0, false, true, "center"));
        var decision = RoadMarkingDashResolver.resolve(voxel, group).orElseThrow();
        assertFalse(decision.skipAsGap());
        assertTrue(decision.chosen().center());
        assertEquals("center", decision.chosen().materialId());
    }
}
