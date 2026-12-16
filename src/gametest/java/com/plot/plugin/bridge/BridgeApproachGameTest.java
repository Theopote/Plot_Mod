package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Alignment;
import com.plot.plugin.bridge.BridgeProject.ApproachPlacement;
import com.plot.plugin.bridge.BridgeProject.ApproachSpec;
import com.plot.plugin.bridge.BridgeProject.ApproachTargetMode;
import com.plot.plugin.bridge.BridgeProject.ApproachWidthMode;
import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.bridge.BridgeProject.Role;
import com.plot.plugin.bridge.BridgeProject.Section;
import com.plot.plugin.bridge.BridgeProject.Space;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Blocks;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static com.plot.plugin.bridge.BridgeProject.PRESETS;
import static com.plot.plugin.bridge.BridgeProject.SLAB;

/**
 * Phase 1.3A.3.2A: ServerWorld flush pave + limited fill write/restore + clearance refuse.
 */
public final class BridgeApproachGameTest {

    private static Sample classifyAbsolute(TestContext test, BlockPos absolute) {
        var world = test.getWorld();
        return BridgeSite.classify(world.getBlockState(absolute), world, absolute);
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard", maxTicks = 200)
    public void a503_approachPaveFillRestoreAndClearance(TestContext test) {
        BlockPos origin = new BlockPos(4, 2, 4);
        // Flat dirt platform under a short slab + start approach.
        for (int dx = 0; dx <= 36; dx++) {
            for (int dz = 3; dz <= 9; dz++) {
                test.setBlockState(origin.add(dx, 0, dz), Blocks.DIRT.getDefaultState());
                test.setBlockState(origin.add(dx, 1, dz), Blocks.AIR.getDefaultState());
                test.setBlockState(origin.add(dx, 2, dz), Blocks.AIR.getDefaultState());
                test.setBlockState(origin.add(dx, 3, dz), Blocks.AIR.getDefaultState());
            }
        }

        BlockPos absOrigin = test.getAbsolutePos(origin);
        int groundY = absOrigin.getY();
        int deckWalk = groundY + 4; // thickness 2 → bottom = groundY+2; limited fill 2 blocks
        int x0 = absOrigin.getX() + 8;
        int z0 = absOrigin.getZ() + 6;

        Land land = new Land() {
            public Sample probe(Cell c, int y) {
                return classifyAbsolute(test, new BlockPos(c.x(), y, c.z()));
            }
            public int columnTopY(Cell c, int fallback) {
                var world = test.getWorld();
                for (int y = world.getBottomY() + world.getHeight() - 1; y >= world.getBottomY(); y--) {
                    Sample s = probe(c, y);
                    if (s.kind() == Kind.SUPPORT_GROUND) return y;
                    if (s.kind() != Kind.AIR) return y;
                }
                return fallback;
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
        ApproachSpec approach = new ApproachSpec(ApproachPlacement.START, 8,
            ApproachWidthMode.INHERIT_DECK, null, ApproachTargetMode.MANUAL, (double) deckWalk,
            null, null, true);
        var section = new Section(preset.structure(), 1, preset.width(), preset.thickness(),
            preset.materials(), null, null, null, null, approach);
        Design design = Design.draft("A503").edit("a503",
            new Alignment(Space.WORLD_XZ, x0, z0, x0 + 16, z0),
            deckWalk, section);
        var planKey = new BridgePlacementPlan.Key("gt", design.id(), design.revision(), "world", "overworld",
            "session", "projection", "flat", "palette", "approach", "checked");

        BridgePlacementPlan plan;
        try {
            plan = BridgePlanner.plan(design, planKey, UUID.randomUUID(), land);
        } catch (RuntimeException error) {
            throw new AssertionError("Approach plan failed: " + error.getMessage(), error);
        }
        test.assertTrue(plan.terrain() != null && plan.terrain().approach() != null
                && !plan.terrain().approach().isEmpty(),
            Text.literal("Plan must carry approach Snapshot"));
        var ap = plan.terrain().approach();
        test.assertTrue(ap.paveBlocks() > 0 || ap.fillBlocks() > 0,
            Text.literal("Expected flush pave and/or limited fill writes"));

        Map<BlockPos, String> originals = new HashMap<>();
        for (var w : plan.writes()) {
            if (!ap.isFill(w) && !ap.isSurface(w)) continue;
            BlockPos abs = new BlockPos(w.x(), w.y(), w.z());
            originals.put(abs, BridgeSite.describe(test.getWorld().getBlockState(abs)));
        }
        test.assertTrue(!originals.isEmpty(), Text.literal("Expected approach write cells"));

        String surfaceMat = design.section().materials().get(Role.DECK_SURFACE);
        String fillMat = "minecraft:stone_bricks";
        int approachWrites = 0;
        for (var w : plan.writes()) {
            if (!ap.isFill(w) && !ap.isSurface(w)) continue;
            BlockPos abs = new BlockPos(w.x(), w.y(), w.z());
            var state = BridgeSite.parse(w.state());
            test.getWorld().setBlockState(abs, state, 2);
            approachWrites++;
            if (ap.isSurface(w))
                test.assertTrue(w.state().equals(surfaceMat) || test.getWorld().getBlockState(abs).isOf(Blocks.SMOOTH_STONE)
                        || BridgeSite.describe(test.getWorld().getBlockState(abs)).startsWith(surfaceMat.split("\\[")[0]),
                    Text.literal("Pave surface must land"));
            if (ap.isFill(w))
                test.assertTrue(fillMat.equals(w.state()), Text.literal("Fill must be stone bricks"));
        }
        test.assertTrue(approachWrites == originals.size(), Text.literal("Approach write count matches"));

        // Restore originals (undo).
        for (var e : originals.entrySet())
            test.getWorld().setBlockState(e.getKey(), BridgeSite.parse(e.getValue()), 3);
        for (var e : originals.entrySet()) {
            String now = BridgeSite.describe(test.getWorld().getBlockState(e.getKey()));
            test.assertTrue(e.getValue().equals(now),
                Text.literal("Restored approach cell must match captured original"));
        }

        // Clearance refuse: obstacle in [W, W+2) on an approach column.
        Cell sample = ap.walkY().keySet().iterator().next();
        int W = ap.walkY().get(sample);
        BlockPos obstacle = new BlockPos(sample.x(), W, sample.z());
        test.getWorld().setBlockState(obstacle, Blocks.STONE.getDefaultState(), 2);
        boolean refused = false;
        try {
            BridgePlanner.plan(design, planKey, UUID.randomUUID(), land);
        } catch (RuntimeException e) {
            refused = "clearance".equals(e.getMessage());
        }
        test.assertTrue(refused, Text.literal("Clearance obstacle must refuse formal plan"));
        test.complete();
    }
}
