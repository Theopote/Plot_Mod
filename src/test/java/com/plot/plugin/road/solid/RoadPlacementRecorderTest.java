package com.plot.plugin.road.solid;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class RoadPlacementRecorderTest {

    @Test
    void approachClearanceRemovesOtherApproachsWallInEitherMergeOrder() {
        var pos = new BlockPos(2, 67, 0);
        var wall = new RoadGenerationResult(0);
        wall.recordPlacementByLayerPriority(pos, "minecraft:stone", "minecraft:stone_bricks",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.STRUCTURAL);
        var clearance = new RoadGenerationResult(0);
        clearance.recordPlacementByLayerPriority(pos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR);
        for (boolean wallFirst : new boolean[]{false, true}) {
            var merged = new RoadGenerationResult(0);
            merged.mergeFrom(wallFirst ? wall : clearance);
            merged.mergeFrom(wallFirst ? clearance : wall);
            assertEquals("minecraft:air", merged.placementRecords.get(pos).newBlockId);
            assertEquals(RoadSolidMaterialPriority.AIR, merged.placementMaterialPriorities.get(pos));
        }
    }

    @Test
    void pavementWinsOverAnotherApproachsLiningAndBatterInEitherMergeOrder() {
        var pos = new BlockPos(2, 64, 0);
        for (var layer : java.util.List.of(RoadSolidLayer.TUNNEL, RoadSolidLayer.SUBGRADE)) {
            var obstruction = new RoadGenerationResult(0);
            obstruction.recordPlacementByLayerPriority(pos, "minecraft:stone", "minecraft:stone_bricks",
                layer, RoadSolidMaterialPriority.STRUCTURAL);
            var surface = new RoadGenerationResult(0);
            surface.recordPlacementByLayerPriority(pos, "minecraft:stone", "minecraft:white_concrete",
                RoadSolidLayer.ROAD, RoadSolidMaterialPriority.DEFAULT);
            for (boolean obstructionFirst : new boolean[]{false, true}) {
                var merged = new RoadGenerationResult(0);
                merged.mergeFrom(obstructionFirst ? obstruction : surface);
                merged.mergeFrom(obstructionFirst ? surface : obstruction);
                assertEquals("minecraft:white_concrete", merged.placementRecords.get(pos).newBlockId);
                assertEquals(RoadSolidLayer.ROAD, merged.placementLayers.get(pos));
                assertEquals(RoadSolidMaterialPriority.DEFAULT, merged.placementMaterialPriorities.get(pos));
            }
        }
    }

    @Test
    void mergingElevatedDeckSupportAndUnderpassAirIsOrderIndependent() {
        var pavement = new BlockPos(0, 70, 0);
        var underside = pavement.down();
        var elevated = new RoadGenerationResult(0);
        elevated.recordPlacementByLayerPriority(
            pavement, "minecraft:air", "minecraft:white_concrete",
            RoadSolidLayer.ROAD, RoadSolidMaterialPriority.DEFAULT);
        elevated.recordPlacementByLayerPriority(
            underside, "minecraft:air", "minecraft:stone_bricks",
            RoadSolidLayer.BRIDGE, RoadSolidMaterialPriority.STRUCTURAL);

        var underpass = new RoadGenerationResult(0);
        underpass.recordPlacementByLayerPriority(
            underside, "minecraft:dirt", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.CLEARANCE);

        for (boolean underpassFirst : new boolean[]{true, false}) {
            var merged = new RoadGenerationResult(0);
            merged.mergeFrom(underpassFirst ? underpass : elevated);
            merged.mergeFrom(underpassFirst ? elevated : underpass);
            assertEquals(
                "minecraft:stone_bricks",
                merged.placementRecords.get(underside).newBlockId,
                "underside must survive regardless of merge order; underpassFirst=" + underpassFirst);
            assertEquals(RoadSolidLayer.BRIDGE, merged.placementLayers.get(underside));
            assertEquals(
                "minecraft:white_concrete",
                merged.placementRecords.get(pavement).newBlockId);
        }
    }

    @Test
    void mergingRetainingWallAndSlopeExcavationAirIsOrderIndependent() {
        var pos = new BlockPos(8, 71, 0);
        var retaining = new RoadGenerationResult(0);
        retaining.recordPlacementByLayerPriority(
            pos, "minecraft:stone", "minecraft:cobblestone",
            RoadSolidLayer.RETAINING_WALL, RoadSolidMaterialPriority.DEFAULT);
        var clearance = new RoadGenerationResult(0);
        clearance.recordPlacementByLayerPriority(
            pos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            com.plot.plugin.road.pipeline.corridor.ClearancePurpose.SLOPE_EXCAVATION);

        for (boolean retainingFirst : new boolean[]{true, false}) {
            var merged = new RoadGenerationResult(0);
            merged.mergeFrom(retainingFirst ? retaining : clearance);
            merged.mergeFrom(retainingFirst ? clearance : retaining);
            assertEquals(
                "minecraft:cobblestone",
                merged.placementRecords.get(pos).newBlockId,
                "retaining must survive slope excavation air; retainingFirst=" + retainingFirst);
            assertEquals(RoadSolidLayer.RETAINING_WALL, merged.placementLayers.get(pos));
        }
    }

    @Test
    void tunnelInteriorAirBeatsRetainingWallInEitherMergeOrder() {
        var pos = new BlockPos(9, 66, 0);
        var retaining = new RoadGenerationResult(0);
        retaining.recordPlacementByLayerPriority(
            pos, "minecraft:stone", "minecraft:cobblestone",
            RoadSolidLayer.RETAINING_WALL, RoadSolidMaterialPriority.DEFAULT);
        var tunnelAir = new RoadGenerationResult(0);
        tunnelAir.recordPlacementByLayerPriority(
            pos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            com.plot.plugin.road.pipeline.corridor.ClearancePurpose.TUNNEL_INTERIOR);

        for (boolean retainingFirst : new boolean[]{true, false}) {
            var merged = new RoadGenerationResult(0);
            merged.mergeFrom(retainingFirst ? retaining : tunnelAir);
            merged.mergeFrom(retainingFirst ? tunnelAir : retaining);
            assertEquals(
                "minecraft:air",
                merged.placementRecords.get(pos).newBlockId,
                "tunnel interior must not be blocked by retaining; retainingFirst=" + retainingFirst);
            assertEquals(RoadSolidLayer.TUNNEL, merged.placementLayers.get(pos));
        }
    }

    @Test
    void airAirSamePriorityKeepsStrongerClearancePurposeEitherOrder() {
        var pos = new BlockPos(11, 70, 0);
        var slopeAir = new RoadGenerationResult(0);
        slopeAir.recordPlacementByLayerPriority(
            pos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.SLOPE_EXCAVATION);
        var tunnelAir = new RoadGenerationResult(0);
        tunnelAir.recordPlacementByLayerPriority(
            pos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.TUNNEL_INTERIOR);

        for (boolean slopeFirst : new boolean[]{true, false}) {
            var merged = new RoadGenerationResult(0);
            merged.mergeFrom(slopeFirst ? slopeAir : tunnelAir);
            merged.mergeFrom(slopeFirst ? tunnelAir : slopeAir);
            assertEquals("minecraft:air", merged.placementRecords.get(pos).newBlockId);
            assertEquals(
                ClearancePurpose.TUNNEL_INTERIOR,
                merged.placementClearancePurposes.get(pos),
                "AIR↔AIR must keep stronger purpose; slopeFirst=" + slopeFirst);
        }
    }

    @Test
    void mergingRoadSurfaceAndOtherEdgesExcavationIsOrderIndependent() {
        var pos = new BlockPos(2, 76, 0);
        var air = new RoadGenerationResult(0);
        air.recordPlacementByLayerPriority(pos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.TUNNEL_INTERIOR);
        for (var layer : java.util.List.of(RoadSolidLayer.ROAD, RoadSolidLayer.SHOULDER, RoadSolidLayer.BRIDGE)) {
            var surface = new RoadGenerationResult(0);
            surface.recordPlacementByLayerPriority(pos, "minecraft:stone", "minecraft:white_concrete",
                layer, RoadSolidMaterialPriority.DEFAULT);
            for (boolean airFirst : new boolean[]{false, true}) {
                var merged = new RoadGenerationResult(0);
                merged.mergeFrom(airFirst ? air : surface);
                merged.mergeFrom(airFirst ? surface : air);
                assertEquals("minecraft:white_concrete", merged.placementRecords.get(pos).newBlockId);
                assertEquals("minecraft:stone", merged.placementRecords.get(pos).previousBlockId);
                assertEquals(layer, merged.placementLayers.get(pos));
                assertEquals(RoadSolidMaterialPriority.DEFAULT, merged.placementMaterialPriorities.get(pos));
                assertFalse(merged.placementClearancePurposes.containsKey(pos),
                    "surface over AIR must clear clearance purpose; layer=" + layer
                        + " airFirst=" + airFirst);
            }
        }
    }

    @Test
    void roadCoveringAirClearsClearancePurpose() {
        var pos = new BlockPos(4, 70, 0);
        var clearance = new RoadGenerationResult(0);
        clearance.recordPlacementByLayerPriority(
            pos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.GRADE_SEPARATION);
        var road = new RoadGenerationResult(0);
        road.recordPlacementByLayerPriority(
            pos, "minecraft:stone", "minecraft:white_concrete",
            RoadSolidLayer.ROAD, RoadSolidMaterialPriority.DEFAULT);

        var merged = new RoadGenerationResult(0);
        merged.mergeFrom(clearance);
        merged.mergeFrom(road);

        assertEquals("minecraft:white_concrete", merged.placementRecords.get(pos).newBlockId);
        assertEquals(RoadSolidLayer.ROAD, merged.placementLayers.get(pos));
        assertNull(merged.placementClearancePurposes.get(pos),
            "ROAD covering AIR must not keep GRADE_SEPARATION purpose");
    }

    @Test
    void losingAirPurposeDoesNotPolluteWinningSolid() {
        var pos = new BlockPos(5, 66, 0);
        var retaining = new RoadGenerationResult(0);
        retaining.recordPlacementByLayerPriority(
            pos, "minecraft:stone", "minecraft:cobblestone",
            RoadSolidLayer.RETAINING_WALL, RoadSolidMaterialPriority.DEFAULT);
        var losingTunnelAir = new RoadGenerationResult(0);
        // 边坡开挖 AIR 不得抹掉挡墙；用途也不应残留到实体方块上。
        losingTunnelAir.recordPlacementByLayerPriority(
            pos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.SLOPE_EXCAVATION);

        var merged = new RoadGenerationResult(0);
        merged.mergeFrom(retaining);
        merged.mergeFrom(losingTunnelAir);

        assertEquals("minecraft:cobblestone", merged.placementRecords.get(pos).newBlockId);
        assertEquals(RoadSolidLayer.RETAINING_WALL, merged.placementLayers.get(pos));
        assertFalse(merged.placementClearancePurposes.containsKey(pos),
            "losing AIR request must not leave clearance purpose on winning solid");
    }

    @Test
    void multiEdgeMergeKeepsWinningBlockAndClearancePurposeAligned() {
        var slopePos = new BlockPos(6, 71, 0);
        var tunnelPos = new BlockPos(7, 66, 0);

        var slopeEdge = new RoadGenerationResult(0);
        slopeEdge.recordPlacementByLayerPriority(
            slopePos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.SLOPE_EXCAVATION);
        slopeEdge.recordPlacementByLayerPriority(
            slopePos, "minecraft:stone", "minecraft:cobblestone",
            RoadSolidLayer.RETAINING_WALL, RoadSolidMaterialPriority.DEFAULT);
        slopeEdge.recordPlacementByLayerPriority(
            tunnelPos, "minecraft:stone", "minecraft:cobblestone",
            RoadSolidLayer.RETAINING_WALL, RoadSolidMaterialPriority.DEFAULT);

        var tunnelEdge = new RoadGenerationResult(0);
        tunnelEdge.recordPlacementByLayerPriority(
            tunnelPos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.TUNNEL_INTERIOR);
        // 失败的边坡开挖 AIR：不得抹掉挡墙，也不得留下用途残留。
        tunnelEdge.recordPlacementByLayerPriority(
            slopePos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.SLOPE_EXCAVATION);

        for (boolean slopeFirst : new boolean[]{true, false}) {
            var merged = new RoadGenerationResult(0);
            merged.mergeFrom(slopeFirst ? slopeEdge : tunnelEdge);
            merged.mergeFrom(slopeFirst ? tunnelEdge : slopeEdge);

            assertEquals("minecraft:cobblestone",
                merged.placementRecords.get(slopePos).newBlockId,
                "legal retaining survives; slopeFirst=" + slopeFirst);
            assertFalse(merged.placementClearancePurposes.containsKey(slopePos),
                "retaining cell must not keep clearance purpose; slopeFirst=" + slopeFirst);

            assertEquals("minecraft:air",
                merged.placementRecords.get(tunnelPos).newBlockId,
                "tunnel interior wins; slopeFirst=" + slopeFirst);
            assertEquals(ClearancePurpose.TUNNEL_INTERIOR,
                merged.placementClearancePurposes.get(tunnelPos),
                "winning AIR purpose must stay TUNNEL_INTERIOR; slopeFirst=" + slopeFirst);
        }
    }

    @Test
    void recordIfAbsentKeepsFirstClaim() {
        Map<BlockPos, BlockRecord> records = new LinkedHashMap<>();
        BlockPos pos = new BlockPos(1, 64, 2);

        RoadPlacementRecorder.recordIfAbsent(records, pos, "minecraft:grass_block", "minecraft:stone");
        RoadPlacementRecorder.recordIfAbsent(records, pos, "minecraft:dirt", "minecraft:gravel");

        assertEquals(1, records.size());
        assertEquals("minecraft:grass_block", records.get(pos).previousBlockId);
        assertEquals("minecraft:stone", records.get(pos).newBlockId);
    }

    @Test
    void recordOverridePreservesOriginalPreviousBlockId() {
        Map<BlockPos, BlockRecord> records = new LinkedHashMap<>();
        BlockPos pos = new BlockPos(4, 65, 6);

        RoadPlacementRecorder.recordIfAbsent(records, pos, "minecraft:grass_block", "minecraft:stone");
        RoadPlacementRecorder.recordOverride(records, pos, "minecraft:dirt", "minecraft:black_concrete");

        assertEquals("minecraft:grass_block", records.get(pos).previousBlockId);
        assertEquals("minecraft:black_concrete", records.get(pos).newBlockId);
    }

    @Test
    void mergeFromUsesFirstClaimForOverlappingPlacements() {
        RoadGenerationResult first = new RoadGenerationResult(0);
        RoadGenerationResult second = new RoadGenerationResult(0);
        BlockPos pos = new BlockPos(2, 64, 3);
        first.recordPlacementIfAbsent(pos, "minecraft:grass_block", "minecraft:stone");
        second.recordPlacementIfAbsent(pos, "minecraft:dirt", "minecraft:gravel");

        RoadGenerationResult aggregate = new RoadGenerationResult(0);
        aggregate.mergeFrom(first);
        aggregate.mergeFrom(second);

        assertEquals(1, aggregate.placementRecords.size());
        assertEquals("minecraft:stone", aggregate.placementRecords.get(pos).newBlockId);
        assertEquals("minecraft:grass_block", aggregate.placementRecords.get(pos).previousBlockId);
    }

    @Test
    void mergeFromKeepsCarriagewayExpectationWhenLaterShoulderLosesPlacement() {
        BlockPos pos = new BlockPos(8, 72, 4);
        RoadGenerationResult road = new RoadGenerationResult(0);
        road.recordExpectedRoadSurface(new ExpectedRoadSurface(
            pos, "minecraft:white_concrete", RoadSolidLayer.ROAD, "a"));
        road.recordPlacementOverride(pos, "minecraft:air", "minecraft:white_concrete");
        road.placementLayers.put(pos, RoadSolidLayer.ROAD);

        RoadGenerationResult shoulder = new RoadGenerationResult(0);
        shoulder.recordExpectedRoadSurface(new ExpectedRoadSurface(
            pos, "minecraft:coarse_dirt", RoadSolidLayer.SHOULDER, "b"));
        shoulder.recordPlacementOverride(pos, "minecraft:air", "minecraft:coarse_dirt");
        shoulder.placementLayers.put(pos, RoadSolidLayer.SHOULDER);

        RoadGenerationResult aggregate = new RoadGenerationResult(0);
        aggregate.mergeFrom(road);
        aggregate.mergeFrom(shoulder);

        assertEquals(RoadSolidLayer.ROAD, aggregate.placementLayers.get(pos));
        assertEquals(RoadSolidLayer.ROAD, aggregate.expectedRoadSurfaces.get(pos).layer());
        FinalPlacementAcceptanceValidator.Report report =
            FinalPlacementAcceptanceValidator.validate(aggregate);
        assertEquals(0, report.missingRoadSurfaceCount());
        assertEquals(0, report.wrongElevationOrMaterialCount());
    }

    @Test
    void mergeFromKeepsFirstClaimExpectationForSameLayerDifferentMaterial() {
        BlockPos pos = new BlockPos(11, 64, 2);
        RoadGenerationResult first = new RoadGenerationResult(0);
        first.recordExpectedRoadSurface(new ExpectedRoadSurface(
            pos, "minecraft:black_concrete", RoadSolidLayer.ROAD, "a"));
        first.recordPlacementOverride(pos, "minecraft:air", "minecraft:black_concrete");
        first.placementLayers.put(pos, RoadSolidLayer.ROAD);

        RoadGenerationResult second = new RoadGenerationResult(0);
        second.recordExpectedRoadSurface(new ExpectedRoadSurface(
            pos, "minecraft:stone", RoadSolidLayer.ROAD, "b"));
        second.recordPlacementOverride(pos, "minecraft:air", "minecraft:stone");
        second.placementLayers.put(pos, RoadSolidLayer.ROAD);

        RoadGenerationResult aggregate = new RoadGenerationResult(0);
        aggregate.mergeFrom(first);
        aggregate.mergeFrom(second);

        assertEquals("minecraft:black_concrete", aggregate.placementRecords.get(pos).newBlockId);
        assertEquals("minecraft:black_concrete",
            aggregate.expectedRoadSurfaces.get(pos).materialId());
        FinalPlacementAcceptanceValidator.Report report =
            FinalPlacementAcceptanceValidator.validate(aggregate);
        assertEquals(0, report.missingRoadSurfaceCount());
        assertEquals(0, report.wrongMaterialOrLayerCount());
        assertFalse(report.hasBlockingIssues());
    }

    @Test
    void mergeFromDoesNotAttachLosingCandidateOverlayAuthByMaterialMatch() {
        // FVD02: same white_concrete material, different owners — loser must not overwrite winner auth.
        BlockPos pos = new BlockPos(4, 64, 9);
        RoadGenerationResult first = new RoadGenerationResult(0);
        first.recordExpectedRoadSurface(new ExpectedRoadSurface(
            pos, "minecraft:stone", RoadSolidLayer.ROAD, "edge-a"));
        first.recordPlacementByLayerPriority(
            pos, "minecraft:air", "minecraft:white_concrete",
            RoadSolidLayer.MARKING, RoadSolidMaterialPriority.DEFAULT, null,
            new com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization(
                pos, RoadSolidLayer.MARKING, "minecraft:white_concrete",
                "edge-a", RoadSolidLayer.ROAD, "edge-a"));

        RoadGenerationResult second = new RoadGenerationResult(0);
        second.recordExpectedRoadSurface(new ExpectedRoadSurface(
            pos, "minecraft:stone", RoadSolidLayer.ROAD, "edge-b"));
        second.recordPlacementByLayerPriority(
            pos, "minecraft:air", "minecraft:white_concrete",
            RoadSolidLayer.MARKING, RoadSolidMaterialPriority.DEFAULT, null,
            new com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization(
                pos, RoadSolidLayer.MARKING, "minecraft:white_concrete",
                "edge-b", RoadSolidLayer.ROAD, "edge-b"));

        RoadGenerationResult aggregate = new RoadGenerationResult(0);
        aggregate.mergeFrom(first);
        aggregate.mergeFrom(second);

        assertEquals("edge-a", aggregate.surfaceOverlayAuthorizationAt(pos).ownerId());
        assertEquals("edge-a", aggregate.expectedRoadSurfaces.get(pos).roadId());

        RoadGenerationResult reverse = new RoadGenerationResult(0);
        reverse.mergeFrom(second);
        reverse.mergeFrom(first);
        assertEquals("edge-b", reverse.surfaceOverlayAuthorizationAt(pos).ownerId());
    }

    @Test
    void mergeFromCopiesWinningClearanceRecordAndMetadataTogether() {
        RoadGenerationResult first = new RoadGenerationResult(0);
        RoadGenerationResult second = new RoadGenerationResult(0);
        BlockPos pos = new BlockPos(2, 66, 3);
        first.recordPlacementIfAbsent(pos, "minecraft:stone", "minecraft:stone_bricks");
        first.placementLayers.put(pos, RoadSolidLayer.TUNNEL);
        first.placementMaterialPriorities.put(pos, RoadSolidMaterialPriority.STRUCTURAL);
        second.recordPlacementIfAbsent(pos, "minecraft:dirt", "minecraft:air");
        second.placementLayers.put(pos, RoadSolidLayer.TUNNEL);
        second.placementMaterialPriorities.put(pos, RoadSolidMaterialPriority.CLEARANCE);

        RoadGenerationResult aggregate = new RoadGenerationResult(0);
        aggregate.mergeFrom(first);
        aggregate.mergeFrom(second);

        assertEquals("minecraft:air", aggregate.placementRecords.get(pos).newBlockId);
        assertEquals(RoadSolidLayer.TUNNEL, aggregate.placementLayers.get(pos));
        assertEquals(RoadSolidMaterialPriority.CLEARANCE, aggregate.placementMaterialPriorities.get(pos));
    }

    @Test
    void recordByLayerPriorityOverridesExistingRecordWhenLayerMissing() {
        Map<BlockPos, BlockRecord> records = new LinkedHashMap<>();
        Map<BlockPos, RoadSolidLayer> layers = new LinkedHashMap<>();
        Map<BlockPos, Integer> materialPriorities = new LinkedHashMap<>();
        BlockPos pos = new BlockPos(0, 66, 0);
        records.put(pos, new BlockRecord(pos, "minecraft:stone", "minecraft:stone_bricks"));

        RoadPlacementRecorder.recordByLayerPriority(
            records, layers, materialPriorities, pos, "minecraft:stone",
            "minecraft:air", RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.CLEARANCE);

        assertEquals("minecraft:air", records.get(pos).newBlockId);
        assertEquals(RoadSolidLayer.TUNNEL, layers.get(pos));
        assertEquals(RoadSolidMaterialPriority.CLEARANCE, materialPriorities.get(pos));
    }

    @Test
    void clearanceAirOverridesMergedTunnelLining() {
        RoadGenerationResult aggregate = new RoadGenerationResult(0);
        BlockPos pos = new BlockPos(0, 66, 0);
        RoadGenerationResult edge = new RoadGenerationResult(0);
        edge.recordPlacementOverride(pos, "minecraft:stone", "minecraft:stone_bricks");
        edge.placementLayers.put(pos, RoadSolidLayer.TUNNEL);
        edge.placementMaterialPriorities.put(pos, RoadSolidMaterialPriority.STRUCTURAL);
        aggregate.mergeFrom(edge);

        RoadSolidModel solids = new RoadSolidModel();
        solids.add(
            new com.plot.api.geometry.Vec2d(0, 0),
            66,
            RoadSolidLayer.TUNNEL,
            "minecraft:air",
            RoadSolidMaterialPriority.CLEARANCE);
        RoadVoxelRasterizer.flushJunctionSolids(
            aggregate,
            solids,
            null,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance(),
            "minecraft:stone",
            "minecraft:stone",
            "minecraft:white_concrete");

        assertEquals("minecraft:air", aggregate.placementRecords.get(pos).newBlockId);
        assertEquals(RoadSolidLayer.TUNNEL, aggregate.placementLayers.get(pos));
    }

    @Test
    void recordByLayerPriorityOverridesLowerLayerAndMaterialPriority() {
        Map<BlockPos, BlockRecord> records = new LinkedHashMap<>();
        Map<BlockPos, RoadSolidLayer> layers = new LinkedHashMap<>();
        Map<BlockPos, Integer> materialPriorities = new LinkedHashMap<>();
        BlockPos pos = new BlockPos(0, 64, 0);

        RoadPlacementRecorder.recordByLayerPriority(
            records, layers, materialPriorities, pos, "minecraft:grass_block",
            "minecraft:stone", RoadSolidLayer.ROAD, RoadSolidMaterialPriority.DEFAULT);
        RoadPlacementRecorder.recordByLayerPriority(
            records, layers, materialPriorities, pos, "minecraft:dirt",
            "minecraft:air", RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR);
        RoadPlacementRecorder.recordByLayerPriority(
            records, layers, materialPriorities, pos, "minecraft:dirt",
            "minecraft:sea_lantern", RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.DECORATIVE);

        assertEquals("minecraft:sea_lantern", records.get(pos).newBlockId);
        assertEquals(RoadSolidLayer.TUNNEL, layers.get(pos));
    }

    @Test
    void retainingWallBeatsSlopeClearanceAirEitherOrder() {
        Map<BlockPos, BlockRecord> records = new LinkedHashMap<>();
        Map<BlockPos, RoadSolidLayer> layers = new LinkedHashMap<>();
        Map<BlockPos, Integer> materialPriorities = new LinkedHashMap<>();
        Map<BlockPos, com.plot.plugin.road.pipeline.corridor.ClearancePurpose> purposes =
            new LinkedHashMap<>();
        BlockPos pos = new BlockPos(5, 71, 0);

        RoadPlacementRecorder.recordByLayerPriority(
            records, layers, materialPriorities, purposes, pos, "minecraft:stone",
            "minecraft:air", RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            com.plot.plugin.road.pipeline.corridor.ClearancePurpose.SLOPE_EXCAVATION);
        RoadPlacementRecorder.recordByLayerPriority(
            records, layers, materialPriorities, purposes, pos, "minecraft:stone",
            "minecraft:cobblestone", RoadSolidLayer.RETAINING_WALL, RoadSolidMaterialPriority.DEFAULT,
            null);

        assertEquals("minecraft:cobblestone", records.get(pos).newBlockId);
        assertEquals(RoadSolidLayer.RETAINING_WALL, layers.get(pos));

        RoadPlacementRecorder.recordByLayerPriority(
            records, layers, materialPriorities, purposes, pos, "minecraft:stone",
            "minecraft:air", RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            com.plot.plugin.road.pipeline.corridor.ClearancePurpose.SLOPE_EXCAVATION);
        assertEquals("minecraft:cobblestone", records.get(pos).newBlockId,
            "later slope excavation AIR must not erase retaining wall");
    }

    @Test
    void flushJunctionSolidsAppliesLayerMaterialOverrides() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        RoadSolidModel solids = new RoadSolidModel();
        solids.add(new com.plot.api.geometry.Vec2d(0, 0), 64, RoadSolidLayer.ROAD);
        solids.add(new com.plot.api.geometry.Vec2d(1, 0), 64, RoadSolidLayer.SIDEWALK);
        solids.add(new com.plot.api.geometry.Vec2d(2, 0), 64, RoadSolidLayer.MARKING);

        RoadVoxelRasterizer.flushJunctionSolids(result, solids, null, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance(), "minecraft:stone", "minecraft:oak_planks", "minecraft:white_concrete");

        assertEquals(2, result.roadBlocks.size());
        assertEquals(1, result.sidewalkBlocks.size());
        assertEquals(3, result.placementRecords.size());
        assertEquals("minecraft:stone", result.placementRecords.get(new BlockPos(0, 64, 0)).newBlockId);
        assertEquals("minecraft:oak_planks", result.placementRecords.get(new BlockPos(1, 64, 0)).newBlockId);
        assertEquals("minecraft:white_concrete", result.placementRecords.get(new BlockPos(2, 64, 0)).newBlockId);
    }
}
