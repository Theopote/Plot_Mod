package com.plot.plugin.road.lamp;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.PlacementReadiness;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.block.BlockSpec;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.marking.RoadMarkingGenerator;
import com.plot.plugin.road.pipeline.marking.RoadRailPlacementPass;
import com.plot.plugin.road.pipeline.marking.RoadRailConnectivityValidator;
import com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.terrain.RoadTerrainStyle;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.command.argument.BlockArgumentParser;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * RLD07: PlacementPass output is written into Minecraft; after neighbor updates we check
 * survival, canPlaceAt, and that world block specs still carry the resolved shape.
 */
public final class RoadRailGameTest {

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void resolvedDiagonalShapesSurviveNeighborUpdates(TestContext test) throws CommandSyntaxException {
        RoadGenerationResult result = stairDiagonal("minecraft:rail");
        RoadRailPlacementPass.apply(result, true);
        Map<BlockPos, String> rails = railSpecs(result);
        Map<BlockPos, BlockArgumentParser.BlockResult> placed =
            writeRails(test, rails, new BlockPos(8, 1, 8));

        test.runAtTick(5, () -> {
            int survived = 0;
            int shapeMatches = 0;
            for (Map.Entry<BlockPos, BlockArgumentParser.BlockResult> entry : placed.entrySet()) {
                BlockPos pos = entry.getKey();
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.isOf(Blocks.RAIL), Text.literal("Missing rail at " + pos));
                test.assertTrue(actual.canPlaceAt(test.getWorld(), test.getAbsolutePos(pos)),
                    Text.literal("Unsupported rail at " + pos));
                String expectedShape = BlockSpec.parse(
                    BlockArgumentParser.stringifyBlockState(entry.getValue().blockState())).property("shape");
                String actualShape = BlockSpec.parse(
                    BlockArgumentParser.stringifyBlockState(actual)).property("shape");
                if (expectedShape != null && expectedShape.equals(actualShape)) {
                    shapeMatches++;
                }
                survived++;
            }
            test.assertTrue(survived >= 4, Text.literal("Expected rails to survive, got " + survived));
            test.assertTrue(shapeMatches >= 3,
                Text.literal("World shapes should match PlacementPass output, matched=" + shapeMatches));
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void ascendingEastRampKeepsConnectedShapes(TestContext test) throws CommandSyntaxException {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos lowBed = new BlockPos(0, 64, 0);
        BlockPos highBed = new BlockPos(1, 65, 0);
        BlockPos lowRail = lowBed.up();
        BlockPos highRail = highBed.up();
        result.placementRecords.put(lowBed, new BlockRecord(lowBed, "minecraft:air", "minecraft:stone"));
        result.placementRecords.put(highBed, new BlockRecord(highBed, "minecraft:air", "minecraft:stone"));
        result.placementRecords.put(lowRail, new BlockRecord(lowRail, "minecraft:air", "minecraft:rail"));
        result.placementRecords.put(highRail, new BlockRecord(highRail, "minecraft:air", "minecraft:rail"));
        RoadRailPlacementPass.apply(result, true);
        Map<BlockPos, String> rails = railSpecs(result);
        test.assertTrue(rails.values().stream().anyMatch(s -> s.contains("ascending")),
            Text.literal("PlacementPass must emit ascending shape for height step"));
        Map<BlockPos, BlockArgumentParser.BlockResult> placed =
            writeRails(test, rails, new BlockPos(32, 1, 8));
        test.runAtTick(5, () -> {
            int survived = 0;
            for (BlockPos pos : placed.keySet()) {
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.isOf(Blocks.RAIL), Text.literal("Missing ramp rail at " + pos));
                test.assertTrue(actual.canPlaceAt(test.getWorld(), test.getAbsolutePos(pos)),
                    Text.literal("Unsupported ramp rail at " + pos));
                survived++;
            }
            test.assertTrue(survived == 2, Text.literal("Both ramp rails must survive, got " + survived));
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void placementPassFallsBackPoweredCurvesInWorld(TestContext test) throws CommandSyntaxException {
        RoadGenerationResult result = stairDiagonal("minecraft:powered_rail");
        RoadRailPlacementPass.apply(result, true);
        Map<BlockPos, String> rails = railSpecs(result);

        boolean sawVanillaCurveSpec = false;
        boolean sawPowered = false;
        for (String spec : rails.values()) {
            BlockSpec parsed = BlockSpec.parse(spec);
            String shape = parsed.property("shape");
            if ("minecraft:rail".equals(parsed.blockId())
                    && shape != null
                    && (shape.equals("north_east") || shape.equals("north_west")
                    || shape.equals("south_east") || shape.equals("south_west"))) {
                sawVanillaCurveSpec = true;
            }
            if ("minecraft:powered_rail".equals(parsed.blockId())) {
                sawPowered = true;
            }
        }
        test.assertTrue(sawVanillaCurveSpec,
            Text.literal("PlacementPass must emit vanilla curve specs on powered diagonal"));
        test.assertTrue(sawPowered,
            Text.literal("Straight segments should keep powered rail where legal"));

        Map<BlockPos, BlockArgumentParser.BlockResult> placed =
            writeRails(test, rails, new BlockPos(20, 1, 8));
        test.runAtTick(5, () -> {
            int vanilla = 0;
            int powered = 0;
            for (BlockPos pos : placed.keySet()) {
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.canPlaceAt(test.getWorld(), test.getAbsolutePos(pos)),
                    Text.literal("Unsupported at " + pos + ": " + actual));
                if (actual.isOf(Blocks.RAIL)) {
                    vanilla++;
                } else if (actual.isOf(Blocks.POWERED_RAIL)) {
                    powered++;
                } else {
                    test.assertTrue(false, Text.literal("Unexpected " + actual));
                }
            }
            test.assertTrue(vanilla > 0, Text.literal("World must contain vanilla curve fallback"));
            test.assertTrue(powered + vanilla >= 4, Text.literal("Too few rails survived"));
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void railSupportUsesRealBlockStateAndRejectsInvalidConstruction(TestContext test) {
        for (String support : java.util.List.of("minecraft:stone", "minecraft:stone_slab[type=top]",
                "minecraft:stone_slab[type=bottom]", "minecraft:stone_slab[type=invalid]",
                "minecraft:stone[unknown=true]", "custom:looks_like_slab[type=top]")) {
            var result = new RoadGenerationResult(0);
            BlockPos rail = new BlockPos(0, 65, 0);
            result.recordPlacementOverride(rail, "minecraft:air", "minecraft:rail[shape=east_west]");
            result.recordPlacementOverride(rail.down(), "minecraft:air", support);
            var report = RoadRailConnectivityValidator.validate(result);
            boolean valid = support.equals("minecraft:stone") || support.equals("minecraft:stone_slab[type=top]");
            test.assertTrue(report.hasIssues() != valid, Text.literal("Support classification: " + support));
        }
        test.complete();
    }

    /**
     * RFA04: Full production pipeline railway with diagonal/curve, slope, and bridge valley
     * written into a real Minecraft world and verified after neighbor updates.
     */
    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void realPipelineSlopedDiagonalBridgeRailwaySurvivesNeighborUpdates(TestContext test)
            throws CommandSyntaxException {
        var world = test.getWorld();
        var registry = world.getRegistryManager().getOrThrow(RegistryKeys.BLOCK);

        // Smooth ramp terrain for x in [6..16] (4->6), valley y=1 in [20..26], plateau y=6 elsewhere.
        TerrainSampler valleyTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                if (point.x >= 20.0 && point.x <= 26.0) {
                    return 1;
                }
                if (point.x <= 6.0) {
                    return 4;
                }
                if (point.x < 16.0) {
                    return (int) Math.round(4.0 + 2.0 * (point.x - 6.0) / 10.0);
                }
                return 6;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                int top = sampleSurfaceY(new Vec2d(x, z));
                return y <= top;
            }
        };
        for (int x = 2; x <= 42; x++) {
            int top = valleyTerrain.sampleSurfaceY(new Vec2d(x, 8));
            for (int z = 2; z <= 24; z++) {
                for (int y = 1; y <= top; y++) {
                    test.setBlockState(new BlockPos(x, y, z), Blocks.STONE.getDefaultState());
                }
            }
        }

        IBlockProjectionService projection = readOnlyProjection(test);
        var network = new RoadNetwork();
        var road = network.createRoad("rail-bridge-slope-gametest");
        road.setWidth(5);
        road.setIncludeSidewalk(false);
        road.setCenterLineStyle(CenterLineStyle.RAIL);
        road.setMarkingMaterial("minecraft:rail");
        // Straight sloped ramp (6,8)->(16,8) climbing 4->6, straight bridge (16,8)->(30,8) over valley,
        // then diagonal curve (30,8)->(38,16) at y=6.
        var n0 = network.createNode(new Vec2d(6, 8));
        var n1 = network.createNode(new Vec2d(16, 8));
        var n2 = network.createNode(new Vec2d(30, 8));
        var n3 = network.createNode(new Vec2d(38, 16));
        n0.setManualElevation(4.0, ManualElevationOrigin.USER);
        n1.setManualElevation(6.0, ManualElevationOrigin.USER);
        n2.setManualElevation(6.0, ManualElevationOrigin.USER);
        n3.setManualElevation(6.0, ManualElevationOrigin.USER);
        network.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());
        network.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), road.getId());
        network.createEdge(n2.getId(), n3.getId(), List.of(n2.getPosition(), n3.getPosition()), road.getId());

        var config = new RoadSystemConfig("rail-bridge-slope-gametest");
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeBikeLane(false);

        var generator = new RoadGenerator(config, SnapshotCoordinateService.uniformScale(1.0), projection);
        RoadGenerationResult result = new RoadNetworkGenerator(generator)
            .generatePreview(network, valleyTerrain)
            .aggregate();

        test.assertTrue(!result.expectedRailRuns.isEmpty(), Text.literal("Expected rail runs must be recorded"));
        test.assertTrue(!result.bridgeBlocks.isEmpty(), Text.literal("Valley crossing must generate real bridge structure"));
        test.assertTrue(!result.expectedBridgeDeckSurfaces.isEmpty(),
            Text.literal("Valley crossing must record expected bridge deck surfaces"));
        test.assertTrue(result.railBlockCount >= 20, Text.literal("Expected >=20 rails, got " + result.railBlockCount));
        test.assertTrue(result.railExpectedRunBreakCount == 0,
            Text.literal("Expected 0 run breaks, got " + result.railExpectedRunBreakCount
                + " runs=" + result.expectedRailRuns
                + " specs14_18=" + railSpecs(result).entrySet().stream()
                    .filter(e -> e.getKey().getX() >= 14 && e.getKey().getX() <= 18).toList()));
        test.assertTrue(result.railOrphanCount == 0 && result.railUnsupportedCount == 0
                && result.railShapeDiscontinuityCount == 0,
            Text.literal("Pipeline rail report has issues: orphan=" + result.railOrphanCount
                + " unsupported=" + result.railUnsupportedCount
                + " disc=" + result.railShapeDiscontinuityCount));

        Map<BlockPos, String> rails = railSpecs(result);
        List<BlockPos> sleepers = result.placementRecords.values().stream()
            .filter(r -> RoadMarkingGenerator.RAIL_SLEEPER_MATERIAL.equals(r.newBlockId))
            .map(r -> r.pos.toImmutable())
            .toList();
        test.assertTrue(!sleepers.isEmpty(), Text.literal("Expected sleepers to be placed along railway"));

        applyPipelineRecordsToWorld(test, result, registry);

        test.runAtTick(10, () -> {
            int shapeMatches = 0;
            for (Map.Entry<BlockPos, String> entry : rails.entrySet()) {
                BlockPos pos = entry.getKey();
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.isOf(Blocks.RAIL),
                    Text.literal("Pipeline rail missing after neighbor update at " + pos + ", got " + actual));
                test.assertTrue(actual.canPlaceAt(world, test.getAbsolutePos(pos)),
                    Text.literal("Pipeline rail fails canPlaceAt at " + pos));
                String expectedShape = BlockSpec.parse(entry.getValue()).property("shape");
                String actualShape = BlockSpec.parse(
                    BlockArgumentParser.stringifyBlockState(actual)).property("shape");
                if (expectedShape != null && expectedShape.equals(actualShape)) {
                    shapeMatches++;
                }
            }
            for (BlockPos sleeper : sleepers) {
                test.assertTrue(test.getBlockState(sleeper).isOf(Blocks.OAK_PLANKS),
                    Text.literal("Sleeper missing at " + sleeper));
            }
            // Verify real bridge deck over the valley (x in [20..26]) supports the railway in world.
            int bridgeDeckVerified = 0;
            for (int x = 20; x <= 26; x++) {
                BlockPos railOverValley = new BlockPos(x, 7, 8);
                test.assertTrue(test.getBlockState(railOverValley).isOf(Blocks.RAIL),
                    Text.literal("Bridge rail missing over valley at " + railOverValley));
                test.assertTrue(!test.getBlockState(railOverValley.down()).isAir(),
                    Text.literal("Bridge deck missing under rail at " + railOverValley.down()));
                bridgeDeckVerified++;
            }
            test.assertTrue(bridgeDeckVerified == 7, Text.literal("Expected 7 valley bridge deck cells"));
            test.assertTrue(shapeMatches == rails.size(),
                Text.literal("All pipeline rail shapes must match world state: " + shapeMatches + "/" + rails.size()));
            test.complete();
        });
    }

    /**
     * RFA04: Full production pipeline powered-rail diagonal/curve must fall back to vanilla rail
     * on curves while keeping powered rail on straights, and survive Minecraft neighbor updates.
     */
    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void realPipelinePoweredCurveRailwayFallbackSurvivesNeighborUpdates(TestContext test)
            throws CommandSyntaxException {
        var world = test.getWorld();
        var registry = world.getRegistryManager().getOrThrow(RegistryKeys.BLOCK);

        TerrainSampler flat = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return 4;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= 4;
            }
        };
        for (int x = 2; x <= 40; x++) {
            for (int z = 2; z <= 24; z++) {
                for (int y = 1; y <= 4; y++) {
                    test.setBlockState(new BlockPos(x, y, z), Blocks.STONE.getDefaultState());
                }
            }
        }

        IBlockProjectionService projection = readOnlyProjection(test);
        var network = new RoadNetwork();
        var road = network.createRoad("powered-curve-rail-gametest");
        road.setWidth(5);
        road.setIncludeSidewalk(false);
        road.setCenterLineStyle(CenterLineStyle.RAIL);
        road.setMarkingMaterial("minecraft:powered_rail");
        var n0 = network.createNode(new Vec2d(6, 8));
        var n1 = network.createNode(new Vec2d(34, 18));
        n0.setManualElevation(4.0, ManualElevationOrigin.USER);
        n1.setManualElevation(4.0, ManualElevationOrigin.USER);
        network.createEdge(
            n0.getId(), n1.getId(),
            List.of(new Vec2d(6, 8), new Vec2d(18, 8), new Vec2d(24, 14), new Vec2d(34, 18)),
            road.getId());

        var config = new RoadSystemConfig("powered-curve-rail-gametest");
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeBikeLane(false);

        var generator = new RoadGenerator(config, SnapshotCoordinateService.uniformScale(1.0), projection);
        RoadGenerationResult result = new RoadNetworkGenerator(generator)
            .generatePreview(network, flat)
            .aggregate();

        test.assertTrue(result.railExpectedRunBreakCount == 0 && result.railShapeDiscontinuityCount == 0
                && result.railUnsupportedCount == 0,
            Text.literal("Powered curve pipeline rail report has issues"));

        Map<BlockPos, String> rails = railSpecs(result);
        applyPipelineRecordsToWorld(test, result, registry);

        test.runAtTick(10, () -> {
            int vanillaCurves = 0;
            int poweredStraights = 0;
            for (Map.Entry<BlockPos, String> entry : rails.entrySet()) {
                BlockPos pos = entry.getKey();
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.isOf(Blocks.RAIL) || actual.isOf(Blocks.POWERED_RAIL),
                    Text.literal("Unexpected block at rail pos " + pos + ": " + actual));
                test.assertTrue(actual.canPlaceAt(world, test.getAbsolutePos(pos)),
                    Text.literal("Powered/fallback rail fails canPlaceAt at " + pos));
                String expectedShape = BlockSpec.parse(entry.getValue()).property("shape");
                String actualShape = BlockSpec.parse(
                    BlockArgumentParser.stringifyBlockState(actual)).property("shape");
                test.assertTrue(expectedShape != null && expectedShape.equals(actualShape),
                    Text.literal("Shape mismatch at " + pos + ": expected=" + expectedShape + " actual=" + actualShape));
                if (actual.isOf(Blocks.RAIL)) {
                    vanillaCurves++;
                } else if (actual.isOf(Blocks.POWERED_RAIL)) {
                    poweredStraights++;
                }
            }
            test.assertTrue(vanillaCurves > 0, Text.literal("Expected vanilla rail curve fallbacks"));
            test.assertTrue(poweredStraights > 0, Text.literal("Expected powered rails on straight segments"));
            test.complete();
        });
    }

    /**
     * Phase 2.6.3.2 (TCA01): Real-world Minecraft terrain modification inside the road corridor
     * must advance worldTerrainEpoch so any preview session bound to the old epoch is invalidated,
     * and regenerating against the live ServerWorld must reflect the modified terrain.
     */
    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void realWorldTerrainModificationInvalidatesPreviewAndUpdatesGeneration(TestContext test) {
        var world = test.getWorld();
        for (int x = 4; x <= 32; x++) {
            for (int z = 4; z <= 14; z++) {
                for (int y = 1; y <= 4; y++) {
                    test.setBlockState(new BlockPos(x, y, z), Blocks.STONE.getDefaultState());
                }
            }
        }

        IBlockProjectionService projection = readOnlyProjection(test);
        var network = new RoadNetwork();
        var road = network.createRoad("tca01-terrain-gametest");
        road.setWidth(5);
        road.setIncludeSidewalk(false);
        var n0 = network.createNode(new Vec2d(6, 9));
        var n1 = network.createNode(new Vec2d(30, 9));
        network.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());

        var config = new RoadSystemConfig("tca01-terrain-gametest");
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeBikeLane(false);

        TerrainSampler liveWorldSampler = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                int bx = (int) Math.floor(point.x);
                int bz = (int) Math.floor(point.y);
                for (int y = 16; y >= 1; y--) {
                    if (!test.getBlockState(new BlockPos(bx, y, bz)).isAir()) {
                        return y;
                    }
                }
                return 1;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return !test.getBlockState(new BlockPos(x, y, z)).isAir();
            }
        };

        var generator = new RoadGenerator(config, SnapshotCoordinateService.uniformScale(1.0), projection);
        var netGen = new RoadNetworkGenerator(generator);

        // 1) Start & complete preview session at initial terrain epoch
        var sessionBefore = netGen.beginPreviewSession(network, liveWorldSampler);
        long epochBefore = sessionBefore.terrainEpoch();
        var previewBefore = netGen.generatePreview(network, liveWorldSampler);
        int placementsBefore = previewBefore.aggregate().placementRecords.size();
        test.assertTrue(placementsBefore > 0, Text.literal("Initial preview must produce placements"));

        // 2) Modify real Minecraft terrain in the road corridor (raise a 5x5 stone mound at x=16..20, z=7..11, y=5..8)
        for (int x = 16; x <= 20; x++) {
            for (int z = 7; z <= 11; z++) {
                for (int y = 5; y <= 8; y++) {
                    test.setBlockState(new BlockPos(x, y, z), Blocks.STONE.getDefaultState());
                }
            }
        }
        // Trigger terrain invalidation just as world block listener / terrain edit does
        com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
        long epochAfter = com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        test.assertTrue(epochAfter > epochBefore,
            Text.literal("Terrain modification must advance worldTerrainEpoch so old preview is invalidated"));

        // 3) Re-generate against modified live world -> new session captures new epoch & updated cut/placements
        var sessionAfter = netGen.beginPreviewSession(network, liveWorldSampler);
        test.assertTrue(sessionAfter.terrainEpoch() == epochAfter,
            Text.literal("New preview session must bind to updated worldTerrainEpoch"));
        var previewAfter = netGen.generatePreview(network, liveWorldSampler);
        test.assertTrue(previewAfter.aggregate().cutVolume > previewBefore.aggregate().cutVolume
                || previewAfter.aggregate().placementRecords.size() != placementsBefore,
            Text.literal("Regenerated preview must reflect modified Minecraft terrain mound"));
        test.complete();
    }

    private static IBlockProjectionService readOnlyProjection(TestContext test) {
        return new IBlockProjectionService() {
            @Override
            public PlacementReadiness checkWorldModificationReadiness() {
                return PlacementReadiness.ok();
            }

            @Override
            public String getBlockIdAt(BlockPos pos) {
                return BlockArgumentParser.stringifyBlockState(test.getBlockState(pos));
            }

            @Override
            public boolean setBlockAt(BlockPos pos, String blockId) {
                throw new UnsupportedOperationException("Preview projection is read-only");
            }
        };
    }

    private static void applyPipelineRecordsToWorld(
            TestContext test,
            RoadGenerationResult result,
            net.minecraft.registry.RegistryWrapper.Impl<Block> registry) throws CommandSyntaxException {
        var world = test.getWorld();
        List<BlockRecord> structural = result.placementRecords.values().stream()
            .filter(r -> r != null && r.newBlockId != null
                && !"minecraft:air".equals(r.newBlockId)
                && !RoadRailShapeResolver.isRailBlockId(r.newBlockId))
            .sorted(Comparator.comparingInt(r -> r.pos.getY()))
            .toList();
        List<BlockRecord> airRecords = result.placementRecords.values().stream()
            .filter(r -> r != null && "minecraft:air".equals(r.newBlockId))
            .sorted(Comparator.comparingInt(r -> r.pos.getY()))
            .toList();
        List<BlockRecord> railRecords = result.placementRecords.values().stream()
            .filter(r -> r != null && RoadRailShapeResolver.isRailBlockId(r.newBlockId))
            .sorted(Comparator.comparingInt(r -> r.pos.getY()))
            .toList();

        for (BlockRecord record : structural) {
            var parsed = BlockArgumentParser.block(registry, record.newBlockId, false);
            world.setBlockState(test.getAbsolutePos(record.pos), parsed.blockState(), Block.NOTIFY_ALL);
        }
        for (BlockRecord record : airRecords) {
            var parsed = BlockArgumentParser.block(registry, record.newBlockId, false);
            world.setBlockState(test.getAbsolutePos(record.pos), parsed.blockState(), Block.NOTIFY_ALL);
        }
        for (BlockRecord record : railRecords) {
            var parsed = BlockArgumentParser.block(registry, record.newBlockId, false);
            world.setBlockState(test.getAbsolutePos(record.pos), parsed.blockState(), Block.NOTIFY_ALL);
        }
    }

    private static RoadGenerationResult stairDiagonal(String material) {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos[] cols = {
            new BlockPos(0, 65, 0),
            new BlockPos(1, 65, 0),
            new BlockPos(1, 65, 1),
            new BlockPos(2, 65, 1),
            new BlockPos(2, 65, 2),
            new BlockPos(3, 65, 2),
            new BlockPos(3, 65, 3)
        };
        for (BlockPos rail : cols) {
            BlockPos bed = rail.down();
            result.placementRecords.put(bed, new BlockRecord(bed, "minecraft:air", "minecraft:stone"));
            result.placementRecords.put(rail, new BlockRecord(rail, "minecraft:air", material));
        }
        return result;
    }

    private static Map<BlockPos, String> railSpecs(RoadGenerationResult result) {
        Map<BlockPos, String> rails = new LinkedHashMap<>();
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record != null && RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
                rails.put(entry.getKey().toImmutable(), record.newBlockId);
            }
        }
        return rails;
    }

    private static Map<BlockPos, BlockArgumentParser.BlockResult> writeRails(
            TestContext test,
            Map<BlockPos, String> rails,
            BlockPos origin) throws CommandSyntaxException {
        var registry = test.getWorld().getRegistryManager().getOrThrow(RegistryKeys.BLOCK);
        int minX = rails.keySet().stream().mapToInt(BlockPos::getX).min().orElse(0);
        int minY = rails.keySet().stream().mapToInt(BlockPos::getY).min().orElse(0);
        int minZ = rails.keySet().stream().mapToInt(BlockPos::getZ).min().orElse(0);
        Map<BlockPos, BlockArgumentParser.BlockResult> placed = new LinkedHashMap<>();
        for (Map.Entry<BlockPos, String> entry : rails.entrySet()) {
            BlockPos src = entry.getKey();
            BlockPos local = new BlockPos(
                origin.getX() + (src.getX() - minX),
                origin.getY() + (src.getY() - minY),
                origin.getZ() + (src.getZ() - minZ));
            test.setBlockState(local.down(), Blocks.STONE);
            var parsed = BlockArgumentParser.block(registry, entry.getValue(), false);
            test.assertTrue(
                test.getWorld().setBlockState(
                    test.getAbsolutePos(local), parsed.blockState(), Block.NOTIFY_ALL),
                Text.literal("Failed to place " + entry.getValue()));
            placed.put(local, parsed);
        }
        return placed;
    }
}
