package com.plot.plugin.road.pipeline.corridor;

import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class TunnelFinalVoxelValidatorTest {

    @Test
    void unclearedTunnelCavityCountsExpectedCellsWithTerrainObstruction() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos cavity = new BlockPos(10, 66, 0);
        result.recordExpectedTunnelCavity(cavity);
        result.recordPlacementByLayerPriority(
            cavity, "minecraft:coal_ore", "minecraft:coal_ore",
            RoadSolidLayer.SUBGRADE, RoadSolidMaterialPriority.DEFAULT);

        var terrain = new com.plot.core.terrain.TerrainSampler() {
            @Override
            public int sampleSurfaceY(com.plot.api.geometry.Vec2d planPoint) {
                return 80;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return true;
            }

            @Override
            public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
                return true;
            }
        };

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, terrain);
        assertEquals(1, report.unclearedTunnelCavityCount());
        assertEquals(0, report.floatingTunnelLightCount());
    }

    @Test
    void solidOverwriteRemovingPurposeStillCountsExpectedCavity() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos cavity = new BlockPos(14, 66, 0);
        result.recordExpectedTunnelCavity(cavity);
        // Plan air with purpose, then solid wins and purpose is deleted — mirrors recorder behavior.
        result.recordPlacementByLayerPriority(
            cavity, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.TUNNEL_INTERIOR);
        // Same layer, higher material priority solid — recorder drops clearance purpose.
        result.recordPlacementByLayerPriority(
            cavity, "minecraft:air", "minecraft:coal_ore",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.STRUCTURAL);
        assertEquals(null, result.placementClearancePurposes.get(cavity),
            "purpose must be gone after solid overwrite");
        // Purpose-map blindness: expected cavity + non-tunnel solid, no purpose entry.
        RoadGenerationResult blocked = new RoadGenerationResult(0);
        BlockPos rock = new BlockPos(16, 66, 0);
        blocked.recordExpectedTunnelCavity(rock);
        blocked.recordPlacementOverride(rock, "minecraft:stone", "minecraft:coal_ore");
        blocked.placementLayers.put(rock, RoadSolidLayer.SUBGRADE);
        blocked.placementMaterialPriorities.put(rock, RoadSolidMaterialPriority.DEFAULT);
        var terrain = new com.plot.core.terrain.TerrainSampler() {
            @Override
            public int sampleSurfaceY(com.plot.api.geometry.Vec2d planPoint) {
                return 80;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return true;
            }

            @Override
            public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
                return true;
            }
        };
        assertEquals(1, TunnelFinalVoxelValidator.validate(blocked, terrain).unclearedTunnelCavityCount(),
            "expected cavity must detect blockage without purpose-map entry");
    }

    @Test
    void clearedTunnelAirIsNotCounted() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos cavity = new BlockPos(11, 66, 0);
        result.recordExpectedTunnelCavity(cavity);
        result.recordPlacementByLayerPriority(
            cavity, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.TUNNEL_INTERIOR);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(0, report.unclearedTunnelCavityCount());
    }

    @Test
    void missingLiningCountsExpectedShellWithoutSolid() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos lining = new BlockPos(15, 67, 3);
        result.recordExpectedTunnelLining(lining);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(1, report.missingTunnelLiningCount());
    }

    @Test
    void missingLiningIgnoresAuthorizedCavityOpenedByConnectivity() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos opened = new BlockPos(18, 67, 0);
        result.recordExpectedTunnelLining(opened);
        result.recordExpectedTunnelCavity(opened);
        result.recordPlacementByLayerPriority(
            opened, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR,
            ClearancePurpose.TUNNEL_INTERIOR);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(0, report.missingTunnelLiningCount(),
            "connectivity-opened cavity must not count as missing lining");
        assertEquals(0, report.unclearedTunnelCavityCount());
    }

    @Test
    void missingLiningCountsUnauthorizedTunnelAirWithoutCavityExpectation() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos opened = new BlockPos(19, 67, 0);
        result.recordExpectedTunnelLining(opened);
        // Placement without ClearancePurpose: no cavity adoption, bare TUNNEL air (FVB03).
        result.recordPlacementOverride(opened, "minecraft:stone", "minecraft:air");
        result.placementLayers.put(opened, RoadSolidLayer.TUNNEL);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(1, report.missingTunnelLiningCount(),
            "TUNNEL-layer air without design cavity must count as lining hole");
    }

    @Test
    void missingLiningExactCountsGapEvenWhenNeighborHasLining() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos missing = new BlockPos(20, 70, 0);
        BlockPos neighbor = missing.east();
        result.recordExpectedTunnelLining(missing);
        result.recordPlacementByLayerPriority(
            neighbor, "minecraft:stone", "minecraft:stone_bricks",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.STRUCTURAL);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(1, report.missingTunnelLiningCount(),
            "adjacent lining must not fulfill the missing expected cell");
        assertEquals(1, report.missingTunnelLiningToleratedCount(),
            "neighbor coverage is diagnostic only");
    }

    @Test
    void bareGuardrailInsideExpectedCavityCountsAsUncleared() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos cavity = new BlockPos(23, 66, 0);
        result.recordExpectedTunnelCavity(cavity);
        result.recordPlacementOverride(cavity, "minecraft:air", "minecraft:cobblestone_wall");
        result.placementLayers.put(cavity, RoadSolidLayer.GUARDRAIL);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(1, report.unclearedTunnelCavityCount(),
            "guardrail without design surface ownership must not auto-exempt cavity");
    }

    @Test
    void guardrailOnExpectedEdgeSurfaceInsideCavityIsNotUncleared() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos cavity = new BlockPos(24, 66, 0);
        result.recordExpectedTunnelCavity(cavity);
        result.recordExpectedRoadSurface(new ExpectedRoadSurface(
            cavity, "minecraft:oak_planks", RoadSolidLayer.SIDEWALK, "edge"));
        result.recordPlacementOverride(cavity, "minecraft:air", "minecraft:cobblestone_wall");
        result.placementLayers.put(cavity, RoadSolidLayer.GUARDRAIL);

        assertEquals(0, TunnelFinalVoxelValidator.validate(result, null).unclearedTunnelCavityCount(),
            "guardrail overlay on designed edge surface is authorized");
    }

    @Test
    void plazaRoadWithExpectedSurfaceInsideCavityIsNotUncleared() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos cavity = new BlockPos(25, 66, 0);
        result.recordExpectedTunnelCavity(cavity);
        result.recordExpectedRoadSurface(new ExpectedRoadSurface(
            cavity, "minecraft:stone", RoadSolidLayer.ROAD, "plaza"));
        result.recordPlacementOverride(cavity, "minecraft:air", "minecraft:stone");
        result.placementLayers.put(cavity, RoadSolidLayer.ROAD);

        assertEquals(0, TunnelFinalVoxelValidator.validate(result, null).unclearedTunnelCavityCount());
    }

    @Test
    void plazaRoadWithoutExpectedSurfaceInsideCavityCountsAsUncleared() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos cavity = new BlockPos(26, 66, 0);
        result.recordExpectedTunnelCavity(cavity);
        result.recordPlacementOverride(cavity, "minecraft:air", "minecraft:stone");
        result.placementLayers.put(cavity, RoadSolidLayer.ROAD);

        assertEquals(1, TunnelFinalVoxelValidator.validate(result, null).unclearedTunnelCavityCount(),
            "ROAD layer alone must not exempt cavity without design expectation");
    }

    /**
     * B02：护栏常在 deckY+level，路面期望在 deckY。同柱同 XZ 不同高度时，
     * 当前洞腔授权只看护栏格是否有期望——不得回退为纯图层豁免。
     * 真实桥隧连接场景若误报，应复用生成阶段位置约束再定点修。
     */
    @Test
    void guardrailAboveDeckExpectationIsNotAuthorizedByLowerSurfaceAlone() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos deck = new BlockPos(27, 64, 0);
        BlockPos rail = new BlockPos(27, 65, 0); // BridgeGuardrailGenerator: deckY + level
        result.recordExpectedTunnelCavity(rail);
        result.recordExpectedRoadSurface(new ExpectedRoadSurface(
            deck, "minecraft:stone", RoadSolidLayer.ROAD, "deck"));
        result.recordPlacementOverride(rail, "minecraft:air", "minecraft:oak_fence");
        result.placementLayers.put(rail, RoadSolidLayer.GUARDRAIL);

        assertEquals(1, TunnelFinalVoxelValidator.validate(result, null).unclearedTunnelCavityCount(),
            "guardrail Y must not inherit authorization from pavement expectation at deckY");
    }

    @Test
    void unauthorizedLiningInsideExpectedCavityCountsAsUncleared() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos cavity = new BlockPos(21, 66, 0);
        result.recordExpectedTunnelCavity(cavity);
        // Structural lining in cavity without being expected lining → intrusion.
        result.recordPlacementByLayerPriority(
            cavity, "minecraft:air", "minecraft:stone_bricks",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.STRUCTURAL);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(1, report.unclearedTunnelCavityCount(),
            "lining that is not an authorized expected lining must block the cavity");
    }

    @Test
    void authorizedExpectedLiningInsideCavityIsNotUncleared() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos pos = new BlockPos(22, 66, 0);
        result.recordExpectedTunnelCavity(pos);
        result.recordExpectedTunnelLining(pos);
        result.recordPlacementByLayerPriority(
            pos, "minecraft:air", "minecraft:stone_bricks",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.STRUCTURAL);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(0, report.unclearedTunnelCavityCount());
        assertEquals(0, report.missingTunnelLiningCount());
    }

    @Test
    void aggregateRevalidationTreatsPlazaOverwriteAsOccupiedNotMissingHole() {
        RoadGenerationResult tunnelEdge = new RoadGenerationResult(0);
        BlockPos lining = new BlockPos(30, 67, 0);
        tunnelEdge.recordExpectedTunnelLining(lining);
        tunnelEdge.recordPlacementByLayerPriority(
            lining, "minecraft:stone", "minecraft:stone_bricks",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.STRUCTURAL);
        assertEquals(0, TunnelFinalVoxelValidator.validate(tunnelEdge, null).missingTunnelLiningCount());

        RoadGenerationResult aggregate = new RoadGenerationResult(0);
        aggregate.mergeFrom(tunnelEdge);
        // A planned plaza surface can replace shell.
        aggregate.recordExpectedRoadSurface(new ExpectedRoadSurface(
            lining, "minecraft:oak_planks", RoadSolidLayer.ROAD, "plaza"));
        aggregate.recordPlacementOverride(lining, "minecraft:stone_bricks", "minecraft:oak_planks");
        aggregate.placementLayers.put(lining, RoadSolidLayer.ROAD);
        aggregate.placementMaterialPriorities.put(lining, RoadSolidMaterialPriority.DEFAULT);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(aggregate, null);
        assertEquals(0, report.missingTunnelLiningCount(),
            "non-air plaza overwrite must not inflate missingTunnelLiningCount");
    }

    @Test
    void clearanceCompetitionCannotRevokeIndependentLiningDesign() {
        for (ClearancePurpose purpose : java.util.List.of(
                ClearancePurpose.SLOPE_EXCAVATION, ClearancePurpose.TUNNEL_INTERIOR)) {
            RoadGenerationResult result = new RoadGenerationResult(0);
            BlockPos pos = new BlockPos(3, 68, 1);
            result.recordExpectedTunnelLining(pos);
            result.recordPlacementByLayerPriority(pos, "minecraft:stone_bricks", "minecraft:air",
                RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.CLEARANCE, purpose);
            assertTrue(result.expectedTunnelLining.contains(pos));
            assertFalse(result.expectedTunnelCavity.contains(pos));
            assertEquals(1, TunnelFinalVoxelValidator.validate(result, null).missingTunnelLiningCount());
        }
    }

    @Test
    void roadLayerAloneCannotReplaceLiningButDesignedConnectionCan() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos pos = new BlockPos(3, 68, 1);
        result.recordExpectedTunnelLining(pos);
        result.recordPlacementByLayerPriority(pos, "minecraft:stone_bricks", "minecraft:stone",
            RoadSolidLayer.ROAD, RoadSolidMaterialPriority.DEFAULT);
        assertEquals(1, TunnelFinalVoxelValidator.validate(result, null).missingTunnelLiningCount());
        result.recordExpectedTunnelCavity(pos);
        result.recordPlacementByLayerPriority(pos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.CLEARANCE, ClearancePurpose.TUNNEL_INTERIOR);
        assertEquals(0, TunnelFinalVoxelValidator.validate(result, null).missingTunnelLiningCount());
    }

    @Test
    void trueLiningHoleWithNoPlacementStillCounts() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos lining = new BlockPos(31, 67, 0);
        result.recordExpectedTunnelLining(lining);

        assertEquals(1, TunnelFinalVoxelValidator.validate(result, null).missingTunnelLiningCount());
    }

    @Test
    void floatingLightWithoutAdjacentLiningIsCounted() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos light = new BlockPos(12, 70, 0);
        result.recordPlacementByLayerPriority(
            light, "minecraft:air", "minecraft:lantern",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.DECORATIVE);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(1, report.floatingTunnelLightCount());
    }

    @Test
    void lanternWithOnlySideLiningIsFloating() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos light = new BlockPos(13, 70, 0);
        BlockPos lining = light.west();
        result.recordPlacementByLayerPriority(
            lining, "minecraft:stone", "minecraft:cobblestone",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.STRUCTURAL);
        result.recordPlacementByLayerPriority(
            light, "minecraft:air", "minecraft:lantern",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.DECORATIVE);

        TunnelFinalVoxelValidator.Report report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(1, report.floatingTunnelLightCount(),
            "ordinary lantern cannot mount on a side-only neighbor");
    }

    @Test
    void lanternHangingFromLiningAboveIsNotFloating() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos light = new BlockPos(13, 70, 1);
        BlockPos lining = light.up();
        result.recordPlacementByLayerPriority(
            lining, "minecraft:stone", "minecraft:cobblestone",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.STRUCTURAL);
        result.recordPlacementByLayerPriority(
            light, "minecraft:air", "minecraft:lantern",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.DECORATIVE);

        assertEquals(0, TunnelFinalVoxelValidator.validate(result, null).floatingTunnelLightCount());
    }

    @Test
    void lanternSittingOnLiningBelowIsNotFloating() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos light = new BlockPos(13, 70, 2);
        BlockPos lining = light.down();
        result.recordPlacementByLayerPriority(
            lining, "minecraft:stone", "minecraft:cobblestone",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.STRUCTURAL);
        result.recordPlacementByLayerPriority(
            light, "minecraft:air", "minecraft:lantern",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.DECORATIVE);

        assertEquals(0, TunnelFinalVoxelValidator.validate(result, null).floatingTunnelLightCount());
    }

    @Test
    void lanternSideMountedOnGuardrailIsFloating() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos light = new BlockPos(14, 70, 0);
        BlockPos rail = light.west();
        result.recordPlacementOverride(rail, "minecraft:air", "minecraft:cobblestone_wall");
        result.placementLayers.put(rail, RoadSolidLayer.GUARDRAIL);
        result.recordPlacementByLayerPriority(
            light, "minecraft:air", "minecraft:lantern",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.DECORATIVE);

        assertEquals(1, TunnelFinalVoxelValidator.validate(result, null).floatingTunnelLightCount(),
            "side-only guardrail is not a valid ordinary lantern mount");
    }

    @Test
    void embeddedGlowstoneWithSideLiningIsNotFloating() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos light = new BlockPos(15, 70, 0);
        BlockPos lining = light.west();
        result.recordPlacementByLayerPriority(
            lining, "minecraft:stone", "minecraft:cobblestone",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.STRUCTURAL);
        result.recordPlacementByLayerPriority(
            light, "minecraft:air", "minecraft:glowstone",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.DECORATIVE);

        assertEquals(0, TunnelFinalVoxelValidator.validate(result, null).floatingTunnelLightCount(),
            "embedded glow materials may use side lining contact");
    }
}
