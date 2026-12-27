package com.plot.plugin.road.lamp;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.PlacementReadiness;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.terrain.RoadTerrainStyle;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.command.argument.BlockArgumentParser;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class RoadLampGameTest {
    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void generatedBridgeFacilitiesSurviveNeighborUpdates(TestContext test) throws CommandSyntaxException {
        generatedBridgeFacilities(test, false);
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void generatedMedianAndFullLampsSurviveNeighborUpdates(TestContext test) throws CommandSyntaxException {
        generatedBridgeFacilities(test, true);
    }

    private void generatedBridgeFacilities(TestContext test, boolean median) throws CommandSyntaxException {
        var world = test.getWorld();
        var registry = world.getRegistryManager().getOrThrow(RegistryKeys.BLOCK);
        TerrainSampler terrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return point.x >= 16 && point.x <= 30 ? 2 : 8;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= sampleSurfaceY(new Vec2d(x, z));
            }
        };
        for (int x = 4; x <= 43; x++) {
            for (int z = 4; z <= 20; z++) {
                int y = terrain.sampleSurfaceY(new Vec2d(x, z));
                test.setBlockState(new BlockPos(x, y, z), Blocks.STONE);
            }
        }
        IBlockProjectionService projection = new IBlockProjectionService() {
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
        var network = new RoadNetwork();
        var road = network.createRoad("facility-bridge");
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(3);
        road.setIncludeBridgeGuardrail(true);
        if (median) {
            road.setLaneCount(2);
            road.setCenterLineStyle(com.plot.plugin.road.model.section.CenterLineStyle.DOUBLE_SOLID);
            road.getCrossSection().setMedian(new com.plot.plugin.road.model.section.Median(
                true, 2, 3, "minecraft:stone_bricks"));
        }
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(new RoadLampPlacement(
            RoadLampPresets.ALL.getFirst().style(),
            median ? RoadLampPlacement.Sides.MEDIAN : RoadLampPlacement.Sides.BOTH,
            8, median ? 0 : 1, 2, true, true));
        var start = network.createNode(new Vec2d(8, 12));
        var end = network.createNode(new Vec2d(38, 12));
        start.setManualElevation(8.0, ManualElevationOrigin.USER);
        end.setManualElevation(8.0, ManualElevationOrigin.USER);
        network.createEdge(start.getId(), end.getId(), List.of(start.getPosition(), end.getPosition()), road.getId());
        var config = new RoadSystemConfig("bridge-facilities-gametest");
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeBikeLane(false);
        var generator = new RoadGenerator(config, SnapshotCoordinateService.uniformScale(1.0), projection);
        var result = new RoadNetworkGenerator(generator).generatePreview(network, terrain).aggregate();
        var deckLamps = result.acceptedRoadLamps.stream().filter(RoadLampPlanner.Candidate::bridgeDeck).toList();
        test.assertTrue(!deckLamps.isEmpty(), Text.literal("Expected a complete lamp on the bridge deck"));

        Map<BlockPos, BlockArgumentParser.BlockResult> expected = new LinkedHashMap<>();
        for (var record : result.placementRecords.values().stream()
                .sorted(Comparator.comparingInt(record -> record.pos.getY())).toList()) {
            var parsed = BlockArgumentParser.block(registry, record.newBlockId, false);
            world.setBlockState(test.getAbsolutePos(record.pos), parsed.blockState(), Block.NOTIFY_ALL);
        }
        for (var lamp : deckLamps) {
            for (var voxel : lamp.voxels()) {
                expected.put(voxel.position(), BlockArgumentParser.block(registry, voxel.block(), false));
            }
            var bearing = lamp.support().down();
            if (median) {
                for (int dy = 0; dy < 3; dy++) {
                    var block = lamp.support().down(dy);
                    test.assertTrue(result.placementLayers.get(block) == RoadSolidLayer.MEDIAN,
                        Text.literal("Missing designed median below lamp at " + block));
                    expected.put(block, BlockArgumentParser.block(
                        registry, result.placementRecords.get(block).newBlockId, false));
                }
            } else {
                test.assertTrue(result.placementLayers.get(bearing) == RoadSolidLayer.BRIDGE,
                    Text.literal("Missing planned bearing below deck lamp at " + bearing));
            }
            expected.put(bearing, BlockArgumentParser.block(
                registry, result.placementRecords.get(bearing).newBlockId, false));
        }
        int railCount = 0;
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() == RoadSolidLayer.GUARDRAIL) {
                var pos = entry.getKey();
                expected.put(pos, BlockArgumentParser.block(registry, result.placementRecords.get(pos).newBlockId, false));
                railCount++;
            }
        }
        test.assertTrue(railCount > 0, Text.literal("Expected guardrails on the generated bridge"));
        test.runAtTick(5, () -> {
            expected.forEach((pos, parsed) -> {
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.isOf(parsed.blockState().getBlock())
                        && parsed.properties().keySet().stream().allMatch(property ->
                            actual.get(property).equals(parsed.blockState().get(property))),
                    Text.literal("Bridge facility changed or vanished at " + pos));
                test.assertTrue(actual.canPlaceAt(world, test.getAbsolutePos(pos)),
                    Text.literal("Unsupported bridge facility at " + pos));
            });
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void allPresetsSurvivePlacementAndNeighborUpdates(TestContext test) throws CommandSyntaxException {
        var world = test.getWorld();
        var registry = world.getRegistryManager().getOrThrow(RegistryKeys.BLOCK);
        Map<BlockPos, BlockArgumentParser.BlockResult> expected = new LinkedHashMap<>();
        for (int i = 0; i < RoadLampPresets.ALL.size(); i++) {
            var preset = RoadLampPresets.ALL.get(i);
            BlockPos base = new BlockPos(6 + 12 * (i % 4), 2, 6 + 12 * (i / 4));
            test.assertTrue(base.getZ() < 49, Text.literal("Expand lamp_yard for " + preset.id()));
            test.setBlockState(base.down(), Blocks.STONE);
            var lamp = RoadLampCompiler.position(RoadLampCompiler.compile(preset.style()), base, 1, 0);
            for (var voxel : lamp) {
                var local = voxel.position();
                test.assertTrue(local.getX() >= 0 && local.getX() < 49 && local.getZ() >= 0 && local.getZ() < 49
                        && local.getY() >= 0 && local.getY() < 28,
                    Text.literal("Outside lamp_yard: " + preset.id() + " at " + local));
                var parsed = BlockArgumentParser.block(registry, voxel.block(), false);
                test.assertTrue(expected.putIfAbsent(voxel.position(), parsed) == null,
                    Text.literal("Overlapping test position for " + preset.id()));
                var pos = test.getAbsolutePos(voxel.position());
                test.assertTrue(world.setBlockState(pos, parsed.blockState(), Block.NOTIFY_ALL),
                    Text.literal("Failed to set " + voxel.block() + " in " + preset.id()));
            }
        }
        test.runAtTick(5, () -> {
            expected.forEach((pos, parsed) -> {
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.isOf(parsed.blockState().getBlock())
                        && parsed.properties().keySet().stream().allMatch(property ->
                            actual.get(property).equals(parsed.blockState().get(property))),
                    Text.literal("Changed or missing block at " + pos + ": expected " + parsed.blockState()));
                test.assertTrue(actual.canPlaceAt(world, test.getAbsolutePos(pos)),
                    Text.literal("Unsupported " + actual + " at " + pos));
            });
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void plannedHangingLampMatchesTheWorldAndRestoresItsBaseline(TestContext test) throws CommandSyntaxException {
        var world = test.getWorld();
        var registry = world.getRegistryManager().getOrThrow(RegistryKeys.BLOCK);
        var support = new BlockPos(6, 1, 6);
        var style = RoadLampPresets.ALL.stream().filter(preset -> preset.id().equals("wooden_hanging_twin"))
            .findFirst().orElseThrow().style();
        var shape = RoadLampCompiler.position(RoadLampCompiler.compile(style), support.up(), 0, -1);
        var result = new RoadGenerationResult(20);
        result.recordPlacementOverride(support, "minecraft:dirt", "minecraft:stone");
        result.placementLayers.put(support, RoadSolidLayer.SIDEWALK);
        var foundation = new ExpectedRoadSurface(support, "minecraft:stone", RoadSolidLayer.SIDEWALK, "edge");
        result.recordExpectedRoadSurface(foundation);
        result.roadLampCandidates.add(new RoadLampPlanner.Candidate(foundation, false, shape));
        test.setBlockState(support, Blocks.DIRT);
        RoadLampPlacementPass.apply(result, Set.of(), pos ->
            BlockArgumentParser.stringifyBlockState(test.getBlockState(pos)));
        test.assertTrue(result.streetlightCount == 1, Text.literal("Expected one complete planned lamp"));

        var writes = new ArrayList<>(result.placementRecords.values());
        for (var write : writes) {
            var state = BlockArgumentParser.block(registry, write.newBlockId, false).blockState();
            world.setBlockState(test.getAbsolutePos(write.pos), state, Block.NOTIFY_ALL);
        }
        test.runAtTick(5, () -> {
            for (var voxel : shape) {
                var record = result.placementRecords.get(voxel.position());
                test.assertTrue(record != null && record.newBlockId.equals(voxel.block()),
                    Text.literal("Placement differs from the compiled block at " + voxel.position()));
                var expected = parseBlockArgument(test, voxel.block());
                var actual = test.getBlockState(voxel.position());
                test.assertTrue(actual.isOf(expected.blockState().getBlock())
                        && expected.properties().keySet().stream().allMatch(property ->
                            actual.get(property).equals(expected.blockState().get(property))),
                    Text.literal("World differs from the placement at " + voxel.position()));
            }
            for (var write : writes.reversed()) {
                var previous = parseBlockArgument(test, write.previousBlockId).blockState();
                world.setBlockState(test.getAbsolutePos(write.pos), previous, Block.NOTIFY_ALL);
            }
            test.runAtTick(8, () -> {
                test.expectBlock(Blocks.DIRT, support);
                for (var voxel : shape) test.expectBlock(Blocks.AIR, voxel.position());
                test.complete();
            });
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void multiLevelCustomMaterialsSurvivePlacement(TestContext test) throws CommandSyntaxException {
        var world = test.getWorld();
        var registry = world.getRegistryManager().getOrThrow(RegistryKeys.BLOCK);
        var style = new RoadLampStyle(
            "三层验收",
            18,
            RoadLampStyle.Material.METAL,
            true,
            java.util.List.of(
                new RoadLampStyle.Level(5, RoadLampStyle.Layout.TWIN, RoadLampStyle.Mount.TOP, 2, 1,
                    RoadLampStyle.Light.LANTERN),
                new RoadLampStyle.Level(11, RoadLampStyle.Layout.INWARD, RoadLampStyle.Mount.HOOD, 2, 1,
                    RoadLampStyle.Light.SEA),
                new RoadLampStyle.Level(17, RoadLampStyle.Layout.OUTWARD, RoadLampStyle.Mount.CHAIN, 2, 2,
                    RoadLampStyle.Light.LANTERN)),
            RoadLampStyle.Detail.NONE,
            RoadLampStyle.MaterialOverrides.NONE
                .withPole("minecraft:polished_andesite")
                .withBeam("minecraft:glass")
                .withTrim("minecraft:smooth_stone")
                .withSlab("minecraft:stone_slab"));
        var base = new BlockPos(20, 2, 20);
        test.setBlockState(base.down(), Blocks.STONE);
        var lamp = RoadLampCompiler.position(RoadLampCompiler.compile(style), base, 1, 0);
        test.assertTrue(RoadLampCompiler.compiledHeadCount(lamp) == 4,
            Text.literal("expected 4 fixtures for twin+inward+outward"));
        // LFE06: compiled result must retain custom pole/beam materials, not theme fallbacks.
        long andesite = lamp.stream().filter(v -> v.block().contains("polished_andesite")).count();
        long glass = lamp.stream().filter(v -> v.block().contains("glass")).count();
        test.assertTrue(andesite > 0, Text.literal("expected polished_andesite pole voxels"));
        test.assertTrue(glass > 0, Text.literal("expected glass beam voxels"));
        boolean hangingLantern = lamp.stream().anyMatch(v ->
            v.fixture() && v.block().contains("lantern") && v.block().contains("hanging=true"));
        test.assertTrue(hangingLantern, Text.literal("expected hanging lantern fixture state"));
        Map<BlockPos, BlockArgumentParser.BlockResult> expected = new LinkedHashMap<>();
        for (var voxel : lamp) {
            var parsed = BlockArgumentParser.block(registry, voxel.block(), false);
            test.assertTrue(expected.putIfAbsent(voxel.position(), parsed) == null,
                Text.literal("Overlapping voxel at " + voxel.position()));
            var pos = test.getAbsolutePos(voxel.position());
            test.assertTrue(world.setBlockState(pos, parsed.blockState(), Block.NOTIFY_ALL),
                Text.literal("Failed to set " + voxel.block()));
        }
        test.runAtTick(5, () -> {
            expected.forEach((pos, parsed) -> {
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.isOf(parsed.blockState().getBlock()),
                    Text.literal("Missing custom-material block at " + pos));
                test.assertTrue(actual.canPlaceAt(world, test.getAbsolutePos(pos)),
                    Text.literal("Unsupported " + actual + " at " + pos));
            });
            test.complete();
        });
    }

    private static BlockArgumentParser.BlockResult parseBlockArgument(TestContext test, String argument) {
        var registry = test.getWorld().getRegistryManager().getOrThrow(RegistryKeys.BLOCK);
        try {
            return BlockArgumentParser.block(registry, argument, false);
        } catch (CommandSyntaxException e) {
            throw new AssertionError(argument, e);
        }
    }
}
