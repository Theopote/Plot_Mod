package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService;
import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.api.world.IBlockPlacementService.ExecutionResult;
import com.plot.api.world.IBlockPlacementService.ProgressSnapshot;
import com.plot.api.world.IBlockPlacementService.WriteGuard;
import com.plot.core.command.Command;
import com.plot.plugin.bridge.BridgeProject.Alignment;
import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.bridge.BridgeProject.LayoutMode;
import com.plot.plugin.bridge.BridgeProject.Pier;
import com.plot.plugin.bridge.BridgeProject.Section;
import com.plot.plugin.bridge.BridgeProject.Space;
import com.plot.plugin.bridge.BridgeProject.SupportSpec;
import com.plot.plugin.bridge.BridgeProject.WingSpec;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Looking;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Blocks;
import net.minecraft.block.FluidBlock;
import net.minecraft.fluid.Fluids;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.plot.plugin.bridge.BridgeProject.PRESETS;
import static com.plot.plugin.bridge.BridgeProject.SLAB;

/**
 * W344: ServerWorld fluid classification, formal plan, actual pier write + water restore.
 * A503: Approach pave/fill via BridgeBuild + BlockPlacementScheduler (ServerWorld Land/Access).
 * Delayed-writer / client async construction is covered by FinalClosureChecks (C359+), not here.
 */
public final class BridgeUnderwaterGameTest {
    @GameTest(structure = "plot_lamp_test:bridge_yard", maxTicks = 120)
    public void jointRoadReplay(TestContext test) {
        new BridgeRoadServerChecks(test).run();
    }


    private static Sample classifyAbsolute(TestContext test, BlockPos absolute) {
        var world = test.getWorld();
        return BridgeSite.classify(world.getBlockState(absolute), world, absolute);
    }

    private static Sample classifyRelative(TestContext test, BlockPos relative) {
        return classifyAbsolute(test, test.getAbsolutePos(relative));
    }

    private static Looking worldLooking(TestContext test) {
        return (cell, y) -> {
            String value = BridgeSite.describe(test.getWorld().getBlockState(
                new BlockPos(cell.x(), y, cell.z())));
            return value.equals("minecraft:air") || value.startsWith("minecraft:cave_air")
                || value.startsWith("minecraft:void_air") ? null : value;
        };
    }

    private static Land serverLand(TestContext test) {
        return new Land() {
            public Sample probeExcavation(Cell c, int y) {
                return BridgeSite.sampleExcavation(test.getWorld(), new BlockPos(c.x(), y, c.z()));
            }
            public Sample probe(Cell c, int y) {
                return classifyAbsolute(test, new BlockPos(c.x(), y, c.z()));
            }
            public int columnTopY(Cell c, int fallback) {
                var world = test.getWorld();
                int top = world.getBottomY() + world.getHeight() - 1;
                for (int y = top; y >= world.getBottomY(); y--) {
                    Sample s = probe(c, y);
                    if (s.kind() == Kind.SUPPORT_GROUND) return y;
                }
                return fallback;
            }
            public String verifyMaterial(String state) { return BridgeSite.verifyMaterial(state, test.getWorld()); }
            public String verifyDeckMaterial(String state) {
                return BridgeSite.verifyDeckMaterial(state, test.getWorld());
            }
            public String verifyDetailMaterial(String state) {
                return BridgeSite.verifyDetailMaterial(state, test.getWorld());
            }
            public void checkColumn(int x, int z, int bottom, int top) {
                var world = test.getWorld();
                int maxY = world.getBottomY() + world.getHeight();
                if (bottom < world.getBottomY() || top > maxY)
                    throw new BridgeSupports.Problem("bounds", new Cell(x, z));
            }
        };
    }

    private static BridgeBuild.Access serverAccess(TestContext test, BridgePlacementPlan plan, Land land) {
        Looking look = worldLooking(test);
        return new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) {
                return BridgeSite.describe(test.getWorld().getBlockState(pos));
            }
            public boolean observed(BlockPos pos, String state) {
                String current = BridgeSite.describe(test.getWorld().getBlockState(pos));
                return BridgeSite.detailStateMatches(current, state)
                    || (look.block(new Cell(pos.getX(), pos.getZ()), pos.getY()) == null
                        && (state == null || state.equals("minecraft:air")
                            || state.startsWith("minecraft:air")));
            }
            public boolean safeToPlace(BlockPos pos) {
                return plan.terrain() == null
                    || plan.terrain().safe(land, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                return plan.terrain() == null || plan.terrain().stageReady(upcoming, land, look);
            }
            public boolean structureIntact() {
                return plan.terrain() == null || plan.terrain().structureIntact(land, look);
            }
            public boolean structureIntactFor(List<BlockWrite> scope) {
                if (plan.terrain() == null) return true;
                if (scope == null || scope.isEmpty()) return structureIntact();
                var writes = scope.stream()
                    .map(w -> new BridgePlacementPlan.Write(
                        w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                return plan.terrain().supportsFor(land, look, writes);
            }
        };
    }

    /**
     * Dedicated GameTest servers cannot load {@code ClientTickEvents} (client-only).
     * Sync checked placement replaces {@code BlockPlacementScheduler} for BridgeBuild waves.
     */
    private static final class SyncServerPlacement implements IBlockPlacementService {
        private final java.util.function.BiFunction<BlockPos, String, Boolean> writer;

        SyncServerPlacement(java.util.function.BiFunction<BlockPos, String, Boolean> writer) {
            this.writer = writer;
        }

        public boolean isBusy() { return false; }
        public ProgressSnapshot getProgressSnapshot() { return null; }
        public boolean cancelAll() { return false; }
        public boolean supportsCheckedWrites() { return true; }

        public void enqueue(List<BlockWrite> writes, java.util.function.Consumer<ExecutionResult> onComplete) {
            throw new UnsupportedOperationException("use enqueueChecked");
        }

        public void enqueueChecked(List<BlockWrite> writes, WriteGuard guard,
                                   java.util.function.Consumer<ExecutionResult> done) {
            List<Integer> ok = new ArrayList<>();
            List<String> baselines = new ArrayList<>(Collections.nCopies(writes.size(), ""));
            int failed = 0, unchanged = 0;
            boolean cancelled = false;
            for (int i = 0; i < writes.size(); i++) {
                BlockWrite w = writes.get(i);
                if (guard.cancelled()) {
                    cancelled = true;
                    break;
                }
                String baseline = guard.baseline(w);
                if (baseline == null) {
                    // Match BlockPlacementScheduler.submitChecked: null baseline → no write.
                    failed++;
                    if (guard.cancelled()) {
                        cancelled = true;
                        break;
                    }
                    continue;
                }
                baselines.set(i, baseline);
                if (baseline.equals(w.blockId())) {
                    // Match production: unchanged only — not a successful write index.
                    unchanged++;
                    continue;
                }
                if (!writer.apply(w.pos().toImmutable(), w.blockId())) {
                    failed++;
                    continue;
                }
                if (!guard.observed(w)) {
                    failed++;
                    continue;
                }
                ok.add(i);
            }
            // Must not hold busy across done — BridgeBuild chains the next wave synchronously.
            done.accept(new ExecutionResult(ok.size(), failed, writes.size(), cancelled,
                List.copyOf(ok), List.copyOf(baselines), unchanged, List.of()));
        }
    }

    private static void drain(BridgeBuild job, SyncServerPlacement queue) {
        // Sync placement completes inside enqueueChecked; waves chain before start() returns.
        if (queue.isBusy() || job.running())
            throw new IllegalStateException("sync placement left job running");
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard", maxTicks = 100)
    public void d906_clearanceSurveyReadsCurrentWorldWithoutClearing(TestContext test) {
        var local = new BlockPos(2, 2, 2);
        var pos = test.getAbsolutePos(local);
        var world = test.getWorld();
        for (var block : List.of(Blocks.AIR, Blocks.STONE, Blocks.WATER, Blocks.CHEST, Blocks.AIR)) {
            test.setBlockState(local, block.getDefaultState());
            var before = world.getBlockState(pos);
            var entity = world.getBlockEntity(pos);
            var expected = block == Blocks.AIR ? BridgeRoadCandidates.Occupancy.AIR
                : BridgeRoadCandidates.Occupancy.OCCUPIED;
            test.assertTrue(before.isOf(block) && BridgeSite.readClearance(world, pos) == expected,
                Text.literal("Wrong clearance classification for " + block));
            test.assertTrue(world.getBlockState(pos).equals(before) && world.getBlockEntity(pos) == entity,
                Text.literal("Clearance survey changed " + block));
        }
        var below = new BlockPos(pos.getX(), world.getBottomY() - 1, pos.getZ());
        test.assertTrue(BridgeSite.readClearance(world, below) == BridgeRoadCandidates.Occupancy.UNKNOWN,
            Text.literal("Out-of-bounds position reported as clear"));
        test.complete();
    }

    @GameTest(structure = "plot_lamp_test:bridge_yard")
    public void unsafeMaterialsCannotProduceAFormalPlan(TestContext test) {
        var origin = test.getAbsolutePos(new BlockPos(44, 19, 12));
        var path = new Alignment(Space.WORLD_XZ, origin.getX() - 12, origin.getZ(),
            origin.getX() + 12, origin.getZ());
        var base = PRESETS.get(SLAB);
        var site = serverLand(test);
        var witness = new HashMap<BlockPos, net.minecraft.block.BlockState>();
        for (var p : BlockPos.iterate(origin.add(-13, -3, -5), origin.add(13, 1, 5)))
            witness.put(p.toImmutable(), test.getWorld().getBlockState(p));
        for (var material : List.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air",
                "minecraft:sand", "minecraft:chest", "minecraft:water", "minecraft:bedrock",
                "minecraft:oak_log[axis=bad]", "minecraft:stone[fake=true]", "plot:missing_bridge_block")) {
            var palette = new HashMap<>(base.materials());
            palette.put(BridgeProject.Role.DECK_BODY, material);
            var section = new Section(base.structure(), 1, base.width(), base.thickness(), palette);
            var d = Design.draft("reject").edit("reject", path, origin.getY(), section);
            var key = new BridgePlacementPlan.Key("gt", d.id(), d.revision(), "world", "overworld",
                "session", "projection", "flat", "palette", "reject", "checked");
            try {
                BridgePlanner.plan(d, key, UUID.randomUUID(), site);
                throw new AssertionError("Accepted " + material);
            } catch (IllegalArgumentException rejected) {
                if (!"material".equals(rejected.getMessage())) throw rejected;
            }
        }
        test.runAtTick(5, () -> {
            witness.forEach((pos, state) -> {
                if (!test.getWorld().getBlockState(pos).equals(state)) throw new AssertionError("Changed " + pos);
            });
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:bridge_yard", maxTicks = 480)
    public void x808_familyConstructionAndHistory(TestContext test) {
        var origin = test.getAbsolutePos(new BlockPos(44, 19, 12));
        var world = test.getWorld();
        for (var p : BlockPos.iterate(origin.add(-41, -16, -9), origin.add(41, -16, 9)))
            world.setBlockState(p, Blocks.DIRT.getDefaultState(), 3);
        // Shared-yard family history: exercise beam + rail catalog (full PRESETS size/plan
        // coverage stays in BridgeAuditFixTest). Avoids cover/castle footing residue and tick blowouts.
        var sections = new java.util.LinkedHashMap<String, Section>();
        for (String id : BridgeProject.BEAM_PRESETS) {
            if (BridgeProject.CASTLE.equals(id)) continue;
            sections.put(id, PRESETS.get(id));
        }
        var bed = PRESETS.get(BridgeProject.RAIL_BED);
        var cross = bed.crossSection();
        var rail = new BridgeCrossSection(BridgeCrossSection.Use.RAIL_TRACK, cross.bands(),
            cross.leftRailing(), cross.rightRailing(), new BridgeCrossSection.Lights(BridgeCrossSection.LightsSide.BOTH, 8));
        sections.put("rail_with_lights", new Section(bed.structure(), 1, bed.width(), bed.thickness(), bed.materials(),
            null, null, bed.support(), null, null, rail));
        test.assertTrue(sections.size() == BridgeProject.BEAM_PRESETS.size(),
            Text.literal("Expected " + BridgeProject.BEAM_PRESETS.size() + " beam family presets"));
        int tick = 2;
        for (var entry : sections.entrySet()) {
            var section = entry.getValue();
            int half = section.stay() == null ? 18 : 36;
            var path = new Alignment(Space.WORLD_XZ, origin.getX() - half, origin.getZ(),
                origin.getX() + half, origin.getZ());
            scheduleFamily(test, tick, origin, section, path, entry.getKey());
            tick += 10;
        }
        test.runAtTick(tick, test::complete);
    }

    @GameTest(structure = "plot_lamp_test:bridge_yard", maxTicks = 120)
    public void curvedSweepHistoryBothDirections(TestContext test) {
        var origin = test.getAbsolutePos(new BlockPos(44, 19, 12));
        for (var p : BlockPos.iterate(origin.add(-41, -16, -9), origin.add(41, -16, 9)))
            test.getWorld().setBlockState(p, Blocks.DIRT.getDefaultState(), 3);
        int x = origin.getX(), z = origin.getZ();
        var path = new Alignment(Space.WORLD_XZ, x - 32, z - 4, x + 32, z + 4,
            new BridgePath.Shape(List.of(new BridgePath.Point(x - 9, z - 4),
                new BridgePath.Point(x + 9, z + 4)), 12));
        scheduleFamily(test, 2, origin, PRESETS.get(SLAB), path, "curve");
        scheduleFamily(test, 12, origin, PRESETS.get(SLAB), path.reversed(), "reverse curve");
        int y = origin.getY();
        var grade = new BridgeProfile(y + 2, List.of(new BridgeProfile.Control(300000, y + 4),
            new BridgeProfile.Control(700000, y - 2)));
        var marks = new ArrayList<>(BridgeSpans.equal(3, List.of()).mainSpan(500000).marks());
        marks.set(1, new BridgeSpans.Mark(marks.get(1).id(), 200000, true));
        var spans = new BridgeSpans(marks, List.of());
        var section = PRESETS.get(BridgeProject.WALL);
        var graded = Design.draft("graded S").edit("graded S", path, y, section, grade, spans);
        scheduleFamily(test, 22, origin, graded);
        scheduleFamily(test, 32, origin, graded.edit("reversed graded S", path.reversed(), grade.endY(),
            section, grade.reversed(y), spans.reversed()));
        test.runAtTick(42, test::complete);
    }

    @GameTest(structure = "plot_lamp_test:bridge_yard", maxTicks = 160)
    public void pierAndAbutmentHistoryOnSlope(TestContext test) {
        var origin = test.getAbsolutePos(new BlockPos(44, 19, 12));
        var terrain = new ArrayList<BlockPos>();
        for (int x = -41; x <= 41; x++) {
            // Gentle steps at the first pier and a four-block ledge at the second.
            int rise = Math.clamp(Math.floorDiv(x + 18, 6), 0, 3) + (x >= 6 ? 4 : 0);
            for (var p : BlockPos.iterate(origin.add(x, -16, -9), origin.add(x, -16 + rise, 9))) {
                terrain.add(p.toImmutable());
                test.getWorld().setBlockState(p, Blocks.DIRT.getDefaultState(), 3);
            }
        }
        var path = new Alignment(Space.WORLD_XZ, origin.getX() - 18, origin.getZ(),
            origin.getX() + 18, origin.getZ());
        var base = PRESETS.get(SLAB);
        int tick = 2;
        // Y-pier geometry is covered by unit tests; this fixture keeps classic pier forms for tick budget.
        for (var pier : List.of(Pier.SINGLE, Pier.DOUBLE, Pier.WALL)) {
            int width = switch (pier) { case SINGLE -> 3; case DOUBLE -> 1; case WALL -> 5; case Y -> 2; };
            var support = new SupportSpec(LayoutMode.MANUAL, 0, pier, width, 2,
                pier == Pier.DOUBLE ? 4 : 0, 7, 2, 1, "minecraft:smooth_stone", "minecraft:stone_bricks", false);
            for (var type : BridgeProject.AbutmentType.values()) {
                var abut = new BridgeProject.AbutmentSpec(BridgeProject.AbutmentPlacement.BOTH,
                    type, 7, 2, "minecraft:red_concrete",
                    type == BridgeProject.AbutmentType.WING_WALL ? new WingSpec(8, 0, 1) : null,
                    type == BridgeProject.AbutmentType.STEPPED ? new BridgeProject.StepSpec(2, 3, 2) : null);
                var section = new Section(base.structure(), 3, 7, 2, base.materials(), null, null, support, abut, null);
                scheduleFamily(test, tick, origin, section, path, pier + " " + type);
                tick += 10;
            }
        }
        test.runAtTick(tick, () -> {
            for (var p : terrain) test.assertTrue(test.getWorld().getBlockState(p).isOf(Blocks.DIRT),
                Text.literal("Changed ground " + p));
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:bridge_yard")
    public void terrainReadBoundaries(TestContext test) {
        var world = test.getWorld();
        var p = test.getAbsolutePos(new BlockPos(44, 19, 12));
        var c = new Cell(p.getX(), p.getZ());
        int bottom = world.getBottomY(), height = world.getHeight();
        expectProblem("no_ground", c, () -> BridgeSite.surfaceY(c, bottom, bottom, height));
        test.assertTrue(BridgeSite.surfaceY(c, bottom + 1, bottom, height) == bottom
            && BridgeSite.surfaceY(c, bottom + height, bottom, height) == bottom + height - 1,
            Text.literal("Valid boundary surface lost"));
        expectProblem("no_ground", c, () -> BridgeSite.sample(world, c, bottom - 1, false));
        expectProblem("bounds", c, () -> BridgeSite.sample(world, c, bottom + height, false));
        var far = new Cell(c.x() + (c.x() < 0 ? 100000 : -100000), c.z());
        expectProblem("chunk", far, () -> BridgeSite.columnTopY(world, far));
        expectProblem("chunk", far, () -> BridgeSite.sample(world, far, p.getY(), false));
        test.assertTrue(!world.isChunkLoaded(far.x() >> 4, far.z() >> 4), Text.literal("Loaded distant chunk"));
        // The GameTest enclosure can have a barrier roof above the chest.
        int previousTop = BridgeSite.columnTopY(world, c);
        world.setBlockState(p, Blocks.CHEST.getDefaultState(), 3);
        test.assertTrue(BridgeSite.columnTopY(world, c) == Math.max(previousTop, p.getY())
            && BridgeSite.sample(world, c, p.getY(), false).kind() == Kind.PROTECTED
            && world.getBlockEntity(p) != null, Text.literal("Protected surface misread"));
        test.complete();
    }

    private static void expectProblem(String code, Cell cell, Runnable read) {
        try {
            read.run();
        } catch (BridgeSupports.Problem problem) {
            if (code.equals(problem.getMessage()) && cell.equals(problem.cell)) return;
            throw problem;
        }
        throw new AssertionError("Expected " + code + " at " + cell);
    }

    private static void scheduleFamily(TestContext test, int start, BlockPos origin, Section section,
                                       Alignment path, String name) {
        scheduleFamily(test, start, origin, Design.draft(name).edit(name, path, origin.getY(), section));
    }

    private static void scheduleFamily(TestContext test, int start, BlockPos origin, Design design) {
        // Prepare only after the previous fixture's last undo has settled.
        var steps = new java.util.ArrayDeque<Runnable>();
        // Preserve the first prepare failure — later empty-queue ticks must not mask it.
        String[] prepareFailure = {null};
        test.runAtTick(start, () -> {
            try {
                prepareFamily(test, origin, design, steps);
            } catch (Throwable failure) {
                String detail = failure.getMessage();
                if (detail == null || detail.isBlank()) {
                    detail = failure.toString();
                }
                Throwable cause = failure.getCause();
                if (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank()) {
                    detail = detail + " | cause: " + cause.getMessage();
                }
                prepareFailure[0] = design.name() + ": " + detail;
                throw new IllegalStateException(prepareFailure[0], failure);
            }
        });
        for (int i = 1; i <= 8; i++) {
            test.runAtTick(start + i, () -> {
                if (prepareFailure[0] != null) {
                    throw new IllegalStateException(prepareFailure[0]);
                }
                if (steps.isEmpty()) {
                    throw new IllegalStateException(design.name() + ": family steps exhausted (prepare failed earlier)");
                }
                steps.removeFirst().run();
            });
        }
    }

    private static void prepareFamily(TestContext test, BlockPos origin, Design d, java.util.Queue<Runnable> steps) {
        var world = test.getWorld();
        String name = d.name();
        var key = new BridgePlacementPlan.Key("gt", d.id(), d.revision(), "world", "overworld",
            "session", "projection", "flat", "palette", "family", "checked");
        var land = serverLand(test);
        var jobId = UUID.randomUUID();
        var plan = BridgePlanner.plan(d, key, jobId, land);
        var bound = plan.terrain() == null ? key : plan.terrain().bind(key);
        test.assertTrue(!plan.writes().isEmpty() && plan.isEligibleForConstruction(bound, jobId),
            Text.literal(name + " missing or ineligible plan"));
        for (var role : d.section().structure().roles())
            test.assertTrue(plan.count(role) > 0, Text.literal(name + " missing " + role));
        var support = d.section().support();
        var abut = d.section().abutment();
        if (support != null && abut != null && abut.enabled() && d.section().spanCount() > 1) {
            var materials = java.util.Map.of(BridgeProject.Role.PIER, support.pierMaterial(),
                BridgeProject.Role.PIER_CAP, support.capMaterial(), BridgeProject.Role.ABUTMENT_BODY, abut.material());
            materials.forEach((role, material) -> {
                var block = BridgeSite.parse(material).getBlock();
                test.assertTrue(plan.count(role) > 0 && plan.writes().stream()
                    .filter(w -> plan.roles().get(w) == role).allMatch(w -> BridgeSite.parse(w.state()).isOf(block)),
                    Text.literal(name + " missing or wrong material for " + role));
            });
        }
        BridgeSupports.assertWaveCover(plan.writes().size(), BridgeBuild.executionWaves(plan));
        var expected = new HashMap<BlockPos, net.minecraft.block.BlockState>();
        for (var w : plan.writes()) {
            var p = new BlockPos(w.x(), w.y(), w.z());
            // Inclusive floor at the dirt pad (pier footings may sit on origin.y - 16).
            test.assertTrue(Math.abs(p.getX() - origin.getX()) <= 41 && Math.abs(p.getZ() - origin.getZ()) <= 9
                && p.getY() >= origin.getY() - 16 && p.getY() < origin.getY() + 31 && world.getBlockState(p).isAir(),
                Text.literal(name + " occupied or outside fixture " + p
                    + " dy=" + (p.getY() - origin.getY())
                    + " state=" + world.getBlockState(p)));
            var state = BridgeSite.parse(w.state());
            test.assertTrue(plan.roles().get(w) == BridgeProject.Role.TRACK
                    || BridgeSite.deckSurfaceMaterial(state, world, p)
                    || BridgeSite.detailMaterial(state, world, p),
                Text.literal(name + " rejected material " + state));
            test.assertTrue(expected.put(p, state) == null, Text.literal(name + " duplicate target " + p));
        }
        var queue = new SyncServerPlacement((pos, value) -> {
            var normalized = com.plot.core.block.BlockIdNormalizer.normalize(value, true);
            return normalized.valid() && world.setBlockState(pos, BridgeSite.parse(normalized.normalized()), 3);
        });
        var job = new BridgeBuild(queue, serverAccess(test, plan, land), plan.key(), name);
        var history = new ArrayList<Command>();
        for (int i = 0; i < 4; i++) {
            int phase = i;
            Runnable verify = () -> {
                for (var entry : expected.entrySet()) {
                    var target = phase % 2 == 0 ? entry.getValue() : Blocks.AIR.getDefaultState();
                    var actual = world.getBlockState(entry.getKey());
                    // Walls/fences/panes mutate connection props after neighbor updates; match like production.
                    boolean ok = phase % 2 != 0
                        ? actual.equals(target)
                        : actual.equals(target)
                            || BridgeSite.detailStateMatches(BridgeSite.describe(actual), BridgeSite.describe(target));
                    if (!ok)
                        test.assertTrue(false, Text.literal(name + " phase " + phase + " at " + entry.getKey()
                            + " expected " + target + " got " + actual));
                }
            };
            var fixture = new net.minecraft.util.math.Box(
                origin.add(-41, -16, -9).toCenterPos(), origin.add(41, 31, 9).toCenterPos())
                .expand(0.5);
            steps.add(() -> {
                if (phase == 0) job.start(plan, jobId, history::add);
                else if (phase == 2) history.getFirst().redo();
                else history.getFirst().undo();
                drain(job, queue);
                // Ballast (gravel/sand) can spawn FallingBlockEntity mid-wave; discard before assert.
                for (var entity : List.copyOf(world.getOtherEntities(null, fixture,
                    e -> e instanceof net.minecraft.entity.FallingBlockEntity))) {
                    entity.discard();
                }
                test.assertTrue(history.size() == 1, Text.literal(name + " expected one history entry"));
                test.assertTrue(job.result().isFullSuccess(), Text.literal(name + " phase " + phase + " " + job.result()));
                verify.run();
            });
            steps.add(verify);
        }
    }
    private static net.minecraft.block.BlockState normalizedTrack(TestContext test, boolean alongX) {
        String target = BridgeTrack.target(alongX);
        var normalized = com.plot.core.block.BlockIdNormalizer.normalize(target, true);
        test.assertTrue(normalized.valid(), Text.literal("Rejected track command " + target));
        var state = BridgeSite.parse(normalized.normalized());
        test.assertTrue(BridgeSite.describe(state).equals(target), Text.literal("Track command lost shape " + target));
        return state;
    }
    @GameTest(structure = "plot_lamp_test:lamp_yard", maxTicks = 100)
    public void x803_lampAndOrthogonalRailUpdates(TestContext test) {
        var world = test.getWorld();
        var origin = test.getAbsolutePos(new BlockPos(8, 6, 8));
        var lamp = BridgeSite.parse("minecraft:sea_lantern");
        test.assertTrue(BridgeSite.stable(lamp, world, origin), Text.literal("Lamp rejected by bridge material gate"));
        world.setBlockState(origin.down(), Blocks.STONE_BRICKS.getDefaultState(), 3);
        world.setBlockState(origin, lamp, 3);
        var east = normalizedTrack(test, true);
        var north = normalizedTrack(test, false);
        for (int i = -2; i <= 2; i++) {
            world.setBlockState(origin.south(3).east(i).down(), Blocks.STONE.getDefaultState(), 3);
            world.setBlockState(origin.west(4).south(i).down(), Blocks.STONE.getDefaultState(), 3);
        }
        for (int i = -2; i <= 2; i++) {
            world.setBlockState(origin.south(3).east(i), east, 3);
            world.setBlockState(origin.west(4).south(i), north, 3);
        }
        test.runAtTick(5, () -> {
            test.assertTrue(world.getBlockState(origin).equals(lamp), Text.literal("Lamp changed"));
            for (int i = -2; i <= 2; i++) {
                var x = origin.south(3).east(i);
                var z = origin.west(4).south(i);
                test.assertTrue(world.getBlockState(x).equals(east) && east.canPlaceAt(world, x)
                    && world.getBlockState(z).equals(north) && north.canPlaceAt(world, z),
                    Text.literal("Native rail shape or support mismatch at " + i));
            }
            test.complete();
        });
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
        Land land = serverLand(test);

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

        Map<BlockPos, String> waterBaselines = new HashMap<>();
        for (var e : plan.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            waterBaselines.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])), e.getValue());
        }

        // Capture full original BlockState at every pier write cell before construction.
        Map<BlockPos, String> pierOriginals = new HashMap<>();
        int expectedWaterRestore = 0;
        for (var w : plan.writes()) {
            if (plan.terrain().pierLayer(w) <= 0) continue;
            BlockPos abs = new BlockPos(w.x(), w.y(), w.z());
            var prior = test.getWorld().getBlockState(abs);
            String described = BridgeSite.describe(prior);
            pierOriginals.put(abs, described);
            if (waterBaselines.containsKey(abs)
                    || BridgeSite.classify(prior, test.getWorld(), abs).kind() == Kind.WATER_SOURCE)
                expectedWaterRestore++;
        }
        test.assertTrue(!pierOriginals.isEmpty(), Text.literal("Expected pier write cells to capture"));
        test.assertTrue(expectedWaterRestore > 0, Text.literal("Expected water-overlay pier cells"));

        // Construction retention: write piers and verify they occupy the world.
        int pierWrites = 0;
        for (var w : plan.writes()) {
            if (plan.terrain().pierLayer(w) <= 0) continue;
            BlockPos abs = new BlockPos(w.x(), w.y(), w.z());
            test.getWorld().setBlockState(abs, Blocks.OAK_PLANKS.getDefaultState(), 2);
            pierWrites++;
            test.assertTrue(test.getWorld().getBlockState(abs).isOf(Blocks.OAK_PLANKS),
                Text.literal("Pier shaft must occupy world cell"));
            test.assertTrue(w.y() != bedY, Text.literal("Riverbed must not be excavated"));
            if (plan.terrain().waterAt(w.x(), w.y(), w.z()) != null)
                test.assertTrue(w.y() > bedY && w.y() <= waterTop,
                    Text.literal("Water overlay writes stay in the water column"));
        }
        test.assertTrue(pierWrites == pierOriginals.size(), Text.literal("Pier write count matches captures"));
        test.assertTrue(classifyAbsolute(test, absOrigin.add(2, 0, 6)).kind() == Kind.SUPPORT_GROUND,
            Text.literal("Riverbed dirt remains after pier write"));

        // Undo/restore: restore every pier cell original via production parse — no skips.
        for (var e : pierOriginals.entrySet()) {
            test.getWorld().setBlockState(e.getKey(), BridgeSite.parse(e.getValue()), 3);
        }
        // ServerWorld settles synchronously; client async delayed writers are covered in JUnit.
        int expectedWater = expectedWaterRestore;
        test.runAtTick(20, () -> {
            int restoredWater = 0;
            for (var e : pierOriginals.entrySet()) {
                var state = test.getWorld().getBlockState(e.getKey());
                Sample restored = BridgeSite.classify(state, test.getWorld(), e.getKey());
                String described = BridgeSite.describe(state);
                test.assertTrue(e.getValue().equals(described)
                        || (restored.state() != null && e.getValue().equals(restored.state())),
                    Text.literal("Restored cell must match captured original state"));
                if (restored.kind() == Kind.WATER_SOURCE) {
                    restoredWater++;
                    test.assertTrue(state.getFluidState().isStill(),
                        Text.literal("Restored still source must remain still after ticks"));
                }
            }
            test.assertTrue(restoredWater > 0, Text.literal("At least one water source must be restored"));
            test.assertTrue(restoredWater == expectedWater,
                Text.literal("Restored water count must equal water-overlay pier captures"));
            test.assertTrue(classifyAbsolute(test, absOrigin.add(2, 0, 6)).kind() == Kind.SUPPORT_GROUND,
                Text.literal("Riverbed dirt untouched after water restore"));
            test.assertTrue(classifyRelative(test, flow).kind() == Kind.FLOWING_WATER
                    || classifyRelative(test, flow).kind() == Kind.WATER_SOURCE
                    || classifyRelative(test, flow).kind() == Kind.PROTECTED,
                Text.literal("Neighbor fluid policy remains non-support"));
            test.complete();
        });
    }

    /**
     * Phase 1.3A.3.2A lifecycle: BridgeBuild + scheduler against ServerWorld Land/Access —
     * pave/fill, settle, undo restore, fence clearance, abut-support destroy refuse.
     */
    @GameTest(structure = "plot_lamp_test:lamp_yard", maxTicks = 400)
    public void a503_approachPaveFill(TestContext test) {
        try {
            a503Body(test);
        } catch (Throwable t) {
            StringBuilder sb = new StringBuilder(String.valueOf(t));
            for (StackTraceElement e : t.getStackTrace()) {
                sb.append(" | ").append(e);
                if (sb.length() > 900) break;
            }
            test.assertTrue(false, Text.literal(sb.toString()));
        }
    }

    private void a503Body(TestContext test) {
        BlockPos origin = new BlockPos(2, 2, 2);
        // Wide pad: stepped abut + approach bands extend beyond the deck envelope.
        for (int dx = 0; dx <= 40; dx++) {
            for (int dz = 0; dz <= 14; dz++) {
                test.setBlockState(origin.add(dx, 0, dz), Blocks.DIRT.getDefaultState());
                for (int dy = 1; dy <= 8; dy++)
                    test.setBlockState(origin.add(dx, dy, dz), Blocks.AIR.getDefaultState());
            }
        }

        BlockPos absOrigin = test.getAbsolutePos(origin);
        int groundY = absOrigin.getY();
        int deckWalk = groundY + 4;
        int x0 = absOrigin.getX() + 10;
        int z0 = absOrigin.getZ() + 7;
        Land land = serverLand(test);
        Looking look = worldLooking(test);

        var preset = PRESETS.get(SLAB);
        var approach = new BridgeProject.ApproachSpec(
            BridgeProject.ApproachPlacement.START, 6,
            BridgeProject.ApproachWidthMode.INHERIT_DECK, null,
            BridgeProject.ApproachTargetMode.MANUAL, (double) deckWalk,
            null, null, true);
        // Wing at bearingTop extends landward into approach (straight body stays under deck).
        var abut = new BridgeProject.AbutmentSpec(
            BridgeProject.AbutmentPlacement.START, BridgeProject.AbutmentType.WING_WALL, 7, 2,
            "minecraft:cobblestone", new WingSpec(6, 0, 1), null);
        var section = new Section(preset.structure(), 1, preset.width(), preset.thickness(),
            preset.materials(), null, null, null, abut, approach);
        Design design = Design.draft("A503").edit("a503",
            new Alignment(Space.WORLD_XZ, x0, z0, x0 + 14, z0),
            deckWalk, section);
        var planKey = new BridgePlacementPlan.Key("gt", design.id(), design.revision(), "world", "overworld",
            "session", "projection", "flat", "palette", "approach", "checked");

        UUID jobToken = UUID.randomUUID();
        BridgePlacementPlan plan;
        try {
            plan = BridgePlanner.plan(design, planKey, jobToken, land);
        } catch (RuntimeException error) {
            throw new AssertionError("Approach plan failed: " + error.getMessage(), error);
        }
        test.assertTrue(plan.terrain() != null && plan.terrain().approach() != null
                && !plan.terrain().approach().isEmpty(),
            Text.literal("Plan must carry approach Snapshot"));
        var ap = plan.terrain().approach();
        test.assertTrue(ap.paveBlocks() > 0 || ap.fillBlocks() > 0,
            Text.literal("Expected flush pave and/or limited fill writes"));
        test.assertTrue(!ap.abutSupport().isEmpty(),
            Text.literal("Wing join must emit abutSupport deps"));
        // Formal UI entry: verify must succeed while abutSupport cells are still AIR.
        try {
            plan.terrain().verify(land);
        } catch (RuntimeException error) {
            throw new AssertionError("Pre-build verify failed: " + error.getMessage(), error);
        }

        Map<BlockPos, String> approachOriginals = new HashMap<>();
        for (var w : plan.writes()) {
            if (!ap.isFill(w) && !ap.isSurface(w)) continue;
            BlockPos abs = new BlockPos(w.x(), w.y(), w.z());
            approachOriginals.put(abs, BridgeSite.describe(test.getWorld().getBlockState(abs)));
        }
        test.assertTrue(!approachOriginals.isEmpty(), Text.literal("Expected approach write cells"));

        var queue = new SyncServerPlacement((pos, value) -> {
            test.getWorld().setBlockState(pos, BridgeSite.parse(value), 2);
            return true;
        });
        List<Command> history = new ArrayList<>();
        var job = new BridgeBuild(queue, serverAccess(test, plan, land), plan.key(), "a503");
        try {
            job.start(plan, jobToken, history::add);
        } catch (RuntimeException error) {
            throw new AssertionError("BridgeBuild.start failed: " + error.getMessage(), error);
        }
        drain(job, queue);
        test.assertTrue(job.result() != null && job.result().isFullSuccess(),
            Text.literal("BridgeBuild must fully succeed for approach+deck"));
        test.assertTrue(plan.terrain().structureIntact(land, look),
            Text.literal("Settle: structureIntact after BridgeBuild"));
        test.assertTrue(history.size() == 1, Text.literal("Construction must push one history command"));

        for (String sk : ap.surfaceKeys()) {
            String[] p = sk.split(",");
            BlockPos abs = new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
            test.assertTrue(ap.surfaceMaterial().equals(
                    BridgeSite.describe(test.getWorld().getBlockState(abs))),
                Text.literal("Surface write must land"));
            Sample paved = BridgeSite.classify(test.getWorld().getBlockState(abs),
                test.getWorld(), abs);
            // Stable artificial pavement is SUPPORT_GROUND; excavation still refuses it via excavationClearable.
            test.assertTrue(paved.kind() == Kind.SUPPORT_GROUND || paved.kind() == Kind.PROTECTED,
                Text.literal("Production classify: paved surface must remain structural (" + paved.kind() + ")"));
        }

        // Real abutSupport cells must exist after build.
        for (var e : ap.abutSupport().entrySet()) {
            String[] p = e.getKey().split(",");
            BlockPos abs = new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
            test.assertTrue(e.getValue().equals(BridgeSite.describe(test.getWorld().getBlockState(abs))),
                Text.literal("abutSupport must be placed by BridgeBuild"));
        }
        test.assertTrue(BridgeApproachPlanner.approachStructureIntact(ap, look),
            Text.literal("approachStructureIntact after real abut placement"));

        // Find abutSupport → approach fill dependency (lowest fill above that support).
        BridgePlacementPlan.Write fillAbove = null;
        BlockPos abutPos = null;
        String abutMat = null;
        for (var e : ap.abutSupport().entrySet()) {
            String[] p = e.getKey().split(",");
            int sx = Integer.parseInt(p[0]), sy = Integer.parseInt(p[1]), sz = Integer.parseInt(p[2]);
            BridgePlacementPlan.Write cand = null;
            for (var w : plan.writes()) {
                if (!ap.isFill(w) || w.x() != sx || w.z() != sz || w.y() <= sy) continue;
                if (cand == null || w.y() < cand.y()) cand = w;
            }
            if (cand == null) continue;
            fillAbove = cand;
            abutPos = new BlockPos(sx, sy, sz);
            abutMat = e.getValue();
            break;
        }
        test.assertTrue(fillAbove != null && abutPos != null,
            Text.literal("Must find abutSupport with a dependent approach fill above it"));
        BlockPos fillPos = new BlockPos(fillAbove.x(), fillAbove.y(), fillAbove.z());
        String fillBaseline = approachOriginals.getOrDefault(fillPos, "minecraft:air");

        // Restore fill target to AIR so clearance cannot false-positive refuse.
        test.getWorld().setBlockState(fillPos, BridgeSite.parse(fillBaseline), 3);
        test.assertTrue(classifyAbsolute(test, fillPos).kind() == Kind.AIR,
            Text.literal("Dependent fill target must be AIR for control/destroy safe checks"));

        var access = serverAccess(test, plan, land);
        // Control: support intact → safeToPlace allows the AIR fill target.
        test.assertTrue(access.safeToPlace(fillPos),
            Text.literal("Control: fill above intact abutSupport must be safe"));

        // Destroy: remove real abutSupport → refuse; checked placement must not write.
        test.getWorld().setBlockState(abutPos, Blocks.AIR.getDefaultState(), 2);
        Looking lookAfter = worldLooking(test);
        test.assertTrue(!BridgeApproachPlanner.approachStructureIntact(ap, lookAfter),
            Text.literal("Destroyed abutSupport must break approachStructureIntact"));
        test.assertTrue(!access.safeToPlace(fillPos),
            Text.literal("Destroy: fill above missing abutSupport must refuse safeToPlace"));
        String beforeRefuse = BridgeSite.describe(test.getWorld().getBlockState(fillPos));
        int[] wrote = {0};
        var refuseQueue = new SyncServerPlacement((pos, value) -> {
            wrote[0]++;
            test.getWorld().setBlockState(pos, BridgeSite.parse(value), 2);
            return true;
        });
        refuseQueue.enqueueChecked(
            List.of(new BlockWrite(fillPos, fillAbove.state())),
            new WriteGuard() {
                public boolean cancelled() { return false; }
                public String baseline(BlockWrite write) {
                    return access.safeToPlace(write.pos()) ? access.before(write.pos()) : null;
                }
                public boolean observed(BlockWrite write) {
                    return access.observed(write.pos(), write.blockId());
                }
            },
            r -> {
                test.assertTrue(r.failed() > 0 && !r.isFullSuccess(),
                    Text.literal("null-baseline wave must fail"));
                test.assertTrue(r.successfulWriteIndices().isEmpty(),
                    Text.literal("unchanged/failed must not claim successful indices"));
            });
        test.assertTrue(wrote[0] == 0, Text.literal("Writer must not run on null baseline"));
        test.assertTrue(beforeRefuse.equals(BridgeSite.describe(test.getWorld().getBlockState(fillPos))),
            Text.literal("Refused fill must not overwrite world"));

        // Restore abut + fill material for undo path of the original job.
        test.getWorld().setBlockState(abutPos, BridgeSite.parse(abutMat), 2);
        test.getWorld().setBlockState(fillPos, BridgeSite.parse(fillAbove.state()), 2);

        history.getFirst().undo();
        drain(job, queue);
        for (var e : approachOriginals.entrySet()) {
            String now = BridgeSite.describe(test.getWorld().getBlockState(e.getKey()));
            test.assertTrue(e.getValue().equals(now),
                Text.literal("Undo must restore approach cell baseline"));
        }

        // Fence clearance refuse on formal re-plan.
        Cell sample = null;
        int W = 0;
        var deck = BridgeApproachAnalysis.deckColumns(design);
        for (var e : ap.walkY().entrySet()) {
            if (deck.contains(e.getKey())) continue;
            sample = e.getKey();
            W = e.getValue();
            break;
        }
        test.assertTrue(sample != null, Text.literal("Need a non-deck approach column"));
        test.getWorld().setBlockState(new BlockPos(sample.x(), W, sample.z()),
            Blocks.OAK_FENCE.getDefaultState(), 2);
        String refuse = null;
        try {
            BridgePlanner.plan(design, planKey, UUID.randomUUID(), land);
        } catch (RuntimeException e) {
            refuse = e.getMessage();
        }
        test.assertTrue("clearance".equals(refuse),
            Text.literal("Clearance obstacle must refuse formal plan, got: " + refuse));
        test.complete();
    }

    /**
     * A507: 3.2B.1 classification-only — natural / artificial / gravity / cavity / foundation /
     * sandstone / neighbor fluid. Byte-compares column before/after assessCut (no world mutation).
     */
    @GameTest(structure = "plot_lamp_test:lamp_yard", maxTicks = 200)
    public void a507_excavationClassify(TestContext test) {
        // Keep W-2 and neighboring witnesses inside the fixture, above superflat grass.
        BlockPos dirt = new BlockPos(2, 9, 2);
        BlockPos bricks = new BlockPos(3, 9, 2);
        BlockPos sand = new BlockPos(4, 9, 2);
        BlockPos cavity = new BlockPos(5, 9, 2);
        BlockPos sandstone = new BlockPos(6, 9, 2);
        test.setBlockState(dirt, Blocks.DIRT.getDefaultState());
        test.setBlockState(bricks, Blocks.STONE_BRICKS.getDefaultState());
        test.setBlockState(sand, Blocks.SAND.getDefaultState());
        test.setBlockState(cavity, Blocks.AIR.getDefaultState());
        test.setBlockState(sandstone, Blocks.SANDSTONE.getDefaultState());

        test.assertTrue(classifyRelative(test, dirt).kind() == Kind.SUPPORT_GROUND,
            Text.literal("Dirt must be SUPPORT_GROUND"));
        test.assertTrue(classifyRelative(test, bricks).kind() == Kind.SUPPORT_GROUND,
            Text.literal("Stone bricks must be SUPPORT_GROUND (stable artificial pad)"));
        // Natural riverbed (sand/gravel) is SUPPORT_GROUND for pier footing; gravity still
        // refuses excavation via excavationNeighborHazard / excavationClearable.
        test.assertTrue(classifyRelative(test, sand).kind() == Kind.SUPPORT_GROUND,
            Text.literal("Sand (natural bed) must be SUPPORT_GROUND"));
        test.assertTrue(classifyRelative(test, cavity).kind() == Kind.AIR,
            Text.literal("Air cavity must be AIR"));
        test.assertTrue(classifyRelative(test, sandstone).kind() == Kind.SUPPORT_GROUND,
            Text.literal("Sandstone must be SUPPORT_GROUND (not gravity)"));

        // Shared production admission (BlockState+World+BlockPos) — not instanceof BridgeSite.
        var world = test.getWorld();
        BlockPos absStoneCheck = test.getAbsolutePos(sandstone);
        test.getWorld().setBlockState(absStoneCheck, Blocks.STONE.getDefaultState(), 2);
        test.assertTrue(BridgeSite.excavationClearable(
                Blocks.STONE.getDefaultState(), world, absStoneCheck),
            Text.literal("Stone must pass shared excavationClearable+restorable"));
        test.assertTrue(!BridgeSite.excavationClearable(
                Blocks.GRASS_BLOCK.getDefaultState(), world, absStoneCheck),
            Text.literal("Grass must fail restorable-aligned excavationClearable (random ticks / class)"));
        test.assertTrue(!BridgeSite.excavationClearable(
                Blocks.STONE_BRICKS.getDefaultState(), world, absStoneCheck),
            Text.literal("Stone bricks (PROTECTED) must fail excavationClearable"));
        test.assertTrue(BridgeSite.excavationNeighborHazard(
                Blocks.LAVA.getDefaultState(), world, absStoneCheck) != null,
            Text.literal("Lava must be neighbor hazard"));
        test.assertTrue(BridgeSite.excavationNeighborHazard(
                Blocks.SAND.getDefaultState(), world, absStoneCheck) != null,
            Text.literal("Sand (FallingBlock) must be neighbor hazard"));

        Land land = serverLand(test);
        Cell c = new Cell(test.getAbsolutePos(dirt).getX(), test.getAbsolutePos(dirt).getZ());
        int G = test.getAbsolutePos(dirt).getY();
        int W = G - 3;
        BlockPos absDirt = test.getAbsolutePos(dirt);
        for (int y = W; y <= G; y++) {
            test.getWorld().setBlockState(new BlockPos(absDirt.getX(), y, absDirt.getZ()),
                Blocks.DIRT.getDefaultState(), 2);
        }
        // Surface W−1 and foundation W−2
        test.getWorld().setBlockState(new BlockPos(absDirt.getX(), W - 1, absDirt.getZ()),
            Blocks.DIRT.getDefaultState(), 2);
        test.getWorld().setBlockState(new BlockPos(absDirt.getX(), W - 2, absDirt.getZ()),
            Blocks.DIRT.getDefaultState(), 2);

        // Snapshot column [W-2, G+1] for immutability check.
        var before = new java.util.ArrayList<net.minecraft.block.BlockState>();
        for (int y = W - 2; y <= G + 1; y++)
            before.add(test.getWorld().getBlockState(new BlockPos(absDirt.getX(), y, absDirt.getZ())));

        var safe = BridgeApproachExcavation.assessCut(c, G, W, land, new ProbeBudget());
        test.assertTrue(safe.verdict() == BridgeApproachExcavation.Verdict.SAFE,
            Text.literal("Continuous dirt cut must be SAFE, got " + safe.verdict()
                + " " + safe.reason()));
        test.assertTrue(safe.clears().size() == 4, Text.literal("Safe cut must list 4 clears"));
        test.assertTrue(safe.clears().stream().noneMatch(v -> v.y() == W - 1),
            Text.literal("Pave S must not be in clear set"));
        test.assertTrue(safe.foundationY() == W - 2, Text.literal("Foundation baseline W-2"));

        for (int y = W - 2; y <= G + 1; y++) {
            var now = test.getWorld().getBlockState(new BlockPos(absDirt.getX(), y, absDirt.getZ()));
            test.assertTrue(now.equals(before.get(y - (W - 2))),
                Text.literal("assessCut must not mutate world at y=" + y));
        }

        // Foundation cavity → UNSAFE.
        test.getWorld().setBlockState(new BlockPos(absDirt.getX(), W - 2, absDirt.getZ()),
            Blocks.AIR.getDefaultState(), 2);
        var foundation = BridgeApproachExcavation.assessCut(c, G, W, land, new ProbeBudget());
        test.assertTrue(foundation.verdict() == BridgeApproachExcavation.Verdict.UNSAFE,
            Text.literal("Foundation cavity must be UNSAFE"));
        test.assertTrue("excavation_foundation".equals(foundation.reason()),
            Text.literal("Expected excavation_foundation, got " + foundation.reason()));
        test.getWorld().setBlockState(new BlockPos(absDirt.getX(), W - 2, absDirt.getZ()),
            Blocks.DIRT.getDefaultState(), 2);

        // Inject cavity mid-column → UNSAFE.
        test.getWorld().setBlockState(new BlockPos(absDirt.getX(), W + 1, absDirt.getZ()),
            Blocks.AIR.getDefaultState(), 2);
        var cavityCol = BridgeApproachExcavation.assessCut(c, G, W, land, new ProbeBudget());
        test.assertTrue(cavityCol.verdict() == BridgeApproachExcavation.Verdict.UNSAFE,
            Text.literal("Cavity must be UNSAFE"));
        test.assertTrue("excavation_cavity".equals(cavityCol.reason()),
            Text.literal("Expected excavation_cavity, got " + cavityCol.reason()));

        // Artificial mid-column → UNSAFE. Stone bricks classify as SUPPORT_GROUND but fail
        // excavationClearable → excavation_material (PROTECTED kind would be excavation_protected).
        test.getWorld().setBlockState(new BlockPos(absDirt.getX(), W + 1, absDirt.getZ()),
            Blocks.STONE_BRICKS.getDefaultState(), 2);
        var prot = BridgeApproachExcavation.assessCut(c, G, W, land, new ProbeBudget());
        test.assertTrue(prot.verdict() == BridgeApproachExcavation.Verdict.UNSAFE,
            Text.literal("Bricks must be UNSAFE"));
        test.assertTrue("excavation_material".equals(prot.reason()),
            Text.literal("Expected excavation_material, got " + prot.reason()));
        test.getWorld().setBlockState(new BlockPos(absDirt.getX(), W + 1, absDirt.getZ()),
            Blocks.DIRT.getDefaultState(), 2);

        // Neighbor lava → UNSAFE fluid/neighbor.
        test.getWorld().setBlockState(
            new BlockPos(absDirt.getX() + 1, W + 1, absDirt.getZ()),
            Blocks.LAVA.getDefaultState(), 2);
        var lavaN = BridgeApproachExcavation.assessCut(c, G, W, land, new ProbeBudget());
        test.assertTrue(lavaN.verdict() == BridgeApproachExcavation.Verdict.UNSAFE,
            Text.literal("Neighbor lava must be UNSAFE"));
        test.assertTrue(lavaN.reason() != null && lavaN.reason().startsWith("excavation_"),
            Text.literal("Expected excavation_* for lava neighbor, got " + lavaN.reason()));

        // Sandstone column SAFE (not gravity false-positive).
        Cell sc = new Cell(test.getAbsolutePos(sandstone).getX(), test.getAbsolutePos(sandstone).getZ());
        BlockPos absSs = test.getAbsolutePos(sandstone);
        for (int y = W - 2; y <= G; y++)
            test.getWorld().setBlockState(new BlockPos(absSs.getX(), y, absSs.getZ()),
                Blocks.SANDSTONE.getDefaultState(), 2);
        var ss = BridgeApproachExcavation.assessCut(sc, G, W, land, new ProbeBudget());
        test.assertTrue(ss.verdict() == BridgeApproachExcavation.Verdict.SAFE,
            Text.literal("Sandstone cut must be SAFE, got " + ss.verdict() + " " + ss.reason()));

        test.complete();
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard", maxTicks = 100)
    public void e08_excavationSideEffects(TestContext test) {
        var world = test.getWorld();
        var p = test.getAbsolutePos(new BlockPos(8, 6, 8));
        var cell = new Cell(p.getX(), p.getZ());
        var land = serverLand(test);
        for (int y = -2; y <= 1; y++) {
            world.setBlockState(p.up(y), (y <= 0 ? Blocks.STONE : Blocks.AIR).getDefaultState(), 3);
            for (var dir : net.minecraft.util.math.Direction.Type.HORIZONTAL)
                world.setBlockState(p.up(y).offset(dir), Blocks.AIR.getDefaultState(), 3);
        }
        for (var block : List.of(Blocks.WALL_TORCH, Blocks.TORCH, Blocks.RAIL, Blocks.REDSTONE_WIRE,
            Blocks.PISTON, Blocks.CHEST, Blocks.ICE, Blocks.SHORT_GRASS, Blocks.GRAVEL,
            Blocks.WATER, Blocks.LAVA, Blocks.OAK_STAIRS, Blocks.GRASS_BLOCK)) {
            var state = block.getDefaultState();
            test.assertTrue(BridgeSite.excavationNeighborHazard(state, world, p.east()) != null,
                Text.literal("Unsafe neighbor accepted " + block));
        }
        var logged = Blocks.OAK_STAIRS.getDefaultState().with(net.minecraft.state.property.Properties.WATERLOGGED, true);
        test.assertTrue("excavation_fluid".equals(BridgeSite.excavationNeighborHazard(logged, world, p.east())),
            Text.literal("Waterlogged neighbor accepted"));
        // Exercise the full column scan against actual neighbors at both the cut and retained surface.
        for (var neighbor : List.of(p.east(), p.down().west())) {
            world.setBlockState(neighbor.down(), Blocks.DIRT.getDefaultState(), 3);
            for (var state : List.of(Blocks.SHORT_GRASS.getDefaultState(), Blocks.RAIL.getDefaultState(),
                    Blocks.GRAVEL.getDefaultState(), Blocks.WATER.getDefaultState(), Blocks.LAVA.getDefaultState(),
                    logged, Blocks.CHEST.getDefaultState(), Blocks.GOLD_BLOCK.getDefaultState())) {
                world.setBlockState(neighbor, state, 3);
                var before = world.getBlockState(neighbor);
                var entity = world.getBlockEntity(neighbor);
                test.assertTrue(before.isOf(state.getBlock()) && (!state.hasBlockEntity() || entity != null),
                    Text.literal("Missing hazard fixture " + state));
                String reason = !state.getFluidState().isEmpty() ? "excavation_fluid"
                    : state.isOf(Blocks.GRAVEL) ? "excavation_gravity" : "excavation_protected";
                var rejected = BridgeApproachExcavation.assessCut(cell, p.getY(), p.getY(), land, new ProbeBudget());
                test.assertTrue(rejected.verdict() == BridgeApproachExcavation.Verdict.UNSAFE
                    && reason.equals(rejected.reason()), Text.literal(state + " at " + neighbor + ": " + rejected.reason()));
                test.assertTrue(world.getBlockState(neighbor).equals(before) && world.getBlockEntity(neighbor) == entity
                    && world.getBlockState(p).isOf(Blocks.STONE) && world.getBlockState(p.down()).isOf(Blocks.STONE),
                    Text.literal("Assessment changed world for " + state));
                world.setBlockState(neighbor, Blocks.AIR.getDefaultState(), 3);
            }
            world.setBlockState(neighbor.down(), Blocks.AIR.getDefaultState(), 3);
        }
        for (var support : List.of(p, p.down())) {
            var wall = Blocks.WALL_TORCH.getDefaultState().with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,
                net.minecraft.util.math.Direction.EAST);
            world.setBlockState(support.east(), wall, 3);
            var col = BridgeApproachExcavation.assessCut(cell, p.getY(), p.getY(), land, new ProbeBudget());
            test.assertTrue(col.verdict() == BridgeApproachExcavation.Verdict.UNSAFE
                && "excavation_protected".equals(col.reason()), Text.literal("Attached torch missed " + support));
            test.assertTrue(world.getBlockState(support.east()).equals(wall), Text.literal("Read changed torch"));
            world.setBlockState(support.east(), Blocks.AIR.getDefaultState(), 3);
        }
        var safe = BridgeApproachExcavation.assessCut(cell, p.getY(), p.getY(), land, new ProbeBudget());
        test.assertTrue(safe.verdict() == BridgeApproachExcavation.Verdict.SAFE,
            Text.literal("Isolated stone rejected " + safe.reason()));
        test.complete();
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard", maxTicks = 160)
    public void e07_cutPaveAndReplay(TestContext test) {
        cutReplay(test, true);
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard", maxTicks = 160)
    public void e07_cutRetainAndReplay(TestContext test) {
        cutReplay(test, false);
    }

    private void cutReplay(TestContext test, boolean pave) {
        var world = test.getWorld();
        BlockPos origin = test.getAbsolutePos(new BlockPos(12, 9, 11));
        int walk = origin.getY();
        var preset = PRESETS.get(SLAB);
        var spec = new BridgeProject.ApproachSpec(BridgeProject.ApproachPlacement.START, 6,
            BridgeProject.ApproachWidthMode.INHERIT_DECK, null, BridgeProject.ApproachTargetMode.MANUAL,
            (double) walk, null, null, pave, true);
        var section = new Section(preset.structure(), 1, preset.width(), preset.thickness(),
            preset.materials(), null, null, null, null, spec);
        var d = Design.draft("E07").edit("E07", new Alignment(Space.WORLD_XZ, origin.getX(),
            origin.getZ(), origin.getX() + 14, origin.getZ()), walk, section);
        for (Cell c : BridgeApproach.prepare(d).start()) {
            for (int y = walk - 2; y <= walk + 3; y++)
                world.setBlockState(new BlockPos(c.x(), y, c.z()), Blocks.STONE.getDefaultState(), 3);
        }
        var key = new BridgePlacementPlan.Key("gt", d.id(), d.revision(), "world", "overworld",
            "session", "projection", "flat", "palette", "approach", "checked");
        var land = serverLand(test);
        var plan = BridgePlanner.plan(d, key, UUID.randomUUID(), land);
        plan.terrain().verify(land);
        var ap = plan.terrain().approach();
        // Safe formal approach cuts are construction-eligible (full undo), not frozen.
        test.assertTrue(plan.hasFormalCuts() && plan.isEligibleForConstruction(plan.key(), plan.job()),
            Text.literal("Safe formal cuts must be construction-eligible"));
        test.assertTrue(ap.cutBlocks() == 4 * ap.cutColumns().size() && (ap.paveBlocks() > 0) == pave,
            Text.literal("Unexpected cut or pave count"));
        var before = new HashMap<BlockPos, net.minecraft.block.BlockState>();
        var after = new HashMap<BlockPos, net.minecraft.block.BlockState>();
        var min = origin.add(-8, -3, -5);
        var max = origin.add(15, 5, 5);
        for (var pos : BlockPos.iterate(min, max)) before.put(pos.toImmutable(), world.getBlockState(pos));
        after.putAll(before);
        for (var w : plan.writes()) {
            var pos = new BlockPos(w.x(), w.y(), w.z());
            test.assertTrue(before.containsKey(pos), Text.literal("Write outside fixture " + pos));
            after.put(pos, BridgeSite.parse(w.state()));
        }
        var queue = new SyncServerPlacement((pos, value) -> world.setBlockState(pos, BridgeSite.parse(value), 3));
        var job = new BridgeBuild(queue, serverAccess(test, plan, land), plan.key(), "E07");
        var history = new ArrayList<Command>();
        CutLifecycleFixture.start(job, plan, plan.job(), history::add);
        test.assertTrue(history.size() == 1 && job.result().isFullSuccess(), Text.literal("Cut failed " + job.result()));
        var box = new net.minecraft.util.math.Box(min).union(new net.minecraft.util.math.Box(max));
        test.runAtTick(12, () -> {
            checkCutWorld(test, after, box);
            BridgeApproachPlanner.approachVerify(ap, land, BridgeApproachPlanner.ApproachPhase.POST_BUILD, java.util.Set.of());
            history.getFirst().undo();
            test.assertTrue(job.result().isFullSuccess(), Text.literal("Undo failed"));
        });
        test.runAtTick(24, () -> {
            checkCutWorld(test, before, box);
            plan.terrain().verify(land);
            history.getFirst().redo();
            test.assertTrue(job.result().isFullSuccess(), Text.literal("Redo failed"));
        });
        test.runAtTick(36, () -> {
            checkCutWorld(test, after, box);
            test.complete();
        });
    }

    private static void checkCutWorld(TestContext test, Map<BlockPos, net.minecraft.block.BlockState> expected,
                                      net.minecraft.util.math.Box box) {
        var world = test.getWorld();
        expected.forEach((pos, state) -> {
            if (!world.getBlockState(pos).equals(state))
                test.assertTrue(false, Text.literal("Unexpected block " + pos + " expected " + state
                    + " actual " + world.getBlockState(pos)));
        });
        test.assertTrue(world.getOtherEntities(null, box, entity ->
            entity instanceof net.minecraft.entity.ItemEntity || entity instanceof net.minecraft.entity.FallingBlockEntity
        ).isEmpty(), Text.literal("Drop or falling block after excavation"));
    }

}
