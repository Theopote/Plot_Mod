package com.plot.plugin.road.lamp;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.PlacementReadiness;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.plugin.road.terrain.RoadTerrainStyle;
import com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign;
import com.plot.plugin.road.tunnel.TunnelLightMount;
import com.plot.plugin.road.tunnel.TunnelLightMountRules;
import com.plot.plugin.road.tunnel.TunnelLightingMode;
import com.plot.plugin.road.tunnel.TunnelStyle;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.command.argument.BlockArgumentParser;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Phase 2.5.3.4.1 (TFB04/TFB07): real Minecraft block-update GameTests verifying:
 * 1) Full road generation pipeline through a natural gravel mountain (no hand-built roof),
 *    confirming gravel does not collapse into the tunnel cavity/road and natural top cover survives.
 * 2) Embedded sea_lantern, auto-resolved hanging lantern, and facing-resolved wall_torch
 *    survive neighbor updates and satisfy {@code canPlaceAt}.
 */
public final class RoadTunnelGameTest {

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void realPipelineShortGravelTunnelSurvivesNeighborUpdates(TestContext test) throws CommandSyntaxException {
        var world = test.getWorld();
        var registry = world.getRegistryManager().getOrThrow(RegistryKeys.BLOCK);

        // 1) Initialize a natural gravel mountain (x in [12..32], z in [4..20], y=5..14 all GRAVEL).
        //    No pre-built stone roof: the real road pipeline must build lining & stabilize gravel itself.
        TerrainSampler gravelMountain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return point.x >= 12.0 && point.x <= 32.0 ? 14 : 4;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= (x >= 12 && x <= 32 ? 14 : 4);
            }

            @Override
            public boolean isGravityAffectedBlock(int x, int y, int z) {
                return x >= 12 && x <= 32 && y >= 5 && y <= 14;
            }
        };
        for (int x = 4; x <= 40; x++) {
            for (int z = 4; z <= 20; z++) {
                int topY = x >= 12 && x <= 32 ? 14 : 4;
                for (int y = 1; y <= topY; y++) {
                    Block block = (x >= 12 && x <= 32 && y >= 5) ? Blocks.GRAVEL : Blocks.STONE;
                    test.setBlockState(new BlockPos(x, y, z), block.getDefaultState());
                }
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

        // 2) Run the real road/tunnel generation pipeline with plain "minecraft:lantern" (TFB04 auto-hanging).
        var network = new RoadNetwork();
        var road = network.createRoad("gravel-tunnel-gametest");
        road.setWidth(5);
        road.setIncludeSidewalk(false);
        var start = network.createNode(new Vec2d(6, 12));
        var end = network.createNode(new Vec2d(38, 12));
        start.setManualElevation(4.0, ManualElevationOrigin.USER);
        end.setManualElevation(4.0, ManualElevationOrigin.USER);
        network.createEdge(start.getId(), end.getId(), List.of(start.getPosition(), end.getPosition()), road.getId());

        var config = new RoadSystemConfig("gravel-tunnel-gametest");
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeBikeLane(false);
        TunnelStyle tunnelStyle = config.getTunnelStyle().copy();
        tunnelStyle.setLightMount(TunnelLightMount.PROTRUDING);
        tunnelStyle.setLightingMode(TunnelLightingMode.CEILING_BAND);
        tunnelStyle.setLightSpacing(5);
        tunnelStyle.setLightMaterial("minecraft:lantern");
        config.setTunnelStyle(tunnelStyle);

        var generator = new RoadGenerator(config, SnapshotCoordinateService.uniformScale(1.0), projection);
        RoadGenerationResult result = new RoadNetworkGenerator(generator).generatePreview(network, gravelMountain).aggregate();

        test.assertTrue(!result.expectedTunnelCavity.isEmpty(),
            Text.literal("Real pipeline must excavate tunnel cavity through gravel mountain"));
        test.assertTrue(!result.expectedTunnelLining.isEmpty(),
            Text.literal("Real pipeline must generate tunnel lining through gravel mountain"));

        List<BlockPos> placedLights = new ArrayList<>();
        for (var entry : result.placementRecords.entrySet()) {
            BlockPos pos = entry.getKey();
            if (result.placementLayers.get(pos) == RoadSolidLayer.TUNNEL) {
                Integer pri = result.placementMaterialPriorities.get(pos);
                if (pri != null && pri >= RoadSolidMaterialPriority.DECORATIVE
                        && !"minecraft:air".equals(entry.getValue().newBlockId)) {
                    placedLights.add(pos);
                }
            }
        }
        test.assertTrue(!placedLights.isEmpty(),
            Text.literal("Real pipeline must place ceiling lanterns inside gravel tunnel"));

        // 3) Apply generated placement records in construction order:
        //    structural solids (lining, gravity-stabilized overburden, pavement) first, then cavity air & lights.
        List<BlockRecord> solids = result.placementRecords.values().stream()
            .filter(r -> !"minecraft:air".equals(r.newBlockId) && !placedLights.contains(r.pos))
            .sorted(Comparator.comparingInt(r -> r.pos.getY()))
            .toList();
        List<BlockRecord> cavityAndLights = result.placementRecords.values().stream()
            .filter(r -> "minecraft:air".equals(r.newBlockId) || placedLights.contains(r.pos))
            .sorted(Comparator.comparingInt(r -> r.pos.getY()))
            .toList();

        for (BlockRecord record : solids) {
            var parsed = BlockArgumentParser.block(registry, record.newBlockId, false);
            world.setBlockState(test.getAbsolutePos(record.pos), parsed.blockState(), Block.NOTIFY_ALL);
        }
        for (BlockRecord record : cavityAndLights) {
            var parsed = BlockArgumentParser.block(registry, record.newBlockId, false);
            world.setBlockState(test.getAbsolutePos(record.pos), parsed.blockState(), Block.NOTIFY_ALL);
        }

        // 4) After 15 ticks of Minecraft gravity & neighbor updates, verify cavity, pavement, overburden & lights.
        test.runAtTick(15, () -> {
            for (BlockPos cavityPos : result.expectedTunnelCavity) {
                BlockState state = test.getBlockState(cavityPos);
                test.assertTrue(!state.isOf(Blocks.GRAVEL),
                    Text.literal("Gravel collapsed into tunnel cavity at " + cavityPos));
                boolean ok = state.isAir()
                    || placedLights.contains(cavityPos)
                    || result.expectedTunnelLining.contains(cavityPos);
                test.assertTrue(ok,
                    Text.literal("Unexpected obstruction in tunnel cavity at " + cavityPos + ": " + state));
            }
            for (var surface : result.expectedRoadSurfaces.values()) {
                if (surface.isCarriageway()) {
                    BlockPos aboveRoad = surface.position().up();
                    BlockState aboveState = test.getBlockState(aboveRoad);
                    test.assertTrue(!aboveState.isOf(Blocks.GRAVEL),
                        Text.literal("Gravel fell onto road pavement at " + aboveRoad));
                }
            }
            // Natural top gravel surface at y=14 over tunnel core must stay intact (not punched through).
            for (int x = 16; x <= 28; x++) {
                BlockPos topSurface = new BlockPos(x, 14, 12);
                test.assertTrue(test.getBlockState(topSurface).isOf(Blocks.GRAVEL),
                    Text.literal("Natural top gravel cover must remain intact at " + topSurface));
            }
            for (BlockPos lightPos : placedLights) {
                BlockState state = test.getBlockState(lightPos);
                test.assertTrue(state.isOf(Blocks.LANTERN),
                    Text.literal("Auto-hanging lantern must survive at " + lightPos + ", got " + state));
                test.assertTrue(state.canPlaceAt(world, test.getAbsolutePos(lightPos)),
                    Text.literal("Lantern must satisfy canPlaceAt at " + lightPos));
            }
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void embeddedLanternAndWallTorchSurviveNeighborUpdates(TestContext test) throws CommandSyntaxException {
        BlockPos origin = new BlockPos(10, 2, 24);
        var lookup = test.getWorld().createCommandRegistryWrapper(RegistryKeys.BLOCK);

        // Build solid roof at y=5 and west wall at x=-1, y=3..5.
        for (int dx = -1; dx <= 3; dx++) {
            test.setBlockState(origin.add(dx, 5, 0), Blocks.STONE_BRICKS.getDefaultState());
        }
        for (int dy = 2; dy <= 5; dy++) {
            test.setBlockState(origin.add(-1, dy, 0), Blocks.STONE_BRICKS.getDefaultState());
        }

        BlockPos embeddedPos = origin.add(0, 5, 0);
        BlockPos hangingPos = origin.add(2, 4, 0);
        BlockPos wallTorchPos = origin.add(0, 3, 0);

        // TFB04: verify resolvePlacedLightMaterial emits valid Minecraft BlockStates for plain lantern & wall_torch.
        String resolvedLantern = TunnelLightMountRules.resolvePlacedLightMaterial(
            "minecraft:lantern", hangingPos, p -> p.equals(hangingPos.up()));
        String resolvedWallTorch = TunnelLightMountRules.resolvePlacedLightMaterial(
            "minecraft:wall_torch", wallTorchPos, p -> p.equals(wallTorchPos.west()));
        test.assertTrue("minecraft:lantern[hanging=true]".equals(resolvedLantern),
            Text.literal("Expected hanging lantern spec, got " + resolvedLantern));
        test.assertTrue("minecraft:wall_torch[facing=east]".equals(resolvedWallTorch),
            Text.literal("Expected east-facing wall_torch spec, got " + resolvedWallTorch));

        BlockState hangingLanternState = BlockArgumentParser.block(lookup, resolvedLantern, false).blockState();
        BlockState wallTorchState = BlockArgumentParser.block(lookup, resolvedWallTorch, false).blockState();

        test.setBlockState(embeddedPos, Blocks.SEA_LANTERN.getDefaultState());
        test.setBlockState(hangingPos, hangingLanternState);
        test.setBlockState(wallTorchPos, wallTorchState);

        // Verify TunnelFinalVoxelValidator agrees on the equivalent result snapshot with EmbeddedTunnelLightDesign.
        RoadGenerationResult result = new RoadGenerationResult(0);
        for (BlockPos support : List.of(origin.add(2, 5, 0), origin.add(1, 5, 0), origin.add(-1, 3, 0))) {
            result.placementRecords.put(support, new BlockRecord(support, "minecraft:stone", "minecraft:stone_bricks"));
            result.placementLayers.put(support, RoadSolidLayer.TUNNEL);
            result.placementMaterialPriorities.put(support, RoadSolidMaterialPriority.STRUCTURAL);
        }
        result.placementRecords.put(embeddedPos, new BlockRecord(embeddedPos, "minecraft:stone", "minecraft:sea_lantern"));
        result.placementLayers.put(embeddedPos, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(embeddedPos, RoadSolidMaterialPriority.DECORATIVE);
        result.recordExpectedTunnelLining(embeddedPos);
        result.recordEmbeddedTunnelLight(embeddedPos,
            new EmbeddedTunnelLightDesign("edge-gt", "minecraft:sea_lantern", "minecraft:stone_bricks"));
        result.placementRecords.put(hangingPos, new BlockRecord(hangingPos, "minecraft:air", resolvedLantern));
        result.placementLayers.put(hangingPos, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(hangingPos, RoadSolidMaterialPriority.DECORATIVE);
        result.placementRecords.put(wallTorchPos, new BlockRecord(wallTorchPos, "minecraft:air", resolvedWallTorch));
        result.placementLayers.put(wallTorchPos, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(wallTorchPos, RoadSolidMaterialPriority.DECORATIVE);
        var report = TunnelFinalVoxelValidator.validate(result, null);
        test.assertTrue(report.isClean(), Text.literal("Validator must accept valid embedded/lantern/wall_torch: " + report));

        test.runAtTick(8, () -> {
            test.assertTrue(test.getBlockState(embeddedPos).isOf(Blocks.SEA_LANTERN),
                Text.literal("Embedded sea_lantern must survive"));
            BlockState actualLantern = test.getBlockState(hangingPos);
            test.assertTrue(actualLantern.isOf(Blocks.LANTERN)
                    && actualLantern.canPlaceAt(test.getWorld(), test.getAbsolutePos(hangingPos)),
                Text.literal("Hanging lantern must survive and satisfy canPlaceAt"));
            BlockState actualTorch = test.getBlockState(wallTorchPos);
            test.assertTrue(actualTorch.isOf(Blocks.WALL_TORCH)
                    && actualTorch.canPlaceAt(test.getWorld(), test.getAbsolutePos(wallTorchPos)),
                Text.literal("Wall torch must survive and satisfy canPlaceAt"));
            logInitializedMinecraftRoadTimings(test);
            test.complete();
        });
    }

    /**
     * Phase 2.6.2.5 (PFC04): Initialized-Minecraft server environment timing capture
     * (real MC 1.21.10 registries & BlockStates; still synthetic TerrainSampler, not client render).
     */
    private static void logInitializedMinecraftRoadTimings(TestContext test) {
        IBlockProjectionService noopProjection = new IBlockProjectionService() {
            @Override
            public PlacementReadiness checkWorldModificationReadiness() {
                return PlacementReadiness.ok();
            }

            @Override
            public String getBlockIdAt(BlockPos pos) {
                return "minecraft:air";
            }

            @Override
            public boolean setBlockAt(BlockPos pos, String blockId) {
                throw new UnsupportedOperationException("Preview projection is read-only");
            }
        };
        var coords = SnapshotCoordinateService.uniformScale(1.0);
        TerrainSampler flat = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= 64;
            }
        };
        TerrainSampler mountain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return (p.x >= 20 && p.x <= 100) ? 84 : 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= ((x >= 20 && x <= 100) ? 84 : 64);
            }
        };

        // 1) Normal road (80m)
        RoadNetwork normalNet = new RoadNetwork();
        var nr = normalNet.createRoad("mc-normal");
        nr.setWidth(7);
        var nn0 = normalNet.createNode(new Vec2d(0, 0));
        var nn1 = normalNet.createNode(new Vec2d(80, 0));
        normalNet.createEdge(nn0.getId(), nn1.getId(), List.of(nn0.getPosition(), nn1.getPosition()), nr.getId());
        measureMcScenario("MC-NORMAL-80M", normalNet, flat, new RoadSystemConfig("mc-normal"), coords, noopProjection);

        // 2) Complex 4-way junction
        RoadNetwork juncNet = new RoadNetwork();
        var jr1 = juncNet.createRoad("mc-junc-ew");
        jr1.setWidth(7);
        jr1.setSidewalkWidth(2);
        var jr2 = juncNet.createRoad("mc-junc-ns");
        jr2.setWidth(7);
        jr2.setSidewalkWidth(2);
        var jc = juncNet.createNode(new Vec2d(0, 0));
        jc.setCornerRadius(4.0);
        var jw = juncNet.createNode(new Vec2d(-30, 0));
        var je = juncNet.createNode(new Vec2d(30, 0));
        var jn = juncNet.createNode(new Vec2d(0, -30));
        var js = juncNet.createNode(new Vec2d(0, 30));
        juncNet.createEdge(jw.getId(), jc.getId(), List.of(jw.getPosition(), jc.getPosition()), jr1.getId());
        juncNet.createEdge(jc.getId(), je.getId(), List.of(jc.getPosition(), je.getPosition()), jr1.getId());
        juncNet.createEdge(jn.getId(), jc.getId(), List.of(jn.getPosition(), jc.getPosition()), jr2.getId());
        juncNet.createEdge(jc.getId(), js.getId(), List.of(jc.getPosition(), js.getPosition()), jr2.getId());
        measureMcScenario("MC-JUNCTION-4WAY", juncNet, flat, new RoadSystemConfig("mc-junc"), coords, noopProjection);

        // 3) Long tunnel (120m mountain)
        RoadNetwork tunNet = new RoadNetwork();
        var tr = tunNet.createRoad("mc-tunnel");
        tr.setWidth(7);
        var tn0 = tunNet.createNode(new Vec2d(0, 0));
        var tn1 = tunNet.createNode(new Vec2d(120, 0));
        tn0.setManualElevation(64.0, ManualElevationOrigin.USER);
        tn1.setManualElevation(64.0, ManualElevationOrigin.USER);
        tunNet.createEdge(tn0.getId(), tn1.getId(), List.of(tn0.getPosition(), tn1.getPosition()), tr.getId());
        RoadSystemConfig tunCfg = new RoadSystemConfig("mc-tunnel");
        tunCfg.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        TunnelStyle ts = tunCfg.getTunnelStyle().copy();
        ts.setLightMount(TunnelLightMount.EMBEDDED);
        ts.setLightingMode(TunnelLightingMode.CEILING_BAND);
        tunCfg.setTunnelStyle(ts);
        measureMcScenario("MC-TUNNEL-120M", tunNet, mountain, tunCfg, coords, noopProjection);

        // 4) Railway (80m with rails & sleepers)
        RoadNetwork railNet = new RoadNetwork();
        var rr = railNet.createRoad("mc-rail");
        rr.setWidth(7);
        rr.setCenterLineStyle(com.plot.plugin.road.model.section.CenterLineStyle.RAIL);
        var rn0 = railNet.createNode(new Vec2d(0, 0));
        var rn1 = railNet.createNode(new Vec2d(40, 12));
        var rn2 = railNet.createNode(new Vec2d(80, 0));
        railNet.createEdge(rn0.getId(), rn1.getId(), List.of(rn0.getPosition(), rn1.getPosition()), rr.getId());
        railNet.createEdge(rn1.getId(), rn2.getId(), List.of(rn1.getPosition(), rn2.getPosition()), rr.getId());
        measureMcScenario("MC-RAILWAY-80M", railNet, flat, new RoadSystemConfig("mc-rail"), coords, noopProjection);
    }

    private static void measureMcScenario(
            String id,
            RoadNetwork network,
            TerrainSampler terrain,
            RoadSystemConfig config,
            SnapshotCoordinateService coords,
            IBlockProjectionService projection) {
        RoadGenerator gen = new RoadGenerator(config, coords, projection);
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);
        // 1 warmup + 3 measured runs
        netGen.generatePreviewTimed(network, terrain);
        double[] samples = new double[3];
        int placements = 0;
        for (int i = 0; i < 3; i++) {
            long t0 = System.nanoTime();
            var timed = netGen.generatePreviewTimed(network, terrain);
            samples[i] = (System.nanoTime() - t0) / 1_000_000.0;
            placements = timed.preview().aggregate().placementRecords.size();
        }
        java.util.Arrays.sort(samples);
        System.out.printf(java.util.Locale.ROOT,
            "[McInitRoadTiming] %s p50Ms=%.2f maxMs=%.2f placements=%d (n=3 w=1, MC 1.21.10 initialized)%n",
            id, samples[1], samples[2], placements);
    }
}
