package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.golden.RoadGoldenHarness;
import com.plot.plugin.road.golden.RoadGoldenScenario;
import com.plot.plugin.road.golden.RoadGoldenScenarioFactory;
import com.plot.plugin.road.model.JunctionMarkingSetting;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator;
import com.plot.plugin.road.pipeline.corridor.UnderpassPavementSealPass;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.plugin.road.solid.RoadVoxelRasterizer;
import com.plot.plugin.road.terrain.RoadTerrainStyle;
import com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign;
import com.plot.plugin.road.tunnel.TunnelLightMount;
import com.plot.plugin.road.tunnel.TunnelLightMountRules;
import com.plot.plugin.road.tunnel.TunnelLightingMode;
import com.plot.plugin.road.tunnel.TunnelShape;
import com.plot.plugin.road.tunnel.TunnelStyle;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.5.3.4 — Tunnel Facility Joint Acceptance (TFA01–TFA07).
 */
class Phase2534TunnelFacilityJointAcceptanceTest {

    // -------------------------------------------------------------------------
    // TFA01: Embedded tunnel lights & lining design basis
    // -------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"minecraft:sea_lantern", "minecraft:glowstone"})
    void embeddedTunnelLightsPlaceCleanlyWithoutMissingLiningFalsePositives(String lightMaterial) {
        var scenario = straightMountainTunnel("P2534-embedded-" + lightMaterial, 60, 88, 64, config -> {
            TunnelStyle style = config.getTunnelStyle().copy();
            style.setLightMount(TunnelLightMount.EMBEDDED);
            style.setLightingMode(TunnelLightingMode.CEILING_BAND);
            style.setLightSpacing(6);
            style.setLightMaterial(lightMaterial);
            config.setTunnelStyle(style);
        });
        var result = RoadGoldenHarness.run(scenario).preview().aggregate();

        var embeddedLights = result.placementRecords.entrySet().stream()
            .filter(e -> result.placementLayers.get(e.getKey()) == RoadSolidLayer.TUNNEL
                && lightMaterial.equals(e.getValue().newBlockId))
            .map(java.util.Map.Entry::getKey)
            .toList();
        assertFalse(embeddedLights.isEmpty(), "EMBEDDED light must actually place in tunnel: " + lightMaterial);
        for (BlockPos pos : embeddedLights) {
            var design = result.embeddedTunnelLightDesigns.get(pos);
            assertNotNull(design, "EMBEDDED light must retain explicit design authorization at " + pos);
            assertTrue(design.matchesPlacedMaterial(lightMaterial),
                "EMBEDDED light design must bind placed light material at " + pos);
        }

        var report = TunnelFinalVoxelValidator.validate(result, scenario.terrain());
        assertEquals(0, report.missingTunnelLiningCount(),
            "legal EMBEDDED lights must not be counted as missing lining: " + report);
        assertEquals(0, report.floatingTunnelLightCount(),
            "legal EMBEDDED lights must not be counted as floating: " + report);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));

        // TFB03 negative check 1: replacing an authorized embedded light slot with a DIFFERENT decorative
        // material must fail material matching and be flagged as missing lining.
        BlockPos firstEmbedded = embeddedLights.getFirst();
        result.recordPlacementOverride(firstEmbedded, "minecraft:stone", "minecraft:red_wool");
        result.placementLayers.put(firstEmbedded, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(firstEmbedded, RoadSolidMaterialPriority.DECORATIVE);
        var wrongLightMaterial = TunnelFinalVoxelValidator.validate(result, scenario.terrain());
        assertTrue(wrongLightMaterial.missingTunnelLiningCount() >= 1,
            "wrong DECORATIVE material in an embedded light slot must be caught as missing lining");
        // Restore firstEmbedded before next negative check.
        result.recordPlacementOverride(firstEmbedded, "minecraft:stone", lightMaterial);

        // Negative check 2: an arbitrary un-registered DECORATIVE block in expectedTunnelLining
        // MUST still be caught as missing lining (not blindly exempted).
        BlockPos plainLining = result.expectedTunnelLining.stream()
            .filter(pos -> !result.embeddedTunnelLightDesigns.containsKey(pos))
            .filter(pos -> !result.expectedTunnelCavity.contains(pos))
            .filter(pos -> !result.expectedRoadSurfaces.containsKey(pos))
            .findFirst()
            .orElseThrow();
        result.recordPlacementOverride(plainLining, "minecraft:stone", "minecraft:red_wool");
        result.placementLayers.put(plainLining, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(plainLining, RoadSolidMaterialPriority.DECORATIVE);
        var tampered = TunnelFinalVoxelValidator.validate(result, scenario.terrain());
        assertTrue(tampered.missingTunnelLiningCount() >= 1,
            "arbitrary DECORATIVE block without embedded design basis must still flag missing lining");
    }

    @Test
    void togglingTunnelLightsKeepsStructureConsistentExceptEmbeddedReplacements() {
        var litScenario = straightMountainTunnel("P2534-lit", 48, 86, 64, config -> {
            TunnelStyle style = config.getTunnelStyle().copy();
            style.setLightMount(TunnelLightMount.EMBEDDED);
            style.setLightingMode(TunnelLightingMode.CEILING_BAND);
            style.setLightSpacing(6);
            style.setLightMaterial("minecraft:sea_lantern");
            config.setTunnelStyle(style);
        });
        var darkScenario = straightMountainTunnel("P2534-dark", 48, 86, 64, config -> {
            TunnelStyle style = config.getTunnelStyle().copy();
            style.setLightingMode(TunnelLightingMode.NONE);
            style.setLightSpacing(0);
            config.setTunnelStyle(style);
        });

        var lit = RoadGoldenHarness.run(litScenario).preview().aggregate();
        var dark = RoadGoldenHarness.run(darkScenario).preview().aggregate();

        assertEquals(dark.expectedRoadSurfaces.keySet(), lit.expectedRoadSurfaces.keySet());
        for (BlockPos p : dark.expectedRoadSurfaces.keySet()) {
            assertEquals(dark.expectedRoadSurfaces.get(p).materialId(), lit.expectedRoadSurfaces.get(p).materialId());
            assertEquals(dark.expectedRoadSurfaces.get(p).layer(), lit.expectedRoadSurfaces.get(p).layer());
        }
        assertEquals(dark.expectedTunnelCavity, lit.expectedTunnelCavity);
        assertEquals(dark.expectedTunnelLining, lit.expectedTunnelLining);
        assertFalse(lit.embeddedTunnelLightDesigns.isEmpty());
        for (BlockPos liningPos : dark.expectedTunnelLining) {
            if (lit.embeddedTunnelLightDesigns.containsKey(liningPos)) {
                assertEquals("minecraft:sea_lantern", lit.placementRecords.get(liningPos).newBlockId);
            } else {
                var darkRec = dark.placementRecords.get(liningPos);
                var litRec = lit.placementRecords.get(liningPos);
                assertEquals(darkRec != null ? darkRec.newBlockId : null,
                    litRec != null ? litRec.newBlockId : null,
                    "non-light lining must stay identical when lights toggle at " + liningPos);
            }
        }
    }

    // -------------------------------------------------------------------------
    // TFA02: Unified light mount rules (BlockSpec state + non-load-bearing)
    // -------------------------------------------------------------------------

    @Test
    void lightMountRulesEnforceBlockSpecDirectionAndLoadBearingSupport() {
        BlockPos origin = new BlockPos(10, 70, 10);

        // Lantern with hanging=true requires UP support; DOWN or side-only must fail.
        assertTrue(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:lantern[hanging=true]", origin, p -> p.equals(origin.up())));
        assertFalse(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:lantern[hanging=true]", origin, p -> p.equals(origin.down())));
        assertFalse(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:lantern[hanging=true]", origin, p -> p.equals(origin.east())));

        // Lantern with hanging=false requires DOWN support; UP or side-only must fail.
        assertTrue(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:soul_lantern[hanging=false]", origin, p -> p.equals(origin.down())));
        assertFalse(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:soul_lantern[hanging=false]", origin, p -> p.equals(origin.up())));
        assertFalse(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:soul_lantern[hanging=false]", origin, p -> p.equals(origin.west())));

        // Plain lantern allows UP or DOWN, never side-only.
        assertTrue(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:lantern", origin, p -> p.equals(origin.up())));
        assertTrue(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:lantern", origin, p -> p.equals(origin.down())));
        assertFalse(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:lantern", origin, p -> p.equals(origin.north())));

        // Full luminous blocks (sea_lantern, glowstone) may anchor to side walls.
        assertTrue(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:sea_lantern", origin, p -> p.equals(origin.east())));
        assertTrue(TunnelLightMountRules.hasValidWorldMount(
            "minecraft:glowstone", origin, p -> p.equals(origin.west())));

        // Non-load-bearing materials (water, rail) must NOT qualify as valid light mounts.
        var res = new RoadGenerationResult(0);
        BlockPos above = origin.up();
        res.placementRecords.put(origin, new BlockRecord(origin, "minecraft:air", "minecraft:lantern[hanging=true]"));
        res.placementLayers.put(origin, RoadSolidLayer.TUNNEL);
        res.placementMaterialPriorities.put(origin, RoadSolidMaterialPriority.DECORATIVE);
        res.placementRecords.put(above, new BlockRecord(above, "minecraft:air", "minecraft:water"));
        res.placementLayers.put(above, RoadSolidLayer.ROAD);
        var report = TunnelFinalVoxelValidator.validate(res, null);
        assertEquals(1, report.floatingTunnelLightCount(),
            "water above hanging lantern must not count as solid mount");
    }

    // -------------------------------------------------------------------------
    // TFA03: Post-merge final tunnel light sanitization
    // -------------------------------------------------------------------------

    @Test
    void sanitizeUnsupportedTunnelLightsRemovesProtrudingAndRestoresEmbeddedLining() {
        var result = new RoadGenerationResult(0);

        // 1) Valid ceiling lantern (has solid lining above) -> MUST survive.
        BlockPos validLight = new BlockPos(0, 68, 0);
        BlockPos validCeiling = validLight.up();
        result.placementRecords.put(validCeiling, new BlockRecord(validCeiling, "minecraft:stone", "minecraft:stone_bricks"));
        result.placementLayers.put(validCeiling, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(validCeiling, RoadSolidMaterialPriority.STRUCTURAL);
        result.placementRecords.put(validLight, new BlockRecord(validLight, "minecraft:air", "minecraft:lantern[hanging=true]"));
        result.placementLayers.put(validLight, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(validLight, RoadSolidMaterialPriority.DECORATIVE);
        result.recordExpectedTunnelCavity(validLight);

        // 2) Unsupported protruding lantern (ceiling cleared away) -> MUST be removed back to cavity air.
        BlockPos floatingProtruding = new BlockPos(4, 68, 0);
        result.placementRecords.put(floatingProtruding,
            new BlockRecord(floatingProtruding, "minecraft:stone", "minecraft:lantern[hanging=true]"));
        result.placementLayers.put(floatingProtruding, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(floatingProtruding, RoadSolidMaterialPriority.DECORATIVE);
        result.recordExpectedTunnelCavity(floatingProtruding);

        // 3) Unsupported embedded sea_lantern (all neighbors cleared) -> MUST restore original lining.
        BlockPos floatingEmbedded = new BlockPos(8, 69, 0);
        result.placementRecords.put(floatingEmbedded,
            new BlockRecord(floatingEmbedded, "minecraft:stone", "minecraft:sea_lantern"));
        result.placementLayers.put(floatingEmbedded, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(floatingEmbedded, RoadSolidMaterialPriority.DECORATIVE);
        result.recordExpectedTunnelLining(floatingEmbedded);
        result.recordEmbeddedTunnelLight(floatingEmbedded,
            new EmbeddedTunnelLightDesign("edge-1", "minecraft:sea_lantern", "minecraft:stone_bricks"));

        // 4) TFB03: Unsupported embedded light at a cell already legally opened as cavity ->
        //    MUST revert to cavity air, NOT re-plug the opened cavity with stone_bricks.
        BlockPos openedCavityLight = new BlockPos(12, 69, 0);
        result.placementRecords.put(openedCavityLight,
            new BlockRecord(openedCavityLight, "minecraft:stone", "minecraft:sea_lantern"));
        result.placementLayers.put(openedCavityLight, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(openedCavityLight, RoadSolidMaterialPriority.DECORATIVE);
        result.recordExpectedTunnelLining(openedCavityLight);
        result.recordExpectedTunnelCavity(openedCavityLight);
        result.recordEmbeddedTunnelLight(openedCavityLight,
            new EmbeddedTunnelLightDesign("edge-1", "minecraft:sea_lantern", "minecraft:stone_bricks"));

        int sanitized = TunnelFinalVoxelValidator.sanitizeUnsupportedTunnelLights(result);
        assertEquals(3, sanitized, "all three unsupported lights must be sanitized");

        // Valid light must remain untouched.
        assertEquals("minecraft:lantern[hanging=true]", result.placementRecords.get(validLight).newBlockId);
        // Protruding light must revert to cavity air.
        assertEquals("minecraft:air", result.placementRecords.get(floatingProtruding).newBlockId);
        // Embedded light in intact lining must restore original structural lining.
        assertEquals("minecraft:stone_bricks", result.placementRecords.get(floatingEmbedded).newBlockId);
        assertEquals(RoadSolidMaterialPriority.STRUCTURAL, result.placementMaterialPriorities.get(floatingEmbedded));
        // Embedded light in legally opened cavity must revert to cavity air (never plug the opening).
        assertEquals("minecraft:air", result.placementRecords.get(openedCavityLight).newBlockId);

        var report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(0, report.floatingTunnelLightCount());
        assertEquals(0, report.missingTunnelLiningCount());
        assertEquals(0, report.unclearedTunnelCavityCount());
    }

    // -------------------------------------------------------------------------
    // TFA04: Cross-road tunnel design expectations & merge order consistency
    // -------------------------------------------------------------------------

    @Test
    void unrelatedRoadIntrudingIntoTunnelCavityOrLiningIsPreservedRegardlessOfMergeOrder() {
        BlockPos cavityPos = new BlockPos(10, 67, 0);
        BlockPos roofLiningPos = new BlockPos(10, 71, 0);

        for (boolean tunnelFirst : new boolean[] {true, false}) {
            var tunnelEdge = new RoadGenerationResult(0);
            tunnelEdge.edgeId = "edge-tunnel";
            tunnelEdge.recordExpectedTunnelCavity(cavityPos);
            tunnelEdge.placementRecords.put(cavityPos, new BlockRecord(cavityPos, "minecraft:stone", "minecraft:air"));
            tunnelEdge.placementLayers.put(cavityPos, RoadSolidLayer.TUNNEL);
            tunnelEdge.recordExpectedTunnelLining(roofLiningPos);
            tunnelEdge.placementRecords.put(roofLiningPos,
                new BlockRecord(roofLiningPos, "minecraft:stone", "minecraft:stone_bricks"));
            tunnelEdge.placementLayers.put(roofLiningPos, RoadSolidLayer.TUNNEL);
            tunnelEdge.placementMaterialPriorities.put(roofLiningPos, RoadSolidMaterialPriority.STRUCTURAL);

            var intrudingRoad = new RoadGenerationResult(0);
            intrudingRoad.edgeId = "edge-unrelated-road";
            for (BlockPos p : List.of(cavityPos, roofLiningPos)) {
                intrudingRoad.recordExpectedRoadSurface(
                    new ExpectedRoadSurface(p, "minecraft:gray_concrete", RoadSolidLayer.ROAD, "edge-unrelated-road"));
                intrudingRoad.placementRecords.put(p, new BlockRecord(p, "minecraft:stone", "minecraft:gray_concrete"));
                intrudingRoad.placementLayers.put(p, RoadSolidLayer.ROAD);
                intrudingRoad.placementMaterialPriorities.put(p, RoadSolidMaterialPriority.DEFAULT);
            }

            var aggregate = new RoadGenerationResult(0);
            aggregate.sameTopologyScope = (pos, a, b) -> a != null && a.equals(b);
            if (tunnelFirst) {
                aggregate.mergeFrom(tunnelEdge);
                aggregate.mergeFrom(intrudingRoad);
            } else {
                aggregate.mergeFrom(intrudingRoad);
                aggregate.mergeFrom(tunnelEdge);
            }
            UnderpassPavementSealPass.apply(aggregate);

            assertTrue(aggregate.expectedTunnelCavity.contains(cavityPos),
                "unrelated road must not silently erase tunnel cavity expectation (tunnelFirst=" + tunnelFirst + ")");
            assertTrue(aggregate.expectedTunnelLining.contains(roofLiningPos),
                "unrelated road must not silently erase tunnel lining expectation (tunnelFirst=" + tunnelFirst + ")");

            var report = TunnelFinalVoxelValidator.validate(aggregate, null);
            assertTrue(report.unclearedTunnelCavityCount() >= 1,
                "unrelated road intruding into tunnel cavity must be reported (tunnelFirst=" + tunnelFirst + ")");
            assertTrue(report.missingTunnelLiningCount() >= 1,
                "unrelated road intruding into tunnel lining must be reported (tunnelFirst=" + tunnelFirst + ")");
        }
    }

    @Test
    void sameRoadFloorIntegrationStillSupersedesTunnelExpectationCleanly() {
        BlockPos floorPos = new BlockPos(10, 64, 0);
        var aggregate = new RoadGenerationResult(0);
        aggregate.edgeId = "edge-same";
        aggregate.sameTopologyScope = (pos, a, b) -> a != null && a.equals(b);
        aggregate.recordExpectedTunnelLining(floorPos);
        aggregate.recordExpectedRoadSurface(
            new ExpectedRoadSurface(floorPos, "minecraft:gray_concrete", RoadSolidLayer.ROAD, "edge-same"));
        aggregate.placementRecords.put(floorPos, new BlockRecord(floorPos, "minecraft:stone", "minecraft:stone_bricks"));
        aggregate.placementLayers.put(floorPos, RoadSolidLayer.TUNNEL);

        UnderpassPavementSealPass.apply(aggregate);
        assertFalse(aggregate.expectedTunnelLining.contains(floorPos),
            "same-road pavement seal must legitimately supersede its own tunnel expectation");
        var report = TunnelFinalVoxelValidator.validate(aggregate, null);
        assertTrue(report.isClean(), "same-road pavement integration must stay clean: " + report);
    }

    // -------------------------------------------------------------------------
    // TFA05: Final voxel material & overlay authorization tightness
    // -------------------------------------------------------------------------

    @Test
    void wrongMaterialOnExpectedRoadSurfaceIsNotExemptedInTunnelCavityOrLining() {
        BlockPos cavityPos = new BlockPos(5, 66, 0);
        BlockPos liningPos = new BlockPos(5, 70, 0);
        var result = new RoadGenerationResult(0);
        result.recordExpectedTunnelCavity(cavityPos);
        result.recordExpectedTunnelLining(liningPos);
        for (BlockPos p : List.of(cavityPos, liningPos)) {
            result.recordExpectedRoadSurface(
                new ExpectedRoadSurface(p, "minecraft:gray_concrete", RoadSolidLayer.ROAD, ""));
            // Wrong material (dirt) placed on ROAD layer without overlay authorization.
            result.placementRecords.put(p, new BlockRecord(p, "minecraft:stone", "minecraft:dirt"));
            result.placementLayers.put(p, RoadSolidLayer.ROAD);
        }

        var report = TunnelFinalVoxelValidator.validate(result, null);
        assertEquals(1, report.unclearedTunnelCavityCount(),
            "wrong material on ExpectedRoadSurface must not be exempted as valid cavity occupant");
        assertEquals(1, report.missingTunnelLiningCount(),
            "wrong material on ExpectedRoadSurface must not be exempted as valid lining substitute");
    }

    // -------------------------------------------------------------------------
    // TFA06 + Joint Acceptance: 7 shapes × 2 mounts, slope/variable width,
    // junctions (T/Cross/Skew), gravel/shallow cover, grade-separated tunnel,
    // tunnel-bridge transition, short/adjacent tunnels
    // -------------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(TunnelShape.class)
    void allSevenTunnelShapesSucceedWithBothLightMounts(TunnelShape shape) {
        for (TunnelLightMount mount : TunnelLightMount.values()) {
            var scenario = straightMountainTunnel("P2534-shape-" + shape + "-" + mount, 40, 88, 64, config -> {
                TunnelStyle style = config.getTunnelStyle().copy();
                style.setShape(shape);
                style.setLightMount(mount);
                style.setLightingMode(TunnelLightingMode.CEILING_BAND);
                style.setLightSpacing(6);
                style.setLightMaterial(mount == TunnelLightMount.EMBEDDED
                    ? "minecraft:sea_lantern"
                    : "minecraft:lantern[hanging=true]");
                config.setTunnelStyle(style);
            });
            var result = RoadGoldenHarness.run(scenario).preview().aggregate();
            assertFalse(result.expectedTunnelCavity.isEmpty(), shape + "/" + mount + " must excavate cavity");
            assertFalse(result.expectedTunnelLining.isEmpty(), shape + "/" + mount + " must build lining");

            // TFB05: positive existence — verify tunnel lights actually placed for all 7 shapes × 2 mounts.
            String expectedLightId = mount == TunnelLightMount.EMBEDDED
                ? "minecraft:sea_lantern"
                : "minecraft:lantern[hanging=true]";
            var placedLights = result.placementRecords.entrySet().stream()
                .filter(e -> result.placementLayers.get(e.getKey()) == RoadSolidLayer.TUNNEL)
                .filter(e -> {
                    Integer pri = result.placementMaterialPriorities.get(e.getKey());
                    return pri != null && pri >= RoadSolidMaterialPriority.DECORATIVE;
                })
                .filter(e -> expectedLightId.equals(e.getValue().newBlockId))
                .map(java.util.Map.Entry::getKey)
                .toList();
            assertFalse(placedLights.isEmpty(),
                "TFB05: " + shape + "/" + mount + " must actually emit lights (" + expectedLightId + ")");
            if (mount == TunnelLightMount.EMBEDDED) {
                for (BlockPos lightPos : placedLights) {
                    var design = result.embeddedTunnelLightDesigns.get(lightPos);
                    assertNotNull(design, shape + " embedded light must have design basis at " + lightPos);
                    assertTrue(design.matchesPlacedMaterial(expectedLightId));
                }
            }

            var report = TunnelFinalVoxelValidator.validate(result, scenario.terrain());
            assertEquals(0, report.unclearedTunnelCavityCount(), shape + "/" + mount + " cavity: " + report);
            assertEquals(0, report.missingTunnelLiningCount(), shape + "/" + mount + " lining: " + report);
            assertEquals(0, report.floatingTunnelLightCount(), shape + "/" + mount + " lights: " + report);
            assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result),
                shape + "/" + mount + " must have no blocking issues");
        }
    }

    @Test
    void deepAndShallowGravelOverburdenStabilizesWithoutBreakingNaturalSurface() {
        // Deep gravel mountain (surface Y=84, road Y=64): gravel above roof must stabilize, cavity stays clear.
        TerrainSampler deepGravel = gravelTerrain(84);
        var deepScenario = straightTunnelWithTerrain("P2534-deep-gravel", 40, 64, deepGravel, null);
        var deepResult = RoadGoldenHarness.run(deepScenario).preview().aggregate();
        assertFalse(deepResult.expectedTunnelCavity.isEmpty());
        var deepReport = TunnelFinalVoxelValidator.validate(deepResult, deepGravel);
        assertEquals(0, deepReport.unclearedTunnelCavityCount());
        assertEquals(0, deepReport.missingTunnelLiningCount());
        // Natural top surface Y=84 must remain untouched (no lining punching through top).
        assertTrue(deepResult.placementRecords.entrySet().stream()
                .noneMatch(e -> e.getKey().getY() >= 84 && deepResult.placementLayers.get(e.getKey()) == RoadSolidLayer.TUNNEL),
            "deep gravel tunnel must not place tunnel blocks at or above natural surface Y=84");

        // Shallow gravel hill sloping from Y=64 to Y=72 and back to Y=64 (road Y=64):
        // natural surface Y >= sampleSurfaceY must never be overwritten by TUNNEL lining even on gravel.
        TerrainSampler shallowGravel = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                double distFromMid = Math.abs(point.x - 24.0);
                return (int) Math.round(Math.max(64.0, 72.0 - distFromMid * 0.5));
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= sampleSurfaceY(new Vec2d(x, z));
            }

            @Override
            public boolean isGravityAffectedBlock(int x, int y, int z) {
                int sy = sampleSurfaceY(new Vec2d(x, z));
                return y <= sy && y >= sy - 3;
            }
        };
        var shallowScenario = straightTunnelWithTerrain("P2534-shallow-gravel", 48, 64, shallowGravel, null);
        var shallowResult = RoadGoldenHarness.run(shallowScenario).preview().aggregate();
        for (var entry : shallowResult.placementRecords.entrySet()) {
            BlockPos pos = entry.getKey();
            if (shallowResult.placementLayers.get(pos) != RoadSolidLayer.TUNNEL) {
                continue;
            }
            if ("minecraft:air".equals(entry.getValue().newBlockId)) {
                continue;
            }
            int sy = shallowGravel.sampleSurfaceY(new Vec2d(pos.getX(), pos.getZ()));
            assertTrue(pos.getY() < sy,
                "TFA06: tunnel lining must not overwrite natural gravel surface at " + pos + " (surfaceY=" + sy + ")");
        }
    }

    @ParameterizedTest
    @CsvSource({"T,90", "CROSS,90", "SKEW,45"})
    void tunnelJunctionFilletVariantsKeepCavityLiningAndOverburdenIntact(String kind, int angleDeg) {
        var base = RoadGoldenScenarioFactory.r04CrossJunction();
        var network = new RoadNetwork();
        var center = network.createNode(new Vec2d(0, 0));
        center.setManualElevation(64.0, ManualElevationOrigin.USER);
        center.setCornerRadius(5.0);
        center.setStopLines(JunctionMarkingSetting.ON);
        center.setCrosswalks(JunctionMarkingSetting.ON);
        double rad = Math.toRadians(angleDeg);
        List<Vec2d> ends = switch (kind) {
            case "T" -> List.of(new Vec2d(36, 0), new Vec2d(-36, 0), new Vec2d(0, 36));
            case "SKEW" -> List.of(
                new Vec2d(36, 0), new Vec2d(-36, 0),
                new Vec2d(36 * Math.cos(rad), 36 * Math.sin(rad)),
                new Vec2d(-36 * Math.cos(rad), -36 * Math.sin(rad)));
            default -> List.of(new Vec2d(36, 0), new Vec2d(-36, 0), new Vec2d(0, 36), new Vec2d(0, -36));
        };
        for (Vec2d endPos : ends) {
            var leaf = network.createNode(endPos);
            leaf.setManualElevation(64.0, ManualElevationOrigin.USER);
            var road = network.createRoad();
            road.setWidth(7);
            network.createEdge(center.getId(), leaf.getId(), List.of(center.getPosition(), leaf.getPosition()), road.getId());
        }
        RoadSystemConfig cfg = base.config();
        cfg.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        var mountain = solidMountain(90);
        var scenario = new RoadGoldenScenario("P2534-junction-" + kind, "tunnel junction " + kind, network, mountain, cfg);
        var result = RoadGoldenHarness.run(scenario).preview().aggregate();

        assertFalse(result.expectedTunnelCavity.isEmpty(), kind + " must excavate tunnel cavity");
        assertFalse(result.expectedTunnelLining.isEmpty(), kind + " must place tunnel lining");
        assertFalse(result.expectedRoadSurfaces.isEmpty(), kind + " must place road pavement");
        var report = TunnelFinalVoxelValidator.validate(result, mountain);
        assertEquals(0, report.unclearedTunnelCavityCount(), kind + " cavity: " + report);
        assertEquals(0, report.missingTunnelLiningCount(), kind + " TFC04 core + arm lining: " + report);
        assertEquals(0, report.floatingTunnelLightCount(), kind + " lights: " + report);
        // TFB06: verify interior junction cavity air AND fillet/junction lining solids actually exist inside radius <= 12.
        long interiorCavity = result.expectedTunnelCavity.stream()
            .filter(pos -> Math.hypot(pos.getX(), pos.getZ()) <= 12.0)
            .filter(pos -> {
                var rec = result.placementRecords.get(pos);
                return rec != null && "minecraft:air".equals(rec.newBlockId);
            })
            .count();
        long interiorLining = result.placementRecords.entrySet().stream()
            .filter(e -> Math.hypot(e.getKey().getX(), e.getKey().getZ()) <= 12.0)
            .filter(e -> result.placementLayers.get(e.getKey()) == RoadSolidLayer.TUNNEL)
            .filter(e -> e.getValue() != null && !"minecraft:air".equals(e.getValue().newBlockId))
            .count();
        assertTrue(interiorCavity > 0, kind + " must have cleared tunnel cavity inside junction core");
        assertTrue(interiorLining > 0, kind + " must have solid tunnel/fillet lining around junction core");
        // Outside the junction/fillet clearance envelope (wider for acute 45-deg skew),
        // standard tunnel arm lining must remain intact.
        double outerRadius = "SKEW".equals(kind) ? 24.0 : 14.0;
        long outerMissing = result.expectedTunnelLining.stream()
            .filter(pos -> Math.hypot(pos.getX(), pos.getZ()) >= outerRadius)
            .filter(pos -> !result.expectedTunnelCavity.contains(pos))
            .filter(pos -> {
                var rec = result.placementRecords.get(pos);
                return rec == null || "minecraft:air".equals(rec.newBlockId);
            })
            .count();
        assertEquals(0, outerMissing, kind + " outer tunnel arms must have zero missing lining");
        // Protective mountain overburden at Y=90 must remain untouched.
        assertTrue(result.placementRecords.entrySet().stream()
                .noneMatch(e -> e.getKey().getY() >= 90 && "minecraft:air".equals(e.getValue().newBlockId)),
            kind + " must not punch through protective overburden at Y=90");
    }

    @Test
    void slopedVariableWidthTunnelAndBridgeTransitionStayValid() {
        // Sloped + variable width tunnel
        var base = RoadGoldenScenarioFactory.r01StraightFlat();
        var network = new RoadNetwork();
        var road = network.createRoad("var-slope-tunnel");
        road.setWidth(7);
        var a = network.createNode(new Vec2d(0, 0));
        var b = network.createNode(new Vec2d(48, 0));
        a.setManualElevation(64.0, ManualElevationOrigin.USER);
        b.setManualElevation(68.0, ManualElevationOrigin.USER);
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        var narrow = road.getCrossSection().copy();
        road.setWidth(11);
        var wide = road.getCrossSection().copy();
        road.setWidth(7);
        road.setDesignEntryNodeId(a.getId());
        road.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(12, narrow),
            StationCrossSection.at(28, wide)), VariableCrossSectionTransitionMode.SMOOTH));
        var mountain = solidMountain(90);
        var slopeScenario = new RoadGoldenScenario("P2534-var-slope", "sloped variable tunnel",
            network, mountain, base.config());
        var slopeResult = RoadGoldenHarness.run(slopeScenario).preview().aggregate();
        assertFalse(slopeResult.expectedTunnelCavity.isEmpty());
        var slopeReport = TunnelFinalVoxelValidator.validate(slopeResult, mountain);
        assertEquals(0, slopeReport.unclearedTunnelCavityCount());
        assertEquals(0, slopeReport.missingTunnelLiningCount());
        assertEquals(0, slopeReport.floatingTunnelLightCount());

        // Tunnel -> Bridge valley transition
        TerrainSampler mountainToValley = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return point.x <= 24 ? 86 : 54;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= (x <= 24 ? 86 : 54);
            }
        };
        var transScenario = straightTunnelWithTerrain("P2534-tunnel-bridge", 56, 66, mountainToValley, null);
        var transResult = RoadGoldenHarness.run(transScenario).preview().aggregate();
        assertFalse(transResult.expectedTunnelCavity.isEmpty(), "mountain half must build tunnel");
        assertFalse(transResult.bridgeBlocks.isEmpty(), "valley half must build bridge");
        var transReport = TunnelFinalVoxelValidator.validate(transResult, mountainToValley);
        assertEquals(0, transReport.unclearedTunnelCavityCount());
        assertEquals(0, transReport.floatingTunnelLightCount());
    }

    @Test
    void gradeSeparatedUnderpassTunnelAndUpperBridgeRemainClean() {
        // Keep original R11 flat baseline clean.
        var base = RoadGoldenScenarioFactory.r11GradeSeparated();
        var scenario = new RoadGoldenScenario(
            "P2534-grade-sep-r11", "grade-separated R11 baseline",
            base.network(), base.terrain(), base.config());
        var result = RoadGoldenHarness.run(scenario).preview().aggregate();
        assertFalse(result.expectedRoadSurfaces.isEmpty());
        var report = TunnelFinalVoxelValidator.validate(result, base.terrain());
        assertEquals(0, report.unclearedTunnelCavityCount());
        assertEquals(0, report.missingTunnelLiningCount());
        assertEquals(0, report.floatingTunnelLightCount());
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void realGradeSeparatedUnderpassTunnelAndUpperBridgeJointAcceptance() {
        // TFB06: true 3D joint scenario — lower EW road runs as a lighted tunnel under a ridge (Y=82),
        // while upper NS road crosses above as a bridge over a saddle/valley (Y=82 -> 64 -> 82 along X, Y=74 deck).
        var base = RoadGoldenScenarioFactory.r11GradeSeparated();
        var network = new RoadNetwork();
        var center = network.createNode(new Vec2d(0, 0));
        var south = network.createNode(new Vec2d(0, -28));
        var north = network.createNode(new Vec2d(0, 28));
        var west = network.createNode(new Vec2d(-28, 0));
        var east = network.createNode(new Vec2d(28, 0));
        center.setManualElevation(64.0, ManualElevationOrigin.USER);
        west.setManualElevation(64.0, ManualElevationOrigin.USER);
        east.setManualElevation(64.0, ManualElevationOrigin.USER);
        south.setManualElevation(78.0, ManualElevationOrigin.USER);
        north.setManualElevation(78.0, ManualElevationOrigin.USER);
        var nsRoad = network.createRoad("ns");
        var ewRoad = network.createRoad("ew");
        network.createEdge(south.getId(), center.getId(), List.of(south.getPosition(), center.getPosition()), nsRoad.getId());
        network.createEdge(center.getId(), north.getId(), List.of(center.getPosition(), north.getPosition()), nsRoad.getId());
        network.createEdge(west.getId(), center.getId(), List.of(west.getPosition(), center.getPosition()), ewRoad.getId());
        network.createEdge(center.getId(), east.getId(), List.of(center.getPosition(), east.getPosition()), ewRoad.getId());
        assertTrue(network.setNodeGradeSeparation(center.getId(), true, nsRoad.getId(), 12.0));

        // Ridge along EW (|z| <= 12 -> Y=75 mountain over lower Y=64 tunnel; |z| > 12 -> Y=62 valley under upper Y=78 bridge).
        TerrainSampler ridgeOverLowerTunnel = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return Math.abs(point.y) <= 10 ? 74 : 62;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= (Math.abs(z) <= 10 ? 74 : 62);
            }
        };
        RoadSystemConfig cfg = base.config();
        cfg.setDefaultCrossingClearance(12.0);
        TunnelStyle style = cfg.getTunnelStyle().copy();
        style.setLightMount(TunnelLightMount.EMBEDDED);
        style.setLightingMode(TunnelLightingMode.CEILING_BAND);
        style.setLightSpacing(6);
        style.setLightMaterial("minecraft:sea_lantern");
        cfg.setTunnelStyle(style);

        var scenario = new RoadGoldenScenario(
            "P2534-real-tunnel-bridge-grade-sep", "real lower tunnel + upper bridge",
            network, ridgeOverLowerTunnel, cfg);
        var result = RoadGoldenHarness.run(scenario).preview().aggregate();

        // 1) Lower tunnel actually exists (cavity + lining + embedded lights).
        assertFalse(result.expectedTunnelCavity.isEmpty(), "lower EW road must generate real tunnel cavity");
        assertFalse(result.expectedTunnelLining.isEmpty(), "lower EW road must generate real tunnel lining");
        long tunnelLights = result.placementRecords.entrySet().stream()
            .filter(e -> result.placementLayers.get(e.getKey()) == RoadSolidLayer.TUNNEL
                && "minecraft:sea_lantern".equals(e.getValue().newBlockId))
            .count();
        assertTrue(tunnelLights > 0, "lower tunnel must actually place embedded lights");

        // 2) Upper bridge deck and supports actually exist above lower tunnel in the SAME XZ crossing columns.
        assertFalse(result.bridgeBlocks.isEmpty(), "upper NS road must generate real bridge structure");
        int crossingColumnsChecked = 0;
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                final int fx = x;
                final int fz = z;
                int colMaxCavityY = result.expectedTunnelCavity.stream()
                    .filter(p -> p.getX() == fx && p.getZ() == fz)
                    .mapToInt(BlockPos::getY).max().orElse(Integer.MIN_VALUE);
                int colMinUpperBridgeY = result.bridgeBlocks.stream()
                    .filter(p -> p.getX() == fx && p.getZ() == fz)
                    .mapToInt(BlockPos::getY).min().orElse(Integer.MAX_VALUE);
                if (colMaxCavityY != Integer.MIN_VALUE && colMinUpperBridgeY != Integer.MAX_VALUE) {
                    crossingColumnsChecked++;
                    assertTrue(colMinUpperBridgeY > colMaxCavityY,
                        "TFC04: upper bridge at (" + fx + "," + fz + ") Y=" + colMinUpperBridgeY
                            + " must stay strictly above lower tunnel cavity max Y=" + colMaxCavityY);
                }
            }
        }
        assertTrue(crossingColumnsChecked > 0,
            "TFC04: crossing zone must contain overlapping XZ columns with both lower tunnel cavity and upper bridge");

        // 3) TFC04 full gating: cavity, lining, lights, protective overburden, and FinalPlacementAcceptanceValidator.
        var report = TunnelFinalVoxelValidator.validate(result, ridgeOverLowerTunnel);
        assertEquals(0, report.unclearedTunnelCavityCount(), "joint grade-sep cavity: " + report);
        assertEquals(0, report.missingTunnelLiningCount(), "TFC04 joint grade-sep missing lining: " + report);
        assertEquals(0, report.floatingTunnelLightCount(), "joint grade-sep lights: " + report);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result),
            "TFC04: real grade-separated tunnel + bridge must pass FinalPlacementAcceptanceValidator cleanly");
        // Verify protective ridge overburden outside the upper bridge corridor (|x| >= 12, |z| <= 4) is untouched at Y=74.
        for (int x = 12; x <= 18; x++) {
            BlockPos coverPos = new BlockPos(x, 74, 0);
            var rec = result.placementRecords.get(coverPos);
            assertTrue(rec == null || !"minecraft:air".equals(rec.newBlockId),
                "TFC04: protective ridge overburden must not be punched at " + coverPos);
        }
    }

    @Test
    void unrelatedCavityIntrudingIntoTunnelRoofLiningIsReportedInBothMergeOrders() {
        // TFC01: independent road A's cavity air intrudes into independent tunnel B's roof lining.
        // Regardless of merge order (A then B vs B then A), real conflict must NOT be silently erased or exempted.
        BlockPos conflictPos = new BlockPos(15, 70, 0);
        for (boolean cavityFirst : new boolean[] {true, false}) {
            var roadA = new RoadGenerationResult(0);
            roadA.edgeId = "edge-cavity-A";
            roadA.recordExpectedTunnelCavity(conflictPos);
            roadA.placementRecords.put(conflictPos, new BlockRecord(conflictPos, "minecraft:stone", "minecraft:air"));
            roadA.placementLayers.put(conflictPos, RoadSolidLayer.TUNNEL);
            roadA.placementMaterialPriorities.put(conflictPos, RoadSolidMaterialPriority.AIR);
            roadA.placementClearancePurposes.put(conflictPos,
                com.plot.plugin.road.pipeline.corridor.ClearancePurpose.TUNNEL_INTERIOR);

            var tunnelB = new RoadGenerationResult(0);
            tunnelB.edgeId = "edge-lining-B";
            tunnelB.recordExpectedTunnelLining(conflictPos);
            tunnelB.placementRecords.put(conflictPos,
                new BlockRecord(conflictPos, "minecraft:stone", "minecraft:stone_bricks"));
            tunnelB.placementLayers.put(conflictPos, RoadSolidLayer.TUNNEL);
            tunnelB.placementMaterialPriorities.put(conflictPos, RoadSolidMaterialPriority.STRUCTURAL);

            var aggregate = new RoadGenerationResult(0);
            aggregate.sameTopologyScope = (p, a, b) -> a != null && a.equals(b);
            if (cavityFirst) {
                aggregate.mergeFrom(roadA);
                aggregate.mergeFrom(tunnelB);
            } else {
                aggregate.mergeFrom(tunnelB);
                aggregate.mergeFrom(roadA);
            }

            assertTrue(aggregate.expectedTunnelLining.contains(conflictPos),
                "TFC01: unrelated cavity A must not erase tunnel B's lining expectation (cavityFirst=" + cavityFirst + ")");
            assertTrue(aggregate.expectedTunnelCavity.contains(conflictPos),
                "TFC01: unrelated lining B must not erase road A's cavity expectation (cavityFirst=" + cavityFirst + ")");
            var report = TunnelFinalVoxelValidator.validate(aggregate, null);
            assertTrue(report.missingTunnelLiningCount() >= 1 || report.unclearedTunnelCavityCount() >= 1,
                "TFC01: validator must report real cavity/lining conflict in both merge orders (cavityFirst="
                    + cavityFirst + "): " + report);
        }
    }

    @Test
    void sharedNodeDistantCollisionAndAutoGradeSeparationRespectActualScope() {
        // TFC02: two roads sharing a node at (0,0) must NOT receive junction authorization for a distant
        // 3D collision at (40, 66, 40) outside the actual JunctionConstructionContext footprint.
        var network = new RoadNetwork();
        var shared = network.createNode(new Vec2d(0, 0));
        var endA = network.createNode(new Vec2d(50, 0));
        var endB = network.createNode(new Vec2d(0, 50));
        var roadA = network.createRoad("road-A");
        var roadB = network.createRoad("road-B");
        var edgeA = network.createEdge(shared.getId(), endA.getId(), List.of(shared.getPosition(), endA.getPosition()), roadA.getId());
        var edgeB = network.createEdge(shared.getId(), endB.getId(), List.of(shared.getPosition(), endB.getPosition()), roadB.getId());

        // Aggregate with empty junctionResults -> tight radius around (0,0) (~6 blocks).
        var resA = new RoadGenerationResult(0);
        resA.edgeId = edgeA.getId();
        BlockPos distantPos = new BlockPos(40, 66, 40);
        resA.recordExpectedTunnelCavity(distantPos);
        resA.placementRecords.put(distantPos, new BlockRecord(distantPos, "minecraft:stone", "minecraft:air"));
        resA.placementLayers.put(distantPos, RoadSolidLayer.TUNNEL);

        var resB = new RoadGenerationResult(0);
        resB.edgeId = edgeB.getId();
        resB.recordExpectedRoadSurface(
            new ExpectedRoadSurface(distantPos, "minecraft:gray_concrete", RoadSolidLayer.ROAD, edgeB.getId()));
        resB.placementRecords.put(distantPos, new BlockRecord(distantPos, "minecraft:stone", "minecraft:gray_concrete"));
        resB.placementLayers.put(distantPos, RoadSolidLayer.ROAD);

        var config = RoadGoldenScenarioFactory.r01StraightFlat().config();
        var generator = new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var aggregate = com.plot.plugin.road.pipeline.RoadGenerationResultAssembler.aggregateNetwork(
            network, List.of(resA, resB), java.util.Map.of(), generator.pipelineHost(), false);

        assertTrue(aggregate.expectedTunnelCavity.contains(distantPos),
            "TFC02: distant collision at (40,66,40) must NOT inherit shared-node permit from (0,0)");
        var distantReport = TunnelFinalVoxelValidator.validate(aggregate, null);
        assertEquals(1, distantReport.unclearedTunnelCavityCount(),
            "TFC02: distant collision between roads sharing a faraway node must be reported");

        // AUTO grade separation at shared node (elevatedRoadId == null): even at (0,66,0) distinct roads
        // must be treated as separate vertical levels, not at-grade peers.
        shared.setGradeSeparated(true);
        shared.setElevatedRoadId(null);
        BlockPos centerPos = new BlockPos(0, 66, 0);
        assertFalse(aggregate.sameTopologyScope.sharesLocalAtGradeScope(centerPos, edgeA.getId(), edgeB.getId()),
            "TFC02: unpinned AUTO grade-separated node must not merge distinct roads as same-level peers");
    }

    @Test
    void embeddedLightAuthorityBindsOwnerAndWinningPlacementOnly() {
        // TFC03: 1) Production path binds real non-blank edgeId to EmbeddedTunnelLightDesign.
        var scenario = straightMountainTunnel("P2534-tfc03-owner", 36, 86, 64, config -> {
            TunnelStyle style = config.getTunnelStyle().copy();
            style.setLightMount(TunnelLightMount.EMBEDDED);
            style.setLightingMode(TunnelLightingMode.CEILING_BAND);
            style.setLightSpacing(6);
            style.setLightMaterial("minecraft:sea_lantern");
            config.setTunnelStyle(style);
        });
        var prodResult = RoadGoldenHarness.run(scenario).preview().aggregate();
        assertFalse(prodResult.embeddedTunnelLightDesigns.isEmpty());
        for (var design : prodResult.embeddedTunnelLightDesigns.values()) {
            assertFalse(design.ownerId().isBlank(),
                "TFC03: production EmbeddedTunnelLightDesign must carry real source edgeId, got " + design);
        }

        // 2) Same light material from unrelated edge-A must NOT authorize substituting edge-B's lining.
        BlockPos pos = new BlockPos(5, 69, 0);
        var aggregate = new RoadGenerationResult(0);
        aggregate.sameTopologyScope = (p, a, b) -> a != null && a.equals(b);
        aggregate.edgeId = "edge-B";
        aggregate.recordExpectedTunnelLining(pos);
        aggregate.placementRecords.put(pos, new BlockRecord(pos, "minecraft:stone", "minecraft:sea_lantern"));
        aggregate.placementLayers.put(pos, RoadSolidLayer.TUNNEL);
        aggregate.placementMaterialPriorities.put(pos, RoadSolidMaterialPriority.DECORATIVE);
        aggregate.recordEmbeddedTunnelLight(pos,
            new EmbeddedTunnelLightDesign("edge-A", "minecraft:sea_lantern", "minecraft:stone_bricks"));
        var crossOwnerReport = TunnelFinalVoxelValidator.validate(aggregate, null);
        assertEquals(1, crossOwnerReport.missingTunnelLiningCount(),
            "TFC03: embedded light owned by unrelated edge-A must not satisfy edge-B's lining expectation");
    }

    @Test
    void junctionPlazaCannotEraseUnrelatedTunnelExpectation() {
        // TFB01: plaza belonging to junction {edge-j1, edge-j2} must NOT erase unrelated tunnel {edge-tunnel-B}.
        BlockPos conflictPos = new BlockPos(10, 66, 10);
        var aggregate = new RoadGenerationResult(0);
        aggregate.sameTopologyScope = (pos, a, b) -> a != null && a.equals(b);
        aggregate.edgeId = "edge-tunnel-B";
        aggregate.recordExpectedTunnelCavity(conflictPos);
        aggregate.recordExpectedTunnelLining(conflictPos.up());
        aggregate.placementRecords.put(conflictPos, new BlockRecord(conflictPos, "minecraft:stone", "minecraft:air"));
        aggregate.placementLayers.put(conflictPos, RoadSolidLayer.TUNNEL);

        RoadSolidModel junctionSolids = new RoadSolidModel();
        junctionSolids.add(new Vec2d(10, 10), 66, RoadSolidLayer.ROAD, "minecraft:gray_concrete");
        junctionSolids.add(new Vec2d(10, 10), 67, RoadSolidLayer.ROAD, "minecraft:gray_concrete");

        RoadVoxelRasterizer.flushJunctionSolids(
            aggregate,
            junctionSolids,
            IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance(),
            "minecraft:gray_concrete",
            "minecraft:stone_bricks",
            "minecraft:white_concrete",
            Set.of(),
            Set.of("edge-j1", "edge-j2"));

        assertTrue(aggregate.expectedTunnelCavity.contains(conflictPos),
            "TFB01: unrelated tunnel cavity expectation must survive plaza rasterization");
        assertTrue(aggregate.expectedTunnelLining.contains(conflictPos.up()),
            "TFB01: unrelated tunnel lining expectation must survive plaza rasterization");
        var report = TunnelFinalVoxelValidator.validate(aggregate, null);
        assertEquals(1, report.unclearedTunnelCavityCount(),
            "TFB01: plaza intruding into unrelated tunnel cavity must be reported");
        assertEquals(1, report.missingTunnelLiningCount(),
            "TFB01: plaza intruding into unrelated tunnel lining must be reported");
    }

    @Test
    void multiOwnerTunnelRevocationPreservesUnrelatedConflictAndDropsStaleOwners() {
        // TFB02: voxel P is claimed by both edge-A and unrelated edge-B; edge-A pavement must only
        // revoke A's claim and keep B's conflict expectation alive. Also verify mergeFrom drops stale owners.
        BlockPos pos = new BlockPos(20, 66, 0);
        var tunnelA = new RoadGenerationResult(0);
        tunnelA.edgeId = "edge-A";
        tunnelA.recordExpectedTunnelCavity(pos);
        // Simulate a stale owner entry in tunnelA whose expectation was already removed.
        BlockPos stalePos = new BlockPos(99, 66, 0);
        tunnelA.expectedTunnelCavityOwners.put(stalePos, new java.util.LinkedHashSet<>(Set.of("edge-stale")));

        var tunnelB = new RoadGenerationResult(0);
        tunnelB.edgeId = "edge-B";
        tunnelB.recordExpectedTunnelCavity(pos);

        var roadA = new RoadGenerationResult(0);
        roadA.edgeId = "edge-A";
        roadA.recordExpectedRoadSurface(
            new ExpectedRoadSurface(pos, "minecraft:gray_concrete", RoadSolidLayer.ROAD, "edge-A"));
        roadA.placementRecords.put(pos, new BlockRecord(pos, "minecraft:stone", "minecraft:gray_concrete"));
        roadA.placementLayers.put(pos, RoadSolidLayer.ROAD);

        var aggregate = new RoadGenerationResult(0);
        aggregate.sameTopologyScope = (p, a, b) -> a != null && a.equals(b);
        aggregate.mergeFrom(tunnelA);
        aggregate.mergeFrom(tunnelB);
        aggregate.mergeFrom(roadA);
        UnderpassPavementSealPass.apply(aggregate);

        assertFalse(aggregate.expectedTunnelCavityOwners.containsKey(stalePos),
            "TFB02: stale revoked owner from source must not leak during mergeFrom");
        assertTrue(aggregate.expectedTunnelCavity.contains(pos),
            "TFB02: revoking edge-A must NOT erase unrelated edge-B's tunnel cavity expectation");
        assertEquals(Set.of("edge-B"), aggregate.expectedTunnelCavityOwners.get(pos),
            "TFB02: only edge-A should be revoked, leaving edge-B as surviving owner");
        var report = TunnelFinalVoxelValidator.validate(aggregate, null);
        assertEquals(1, report.unclearedTunnelCavityCount(),
            "TFB02: surviving edge-B conflict must be reported by validator");
    }

    @Test
    void plainLanternAndWallTorchResolveExplicitBlockStates() {
        // TFB04: plain lantern resolves hanging=true/false; plain wall_torch resolves facing from actual wall.
        BlockPos pos = new BlockPos(10, 70, 10);
        assertEquals("minecraft:lantern[hanging=true]",
            TunnelLightMountRules.resolvePlacedLightMaterial("minecraft:lantern", pos, p -> p.equals(pos.up())));
        assertEquals("minecraft:lantern[hanging=false]",
            TunnelLightMountRules.resolvePlacedLightMaterial("minecraft:lantern", pos, p -> p.equals(pos.down())));
        assertNull(
            TunnelLightMountRules.resolvePlacedLightMaterial("minecraft:lantern", pos, p -> p.equals(pos.east())));
        assertEquals("minecraft:wall_torch[facing=east]",
            TunnelLightMountRules.resolvePlacedLightMaterial("minecraft:wall_torch", pos, p -> p.equals(pos.west())));
        assertEquals("minecraft:wall_torch[facing=north]",
            TunnelLightMountRules.resolvePlacedLightMaterial("minecraft:wall_torch", pos, p -> p.equals(pos.south())));
    }

    // -------------------------------------------------------------------------
    // TFA07: Long tunnel lighting performance measurement
    // -------------------------------------------------------------------------

    @Test
    void measureLongTunnelLightingPerformance() {
        var lit100 = straightMountainTunnel("P2534-perf-100-lit", 100, 86, 64, config -> {
            TunnelStyle style = config.getTunnelStyle().copy();
            style.setLightingMode(TunnelLightingMode.CEILING_BAND);
            style.setLightSpacing(6);
            config.setTunnelStyle(style);
        });
        var dark100 = straightMountainTunnel("P2534-perf-100-dark", 100, 86, 64, config -> {
            TunnelStyle style = config.getTunnelStyle().copy();
            style.setLightingMode(TunnelLightingMode.NONE);
            style.setLightSpacing(0);
            config.setTunnelStyle(style);
        });
        var lit300 = straightMountainTunnel("P2534-perf-300-lit", 300, 86, 64, config -> {
            TunnelStyle style = config.getTunnelStyle().copy();
            style.setLightingMode(TunnelLightingMode.CEILING_BAND);
            style.setLightSpacing(6);
            config.setTunnelStyle(style);
        });
        var dark300 = straightMountainTunnel("P2534-perf-300-dark", 300, 86, 64, config -> {
            TunnelStyle style = config.getTunnelStyle().copy();
            style.setLightingMode(TunnelLightingMode.NONE);
            style.setLightSpacing(0);
            config.setTunnelStyle(style);
        });

        long t0 = System.nanoTime();
        var r100Lit = RoadGoldenHarness.run(lit100).preview().aggregate();
        long ms100Lit = (System.nanoTime() - t0) / 1_000_000L;

        long t1 = System.nanoTime();
        var r100Dark = RoadGoldenHarness.run(dark100).preview().aggregate();
        long ms100Dark = (System.nanoTime() - t1) / 1_000_000L;

        long t2 = System.nanoTime();
        var r300Lit = RoadGoldenHarness.run(lit300).preview().aggregate();
        long ms300Lit = (System.nanoTime() - t2) / 1_000_000L;

        long t3 = System.nanoTime();
        var r300Dark = RoadGoldenHarness.run(dark300).preview().aggregate();
        long ms300Dark = (System.nanoTime() - t3) / 1_000_000L;

        System.out.printf(
            "[TFA07 PERF] 100m lit=%dms dark=%dms | 300m lit=%dms dark=%dms%n",
            ms100Lit, ms100Dark, ms300Lit, ms300Dark);
        assertFalse(r100Lit.expectedTunnelCavity.isEmpty());
        assertFalse(r100Dark.expectedTunnelCavity.isEmpty());
        assertFalse(r300Lit.expectedTunnelCavity.isEmpty());
        assertFalse(r300Dark.expectedTunnelCavity.isEmpty());
    }

    // -------------------------------------------------------------------------
    // Targeted Tunnel Residual Regression Tests (Phase 2.5.3.5)
    // -------------------------------------------------------------------------

    @Test
    void nonLocalSpatialOverlapOfSameRoadIdDoesNotShareAtGradeTopologyPermit() {
        RoadNetwork network = new RoadNetwork();
        Road spiral = network.createRoad("same-road-spiral");
        RoadNode n0 = network.createNode(new Vec2d(0, 0));
        RoadNode n1 = network.createNode(new Vec2d(20, 0));
        RoadNode n2 = network.createNode(new Vec2d(20, 20));
        RoadNode n3 = network.createNode(new Vec2d(10, -10));
        RoadNode n4 = network.createNode(new Vec2d(10, 10));
        for (RoadNode n : List.of(n0, n1, n2, n3, n4)) {
            n.setManualElevation(64.0, ManualElevationOrigin.USER);
        }
        var edgeLower = network.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), spiral.getId());
        network.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), spiral.getId());
        var edgeUpper = network.createEdge(n3.getId(), n4.getId(), List.of(n3.getPosition(), n4.getPosition()), spiral.getId());

        RoadSystemConfig config = RoadGoldenScenarioFactory.r01StraightFlat().config();
        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var aggregate = com.plot.plugin.road.pipeline.RoadGenerationResultAssembler.aggregateNetwork(
            network, List.of(), java.util.Map.of(), generator.pipelineHost(), false);

        BlockPos overlapPos = new BlockPos(10, 66, 0);
        assertFalse(aggregate.sameTopologyScope.sharesLocalAtGradeScope(overlapPos, edgeLower.getId(), edgeUpper.getId()),
            "Non-adjacent edges of the same roadId must NOT gain a blanket same-grade permit for 3D overlap");
    }

    @Test
    void autoGradeSeparationExcludesResolvedElevatedRoadFromAtGradeParticipants() {
        RoadNetwork network = new RoadNetwork();
        Road lower = network.createRoad("auto-lower");
        Road upper = network.createRoad("auto-upper");
        RoadNode center = network.createNode(new Vec2d(0, 0));
        center.setManualElevation(64.0, ManualElevationOrigin.USER);
        center.setGradeSeparated(true);
        // AUTO mode: elevatedRoadId starts null; simulate resolved pin before junction merge.
        center.setElevatedRoadId(upper.getId());

        RoadNode w = network.createNode(new Vec2d(-20, 0));
        RoadNode e = network.createNode(new Vec2d(20, 0));
        RoadNode n = network.createNode(new Vec2d(0, -20));
        RoadNode s = network.createNode(new Vec2d(0, 20));
        w.setManualElevation(64.0, ManualElevationOrigin.USER);
        e.setManualElevation(64.0, ManualElevationOrigin.USER);
        n.setManualElevation(72.0, ManualElevationOrigin.USER);
        s.setManualElevation(72.0, ManualElevationOrigin.USER);
        var lowerEdge = network.createEdge(w.getId(), center.getId(), List.of(w.getPosition(), center.getPosition()), lower.getId());
        network.createEdge(center.getId(), e.getId(), List.of(center.getPosition(), e.getPosition()), lower.getId());
        var upperEdge = network.createEdge(n.getId(), center.getId(), List.of(n.getPosition(), center.getPosition()), upper.getId());
        network.createEdge(center.getId(), s.getId(), List.of(center.getPosition(), s.getPosition()), upper.getId());

        RoadSystemConfig config = RoadGoldenScenarioFactory.r01StraightFlat().config();
        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var aggregate = com.plot.plugin.road.pipeline.RoadGenerationResultAssembler.aggregateNetwork(
            network, List.of(), java.util.Map.of(), generator.pipelineHost(), false);

        assertFalse(aggregate.sameTopologyScope.sharesLocalAtGradeScope(
                new BlockPos(0, 66, 0), lowerEdge.getId(), upperEdge.getId()),
            "Resolved AUTO grade-separated upper and lower edges must not share at-grade tunnel permit");
    }

    @Test
    void productionTunnelExpectationsAlwaysCarryNonEmptyOwnership() {
        var scenario = straightMountainTunnel("P2535-owner-audit", 36, 86, 64, null);
        var result = RoadGoldenHarness.run(scenario).preview().aggregate();
        assertFalse(result.expectedTunnelCavity.isEmpty());
        assertFalse(result.expectedTunnelLining.isEmpty());
        for (BlockPos pos : result.expectedTunnelCavity) {
            var owners = result.expectedTunnelCavityOwners.get(pos);
            assertTrue(owners != null && !owners.isEmpty(),
                "Every production expectedTunnelCavity voxel must carry non-empty ownership at " + pos);
        }
        for (BlockPos pos : result.expectedTunnelLining) {
            var owners = result.expectedTunnelLiningOwners.get(pos);
            assertTrue(owners != null && !owners.isEmpty(),
                "Every production expectedTunnelLining voxel must carry non-empty ownership at " + pos);
        }
    }

    @Test
    void embeddedLightLiningRestorationPreservesIndependentCoOwnerLining() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos pos = new BlockPos(10, 68, 0);
        // Two independent tunnels declare lining at pos; edgeA also places an embedded light with no valid support.
        result.edgeId = "edge-A";
        result.recordExpectedTunnelLining(pos);
        result.edgeId = "edge-B";
        result.recordExpectedTunnelLining(pos);
        result.recordEmbeddedTunnelLight(pos, new com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign(
            "edge-A", "minecraft:sea_lantern", "minecraft:stone_bricks"));
        result.recordPlacementOverride(pos, "minecraft:stone", "minecraft:sea_lantern");
        result.placementLayers.put(pos, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(pos, RoadSolidMaterialPriority.DECORATIVE);
        // No adjacent solid tunnel structure around pos -> embedded light is unsupported and must be restored.

        TunnelFinalVoxelValidator.sanitizeUnsupportedTunnelLights(result);

        assertEquals("minecraft:stone_bricks", result.placementRecords.get(pos).newBlockId,
            "Invalidated embedded light must restore fallback lining material");
        assertTrue(result.expectedTunnelLining.contains(pos),
            "Lining expectation must remain active after restoration");
        var remainingOwners = result.expectedTunnelLiningOwners.get(pos);
        assertTrue(remainingOwners != null && remainingOwners.contains("edge-B"),
            "Restoring edge-A embedded light must preserve independent co-owner edge-B");
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static RoadGoldenScenario straightMountainTunnel(
            String id,
            int length,
            int mountainY,
            int roadY,
            java.util.function.Consumer<RoadSystemConfig> configCustomizer) {
        return straightTunnelWithTerrain(id, length, roadY, solidMountain(mountainY), configCustomizer);
    }

    private static RoadGoldenScenario straightTunnelWithTerrain(
            String id,
            int length,
            int roadY,
            TerrainSampler terrain,
            java.util.function.Consumer<RoadSystemConfig> configCustomizer) {
        var base = RoadGoldenScenarioFactory.r01StraightFlat();
        var network = new RoadNetwork();
        Road road = network.createRoad(id);
        road.setWidth(7);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(length, 0));
        a.setManualElevation((double) roadY, ManualElevationOrigin.USER);
        b.setManualElevation((double) roadY, ManualElevationOrigin.USER);
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        RoadSystemConfig config = base.config();
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        if (configCustomizer != null) {
            configCustomizer.accept(config);
        }
        return new RoadGoldenScenario(id, id, network, terrain, config);
    }

    private static TerrainSampler solidMountain(int height) {
        return new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return height;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= height;
            }
        };
    }

    private static TerrainSampler gravelTerrain(int height) {
        return new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return height;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= height;
            }

            @Override
            public boolean isGravityAffectedBlock(int x, int y, int z) {
                return y <= height && y >= height - 16;
            }
        };
    }
}
