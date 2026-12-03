package com.plot.plugin.road.lamp;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.plugin.road.tunnel.TunnelRoofGapSealer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.command.argument.BlockArgumentParser;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

/**
 * Phase 2.5.3.4 (TFA06/TFA02/TFA03): real Minecraft block-update GameTests verifying
 * that stabilized gravel overburden above a tunnel roof does not collapse into the cavity,
 * and that embedded sea_lantern + hanging lantern fixtures survive neighbor updates.
 */
public final class RoadTunnelGameTest {

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void stabilizedGravelOverburdenDoesNotCollapseIntoTunnelCavity(TestContext test) {
        BlockPos base = new BlockPos(12, 2, 12);
        // Build a 3-wide, 5-long tunnel box: floor at y=0, cavity y=1..3, roof lining y=4, gravel overburden y=5..7.
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                test.setBlockState(base.add(dx, 0, dz), Blocks.GRAY_CONCRETE.getDefaultState());
                for (int dy = 1; dy <= 3; dy++) {
                    test.setBlockState(base.add(dx, dy, dz), Blocks.AIR.getDefaultState());
                }
                // Stabilize roof shell via TunnelRoofGapSealer over a gravel column.
                RoadSolidModel solids = new RoadSolidModel();
                int roofY = base.getY() + 4;
                TerrainSampler gravelColumn = new TerrainSampler() {
                    @Override
                    public int sampleSurfaceY(Vec2d point) {
                        return roofY + 4;
                    }

                    @Override
                    public boolean isSolidBlock(int x, int y, int z) {
                        return y <= roofY + 4;
                    }

                    @Override
                    public boolean isGravityAffectedBlock(int x, int y, int z) {
                        return y >= roofY && y <= roofY + 3;
                    }
                };
                TunnelRoofGapSealer.stabilizeGravityColumn(
                    solids, new Vec2d(base.getX() + dx, base.getZ() + dz),
                    base.getX() + dx, base.getZ() + dz, roofY, gravelColumn, "minecraft:stone");
                // Place structural roof + sealer outputs, then natural gravel above.
                test.setBlockState(base.add(dx, 4, dz), Blocks.STONE_BRICKS.getDefaultState());
                for (int dy = 5; dy <= 7; dy++) {
                    test.setBlockState(base.add(dx, dy, dz), Blocks.GRAVEL.getDefaultState());
                }
                for (var primitive : solids.primitives()) {
                    int relY = primitive.elevation() - base.getY();
                    if (relY >= 4 && relY <= 7) {
                        test.setBlockState(base.add(dx, relY, dz), Blocks.STONE.getDefaultState());
                    }
                }
            }
        }

        test.runAtTick(10, () -> {
            for (int dx = 0; dx < 5; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dy = 1; dy <= 3; dy++) {
                        BlockPos cavityPos = base.add(dx, dy, dz);
                        test.assertTrue(test.getBlockState(cavityPos).isAir(),
                            Text.literal("Gravel must not collapse into tunnel cavity at " + cavityPos));
                    }
                    test.assertTrue(!test.getBlockState(base.add(dx, 4, dz)).isAir(),
                        Text.literal("Tunnel roof lining must remain intact at dx=" + dx + ",dz=" + dz));
                }
            }
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void embeddedAndHangingTunnelLightsSurviveNeighborUpdates(TestContext test) throws CommandSyntaxException {
        BlockPos origin = new BlockPos(24, 2, 12);
        var lookup = test.getWorld().createCommandRegistryWrapper(RegistryKeys.BLOCK);
        BlockState hangingLantern = BlockArgumentParser.block(lookup, "minecraft:lantern[hanging=true]", false).blockState();

        // Build solid roof at y=5; embedded sea_lantern at (0,5,0) and hanging lantern at (2,4,0).
        for (int dx = -1; dx <= 3; dx++) {
            test.setBlockState(origin.add(dx, 5, 0), Blocks.STONE_BRICKS.getDefaultState());
        }
        BlockPos embeddedPos = origin.add(0, 5, 0);
        BlockPos hangingPos = origin.add(2, 4, 0);
        test.setBlockState(embeddedPos, Blocks.SEA_LANTERN.getDefaultState());
        test.setBlockState(hangingPos, hangingLantern);

        // Verify TunnelFinalVoxelValidator agrees on the equivalent result snapshot.
        RoadGenerationResult result = new RoadGenerationResult(0);
        result.placementRecords.put(origin.add(2, 5, 0), new BlockRecord(origin.add(2, 5, 0), "minecraft:stone", "minecraft:stone_bricks"));
        result.placementLayers.put(origin.add(2, 5, 0), RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(origin.add(2, 5, 0), RoadSolidMaterialPriority.STRUCTURAL);
        result.placementRecords.put(origin.add(1, 5, 0), new BlockRecord(origin.add(1, 5, 0), "minecraft:stone", "minecraft:stone_bricks"));
        result.placementLayers.put(origin.add(1, 5, 0), RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(origin.add(1, 5, 0), RoadSolidMaterialPriority.STRUCTURAL);
        result.placementRecords.put(embeddedPos, new BlockRecord(embeddedPos, "minecraft:stone", "minecraft:sea_lantern"));
        result.placementLayers.put(embeddedPos, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(embeddedPos, RoadSolidMaterialPriority.DECORATIVE);
        result.recordExpectedTunnelLining(embeddedPos);
        result.recordEmbeddedTunnelLight(embeddedPos, "minecraft:stone_bricks");
        result.placementRecords.put(hangingPos, new BlockRecord(hangingPos, "minecraft:air", "minecraft:lantern[hanging=true]"));
        result.placementLayers.put(hangingPos, RoadSolidLayer.TUNNEL);
        result.placementMaterialPriorities.put(hangingPos, RoadSolidMaterialPriority.DECORATIVE);
        var report = TunnelFinalVoxelValidator.validate(result, null);
        test.assertTrue(report.isClean(), Text.literal("Validator must accept valid embedded + hanging lights: " + report));

        test.runAtTick(8, () -> {
            test.assertTrue(test.getBlockState(embeddedPos).isOf(Blocks.SEA_LANTERN),
                Text.literal("Embedded sea_lantern must survive"));
            BlockState actualLantern = test.getBlockState(hangingPos);
            test.assertTrue(actualLantern.isOf(Blocks.LANTERN),
                Text.literal("Hanging lantern must survive"));
            test.assertTrue(actualLantern.canPlaceAt(test.getWorld(), test.getAbsolutePos(hangingPos)),
                Text.literal("Hanging lantern must satisfy canPlaceAt"));
            test.complete();
        });
    }
}
