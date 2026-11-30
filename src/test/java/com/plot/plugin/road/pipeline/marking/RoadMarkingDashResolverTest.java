package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.geometry.WorldCoordinateUtils;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadMarkingDashResolverTest {

    @Test
    void denserSamplingDoesNotFlipDashPhaseAtSameRealVoxel() {
        ICoordinateService identity = com.plot.test.world.IdentityCoordinateService.INSTANCE;
        BlockPos voxel = WorldCoordinateUtils.canvasToBlockXZ(new Vec2d(10.0, 3.0), identity)
            .withY(64);
        assertEquals(10, voxel.getX());
        assertEquals(3, voxel.getZ());

        // Keep all chainages inside the same solid dash block [2,3) while densifying toward center.
        List<RoadMarkingDashResolver.Candidate> sparse = realVoxelCandidates(
            identity, voxel, List.of(9.7, 10.2), 3.0, x -> 2.0 + (x - 9.5) * 0.2);
        List<RoadMarkingDashResolver.Candidate> dense = realVoxelCandidates(
            identity, voxel, List.of(9.7, 9.9, 10.0, 10.2), 3.0, x -> 2.0 + (x - 9.5) * 0.2);

        var sparseDecision = RoadMarkingDashResolver.resolve(voxel, sparse).orElseThrow();
        var denseDecision = RoadMarkingDashResolver.resolve(voxel, dense).orElseThrow();
        assertEquals(
            sparseDecision.skipAsGap(),
            denseDecision.skipAsGap(),
            "dash gap must not flip when sampling density changes inside one round-cell");
    }

    @Test
    void worldSpaceDistanceUsesScaledCoordinatesNotCanvas() {
        // Canvas 1 unit = 4 world blocks; origin shifted.
        ICoordinateService scale4 = new ICoordinateService() {
            @Override
            public Vec2d canvasToMinecraftWorld(Vec2d canvasPos) {
                return new Vec2d(canvasPos.x * 4.0 + 100.0, canvasPos.y * 4.0 - 50.0);
            }

            @Override
            public com.plot.api.world.WorldViewBounds getMinecraftWorldViewBounds() {
                return new com.plot.api.world.WorldViewBounds(-1000, -1000, 1000, 1000);
            }
        };
        Vec2d plan = new Vec2d(2.5, 1.0);
        Vec2d world = scale4.canvasToMinecraftWorld(plan);
        BlockPos voxel = new BlockPos(
            (int) Math.round(world.x),
            64,
            (int) Math.round(world.y));

        var near = RoadMarkingDashResolver.candidate(
            plan, 64, 5.0, true, false, "near", scale4);
        var farCanvasLooksCloser = RoadMarkingDashResolver.candidate(
            new Vec2d(10.1, 3.1), 64, 3.0, true, false, "far", scale4);

        var decision = RoadMarkingDashResolver.resolve(
            voxel, List.of(farCanvasLooksCloser, near)).orElseThrow();
        assertEquals("near", decision.chosen().materialId(),
            "nearest must use world distance, not raw canvas values");
        // Round-cell center is integer column, not +0.5 edge.
        double distToRoundCenter =
            Math.pow(near.worldPoint().x - voxel.getX(), 2)
                + Math.pow(near.worldPoint().y - voxel.getZ(), 2);
        double distToHalfOffset =
            Math.pow(near.worldPoint().x - (voxel.getX() + 0.5), 2)
                + Math.pow(near.worldPoint().y - (voxel.getZ() + 0.5), 2);
        assertTrue(distToRoundCenter < distToHalfOffset
                || Math.abs(near.worldPoint().x - voxel.getX()) < 1e-9,
            "authority distance must target round-cell center");
    }

    @Test
    void negativeWorldCoordinatesRoundConsistently() {
        ICoordinateService identity = com.plot.test.world.IdentityCoordinateService.INSTANCE;
        Vec2d plan = new Vec2d(-3.4, -1.6);
        BlockPos voxel = WorldCoordinateUtils.canvasToBlockXZ(plan, identity).withY(64);
        assertEquals(-3, voxel.getX());
        assertEquals(-2, voxel.getZ());
        var candidate = RoadMarkingDashResolver.candidate(
            plan, 64, 1.0, false, true, "neg", identity);
        var decision = RoadMarkingDashResolver.resolve(voxel, List.of(candidate)).orElseThrow();
        assertFalse(decision.skipAsGap());
        assertEquals("neg", decision.chosen().materialId());
    }

    @Test
    void centerSolidOutranksDashedDividerOnSameVoxel() {
        ICoordinateService identity = com.plot.test.world.IdentityCoordinateService.INSTANCE;
        BlockPos voxel = new BlockPos(0, 64, 0);
        var group = List.of(
            RoadMarkingDashResolver.candidate(new Vec2d(0.1, 0.1), 64, 5.1, true, false, "divider", identity),
            RoadMarkingDashResolver.candidate(new Vec2d(0.0, 0.0), 64, 5.0, false, true, "center", identity));
        var decision = RoadMarkingDashResolver.resolve(voxel, group).orElseThrow();
        assertFalse(decision.skipAsGap());
        assertTrue(decision.chosen().center());
        assertEquals("center", decision.chosen().materialId());
    }

    private static List<RoadMarkingDashResolver.Candidate> realVoxelCandidates(
            ICoordinateService coordinates,
            BlockPos voxel,
            List<Double> planXs,
            double planZ,
            java.util.function.DoubleUnaryOperator chainageAtX) {
        List<RoadMarkingDashResolver.Candidate> out = new ArrayList<>();
        for (double x : planXs) {
            Vec2d plan = new Vec2d(x, planZ);
            BlockPos mapped = WorldCoordinateUtils.canvasToBlockXZ(plan, coordinates).withY(voxel.getY());
            assertEquals(voxel.getX(), mapped.getX(), "test fixture must stay in voxel X");
            assertEquals(voxel.getZ(), mapped.getZ(), "test fixture must stay in voxel Z");
            out.add(RoadMarkingDashResolver.candidate(
                plan, voxel.getY(), chainageAtX.applyAsDouble(x), true, false, "dash", coordinates));
        }
        return out;
    }
}
