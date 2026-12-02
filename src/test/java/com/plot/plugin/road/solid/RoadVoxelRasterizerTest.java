package com.plot.plugin.road.solid;

import com.plot.api.geometry.Vec2d;
import org.junit.jupiter.api.Test;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import net.minecraft.util.math.BlockPos;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadVoxelRasterizerTest {
    @Test
    void losingOverlayCandidatesCannotChangeWinningCredentialsAcrossFlushAndMerge() {
        BlockPos pos = new BlockPos(4, 64, 0);
        for (boolean reverse : List.of(false, true)) {
            RoadGenerationResult result = new RoadGenerationResult(0);
            result.recordExpectedRoadSurface(new ExpectedRoadSurface(pos, "minecraft:stone", RoadSolidLayer.ROAD, "A"));
            RoadSolidModel winner = overlay(pos, "minecraft:white_concrete", 20, "A", "A", RoadSolidLayer.ROAD);
            RoadSolidModel loser = overlay(pos, "minecraft:yellow_concrete", 10, "B", "B", RoadSolidLayer.ROAD);
            for (RoadSolidModel model : reverse ? List.of(loser, winner) : List.of(winner, loser)) {
                RoadVoxelRasterizer.flushEdgeSolids(result, model,
                    com.plot.test.world.IdentityCoordinateService.INSTANCE,
                    com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
            }
            assertEquals("minecraft:white_concrete", result.placementRecords.get(pos).newBlockId);
            assertEquals("A", result.surfaceOverlayAuthorizationAt(pos).ownerId());
            assertFalse(FinalPlacementAcceptanceValidator.validate(result).hasBlockingIssues());

            var competing = new RoadGenerationResult(0);
            RoadVoxelRasterizer.flushEdgeSolids(competing,
                overlay(pos, "minecraft:white_concrete", 20, "B", "B", RoadSolidLayer.ROAD),
                com.plot.test.world.IdentityCoordinateService.INSTANCE,
                com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
            result.mergeFrom(competing);
            assertEquals("A", result.surfaceOverlayAuthorizationAt(pos).ownerId(),
                "same material from a different owner lost first claim");
        }
    }

    @Test
    void plannerCannotAcquireAnotherRoadOrWrongLayerByLandingOnIt() {
        BlockPos pos = new BlockPos(4, 64, 0);
        for (SurfaceOverlayAuthorization authorization : List.of(
                new SurfaceOverlayAuthorization(pos, RoadSolidLayer.MARKING, "minecraft:smooth_quartz",
                    "A", RoadSolidLayer.ROAD, "B"),
                new SurfaceOverlayAuthorization(pos, RoadSolidLayer.MARKING, "minecraft:smooth_quartz",
                    "B", RoadSolidLayer.SIDEWALK, "B"))) {
            var result = new RoadGenerationResult(0);
            result.recordExpectedRoadSurface(new ExpectedRoadSurface(pos, "minecraft:stone", RoadSolidLayer.ROAD, "B"));
            var model = new RoadSolidModel();
            model.setOverlayDesign(ignored -> authorization);
            model.add(new Vec2d(4, 0), 64, RoadSolidLayer.MARKING, "minecraft:smooth_quartz");
            RoadVoxelRasterizer.flushEdgeSolids(result, model,
                com.plot.test.world.IdentityCoordinateService.INSTANCE,
                com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
            assertTrue(FinalPlacementAcceptanceValidator.validate(result).hasBlockingIssues());
        }
    }

    private static RoadSolidModel overlay(BlockPos pos, String material, int priority,
                                          String owner, String target, RoadSolidLayer expected) {
        var model = new RoadSolidModel();
        model.setOverlayDesign(primitive -> new SurfaceOverlayAuthorization(
            pos, primitive.layer(), primitive.materialId(), owner, expected, target));
        model.add(new Vec2d(pos.getX(), pos.getZ()), pos.getY(), RoadSolidLayer.MARKING, material, priority);
        return model;
    }

    @Test
    void lowerJunctionStructuresCannotReplaceProtectedUpperDeckSupport() {
        for (var layer : List.of(RoadSolidLayer.TUNNEL, RoadSolidLayer.SUBGRADE, RoadSolidLayer.BRIDGE)) {
            var support = new net.minecraft.util.math.BlockPos(3, 68, 0);
            var aggregate = new RoadGenerationResult(0);
            aggregate.recordPlacementByLayerPriority(support, "minecraft:air", "minecraft:stone",
                RoadSolidLayer.BRIDGE, RoadSolidMaterialPriority.STRUCTURAL);
            var solids = new RoadSolidModel();
            solids.add(new Vec2d(3, 0), 68, layer, "minecraft:stone_bricks", RoadSolidMaterialPriority.STRUCTURAL);
            RoadVoxelRasterizer.flushJunctionSolids(aggregate, solids,
                com.plot.test.world.IdentityCoordinateService.INSTANCE,
                com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance(), null, null, null,
                java.util.Set.of(support));
            assertEquals("minecraft:stone", aggregate.placementRecords.get(support).newBlockId);
            assertEquals(RoadSolidLayer.BRIDGE, aggregate.placementLayers.get(support));
        }
    }

    @Test
    void junctionExcavationProtectsAnActualSlopingDeckBelowNominalClearancePlane() {
        var deck = new net.minecraft.util.math.BlockPos(3, 69, 0);
        var aggregate = new RoadGenerationResult(0);
        aggregate.recordPlacementByLayerPriority(deck, "minecraft:stone", "minecraft:white_concrete",
            RoadSolidLayer.ROAD, RoadSolidMaterialPriority.DEFAULT);
        var solids = new RoadSolidModel();
        solids.add(new Vec2d(3, 0), 69, RoadSolidLayer.TUNNEL, "minecraft:air", RoadSolidMaterialPriority.CLEARANCE);
        solids.add(new Vec2d(3, 0), 68, RoadSolidLayer.TUNNEL, "minecraft:air", RoadSolidMaterialPriority.CLEARANCE);
        RoadVoxelRasterizer.flushJunctionSolids(aggregate, solids,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance(), null, null, null, java.util.Set.of(deck));
        assertEquals("minecraft:white_concrete", aggregate.placementRecords.get(deck).newBlockId);
        assertEquals("minecraft:air", aggregate.placementRecords.get(deck.down()).newBlockId);
    }

    @Test
    void connectedPlanPointsFillFourConnectedDiagonal() {
        List<Vec2d> points = RoadVoxelRasterizer.sampleConnectedPlanPoints(
            new Vec2d(0, 0), new Vec2d(2, 2));

        assertEquals(5, points.size());
        assertEquals(0, points.getFirst().x, 1e-9);
        assertEquals(0, points.getFirst().y, 1e-9);
        assertEquals(2, points.getLast().x, 1e-9);
        assertEquals(2, points.getLast().y, 1e-9);
        for (int i = 1; i < points.size(); i++) {
            int manhattan = (int) Math.round(Math.abs(points.get(i).x - points.get(i - 1).x)
                + Math.abs(points.get(i).y - points.get(i - 1).y));
            assertEquals(1, manhattan);
        }
    }

    @Test
    void connectedPlanPointsKeepAxisAlignedStrip() {
        List<Vec2d> points = RoadVoxelRasterizer.sampleConnectedPlanPoints(
            new Vec2d(2, 5), new Vec2d(6, 5));
        assertEquals(5, points.size());
        assertTrue(points.stream().allMatch(p -> Math.abs(p.y - 5) < 1e-9));
    }

    @Test
    void explicitMarkingMaterialSurvivesJunctionDefaultOverride() {
        var aggregate = new RoadGenerationResult(0);
        var solids = new RoadSolidModel();
        solids.add(new Vec2d(4, 0), 64, RoadSolidLayer.MARKING, "minecraft:yellow_concrete");
        solids.add(new Vec2d(5, 0), 64, RoadSolidLayer.MARKING);
        RoadVoxelRasterizer.flushJunctionSolids(
            aggregate,
            solids,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance(),
            "minecraft:stone",
            "minecraft:oak_planks",
            "minecraft:white_concrete",
            java.util.Set.of());
        assertEquals(
            "minecraft:yellow_concrete",
            aggregate.placementRecords.get(new net.minecraft.util.math.BlockPos(4, 64, 0)).newBlockId,
            "explicit marking material must outrank junction default");
        assertEquals(
            "minecraft:white_concrete",
            aggregate.placementRecords.get(new net.minecraft.util.math.BlockPos(5, 64, 0)).newBlockId,
            "unspecified marking still uses junction default");
    }
}
