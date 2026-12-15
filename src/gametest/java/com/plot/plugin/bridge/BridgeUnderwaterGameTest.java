package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Alignment;
import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.bridge.BridgeProject.LayoutMode;
import com.plot.plugin.bridge.BridgeProject.Pier;
import com.plot.plugin.bridge.BridgeProject.Section;
import com.plot.plugin.bridge.BridgeProject.Space;
import com.plot.plugin.bridge.BridgeProject.SupportSpec;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.FluidBlock;
import net.minecraft.fluid.Fluids;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.UUID;

import static com.plot.plugin.bridge.BridgeProject.PRESETS;
import static com.plot.plugin.bridge.BridgeProject.SLAB;

/**
 * W344: real ServerWorld fluid/terrain classification + formal underwater plan over still water.
 * Acceptance modes: ServerWorld GameTest (this class); delayed-writer / sync unit tests are U345+.
 */
public final class BridgeUnderwaterGameTest {

    private static Sample classifyAbsolute(TestContext test, BlockPos absolute) {
        var world = test.getWorld();
        var state = world.getBlockState(absolute);
        if (state.isOf(Blocks.VOID_AIR)) return Sample.of(Kind.UNAVAILABLE, "minecraft:void_air");
        if (state.isOf(Blocks.AIR) || state.isOf(Blocks.CAVE_AIR)) return Sample.air();
        var fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            if (!(state.getBlock() instanceof FluidBlock)
                    || fluid.getFluid() == Fluids.LAVA
                    || fluid.getFluid() == Fluids.FLOWING_LAVA)
                return Sample.of(Kind.PROTECTED, state.getBlock().getTranslationKey());
            if (fluid.isStill() && fluid.getFluid() == Fluids.WATER)
                return Sample.of(Kind.WATER_SOURCE, "minecraft:water");
            return Sample.of(Kind.FLOWING_WATER, "minecraft:water");
        }
        if (!com.plot.core.terrain.EngineeringTerrainService.isEngineeringTerrain(state)
                || state.hasBlockEntity() || state.getBlock() instanceof FallingBlock
                || !state.isFullCube(world, absolute)
                || !Block.isShapeFullCube(state.getCollisionShape(world, absolute)))
            return Sample.of(Kind.PROTECTED, state.getBlock().getTranslationKey());
        return Sample.of(Kind.SUPPORT_GROUND, BridgeSite.describe(state));
    }

    private static Sample classifyRelative(TestContext test, BlockPos relative) {
        return classifyAbsolute(test, test.getAbsolutePos(relative));
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard", maxTicks = 200)
    public void w344_stillWaterSourceAndRiverbed(TestContext test) {
        BlockPos bed = new BlockPos(10, 3, 10);
        BlockPos water = bed.up();
        test.setBlockState(bed, Blocks.DIRT.getDefaultState());
        test.setBlockState(water, Blocks.WATER.getDefaultState());

        var bedState = test.getBlockState(bed);
        var waterState = test.getBlockState(water);
        test.assertTrue(bedState.isOf(Blocks.DIRT), Text.literal("Riverbed must remain dirt"));
        test.assertTrue(waterState.getBlock() instanceof FluidBlock,
            Text.literal("Still water must be a FluidBlock"));
        test.assertTrue(waterState.getFluidState().isStill(),
            Text.literal("Default water block must be a still source"));
        test.assertTrue(waterState.getFluidState().getFluid() == Fluids.WATER,
            Text.literal("Expected water fluid"));

        BlockPos flow = water.east();
        test.setBlockState(flow, Fluids.FLOWING_WATER.getDefaultState().getBlockState());
        var flowing = test.getBlockState(flow);
        test.assertTrue(!flowing.getFluidState().isStill()
                || flowing.getFluidState().getFluid() == Fluids.FLOWING_WATER,
            Text.literal("Flowing water must not classify as a still source"));

        BlockPos logged = bed.west();
        test.setBlockState(logged, Blocks.OAK_STAIRS.getDefaultState());
        var stairs = test.getBlockState(logged);
        test.setBlockState(logged, stairs.withIfExists(
            net.minecraft.state.property.Properties.WATERLOGGED, true));
        var waterlogged = test.getBlockState(logged);
        test.assertTrue(!(waterlogged.getBlock() instanceof FluidBlock)
                && !waterlogged.getFluidState().isEmpty(),
            Text.literal("Waterlogged stairs must not be treated as a pure water source column"));

        BlockPos lava = bed.north();
        test.setBlockState(lava, Blocks.LAVA.getDefaultState());
        var lavaState = test.getBlockState(lava);
        test.assertTrue(lavaState.getFluidState().getFluid() == Fluids.LAVA
                || lavaState.getFluidState().getFluid() == Fluids.FLOWING_LAVA,
            Text.literal("Lava must remain a distinct fluid"));

        test.assertTrue(classifyRelative(test, bed).kind() == Kind.SUPPORT_GROUND,
            Text.literal("Dirt bed is support ground"));
        test.assertTrue(classifyRelative(test, water).kind() == Kind.WATER_SOURCE,
            Text.literal("Still water classifies as source"));
        test.assertTrue(classifyRelative(test, flow).kind() == Kind.FLOWING_WATER,
            Text.literal("Flowing classifies as flowing"));
        test.assertTrue(classifyRelative(test, logged).kind() == Kind.PROTECTED,
            Text.literal("Waterlogged is protected"));
        test.assertTrue(classifyRelative(test, lava).kind() == Kind.PROTECTED,
            Text.literal("Lava is protected"));

        // Compact still-water corridor for a short formal plan (shared classify/sampling).
        BlockPos origin = new BlockPos(4, 2, 4);
        for (int dx = 0; dx <= 28; dx++) {
            for (int dz = 4; dz <= 8; dz++) {
                test.setBlockState(origin.add(dx, 0, dz), Blocks.DIRT.getDefaultState());
                test.setBlockState(origin.add(dx, 1, dz), Blocks.WATER.getDefaultState());
                test.setBlockState(origin.add(dx, 2, dz), Blocks.WATER.getDefaultState());
                test.setBlockState(origin.add(dx, 3, dz), Blocks.AIR.getDefaultState());
            }
        }

        BlockPos absOrigin = test.getAbsolutePos(origin);
        int bedY = absOrigin.getY();
        int waterTop = bedY + 2;
        int x0 = absOrigin.getX() + 2;
        int z0 = absOrigin.getZ() + 6;
        Land land = new Land() {
            public Sample probe(Cell c, int y) {
                return classifyAbsolute(test, new BlockPos(c.x(), y, c.z()));
            }
            public String verifyMaterial(String state) { return state; }
            public void checkColumn(int x, int z, int bottom, int top) {
                var world = test.getWorld();
                int maxY = world.getBottomY() + world.getHeight();
                if (bottom < world.getBottomY() || top > maxY)
                    throw new BridgeSupports.Problem("bounds", new Cell(x, z));
            }
        };

        var preset = PRESETS.get(SLAB);
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 3, 2, 0, 7, 2, 1,
            "minecraft:red_concrete", "minecraft:oak_planks", true);
        var section = new Section(preset.structure(), 2, preset.width(), preset.thickness(),
            preset.materials(), null, null, support);
        Design design = Design.draft("W344").edit("w344",
            new Alignment(Space.WORLD_XZ, x0, z0, x0 + 20, z0),
            bedY + 8, section);
        var planKey = new BridgePlacementPlan.Key("gt", design.id(), design.revision(), "world", "overworld",
            "session", "projection", "flat", "palette", "water", "checked");
        BridgePlacementPlan plan;
        try {
            plan = BridgePlanner.plan(design, planKey, UUID.randomUUID(), land);
        } catch (RuntimeException error) {
            throw new AssertionError("Formal underwater plan failed: " + error.getMessage(), error);
        }
        test.assertTrue(plan.terrain() != null, Text.literal("Plan must carry terrain snapshot"));
        test.assertTrue(plan.terrain().waterBlocks() > 0, Text.literal("Still water must be sampled"));
        test.assertTrue(plan.terrain().allowWater(), Text.literal("Underwater mode required"));

        for (var g : plan.terrain().ground().values())
            test.assertTrue(g.y() == bedY, Text.literal("Riverbed Y must match placed dirt"));
        for (var w : plan.writes()) {
            if (plan.terrain().waterAt(w.x(), w.y(), w.z()) != null) {
                test.assertTrue(w.y() > bedY && w.y() <= waterTop,
                    Text.literal("Water overlay writes stay in the water column"));
                test.assertTrue(w.y() != bedY, Text.literal("Riverbed must not be excavated"));
            }
        }
        boolean pierInWater = plan.writes().stream().anyMatch(w ->
            plan.terrain().pierLayer(w) > 0 && plan.terrain().waterAt(w.x(), w.y(), w.z()) != null);
        test.assertTrue(pierInWater, Text.literal("Pier shafts must occupy sampled still-water cells"));
        test.assertTrue(classifyAbsolute(test, absOrigin.add(2, 0, 6)).kind() == Kind.SUPPORT_GROUND,
            Text.literal("Riverbed dirt remains after planning (not excavated)"));
        test.complete();
    }
}
