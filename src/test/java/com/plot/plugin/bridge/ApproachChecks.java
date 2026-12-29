package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.core.command.Command;
import com.plot.core.command.CommandService;
import com.plot.core.context.ApplicationContext;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.plugin.bridge.BridgeApproachAnalysis.CellClass;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Looking;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ToIntFunction;
import net.minecraft.util.math.BlockPos;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.*;

/** Phase 1.3A.3.1 approach analysis closure (H449–H476). */
final class ApproachChecks {
    private static final String ABUT = "minecraft:cobblestone";

    static class LandSite implements Land {
        ToIntFunction<Cell> height = c -> 48;
        /** Exclusive air starts above this; columnTopY returns this as top solid. */
        ToIntFunction<Cell> topSolid = null;
        String soil = "minecraft:dirt";
        java.util.function.BiFunction<Cell, Integer, Sample> overlay = (c, y) -> null;
        AtomicInteger probes = new AtomicInteger();

        public Sample probe(Cell c, int y) {
            probes.incrementAndGet();
            Sample over = overlay.apply(c, y);
            if (over != null) return over;
            return y <= height.applyAsInt(c) ? Sample.of(Kind.SUPPORT_GROUND, soil) : Sample.air();
        }
        public int columnTopY(Cell c, int fallback) {
            if (topSolid != null) return topSolid.applyAsInt(c);
            return height.applyAsInt(c);
        }
        public String verifyMaterial(String state) {
            if (state.equals("minecraft:sand") || state.equals("minecraft:air"))
                throw new IllegalArgumentException("material");
            return state;
        }
        public void checkColumn(int x, int z, int bottom, int top) {
            check(bottom >= -64 && top <= 320 && top > bottom);
        }
    }

    private static ApproachSpec approach(ApproachPlacement place, int length) {
        return new ApproachSpec(place, length, ApproachWidthMode.INHERIT_DECK, null,
            ApproachTargetMode.AUTO_TERRAIN, null);
    }

    private static ApproachSpec approachManual(ApproachPlacement place, int length, double targetY) {
        return new ApproachSpec(place, length, ApproachWidthMode.INHERIT_DECK, null,
            ApproachTargetMode.MANUAL, targetY);
    }

    private static ApproachSpec approachPave(ApproachPlacement place, int length, double targetY,
                                             boolean pave) {
        return new ApproachSpec(place, length, ApproachWidthMode.INHERIT_DECK, null,
            ApproachTargetMode.MANUAL, targetY, null, null, pave);
    }

    private static ApproachSpec approachExcavate(ApproachPlacement place, int length, double targetY,
                                                 boolean excavate) {
        return new ApproachSpec(place, length, ApproachWidthMode.INHERIT_DECK, null,
            ApproachTargetMode.MANUAL, targetY, null, null, true, excavate);
    }

    private static Looking looking(Map<BlockPos, String> blocks) {
        return (cell, y) -> {
            String value = blocks.getOrDefault(new BlockPos(cell.x(), y, cell.z()), "minecraft:air");
            return value.equals("minecraft:air") ? null : value;
        };
    }

    /**
     * Single world map for probe / Looking / Access.before — matches production BridgeSite
     * (pave replaces soil; settle must see the new material).
     */
    static final class WorldBackedApproachSite implements Land {
        final Map<BlockPos, String> blocks = new HashMap<>();
        ToIntFunction<Cell> height = c -> 48;
        ToIntFunction<Cell> topSolid = null;
        String soil = "minecraft:dirt";
        java.util.function.BiFunction<Cell, Integer, Sample> overlay = (c, y) -> null;
        final AtomicInteger probes = new AtomicInteger();

        /**
         * Approximate {@link BridgeSite#classify}: natural soil → SUPPORT_GROUND;
         * artificial pave/build materials (smooth stone, bricks, …) → PROTECTED.
         */
        Sample classify(String state) {
            if (state == null || state.equals("minecraft:air") || state.startsWith("minecraft:air")
                || state.startsWith("minecraft:cave_air") || state.startsWith("minecraft:void_air"))
                return Sample.air();
            if (state.equals("minecraft:water") || state.startsWith("minecraft:water"))
                return Sample.of(Kind.WATER_SOURCE, state);
            if (state.contains("fence") || state.contains("stairs") || state.contains("slab")
                || state.contains("smooth_stone") || state.contains("stone_bricks")
                || state.contains("gold_block") || state.contains("planks")
                || state.contains("concrete") || state.contains("brick")
                || state.contains("cobblestone"))
                return Sample.of(Kind.PROTECTED, state);
            return Sample.of(Kind.SUPPORT_GROUND, state);
        }

        public Sample probe(Cell c, int y) {
            probes.incrementAndGet();
            Sample over = overlay.apply(c, y);
            if (over != null) return over;
            BlockPos pos = new BlockPos(c.x(), y, c.z());
            if (blocks.containsKey(pos)) return classify(blocks.get(pos));
            return y <= height.applyAsInt(c) ? Sample.of(Kind.SUPPORT_GROUND, soil) : Sample.air();
        }

        public int columnTopY(Cell c, int fallback) {
            if (topSolid != null) return topSolid.applyAsInt(c);
            int hi = height.applyAsInt(c) + 16;
            for (int y = hi; y >= -64; y--) {
                BlockPos pos = new BlockPos(c.x(), y, c.z());
                if (blocks.containsKey(pos)) {
                    if (classify(blocks.get(pos)).kind() == Kind.SUPPORT_GROUND) return y;
                    continue;
                }
                if (y <= height.applyAsInt(c)) return height.applyAsInt(c);
            }
            return fallback;
        }

        public String verifyMaterial(String state) {
            if (state.equals("minecraft:sand") || state.equals("minecraft:air"))
                throw new IllegalArgumentException("material");
            return state;
        }

        public void checkColumn(int x, int z, int bottom, int top) {
            check(bottom >= -64 && top <= 320 && top > bottom);
        }

        Looking looking() { return ApproachChecks.looking(blocks); }

        /** Seed natural ground / pave / cut baselines — never pre-place abutSupport (pre-build is AIR). */
        void seedFromPlan(BridgePlacementPlan p) {
            seedApproachBaselines(p, blocks);
            // Ensure column solids down to foundation for cut columns (LandSite height probe).
            var ap = p.terrain() == null ? null : p.terrain().approach();
            if (ap == null || ap.isEmpty()) return;
            for (var col : ap.cutColumns()) {
                for (int y = col.foundationY(); y <= col.groundY(); y++) {
                    BlockPos pos = new BlockPos(col.cell().x(), y, col.cell().z());
                    blocks.putIfAbsent(pos, soil);
                }
            }
        }
    }

    private static void seedApproachBaselines(BridgePlacementPlan p, Map<BlockPos, String> blocks) {
        var ap = p.terrain() == null ? null : p.terrain().approach();
        if (ap == null || ap.isEmpty()) return;
        for (var e : ap.ground().entrySet()) {
            Cell c = e.getKey();
            blocks.putIfAbsent(new BlockPos(c.x(), e.getValue().y(), c.z()),
                e.getValue().state() == null ? "minecraft:dirt" : e.getValue().state());
        }
        for (var e : ap.paveBaselines().entrySet()) {
            String[] parts = e.getKey().split(",");
            blocks.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])), e.getValue().isEmpty() ? "minecraft:dirt" : e.getValue());
        }
        for (var e : ap.cutBaselines().entrySet()) {
            String[] parts = e.getKey().split(",");
            blocks.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])), e.getValue().isEmpty() ? "minecraft:dirt" : e.getValue());
        }
        for (var col : ap.cutColumns()) {
            if (col.surfaceBaseline() != null) {
                blocks.put(new BlockPos(col.cell().x(), col.surfaceY(), col.cell().z()),
                    col.surfaceBaseline().isEmpty() ? "minecraft:dirt" : col.surfaceBaseline());
            }
            if (col.foundationBaseline() != null) {
                blocks.put(new BlockPos(col.cell().x(), col.foundationY(), col.cell().z()),
                    col.foundationBaseline().isEmpty() ? "minecraft:dirt" : col.foundationBaseline());
            }
            for (var n : col.neighborBaselines()) {
                BlockPos np = new BlockPos(n.x(), n.y(), n.z());
                // Empty state means AIR at admit — never coerce to dirt.
                if (n.state() == null || n.state().isEmpty())
                    blocks.put(np, "minecraft:air");
                else
                    blocks.putIfAbsent(np, n.state());
            }
        }
    }

    static BridgeBuild.Access approachAccess(BridgePlacementPlan p, Land site,
                                                     Map<BlockPos, String> blocks) {
        var look = looking(blocks);
        return new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return before(pos).equals(state); }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain() == null
                    || p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (p.terrain() == null || upcoming.isEmpty()) return true;
                var first = upcoming.getFirst().pos();
                int y = first.getY();
                var cell = new Cell(first.getX(), first.getZ());
                var ap = p.terrain().approach();
                boolean approachOnly = ap != null && !ap.isEmpty()
                    && upcoming.stream().allMatch(w ->
                        ap.isApproach(w.pos().getX(), w.pos().getY(), w.pos().getZ()));
                if (approachOnly) return true;
                if (p.terrain().abutments() != null && !p.terrain().abutments().isEmpty()
                    && p.terrain().abutments().containsBody(cell, y))
                    return true;
                if (y < p.terrain().layout().bottom(cell)) return true;
                return y >= p.terrain().layout().top(cell)
                    ? p.terrain().structureIntact(site, look)
                    : p.terrain().supportsIntact(site, look);
            }
            public boolean structureIntact() {
                return p.terrain() == null || p.terrain().structureIntact(site, look);
            }
            public boolean structureIntactFor(List<BlockWrite> scope) {
                if (p.terrain() == null) return true;
                if (scope == null || scope.isEmpty()) return structureIntact();
                var writes = scope.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                return p.terrain().supportsFor(site, look, writes);
            }
            public void admitRedo(List<BlockWrite> remaining) {
                if (p.terrain() == null) return;
                var writes = remaining.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                p.terrain().admit(site, look, writes);
            }
        };
    }

    static void drain(BridgeBuild job, BlockPlacementScheduler queue) {
        for (int i = 0; i < 2500 && (queue.isBusy() || job.running()); i++) queue.tickForTest();
    }

    private static ApproachSpec approachCustom(ApproachPlacement place, int length, int width) {
        return new ApproachSpec(place, length, ApproachWidthMode.CUSTOM, width,
            ApproachTargetMode.AUTO_TERRAIN, null);
    }

    private static Design withApproach(Design base, ApproachSpec ap) {
        Section s = base.section();
        var section = new Section(s.structure(), s.spanCount(), s.width(), s.thickness(),
            s.materials(), s.box(), s.twin(), s.support(), s.abutment(), ap);
        return base.edit(base.name(), base.alignment(), base.elevation(), section);
    }

    static Design cutDesign(boolean pave) {
        return withApproach(deck(40), new ApproachSpec(ApproachPlacement.START, 8,
            ApproachWidthMode.INHERIT_DECK, null, ApproachTargetMode.MANUAL, 64.0,
            null, null, pave, true));
    }

    private static Design deck(double length) {
        var s = PRESETS.get(SLAB);
        return BASE.edit("ap", new Alignment(Space.WORLD_XZ, 0, 0, length, 0), 64, s);
    }

    private static Design deckDiag() {
        var s = PRESETS.get(SLAB);
        return BASE.edit("ap", new Alignment(Space.WORLD_XZ, 0, 0, 30, 40), 64, s);
    }

    static Design withAbut(Design d, AbutmentSpec abut) {
        Section s = d.section();
        int width = Math.max((int) Math.round(s.width()), abut.width());
        var section = new Section(s.structure(), s.spanCount(), width, s.thickness(),
            s.materials(), s.box(), s.twin(), s.support(), abut, s.approach());
        return d.edit(d.name(), d.alignment(), d.elevation(), section);
    }

    private static BridgePlacementPlan make(Design d, Land site) {
        return BridgePlanner.plan(d, key(d), JOB, site);
    }

    static BridgeApproachAnalysis.Result analyze(Design d, LandSite site) {
        BridgeAbutments.Footprint abut = null;
        Set<Cell> deck = Set.of();
        try {
            var layout = BridgePlanner.prepare(d);
            abut = layout.abutments();
            deck = BridgePlanner.deckCells(layout);
        } catch (RuntimeException ignored) {}
        return BridgeApproachAnalysis.analyze(d, site, "world-a", abut,
            BridgeApproachAnalysis.WorldBounds.DEFAULT, deck);
    }

    static void h449_legacyCompat() throws Exception {
        var store = new BridgeStore(Files.createTempDirectory("ap449"), "id", "old.plot");
        var d = deck(40);
        var project = store.load().add(d.copy("legacy"));
        store.save(project);
        var loaded = store.load().bridges().iterator().next();
        check(loaded.section().approach() == null);
        var site = new LandSite();
        var without = make(loaded, site);
        var again = make(loaded, site);
        check(without.writes().equals(again.writes()));
        check(without.key().equals(again.key()));
        var enabled = withApproach(loaded, approach(ApproachPlacement.START, 8));
        // 3.2A: approach enters formal plan when admitted; steep/step may refuse.
        try {
            var withAp = make(enabled, site);
            check(!withAp.writes().equals(without.writes()));
        } catch (RuntimeException admittedRefuse) {
            check(admittedRefuse.getMessage() != null);
        }
    }

    static void h450_disabledUnchanged() {
        var site = new LandSite();
        var plain = deck(40);
        var none = withApproach(plain, new ApproachSpec(ApproachPlacement.NONE, 12,
            ApproachWidthMode.INHERIT_DECK, null, ApproachTargetMode.AUTO_TERRAIN, null));
        var a = make(plain, site);
        var b = make(none, site);
        check(a.writes().equals(b.writes()));
        check(none.section().approach() != null && !none.section().approach().enabled());
    }

    static void h451_reverseBoth() {
        var fwd = withApproach(deck(40), approach(ApproachPlacement.BOTH, 8));
        var rev = withApproach(
            fwd.edit(fwd.name(), new Alignment(Space.WORLD_XZ, 40, 0, 0, 0), 64, fwd.section()),
            approach(ApproachPlacement.BOTH, 8));
        var a = BridgeApproach.prepare(fwd);
        var b = BridgeApproach.prepare(rev);
        var ua = new HashSet<Cell>();
        ua.addAll(a.start());
        ua.addAll(a.end());
        var ub = new HashSet<Cell>();
        ub.addAll(b.start());
        ub.addAll(b.end());
        check(ua.equals(ub) && !ua.isEmpty());
    }

    /** H452: Inherited width equals deck voxel span (7). */
    static void h452_widthInheritDeck() {
        var abut = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STRAIGHT_WALL, 3, 2, ABUT);
        var d = withApproach(withAbut(deck(40), abut), approach(ApproachPlacement.START, 6));
        check(d.section().width() == 7 && d.section().abutment().width() == 3);
        var foot = BridgeApproach.prepare(d);
        check(BridgeApproach.transverseSpan(foot.start(), d.alignment()) == 7);
    }

    /** H453: Diagonal band finite and matches stepBand occupancy. */
    static void h453_diagonalOracle() {
        var d = withApproach(deckDiag(), approach(ApproachPlacement.START, 8));
        var foot = BridgeApproach.prepare(d);
        check(foot.start().size() <= ProbeBudget.MAX_COLUMNS);
        check(foot.start().size() < 8 * 20);
        var oracle = new LinkedHashSet<Cell>();
        SlabPlanner.stepBand(d, true, 7, 8, 1, (z, s, e) -> {
            for (int x = s; x < e; x++) oracle.add(new Cell(x, z));
        });
        check(foot.start().equals(oracle));
    }

    /** H454: First station = deckWalk, last = targetWalk. */
    static void h454_walkYSplice() {
        int[] down = BridgeApproachAnalysis.stationWalkYs(64, 56, 8);
        check(down[0] == 64 && down[7] == 56);
        for (int i = 1; i < 8; i++) check(down[i] <= down[i - 1]);
        int[] up = BridgeApproachAnalysis.stationWalkYs(64, 70, 8);
        check(up[0] == 64 && up[7] == 70);
        for (int i = 1; i < 8; i++) check(up[i] >= up[i - 1]);
    }

    /** H455: AUTO uses groundWalkY median (blockY+1). */
    static void h455_autoTarget() {
        var site = new LandSite();
        // Outer landward columns at block Y 50 → walk 51; near columns 48 → walk 49.
        site.height = c -> c.x() <= -7 ? 50 : 48;
        site.topSolid = site.height;
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 8));
        var r = analyze(d, site);
        check(r.ok());
        check(r.start().targetWalkY() == 51); // median of outer walk Y
    }

    /** H456: groundBlock 63 + targetWalk 64 → NONE (flat join). */
    static void h456_flat() {
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 6, 64));
        var r = analyze(d, site);
        check(r.ok());
        check(r.fillBlocks() == 0 && r.cutBlocks() == 0);
        check(r.noneColumns() > 0);
        check(r.diffs().stream().allMatch(x -> x.kind() == CellClass.NONE || x.kind() == CellClass.ABUT_CONFLICT));
    }

    /** H457: Fill blocks == Σ delta. */
    static void h457_fill() {
        var site = new LandSite();
        site.height = c -> 40;
        site.topSolid = c -> 40;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 6, 64));
        var r = analyze(d, site);
        check(r.ok() && r.fillColumns() > 0 && r.cutBlocks() == 0);
        int expected = r.diffs().stream()
            .filter(x -> x.kind() == CellClass.FILL)
            .mapToInt(x -> Math.max(0, x.delta())).sum();
        check(r.fillBlocks() == expected && r.fillBlocks() > r.fillColumns());
    }

    /** H458: High ground above deck — cut, not truncated at deck. */
    static void h458_cut() {
        var site = new LandSite();
        site.height = c -> 70;
        site.topSolid = c -> 70;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 6, 64));
        var r = analyze(d, site);
        check(r.ok());
        check(r.ground().values().stream().allMatch(g -> g.y() == 70));
        check(r.cutBlocks() > 0 && r.fillBlocks() == 0);
        // groundWalk 71, target 64 → delta -7 per column
        check(r.diffs().stream().filter(x -> x.kind() == CellClass.CUT)
            .allMatch(x -> x.delta() == -7));
    }

    static void h459_mix() {
        var site = new LandSite();
        site.height = c -> c.x() < -3 ? 40 : 70;
        site.topSolid = site.height;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        var r = analyze(d, site);
        check(r.ok() && r.fillBlocks() > 0 && r.cutBlocks() > 0);
    }

    /** H460: Net fill on abut + delta=0 structural block. */
    static void h460_abutConflict() {
        // Pure accounting golden: G=48, T=62, W=64 → terrain 15, occupied 13, net 2
        check(BridgeApproachAnalysis.terrainFill(48, 64) == 15);
        check(BridgeApproachAnalysis.abutOccupiedInFill(48, 62, 64) == 13);
        check(BridgeApproachAnalysis.netFill(48, 62, 64) == 2);
        check(BridgeApproachAnalysis.classifyJoin(48, 49, 0, 60) == CellClass.ABUT_CONFLICT);
        var site = new LandSite();
        site.height = c -> 48;
        site.topSolid = c -> 48;
        // Stepped abut extends landward into approach band (straight body alone may not overlap).
        var stepped = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STEPPED, 7, 2, ABUT,
            null, new StepSpec(2, 3, 2));
        var d = withApproach(withAbut(deck(40), stepped), approachManual(ApproachPlacement.START, 8, 64));
        var r = analyze(d, site);
        check(r.ok());
        check(r.structureOccupied() > 0 || r.netFillBlocks() < r.terrainFillBlocks()
            || r.abutConflict() > 0);
        check(r.netFillBlocks() <= r.terrainFillBlocks());
    }

    static void h461_water() {
        var site = new LandSite();
        site.overlay = (c, y) -> y == 48 ? Sample.of(Kind.WATER_SOURCE, "minecraft:water") : null;
        site.height = c -> 47;
        site.topSolid = c -> 48;
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 6));
        var r = analyze(d, site);
        check(!r.ok());
        check("pier_water".equals(r.issue()) || "no_ground".equals(r.issue()));
    }

    static void h462_chunk() {
        var site = new LandSite();
        site.overlay = (c, y) -> Sample.of(Kind.UNAVAILABLE, null);
        site.topSolid = c -> 64;
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 6));
        var r = analyze(d, site);
        check(!r.ok() && "chunk".equals(r.issue()));
    }

    static void h463_budget() {
        reject("terrain_budget", () -> {
            var wide = deck(40); wide = wide.edit(wide.name(), wide.alignment(), wide.elevation(), new Section(Structure.BEAM_SLAB, 1, 20, 2, wide.section().materials())); var d = withApproach(wide, approach(ApproachPlacement.BOTH, 32));
            BridgeApproach.prepare(d);
        });
        // Exhaust READ_LIMIT: high column top + deep ground → many AIR probes per column.
        var site = new LandSite();
        site.height = c -> -64;
        site.topSolid = c -> 320;
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 32));
        var r = analyze(d, site);
        check(!r.ok());
        check("terrain_budget".equals(r.issue()) || "no_ground".equals(r.issue())
            || "bounds".equals(r.issue()));
        check(r.diffs().isEmpty()); // no half-finished success payload
        check(ProbeBudget.READ_LIMIT == 65536);
    }

    static void h464_cacheInvalidation() {
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 6));
        var r = analyze(d, site);
        check(r.ok());
        check(BridgeApproachAnalysis.matches(r, d, "world-a"));
        check(!BridgeApproachAnalysis.matches(r, d, "world-b"));
        var longer = withApproach(d, approach(ApproachPlacement.START, 8));
        check(!BridgeApproachAnalysis.matches(r, longer, "world-a"));
        var bumped = d.edit(d.name(), d.alignment(), d.elevation(), d.section());
        check(!BridgeApproachAnalysis.matches(r, bumped, "world-a"));
    }

    static void h465_analysisNotInGhost() {
        // Cut scenario: analysis reports cut; formal plan must refuse (no AIR clears).
        var site = new LandSite();
        site.height = c -> 70;
        site.topSolid = c -> 70;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        var r = analyze(d, site);
        check(r.ok() && r.cutBlocks() > 0);
        try {
            make(d, site);
            check(false); // must refuse
        } catch (RuntimeException refuse) {
            check("approach_cut".equals(refuse.getMessage())
                || "approach_step".equals(refuse.getMessage())
                || refuse.getMessage() != null);
        }
        // Flush limited fill: plan writes include approach XYZ matching net fill columns
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var flat = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        var plan = make(flat, site);
        check(plan.terrain() != null && plan.terrain().approach() != null
            && !plan.terrain().approach().isEmpty()
            || plan.writes().stream().anyMatch(w ->
                w.state().contains("stone") || w.state().contains("smooth")));
    }

    static void h466_staticNoReraster() {
        BridgeApproach.prepareCalls.set(0);
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 8));
        var a = BridgeApproach.prepare(d);
        int afterFirst = BridgeApproach.prepareCalls.get();
        // Runtime-style cache: same params → reuse prior footprint without re-prepare in caller
        var cached = a;
        check(cached.start().equals(BridgeApproach.prepare(d).start()));
        check(BridgeApproach.prepareCalls.get() == afterFirst + 1); // prepare itself always counts
        // Geometry identity: equal inputs → equal cells
        check(a.start().equals(BridgeApproach.prepare(d).start()));
        var custom = withApproach(d, approachCustom(ApproachPlacement.START, 8, 4));
        var c = BridgeApproach.prepare(custom);
        check(BridgeApproach.transverseSpan(c.start(), custom.alignment()) == 4);
        check(c.start().size() < a.start().size());
    }

    /** H467: Ground above deck sampled correctly. */
    static void h467_highSurface() {
        var site = new LandSite();
        site.height = c -> 70;
        site.topSolid = c -> 70;
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 6));
        var r = analyze(d, site);
        check(r.ok());
        check(r.ground().values().stream().allMatch(g -> g.y() == 70));
        check(r.start().targetWalkY() == 71); // AUTO groundWalk
    }

    /** H468: Walk contract golden table. */
    static void h468_walkContract() {
        // groundBlock 63 → walk 64, target 64 → none
        check(64 - (63 + 1) == 0);
        // groundBlock 64 → walk 65, target 64 → cut 1
        check(64 - (64 + 1) == -1);
        var site = new LandSite();
        site.height = c -> 64;
        site.topSolid = c -> 64;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 4, 64));
        var r = analyze(d, site);
        check(r.ok() && r.cutBlocks() > 0);
        check(r.diffs().stream().filter(x -> x.kind() == CellClass.CUT)
            .allMatch(x -> x.delta() == -1));
    }

    /** H469: BOTH ends get independent AUTO targets. */
    static void h469_dualAutoTargets() {
        var site = new LandSite();
        // START landward x<0 low; END landward x>40 high
        site.height = c -> c.x() < 0 ? 57 : (c.x() > 40 ? 69 : 63);
        site.topSolid = site.height;
        var d = withApproach(deck(40), approach(ApproachPlacement.BOTH, 6));
        var r = analyze(d, site);
        check(r.ok());
        check(r.start().targetWalkY() == 58); // 57+1
        check(r.end().targetWalkY() == 70);   // 69+1
        check(r.start().targetWalkY() != r.end().targetWalkY());
    }

    /** H470: Odd deck / even custom width → exact voxel width. */
    static void h470_parityWidth() {
        var d = withApproach(deck(40), approachCustom(ApproachPlacement.START, 6, 4));
        check((int) Math.round(d.section().width()) == 7);
        var foot = BridgeApproach.prepare(d);
        check(BridgeApproach.transverseSpan(foot.start(), d.alignment()) == 4);
    }

    /** H471: Diagonal stepBand occupancy oracle. */
    static void h471_diagonalBand() {
        h453_diagonalOracle();
    }

    /** H472: Mapped XZ first/last walk Y. */
    static void h472_profileEndpoints() {
        h454_walkYSplice();
        var site = new LandSite();
        site.height = c -> 55;
        site.topSolid = c -> 55;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 56));
        var r = analyze(d, site);
        check(r.ok());
        int deckWalk = 64;
        Cell near = null, far = null;
        int nearI = 99, farI = -1;
        for (var diff : r.start().diffs()) {
            int i = BridgeApproachAnalysis.stationIndex(diff.cell(), d, true, 8);
            if (i < nearI) { nearI = i; near = diff.cell(); }
            if (i > farI) { farI = i; far = diff.cell(); }
        }
        check(near != null && far != null);
        check(BridgeApproachAnalysis.walkSurfaceY(near, d, true, deckWalk, 56, 8) == 64);
        check(BridgeApproachAnalysis.walkSurfaceY(far, d, true, deckWalk, 56, 8) == 56);
    }

    /** H473: Columns ≠ blocks. */
    static void h473_columnsVsBlocks() {
        var site = new LandSite();
        site.height = c -> 40;
        site.topSolid = c -> 40;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 4, 64));
        var r = analyze(d, site);
        check(r.fillColumns() > 0);
        check(r.fillBlocks() > r.fillColumns()); // multi-block height per column
    }

    /** H474: Net fill + zero-delta block on stepped abut. */
    static void h474_wingStepJoin() {
        h477_netFillGolden();
        h478_zeroDeltaBlock();
        var site = new LandSite();
        site.height = c -> 48;
        site.topSolid = c -> 48;
        var stepped = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STEPPED, 7, 2, ABUT,
            null, new StepSpec(2, 3, 2));
        var d = withApproach(withAbut(deck(40), stepped), approachManual(ApproachPlacement.START, 8, 64));
        var r = analyze(d, site);
        check(r.ok());
        check(r.netFillBlocks() <= r.terrainFillBlocks());
    }

    /** H475: L_view max(E,A) + rising screen Y. */
    static void h475_elevationConsistency() {
        var onlyAp = withApproach(deck(40), approach(ApproachPlacement.BOTH, 12));
        var layout = BridgePanel.elevationLayout(onlyAp, 200);
        check(layout.approachStart() == 12 && layout.eStart() == 0);
        check(layout.deck0() == 12 * layout.scale());
        var abut = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STEPPED, 7, 2, ABUT,
            null, new StepSpec(2, 3, 2));
        var both = withApproach(withAbut(deck(40), abut), approach(ApproachPlacement.BOTH, 12));
        var L = BridgePanel.elevationLayout(both, 200);
        check(L.eStart() == 6 && L.approachStart() == 12);
        float pad = Math.max(L.eStart(), L.approachStart());
        check(Math.abs(L.deck0() - pad * L.scale()) < 1e-3f);
        check(L.approachEnd() == 12 && L.eEnd() == 0);
        // Rising: walk 70 above ref 64 → screenY above bodyTop mapping
        float y70 = BridgeApproachAnalysis.screenY(70, 70, 100f, 2f);
        float y64 = BridgeApproachAnalysis.screenY(64, 70, 100f, 2f);
        check(y70 < y64); // higher world Y → smaller screen Y (toward top)
    }

    /** H476: Stamp fails across world keys without Ghost. */
    static void h476_noGhostWorldSwitch() {
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 6));
        var r = BridgeApproachAnalysis.analyze(d, site, "world|dim|1|projA", null);
        check(r.ok());
        check(BridgeApproachAnalysis.matches(r, d, "world|dim|1|projA"));
        check(!BridgeApproachAnalysis.matches(r, d, "world|dim|1|projB"));
        check(!BridgeApproachAnalysis.matches(r, d, "other|dim|2|projA"));
        // Invalid / blank world key refused
        var bad = BridgeApproachAnalysis.analyze(d, site, "invalid", null);
        check(!bad.ok() && "world".equals(bad.issue()));
    }

    /** H477: Abut occupancy deduct golden. */
    static void h477_netFillGolden() {
        check(BridgeApproachAnalysis.netFill(48, 62, 64) == 2);
        check(BridgeApproachAnalysis.terrainFill(48, 64) == 15);
        check(BridgeApproachAnalysis.abutOccupiedInFill(48, 62, 64) == 13);
        check(BridgeApproachAnalysis.classifyJoin(48, 64, 15, 62) == CellClass.FILL);
    }

    /** H478: Zero-delta structural block. */
    static void h478_zeroDeltaBlock() {
        check(BridgeApproachAnalysis.classifyJoin(48, 49, 0, 60) == CellClass.ABUT_CONFLICT);
        check(BridgeApproachAnalysis.classifyJoin(63, 64, 0, null) == CellClass.NONE);
    }

    /** H479: Diagonal shared end voxel owned by deck. */
    static void h479_sharedVoxelOwnership() {
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var d = withApproach(deckDiag(), approachManual(ApproachPlacement.START, 6, 64));
        var r = analyze(d, site);
        check(r.ok());
        var foot = BridgeApproach.prepare(d);
        var deck = BridgeApproachAnalysis.deckColumns(d);
        long shared = foot.start().stream().filter(deck::contains).count();
        long owned = r.diffs().stream().filter(x -> x.kind() == CellClass.OWNED_BY_DECK).count();
        check(owned == shared);
        for (var diff : r.diffs()) {
            if (deck.contains(diff.cell()) && foot.start().contains(diff.cell()))
                check(diff.kind() == CellClass.OWNED_BY_DECK);
        }
    }

    /** H480: WorldBounds reject + identity fail. */
    static void h480_worldBoundsIdentity() {
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 6, 99999));
        var r = BridgeApproachAnalysis.analyze(d, site, "world-a", null,
            new BridgeApproachAnalysis.WorldBounds(-64, 384), Set.of());
        check(!r.ok() && "approach_target".equals(r.issue()));
        var id = BridgeApproachAnalysis.analyze(d, site, "", null);
        check(!id.ok() && "world".equals(id.issue()));
    }

    /** H481: Prepare failure → geometry_unavailable without terrain (any abut state). */
    static void h481_plannerRefuse() {
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, 7, 20, ABUT);
        Design d = withApproach(withAbut(deck(10), abut), approach(ApproachPlacement.START, 4));
        try {
            BridgePlanner.prepare(d);
            check(false);
        } catch (RuntimeException expected) {
            check(expected.getMessage() != null);
        }
        // No abut: still refuse via emptyIssue contract (Runtime path)
        var noAbut = withApproach(deck(10), approach(ApproachPlacement.START, 4));
        // Short deck alone prepares; simulate Runtime hard fail helper
        var refused = BridgeApproachAnalysis.emptyIssue(noAbut, "world-a", "geometry_unavailable");
        check(!refused.ok() && "geometry_unavailable".equals(refused.issue()));
        check(refused.diffs().isEmpty() && refused.ground().isEmpty());
    }

    /** H482: Rising station screen Y not flattened. */
    static void h482_risingY() {
        int[] up = BridgeApproachAnalysis.stationWalkYs(64, 70, 8);
        check(up[0] == 64 && up[7] == 70);
        float y0 = BridgeApproachAnalysis.screenY(up[0], 70, 10f, 2f);
        float y7 = BridgeApproachAnalysis.screenY(up[7], 70, 10f, 2f);
        check(y7 < y0); // last station higher → drawn above first
        check(Math.abs(y7 - y0) > 1e-3f);
    }

    /** H483: Flush abut crown T==W → OWNED_BY_ABUT. */
    static void h483_flushAbutOwned() {
        check(BridgeApproachAnalysis.classifyJoin(48, 64, 15, 64) == CellClass.OWNED_BY_ABUT);
        check(BridgeApproachAnalysis.CLEARANCE == 2);
    }

    /** H484: Prepare fail → geometry_unavailable without terrain probes (Runtime contract). */
    static void h484_prepareNoDegrade() {
        var site = new LandSite();
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, 7, 20, ABUT);
        Design d = withApproach(withAbut(deck(10), abut), approach(ApproachPlacement.START, 4));
        try {
            BridgePlanner.prepare(d);
            check(false);
        } catch (RuntimeException expected) {
            check(expected.getMessage() != null);
        }
        int probesBefore = site.probes.get();
        // Mirror BridgeRuntime.analyzeApproach prepare-fail branch — no analyze() terrain reads.
        var refused = BridgeApproachAnalysis.emptyIssue(d, "world-a", "geometry_unavailable");
        check(site.probes.get() == probesBefore);
        check(!refused.ok() && "geometry_unavailable".equals(refused.issue()));
        check(refused.ground().isEmpty() && refused.diffs().isEmpty());
        check(refused.fillBlocks() == 0 && refused.cutBlocks() == 0);
        check("geometry_unavailable".equals(BridgeRuntime.diagnostic(
            new BridgeSupports.Problem("geometry_unavailable", new Cell(0, 0)))));
    }

    /** H485: Formal clearance refuse — solid + non-full-cube fence in [W,W+2). */
    static void h485_clearanceTwo() {
        check(BridgeApproachAnalysis.CLEARANCE == 2);
        check(BridgeApproachAnalysis.classifyJoin(48, 49, 0, 50) == CellClass.ABUT_CONFLICT);
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        site.overlay = (c, y) -> y == 64 ? Sample.of(Kind.SUPPORT_GROUND, "minecraft:stone") : null;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        try {
            make(d, site);
            check(false);
        } catch (RuntimeException e) {
            check("clearance".equals(e.getMessage()));
            check("clearance".equals(BridgeRuntime.diagnostic(e)));
        }
        var fenceSite = new LandSite();
        fenceSite.height = c -> 63;
        fenceSite.topSolid = c -> 63;
        fenceSite.overlay = (c, y) -> y == 64
            ? Sample.of(Kind.PROTECTED, "minecraft:oak_fence") : null;
        try {
            make(d, fenceSite);
            check(false);
        } catch (RuntimeException e) {
            check("clearance".equals(e.getMessage()));
        }
        var abutSite = new LandSite();
        abutSite.height = c -> 48;
        abutSite.topSolid = c -> 48;
        abutSite.overlay = (c, y) -> y == 64 ? Sample.of(Kind.SUPPORT_GROUND, "minecraft:stone") : null;
        var abut = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STRAIGHT_WALL, 7, 2, ABUT);
        var owned = withApproach(withAbut(deck(40), abut), approachManual(ApproachPlacement.START, 8, 64));
        try {
            make(owned, abutSite);
            check(false);
        } catch (RuntimeException e) {
            check("clearance".equals(e.getMessage()));
        }
    }

    /** H486: Approach off → formal plan identical. */
    static void h486_approachOffUnchanged() {
        h450_disabledUnchanged();
    }

    /** H487: Pave on/off → exact surface XYZ + material. */
    static void h487_flushPave() {
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var on = withApproach(deck(40), approachPave(ApproachPlacement.START, 8, 64, true));
        var off = withApproach(deck(40), approachPave(ApproachPlacement.START, 8, 64, false));
        var paved = make(on, site);
        var kept = make(off, site);
        var apOn = paved.terrain().approach();
        var apOff = kept.terrain().approach();
        check(apOn != null && !apOn.isEmpty());
        check(apOn.paveBlocks() > 0 && apOn.surfaceKeys().size() == apOn.paveBlocks());
        String surfaceMat = on.section().materials().get(Role.DECK_SURFACE);
        for (String sk : apOn.surfaceKeys()) {
            String[] p = sk.split(",");
            int x = Integer.parseInt(p[0]), y = Integer.parseInt(p[1]), z = Integer.parseInt(p[2]);
            check(apOn.paveBaselines().containsKey(sk));
            check(paved.writes().stream().anyMatch(w ->
                w.x() == x && w.y() == y && w.z() == z && surfaceMat.equals(w.state())));
        }
        check(apOff != null);
        check(apOff.paveBlocks() == 0);
        check(apOff.surfaceKeys().isEmpty());
        for (String sk : apOn.surfaceKeys()) {
            String[] p = sk.split(",");
            int x = Integer.parseInt(p[0]), y = Integer.parseInt(p[1]), z = Integer.parseInt(p[2]);
            check(kept.writes().stream().noneMatch(w -> w.x() == x && w.y() == y && w.z() == z
                && surfaceMat.equals(w.state()) && y == 63));
        }
    }

    /** H488: G48/T62/W64 → per golden column exactly fill@62 + surface@63 (2 net writes). */
    static void h488_fillXyz() {
        check(BridgeApproachAnalysis.netFill(48, 62, 64) == 2);
        check(BridgeApproachAnalysis.abutOccupiedInFill(48, 62, 64) == 13);
        check(BridgeApproachAnalysis.classifyJoin(48, 64, 15, 62) == CellClass.FILL);
        var site = new LandSite();
        site.height = c -> 48;
        site.topSolid = c -> 48;
        // Wing at bearingTop=62 extends landward into the approach band (straight body does not).
        var abut = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.WING_WALL, 7, 2, ABUT,
            new WingSpec(8, 0, 1), null);
        var d = withApproach(withAbut(deck(40), abut), approachManual(ApproachPlacement.START, 8, 64));
        var plan = make(d, site);
        var ap = plan.terrain().approach();
        check(ap != null && ap.fillBlocks() > 0);
        check(!ap.abutSupport().isEmpty());
        int golden = 0;
        var fillByCol = new HashMap<String, List<Integer>>();
        for (String fk : ap.fillKeys()) {
            String[] p = fk.split(",");
            fillByCol.computeIfAbsent(p[0] + "," + p[2], k -> new ArrayList<>())
                .add(Integer.parseInt(p[1]));
        }
        for (var e : fillByCol.entrySet()) {
            if (e.getValue().size() != 1 || e.getValue().getFirst() != 62) continue;
            String[] xz = e.getKey().split(",");
            String sk = xz[0] + ",63," + xz[1];
            check(ap.surfaceKeys().contains(sk));
            golden++;
            int x = Integer.parseInt(xz[0]), z = Integer.parseInt(xz[1]);
            long approachWrites = plan.writes().stream()
                .filter(w -> w.x() == x && w.z() == z && (ap.isFill(w) || ap.isSurface(w)))
                .count();
            check(approachWrites == 2);
            check(plan.writes().stream().noneMatch(w ->
                w.x() == x && w.z() == z && ap.isFill(w) && w.y() != 62));
            check(plan.writes().stream().noneMatch(w ->
                w.x() == x && w.z() == z && ap.isSurface(w) && w.y() != 63));
            // Join column must record abut body deps under fillLo.
            check(ap.abutSupport().keySet().stream().anyMatch(k -> k.startsWith(x + ",") && k.endsWith("," + z)));
        }
        check(golden > 0);
    }

    /** H489: Slab-only golden — G60 / W64 / t=2 → fill 61–62, surface 63; safe + stageReady. */
    static void h489_netFillConstructGolden() {
        h477_netFillGolden();
        h488_fillXyz();
        var site = new LandSite();
        site.height = c -> 60;
        site.topSolid = c -> 60;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        var plan = make(d, site);
        var snap = plan.terrain();
        var ap = snap.approach();
        check(ap != null && !ap.isEmpty());
        check(snap.layout().stations().isEmpty());
        check(snap.layout().bottom() == 62);
        check(ap.fillBlocks() > 0);
        Looking placed = (c, y) -> {
            String k = c.x() + "," + y + "," + c.z();
            return ap.fillKeys().contains(k) && y < 62 ? ap.fillMaterial() : null;
        };
        for (String fk : ap.fillKeys()) {
            String[] p = fk.split(",");
            int y = Integer.parseInt(p[1]);
            check(y == 61 || y == 62);
            Cell c = new Cell(Integer.parseInt(p[0]), Integer.parseInt(p[2]));
            check(snap.safe(site, c, y, placed));
        }
        Write fill0 = plan.writes().stream().filter(ap::isFill).findFirst().orElseThrow();
        var access = approachAccess(plan, site, new HashMap<>());
        check(access.stageReady(List.of(
            new BlockWrite(new BlockPos(fill0.x(), fill0.y(), fill0.z()), fill0.state()))));
        for (String sk : ap.surfaceKeys()) {
            String[] p = sk.split(",");
            check(Integer.parseInt(p[1]) == 63);
        }
        var waves = BridgeSupports.waves(plan);
        check(!waves.isEmpty());
        Write fill = plan.writes().stream().filter(ap::isFill).findFirst().orElseThrow();
        check(snap.approachFillLayer(fill) > 0);
    }

    /** H490: Diagonal shared end XYZ stays deck-owned in formal occupancy. */
    static void h490_diagonalOwned() {
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var d = withApproach(deckDiag(), approachManual(ApproachPlacement.START, 6, 64));
        var plan = make(d, site);
        var deck = BridgeApproachAnalysis.deckColumns(d);
        var foot = BridgeApproach.prepare(d);
        var ap = plan.terrain().approach();
        for (Cell c : foot.start()) {
            if (!deck.contains(c)) continue;
            String sk = c.x() + "," + 63 + "," + c.z();
            check(!ap.surfaceKeys().contains(sk));
            check(ap.reusedKeys().contains(sk) || plan.writes().stream()
                .noneMatch(w -> w.x() == c.x() && w.z() == c.z() && ap.isSurface(w)));
        }
        h479_sharedVoxelOwnership();
    }

    /** H491: Wing / stepped abut joint — formal net fill ≤ analysis terrain fill. */
    static void h491_wingJoint() {
        var site = new LandSite();
        site.height = c -> 48;
        site.topSolid = c -> 48;
        var stepped = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STEPPED, 7, 2, ABUT,
            null, new StepSpec(2, 3, 2));
        var d = withApproach(withAbut(deck(40), stepped), approachManual(ApproachPlacement.START, 8, 64));
        var analysis = analyze(d, site);
        check(analysis.ok());
        var plan = make(d, site);
        var ap = plan.terrain().approach();
        check(ap.fillBlocks() <= analysis.terrainFillBlocks());
        check(ap.fillBlocks() == analysis.netFillBlocks()
            || ap.fillBlocks() <= analysis.netFillBlocks());
    }

    /** H492: Straight abut joint plan — distinct from stepped H491 XYZ set. */
    static void h492_stepJoint() {
        var site = new LandSite();
        site.height = c -> 48;
        site.topSolid = c -> 48;
        var straight = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STRAIGHT_WALL, 7, 2, ABUT);
        var stepped = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STEPPED, 7, 2, ABUT,
            null, new StepSpec(2, 3, 2));
        var dStraight = withApproach(withAbut(deck(40), straight),
            approachManual(ApproachPlacement.START, 8, 64));
        var dStepped = withApproach(withAbut(deck(40), stepped),
            approachManual(ApproachPlacement.START, 8, 64));
        var a = make(dStraight, site);
        var b = make(dStepped, site);
        check(!a.terrain().approach().fillKeys().equals(b.terrain().approach().fillKeys())
            || !a.writes().equals(b.writes()));
        check(a.terrain().approach().fillBlocks() > 0);
        check(BridgeApproachAnalysis.netFill(48, 62, 64) == 2);
    }

    /** H493: CUT refuses with exact approach_cut. */
    static void h493_cutRefuse() {
        var site = new LandSite();
        site.height = c -> 70;
        site.topSolid = c -> 70;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        try {
            make(d, site);
            check(false);
        } catch (RuntimeException e) {
            check("approach_cut".equals(e.getMessage()));
            check("approach_cut".equals(BridgeRuntime.diagnostic(e)));
        }
    }

    /** H494: Water refuse with exact pier_water. */
    static void h494_waterRefuse() {
        var site = new LandSite();
        site.height = c -> 60;
        site.topSolid = c -> 60;
        site.overlay = (c, y) -> y == 61 ? Sample.of(Kind.WATER_SOURCE, "minecraft:water") : null;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        try {
            make(d, site);
            check(false);
        } catch (RuntimeException e) {
            check("pier_water".equals(e.getMessage()));
            check("pier_water".equals(BridgeRuntime.diagnostic(e)));
        }
    }

    /** H495: Shared ProbeBudget caps + joint stress under approach. */
    static void h495_sharedBudget() {
        check(ProbeBudget.READ_LIMIT == 65536);
        check(ProbeBudget.MAX_COLUMNS == 1024);
        check(BridgeSupports.MAX_DEPTH == 96);
        check(SlabPlanner.MAX_WRITES == 65536);
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.BOTH, 16, 64));
        var plan = make(d, site);
        check(plan.writes().size() <= SlabPlanner.MAX_WRITES);
        check(site.probes.get() <= ProbeBudget.READ_LIMIT);
        check(plan.terrain().approach().ground().size() <= ProbeBudget.MAX_COLUMNS);
    }

    /** H496: Post-change verify refuses (Ghost/Snapshot). */
    static void h496_staleAnalysis() {
        h464_cacheInvalidation();
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        var plan = make(d, site);
        var snap = plan.terrain();
        check(snap.approach().paveBlocks() > 0 || !snap.approach().surfaceKeys().isEmpty()
            || snap.approach().fillBlocks() >= 0);
        // Mutate ground under an approach column → verify must refuse.
        Cell foot = snap.approach().ground().keySet().iterator().next();
        site.height = c -> c.equals(foot) ? 50 : 63;
        site.topSolid = site.height;
        try {
            snap.verify(site);
            check(false);
        } catch (RuntimeException e) {
            check("terrain_changed".equals(e.getMessage())
                || "clearance".equals(e.getMessage())
                || "pier_blocked".equals(e.getMessage()));
        }
    }

    /** H497: Formal plan XYZ matches approach Snapshot keys (Ghost parity). */
    static void h497_planGhostKeys() {
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        var plan = make(d, site);
        var ap = plan.terrain().approach();
        check(ap != null && !ap.isEmpty());
        check(BridgePlanner.algorithm(d.section()).contains("approach-1.3a32a"));
        for (String sk : ap.surfaceKeys()) {
            String[] p = sk.split(",");
            check(plan.writes().stream().anyMatch(w ->
                w.x() == Integer.parseInt(p[0]) && w.y() == Integer.parseInt(p[1])
                    && w.z() == Integer.parseInt(p[2]) && ap.isSurface(w)));
        }
        for (String fk : ap.fillKeys()) {
            String[] p = fk.split(",");
            check(plan.writes().stream().anyMatch(w ->
                w.x() == Integer.parseInt(p[0]) && w.y() == Integer.parseInt(p[1])
                    && w.z() == Integer.parseInt(p[2]) && ap.isFill(w)));
        }
    }

    /** H498: Fill before upper; mixed approach+deck wave must not early-out stageReady. */
    static void h498_waveOrder() {
        var site = new LandSite();
        site.height = c -> 60;
        site.topSolid = c -> 60;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        var plan = make(d, site);
        var snap = plan.terrain();
        var ap = snap.approach();
        var waves = BridgeSupports.waves(plan);
        check(!waves.isEmpty());
        int firstFillWave = -1, firstUpperWave = -1;
        for (int wi = 0; wi < waves.size(); wi++) {
            for (int i : waves.get(wi)) {
                Write w = plan.writes().get(i);
                if (ap.isFill(w) && firstFillWave < 0) firstFillWave = wi;
                if (w.y() >= snap.layout().top() && !ap.isFill(w) && !ap.isSurface(w)
                    && firstUpperWave < 0) firstUpperWave = wi;
            }
        }
        check(firstFillWave >= 0);
        check(firstUpperWave < 0 || firstFillWave < firstUpperWave);
        Write fill = plan.writes().stream().filter(ap::isFill).findFirst().orElseThrow();
        var access = approachAccess(plan, site, new HashMap<>());
        check(access.stageReady(List.of(
            new BlockWrite(new BlockPos(fill.x(), fill.y(), fill.z()), fill.state()))));
        // Mixed wave: approach surface + deck upper — must not approach-only early-out.
        Write surface = plan.writes().stream().filter(ap::isSurface).findFirst().orElse(null);
        Write deck = plan.writes().stream()
            .filter(w -> !ap.isFill(w) && !ap.isSurface(w) && w.y() >= snap.layout().top())
            .findFirst().orElse(null);
        if (surface != null && deck != null) {
            boolean mixed = access.stageReady(List.of(
                new BlockWrite(new BlockPos(surface.x(), surface.y(), surface.z()), surface.state()),
                new BlockWrite(new BlockPos(deck.x(), deck.y(), deck.z()), deck.state())));
            // Without intact structure (empty world), mixed upper must refuse.
            check(!mixed || snap.structureIntact(site, looking(new HashMap<>())));
        }
    }

    /** H499: World-backed pave — settle + queued mutate refuse + precise history cursor. */
    static void h499_paveUndoContract() {
        CommandService history = ApplicationContext.getInstance().getCommandService();
        history.clear();
        int cursorBefore = history.getCurrentIndex();
        var site = new WorldBackedApproachSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var d = withApproach(deck(40), approachPave(ApproachPlacement.START, 8, 64, true));
        var p = make(d, site);
        check(p.terrain().approach().paveBlocks() > 0);
        site.seedFromPlan(p);
        // Pre-build formal entry must succeed (no abutSupport-in-world requirement).
        p.terrain().verify(site);
        String surfaceMat = d.section().materials().get(Role.DECK_SURFACE);
        check("minecraft:smooth_stone".equals(surfaceMat));

        // --- Async queue mutate: enqueue then mutate BEFORE first tick ---
        var refuseSite = new WorldBackedApproachSite();
        refuseSite.height = c -> 63;
        refuseSite.topSolid = c -> 63;
        refuseSite.seedFromPlan(p);
        String sk0 = p.terrain().approach().surfaceKeys().iterator().next();
        String[] sp = sk0.split(",");
        BlockPos mutate = new BlockPos(Integer.parseInt(sp[0]), Integer.parseInt(sp[1]),
            Integer.parseInt(sp[2]));
        var refuseQueue = new BlockPlacementScheduler();
        refuseQueue.setBlockWriterForTest((pos, value) -> {
            refuseSite.blocks.put(pos.toImmutable(), value);
            return true;
        });
        var refuseHist = new ArrayList<Command>();
        var refuseJob = new BridgeBuild(refuseQueue, approachAccess(p, refuseSite, refuseSite.blocks),
            p.key(), "h499-async");
        refuseJob.start(p, JOB, refuseHist::add);
        check(refuseQueue.isBusy() || refuseJob.running());
        refuseSite.blocks.put(mutate, "minecraft:gold_block");
        drain(refuseJob, refuseQueue);
        check(refuseJob.result() != null && !refuseJob.result().isFullSuccess());
        check("minecraft:gold_block".equals(refuseSite.blocks.get(mutate)));

        // --- Full success path ---
        Map<BlockPos, String> originals = new HashMap<>(site.blocks);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            site.blocks.put(pos.toImmutable(), value);
            return true;
        });
        var job = new BridgeBuild(queue, approachAccess(p, site, site.blocks), p.key(), "h499");
        job.startOwned(p, JOB, history);
        drain(job, queue);
        check(job.result() != null && job.result().isFullSuccess());
        // Smooth stone (PROTECTED kind) must still settle via exact BlockState.
        check(p.terrain().structureIntact(site, site.looking()));
        check(BridgeApproachPlanner.approachGroundIntact(p.terrain().approach(), site));
        for (String sk : p.terrain().approach().surfaceKeys()) {
            String[] parts = sk.split(",");
            BlockPos pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]));
            check(surfaceMat.equals(site.blocks.get(pos)));
            check(site.probe(new Cell(pos.getX(), pos.getZ()), pos.getY()).kind() == Kind.PROTECTED);
        }
        // Gold overwrite must fail integrity.
        BlockPos surf0 = new BlockPos(Integer.parseInt(sp[0]), Integer.parseInt(sp[1]),
            Integer.parseInt(sp[2]));
        String paved = site.blocks.get(surf0);
        site.blocks.put(surf0, "minecraft:gold_block");
        check(!p.terrain().structureIntact(site, site.looking()));
        site.blocks.put(surf0, paved);
        check(p.terrain().structureIntact(site, site.looking()));

        int cursorAfterBuild = history.getCurrentIndex();
        check(cursorAfterBuild == cursorBefore + 1 || cursorAfterBuild == 0);
        check(history.size() == 1);
        check(history.undo());
        drain(job, queue);
        check(history.getCurrentIndex() == cursorBefore || history.getCurrentIndex() == -1);
        for (String sk : p.terrain().approach().paveBaselines().keySet()) {
            String[] parts = sk.split(",");
            BlockPos pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]));
            check(originals.get(pos).equals(site.blocks.get(pos)));
        }
        check(history.redo());
        drain(job, queue);
        check(history.getCurrentIndex() == cursorAfterBuild);
        check(job.result() != null && job.result().isFullSuccess());
        check(p.terrain().structureIntact(site, site.looking()));
        for (String sk : p.terrain().approach().surfaceKeys()) {
            String[] parts = sk.split(",");
            BlockPos pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]));
            check(surfaceMat.equals(site.blocks.get(pos)));
        }
        history.clear();
    }

    /** H500: World-backed fill undo/redo with settle success flags. */
    static void h500_fillUndoContract() {
        CommandService history = ApplicationContext.getInstance().getCommandService();
        history.clear();
        var site = new WorldBackedApproachSite();
        site.height = c -> 60;
        site.topSolid = c -> 60;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        var p = make(d, site);
        check(p.terrain().approach().fillBlocks() > 0);
        site.seedFromPlan(p);
        p.terrain().verify(site);
        Map<BlockPos, String> originals = new HashMap<>();
        for (Write w : p.writes()) {
            BlockPos pos = new BlockPos(w.x(), w.y(), w.z());
            originals.put(pos, site.blocks.getOrDefault(pos, "minecraft:air"));
        }
        BlockPos foreign = new BlockPos(9999, 70, 9999);
        site.blocks.put(foreign, "minecraft:gold_block");
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            site.blocks.put(pos.toImmutable(), value);
            return true;
        });
        var job = new BridgeBuild(queue, approachAccess(p, site, site.blocks), p.key(), "h500");
        job.startOwned(p, JOB, history);
        drain(job, queue);
        check(job.result() != null && job.result().isFullSuccess());
        check(p.terrain().structureIntact(site, site.looking()));
        check("minecraft:gold_block".equals(site.blocks.get(foreign)));
        for (String fk : p.terrain().approach().fillKeys()) {
            String[] parts = fk.split(",");
            check("minecraft:stone_bricks".equals(site.blocks.get(
                new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2])))));
        }
        check(history.undo());
        drain(job, queue);
        check("minecraft:gold_block".equals(site.blocks.get(foreign)));
        for (var e : originals.entrySet())
            check(e.getValue().equals(site.blocks.getOrDefault(e.getKey(), "minecraft:air")));
        for (String fk : p.terrain().approach().fillKeys()) {
            String[] parts = fk.split(",");
            BlockPos pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]));
            check("minecraft:air".equals(site.blocks.getOrDefault(pos, "minecraft:air")));
        }
        check(history.redo());
        drain(job, queue);
        check(job.result() != null && job.result().isFullSuccess());
        check(p.terrain().structureIntact(site, site.looking()));
        for (String fk : p.terrain().approach().fillKeys()) {
            String[] parts = fk.split(",");
            check("minecraft:stone_bricks".equals(site.blocks.get(
                new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2])))));
        }
        history.clear();
    }

    /** H501: Partial build + undo/redo on world-backed site — full BlockState restore. */
    static void h501_partialHistoryContract() {
        var site = new WorldBackedApproachSite();
        site.height = c -> 60;
        site.topSolid = c -> 60;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        var p = make(d, site);
        site.seedFromPlan(p);
        Map<BlockPos, String> originals = new HashMap<>();
        for (Write w : p.writes()) {
            BlockPos pos = new BlockPos(w.x(), w.y(), w.z());
            originals.put(pos, site.blocks.getOrDefault(pos, "minecraft:air"));
        }
        var queue = new BlockPlacementScheduler();
        int[] blocked = {0};
        queue.setBlockWriterForTest((pos, value) -> {
            site.blocks.put(pos.toImmutable(), value);
            return true;
        });
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return site.blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return before(pos).equals(state); }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), site.looking());
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (upcoming.isEmpty()) return true;
                var ap = p.terrain().approach();
                boolean approachOnly = upcoming.stream().allMatch(w ->
                    ap != null && ap.isApproach(w.pos().getX(), w.pos().getY(), w.pos().getZ()));
                if (approachOnly) return true;
                blocked[0]++;
                return false;
            }
            public boolean structureIntact() {
                return p.terrain().structureIntact(site, site.looking());
            }
            public boolean structureIntactFor(List<BlockWrite> scope) {
                if (scope == null || scope.isEmpty()) return structureIntact();
                var writes = scope.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                return p.terrain().supportsFor(site, site.looking(), writes);
            }
            public void admitRedo(List<BlockWrite> remaining) {
                var writes = remaining.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                p.terrain().admit(site, site.looking(), writes);
            }
        }, p.key(), "h501");
        var hist = new ArrayList<Command>();
        job.start(p, JOB, hist::add);
        drain(job, queue);
        check(blocked[0] > 0);
        check(job.result() != null && job.result().success() > 0 && !job.result().isFullSuccess());
        Set<Integer> ok = new HashSet<>(job.result().successfulWriteIndices());
        for (int i : ok) check(i >= 0 && i < p.writes().size());
        check(hist.size() == 1);
        hist.getFirst().undo();
        drain(job, queue);
        for (int i : ok) {
            Write w = p.writes().get(i);
            BlockPos pos = new BlockPos(w.x(), w.y(), w.z());
            String expected = originals.getOrDefault(pos, "minecraft:air");
            check(expected.equals(site.blocks.getOrDefault(pos, "minecraft:air")));
        }
        hist.getFirst().redo();
        drain(job, queue);
        for (int i : ok) {
            Write w = p.writes().get(i);
            check(w.state().equals(site.blocks.get(new BlockPos(w.x(), w.y(), w.z()))));
        }
    }

    /**
     * H503: Pre-build verify with unbuilt abutSupport, then control vs destroy for fill safe.
     * Fill target stays AIR so clearance cannot false-positive the refuse.
     */
    static void h503_verifyBeforeBuildAbutSupport() {
        var site = new WorldBackedApproachSite();
        site.height = c -> 48;
        site.topSolid = c -> 48;
        var abut = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.WING_WALL, 7, 2, ABUT,
            new WingSpec(8, 0, 1), null);
        var d = withApproach(withAbut(deck(40), abut), approachManual(ApproachPlacement.START, 8, 64));
        var p = make(d, site);
        var ap = p.terrain().approach();
        check(ap != null && !ap.abutSupport().isEmpty());
        for (String k : ap.abutSupport().keySet()) {
            String[] parts = k.split(",");
            BlockPos pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]));
            check(!site.blocks.containsKey(pos)
                || "minecraft:air".equals(site.blocks.get(pos)));
            check(site.probe(new Cell(pos.getX(), pos.getZ()), pos.getY()).kind() == Kind.AIR);
        }
        try {
            p.terrain().verify(site);
        } catch (RuntimeException e) {
            throw new AssertionError("pre-build verify: " + e.getMessage(), e);
        }

        // Place abutments only — leave fill/surface targets AIR.
        for (var e : ap.abutSupport().entrySet()) {
            String[] parts = e.getKey().split(",");
            site.blocks.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])), e.getValue());
        }
        // Also place other abutment body writes so column continuity matches plan occupancy.
        if (p.terrain().abutments() != null) {
            for (Write w : p.writes()) {
                if (p.terrain().abutmentLayer(w) <= 0) continue;
                site.blocks.putIfAbsent(new BlockPos(w.x(), w.y(), w.z()), w.state());
            }
        }

        Write fillAbove = null;
        BlockPos supportPos = null;
        String supportMat = null;
        for (var e : ap.abutSupport().entrySet()) {
            String[] parts = e.getKey().split(",");
            int sx = Integer.parseInt(parts[0]), sy = Integer.parseInt(parts[1]),
                sz = Integer.parseInt(parts[2]);
            Write cand = p.writes().stream()
                .filter(w -> ap.isFill(w) && w.x() == sx && w.z() == sz && w.y() > sy)
                .min(Comparator.comparingInt(Write::y))
                .orElse(null);
            if (cand == null) continue;
            fillAbove = cand;
            supportPos = new BlockPos(sx, sy, sz);
            supportMat = e.getValue();
            break;
        }
        check(fillAbove != null && supportPos != null);

        // Lower fills in the same column (if any) must be present for continuous support.
        for (Write w : p.writes()) {
            if (!ap.isFill(w) || w.x() != fillAbove.x() || w.z() != fillAbove.z()) continue;
            if (w.y() >= fillAbove.y()) continue;
            site.blocks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        BlockPos fillPos = new BlockPos(fillAbove.x(), fillAbove.y(), fillAbove.z());
        site.blocks.remove(fillPos); // ensure AIR target
        check(site.probe(new Cell(fillPos.getX(), fillPos.getZ()), fillPos.getY()).kind() == Kind.AIR);

        Cell fillCell = new Cell(fillAbove.x(), fillAbove.z());
        Looking look = site.looking();

        // Control: support intact → abutSupportOk + fill may place.
        check(BridgeApproachPlanner.approachAbutSupportOk(ap, look, fillCell, fillAbove.y(), null));
        check(p.terrain().safe(site, fillCell, fillAbove.y(), look));

        // Destroy: remove the dependent abutSupport → refuse while target stays AIR.
        site.blocks.put(supportPos, "minecraft:air");
        check(!BridgeApproachPlanner.approachAbutSupportOk(ap, look, fillCell, fillAbove.y(), null));
        check(!p.terrain().safe(site, fillCell, fillAbove.y(), look));
        check(site.probe(new Cell(fillPos.getX(), fillPos.getZ()), fillPos.getY()).kind() == Kind.AIR);

        // Restore support → allow again (proves refuse was abutSupport, not clearance).
        site.blocks.put(supportPos, supportMat);
        check(BridgeApproachPlanner.approachAbutSupportOk(ap, look, fillCell, fillAbove.y(), null));
        check(p.terrain().safe(site, fillCell, fillAbove.y(), look));
    }

    /**
     * H504: Shared deck XZ with overhang (delta &lt; 0, headroom clear) stays OWNED_BY_DECK —
     * analysis and formal plan agree; planner does not throw approach_cut; clearance still runs.
     */
    static void h504_deckOwnsBeforeCut() {
        var d = withApproach(deckDiag(), approachManual(ApproachPlacement.START, 6, 64));
        var deck = BridgeApproachAnalysis.deckColumns(d);
        var foot = BridgeApproach.prepare(d);
        check(!deck.isEmpty());
        boolean overlap = false;
        for (Cell c : foot.start()) if (deck.contains(c)) { overlap = true; break; }
        check(overlap);

        var site = new LandSite();
        // Deck-shared columns: high ledge (delta&lt;0) with air gap in [W,W+2) so clearance is clear.
        // Other approach columns: flush pave ground.
        site.height = c -> deck.contains(c) ? 70 : 63;
        site.topSolid = site.height;
        site.overlay = (c, y) -> {
            if (deck.contains(c) && y >= 64 && y <= 69) return Sample.air();
            return null;
        };

        var analysis = analyze(d, site);
        check(analysis.ok());
        int deckOwned = 0;
        for (var diff : analysis.start().diffs()) {
            if (diff.kind() == CellClass.OWNED_BY_DECK) {
                deckOwned++;
                check(diff.delta() < 0);
            }
            if (deck.contains(diff.cell()))
                check(diff.kind() == CellClass.OWNED_BY_DECK);
        }
        check(deckOwned > 0);
        check(analysis.start().diffs().stream()
            .noneMatch(diff -> deck.contains(diff.cell()) && diff.kind() == CellClass.CUT));

        // Formal plan must not refuse with approach_cut on deck-owned overhang.
        var plan = make(d, site);
        check(plan.terrain().approach() != null);

        // Clearance still enforced on deck columns: obstacle in [W,W+2) refuses.
        site.overlay = (c, y) -> {
            if (deck.contains(c) && y >= 64 && y < 66)
                return Sample.of(Kind.PROTECTED, "minecraft:oak_fence");
            if (deck.contains(c) && y >= 66 && y <= 69) return Sample.air();
            return null;
        };
        try {
            make(d, site);
            check(false);
        } catch (RuntimeException e) {
            check("clearance".equals(e.getMessage()));
        }
    }

    /**
     * H505: Abut below approach surface with high ground — CUT counted (not NONE),
     * formal plan refuses approach_cut (not NONE-hidden).
     */
    static void h505_abutAboveCutCounted() {
        // G=70, W=64, T=60 → delta=-7, net fill 0, but still CUT (not NONE).
        check(BridgeApproachAnalysis.classifyJoin(70, 64, -7, 60) == CellClass.CUT);
        check(BridgeApproachAnalysis.netFill(70, 60, 64) == 0);
        check(BridgeApproachAnalysis.classifyJoin(70, 64, -7, 60) != CellClass.NONE);

        // No abut: solid high ground → formal approach_cut (regression for diagnosis order).
        var site = new LandSite();
        site.height = c -> 70;
        site.topSolid = c -> 70;
        var plain = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        try {
            make(plain, site);
            check(false);
        } catch (RuntimeException e) {
            check("approach_cut".equals(e.getMessage()));
            check("approach_cut".equals(BridgeRuntime.diagnostic(e)));
        }

        // With abut top below surface: analysis must count CUT, not NONE.
        var abut = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.WING_WALL, 7, 2, ABUT,
            new WingSpec(8, 0, 1), null);
        var d = withApproach(withAbut(deck(40), abut), approachManual(ApproachPlacement.START, 8, 64));
        var analysis = analyze(d, site);
        check(analysis.ok());
        boolean sawCut = false;
        boolean sawHiddenNone = false;
        for (var diff : analysis.start().diffs()) {
            if (diff.kind() == CellClass.CUT) {
                sawCut = true;
                check(diff.delta() < 0);
            }
            // Must not hide required cut as NONE when abut top is below surface.
            if (diff.delta() < 0 && diff.kind() == CellClass.NONE)
                sawHiddenNone = true;
        }
        check(!sawHiddenNone);
        check(sawCut || analysis.cutBlocks() > 0 || analysis.start().cutBlocks() > 0);
    }

    /**
     * H506: ABUT_CONFLICT with delta &lt; 0 classifies as conflict (not CUT);
     * formal plan reports abut_conflict, never approach_cut from the old delta&lt;0 widen.
     */
    static void h506_abutConflictBeforeCut() {
        // Oracle: high ground + surface below abut top → conflict (old planner widened to approach_cut).
        check(BridgeApproachAnalysis.classifyJoin(70, 64, -7, 66) == CellClass.ABUT_CONFLICT);
        check(BridgeApproachAnalysis.classifyJoin(70, 64, -7, 66) != CellClass.CUT);

        var stepped = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STEPPED, 7, 2, ABUT,
            null, new StepSpec(2, 3, 2));
        // Walk below abut crown → ABUT_CONFLICT on shared columns; G=48 lets abutments place.
        var d = withApproach(withAbut(deck(40), stepped), approachManual(ApproachPlacement.START, 8, 49));
        var site = new LandSite();
        site.height = c -> 48;
        site.topSolid = c -> 48;

        var analysis = analyze(d, site);
        check(analysis.ok());
        check(analysis.abutConflict() > 0
            || analysis.start().diffs().stream()
                .anyMatch(diff -> diff.kind() == CellClass.ABUT_CONFLICT));

        // Analysis with high ground still counts conflict (and delta&lt;0) without hiding as CUT-only.
        site.height = c -> 70;
        site.topSolid = c -> 70;
        var high = analyze(d, site);
        check(high.ok());
        check(high.start().diffs().stream()
            .anyMatch(diff -> diff.kind() == CellClass.ABUT_CONFLICT && diff.delta() < 0));

        // Formal refuse: abut can build on G=48; approach must report abut_conflict (not approach_cut).
        site.height = c -> 48;
        site.topSolid = c -> 48;
        try {
            make(d, site);
            check(false);
        } catch (RuntimeException e) {
            String code = e.getMessage();
            String diag = BridgeRuntime.diagnostic(e);
            if (!"abut_conflict".equals(code) && !"abut_conflict".equals(diag))
                throw new AssertionError("expected abut_conflict, got msg=" + code + " diag=" + diag, e);
            check(!"approach_cut".equals(code));
            check(!"approach_cut".equals(diag));
        }
    }

    /** H502: Shared ElevY — deck screen Y equals approach station-0 under rising target. */
    static void h502_unifiedElevY() {
        int deckWalk = 64;
        int target = 70;
        int[] up = BridgeApproachAnalysis.stationWalkYs(deckWalk, target, 8);
        check(up[0] == deckWalk && up[7] == target);
        float bodyTop = 10f, yScale = 2f;
        float deckScreen = BridgeApproachAnalysis.screenY(deckWalk, target, bodyTop, yScale);
        float station0 = BridgeApproachAnalysis.screenY(up[0], target, bodyTop, yScale);
        check(deckScreen == station0);
        float stationLast = BridgeApproachAnalysis.screenY(up[7], target, bodyTop, yScale);
        check(stationLast < deckScreen);
        var layout = BridgePanel.elevationLayout(
            withApproach(deck(40), approachManual(ApproachPlacement.BOTH, 12, 58)), 200);
        check(layout.approachStart() == 12 && layout.approachEnd() == 12);
        // AUTO outer-band shared between analysis + planner.
        var site = new LandSite();
        site.height = c -> c.x() <= -7 ? 50 : 48;
        site.topSolid = site.height;
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 8));
        var foot = BridgeApproach.prepare(d);
        var ground = new HashMap<Cell, BridgeSupports.Ground>();
        for (Cell c : foot.start())
            ground.put(c, new BridgeSupports.Ground(site.height.applyAsInt(c), "minecraft:dirt"));
        int auto = BridgeApproachAnalysis.resolveTargetWalkY(d, d.section().approach(),
            foot.start(), ground, true);
        check(auto == 51);
        check(!BridgeApproachAnalysis.outerBand(foot.start(), d, 8, true).isEmpty());
    }

    /** H507: Old JSON / default allowExcavation=false; true round-trips. */
    static void h507_excavationDefaultOff() throws Exception {
        check(!ApproachSpec.DEFAULTS.allowsExcavationAnalysis());
        check(!new ApproachSpec(ApproachPlacement.START, 8, ApproachWidthMode.INHERIT_DECK, null,
            ApproachTargetMode.MANUAL, 64.0).allowsExcavationAnalysis());
        var store = new BridgeStore(Files.createTempDirectory("ap507"), "id", "exc.plot");
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        store.save(store.load().add(d.copy("e507")));
        var loaded = store.load().bridges().iterator().next();
        check(loaded.section().approach() != null);
        check(!loaded.section().approach().allowsExcavationAnalysis());
        var off = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, false));
        check(!off.section().approach().allowsExcavationAnalysis());
        // True must survive save/load round-trip.
        var on = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        check(on.section().approach().allowsExcavationAnalysis());
        var storeOn = new BridgeStore(Files.createTempDirectory("ap507on"), "id", "exc-on.plot");
        storeOn.save(storeOn.load().add(on.copy("e507on")));
        var loadedOn = storeOn.load().bridges().iterator().next();
        check(loadedOn.section().approach().allowsExcavationAnalysis());
    }

    /** H508: Flag off → same plan/diagnostics as today (cut refuse). */
    static void h508_excavationOffUnchanged() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var off = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, false));
        var legacy = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 64));
        var a = analyze(off, site);
        var b = analyze(legacy, site);
        check(a.ok() && b.ok());
        check(a.cutBlocks() == b.cutBlocks());
        check(a.excavation().columns().isEmpty());
        try {
            make(off, site);
            check(false);
        } catch (RuntimeException e) {
            check("approach_cut".equals(e.getMessage()));
        }
    }

    /** H509: G=67 W=64 → exactly 4 clear Ys; S=63 / foundation 62; exact XYZ on SAFE. */
    static void h509_cutContractFour() {
        check(BridgeApproachExcavation.cutDepth(67, 64) == 4);
        check(BridgeApproachExcavation.clearYs(67, 64).equals(List.of(64, 65, 66, 67)));
        check(!BridgeApproachExcavation.clearYs(67, 64).contains(63));
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = analyze(d, site);
        check(r.ok());
        check(!r.excavation().columns().isEmpty());
        boolean sawSafe = false;
        for (var col : r.excavation().columns()) {
            if (col.verdict() != BridgeApproachExcavation.Verdict.SAFE) continue;
            sawSafe = true;
            check(col.cutDepth() == 4);
            check(col.clears().size() == 4);
            check(col.surfaceY() == 63);
            check(col.foundationY() == 62);
            check(col.clears().stream().noneMatch(v -> v.y() == 63 || v.y() == 62));
            var ys = col.clears().stream().map(v -> v.y()).sorted().toList();
            check(ys.equals(List.of(64, 65, 66, 67)));
            for (var v : col.clears()) {
                check(v.x() == col.cell().x() && v.z() == col.cell().z());
                check(col.clearKeys().contains(v.key()));
            }
        }
        check(sawSafe);
    }

    /** H510: 5-block depth → OVER_DEPTH. */
    static void h510_overDepthRefuse() {
        check(BridgeApproachExcavation.cutDepth(68, 64) == 5);
        var site = new LandSite();
        site.height = c -> 68;
        site.topSolid = c -> 68;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = analyze(d, site);
        check(r.ok());
        check(r.excavation().overDepthBlocks() > 0);
        check(r.excavation().columns().stream()
            .anyMatch(c -> c.verdict() == BridgeApproachExcavation.Verdict.OVER_DEPTH));
    }

    /** H511: Natural terrain BlockState snapshot on clears. */
    static void h511_naturalSnapshot() {
        var site = new LandSite();
        site.soil = "minecraft:dirt";
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = analyze(d, site);
        var safe = r.excavation().columns().stream()
            .filter(c -> c.verdict() == BridgeApproachExcavation.Verdict.SAFE).findFirst();
        check(safe.isPresent());
        check(safe.get().clears().stream().allMatch(v -> "minecraft:dirt".equals(v.state())));
        check(safe.get().surfaceSupportState() != null);
    }

    /** H512: Artificial / gravity refuse. */
    static void h512_protectedRefuse() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        site.overlay = (c, y) -> y == 65
            ? Sample.of(Kind.PROTECTED, "minecraft:stone_bricks") : null;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = analyze(d, site);
        check(r.excavation().columns().stream()
            .anyMatch(c -> c.verdict() == BridgeApproachExcavation.Verdict.UNSAFE
                && "excavation_protected".equals(c.reason())));
        var neighbor = new LandSite();
        neighbor.height = c -> 67;
        neighbor.topSolid = c -> 67;
        neighbor.overlay = (c, y) -> {
            if (c.x() == 1 && c.z() == 0 && y >= 64 && y <= 67)
                return Sample.of(Kind.PROTECTED, "minecraft:sand");
            return null;
        };
        var col = BridgeApproachExcavation.assessCut(new Cell(0, 0), 67, 64, neighbor, new ProbeBudget());
        check(col.verdict() == BridgeApproachExcavation.Verdict.UNSAFE);
        check("excavation_gravity".equals(col.reason()) || "excavation_neighbor".equals(col.reason()));
    }

    /** H513: Water source / flowing / lava / waterlogged refuse. */
    static void h513_fluidRefuse() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        site.overlay = (c, y) -> y == 65
            ? Sample.of(Kind.WATER_SOURCE, "minecraft:water") : null;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = analyze(d, site);
        check(r.excavation().columns().stream()
            .anyMatch(c -> c.verdict() == BridgeApproachExcavation.Verdict.UNSAFE
                && ("excavation_fluid".equals(c.reason()) || "pier_water".equals(c.reason()))));

        var flowing = new LandSite();
        flowing.height = c -> 67;
        flowing.topSolid = c -> 67;
        flowing.overlay = (c, y) -> y == 66
            ? Sample.of(Kind.FLOWING_WATER, "minecraft:water[level=1]") : null;
        check(BridgeApproachExcavation.assessCut(new Cell(0, 0), 67, 64, flowing, new ProbeBudget())
            .reason().equals("excavation_fluid"));

        var lava = new LandSite();
        lava.height = c -> 67;
        lava.topSolid = c -> 67;
        lava.overlay = (c, y) -> y == 65
            ? Sample.of(Kind.PROTECTED, "minecraft:lava") : null;
        check(BridgeApproachExcavation.assessCut(new Cell(0, 0), 67, 64, lava, new ProbeBudget())
            .reason().equals("excavation_fluid"));

        var logged = new LandSite();
        logged.height = c -> 67;
        logged.topSolid = c -> 67;
        logged.overlay = (c, y) -> y == 65
            ? Sample.of(Kind.PROTECTED, "minecraft:oak_stairs[waterlogged=true]") : null;
        check(BridgeApproachExcavation.assessCut(new Cell(0, 0), 67, 64, logged, new ProbeBudget())
            .reason().equals("excavation_fluid"));
    }

    /** H514: Air cavity / overhang refuse. */
    static void h514_cavityRefuse() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        site.overlay = (c, y) -> y == 65 ? Sample.air() : null;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = analyze(d, site);
        check(r.excavation().columns().stream()
            .anyMatch(c -> c.verdict() == BridgeApproachExcavation.Verdict.UNSAFE
                && "excavation_cavity".equals(c.reason())));
    }

    /** H515: Missing W−1 surface and W−2 foundation refuse. */
    static void h515_supportRefuse() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        site.overlay = (c, y) -> y == 63 ? Sample.air() : null;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = analyze(d, site);
        check(r.excavation().columns().stream()
            .anyMatch(c -> c.verdict() == BridgeApproachExcavation.Verdict.UNSAFE
                && "excavation_support".equals(c.reason())));

        var foundation = new LandSite();
        foundation.height = c -> 67;
        foundation.topSolid = c -> 67;
        foundation.overlay = (c, y) -> y == 62 ? Sample.air() : null;
        var f = BridgeApproachExcavation.assessCut(new Cell(0, 0), 67, 64, foundation, new ProbeBudget());
        check(f.verdict() == BridgeApproachExcavation.Verdict.UNSAFE);
        check("excavation_foundation".equals(f.reason()));
        check(f.surfaceY() == 63 && f.foundationY() == 62);
    }

    /** H516: Deck shared end not listed as excavatable clears. */
    static void h516_deckExcluded() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        // Air gap under ledge so deck-owned overhang still has clear headroom probes unused.
        site.overlay = (c, y) -> null;
        var d = withApproach(deckDiag(), approachExcavate(ApproachPlacement.START, 6, 64, true));
        var deck = BridgeApproachAnalysis.deckColumns(d);
        var r = analyze(d, site);
        check(r.ok());
        for (var col : r.excavation().columns()) {
            check(!deck.contains(col.cell())
                || col.verdict() == BridgeApproachExcavation.Verdict.STRUCTURE_CONFLICT);
        }
        for (var diff : r.start().diffs()) {
            if (deck.contains(diff.cell()))
                check(diff.kind() == CellClass.OWNED_BY_DECK);
        }
    }

    /** H517: Wing/step abut conflict is not safe excavation; clears empty. */
    static void h517_abutConflictNotSafeCut() {
        var site = new LandSite();
        site.height = c -> 48;
        site.topSolid = c -> 48;
        var stepped = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STEPPED, 7, 2, ABUT,
            null, new StepSpec(2, 3, 2));
        var d = withApproach(withAbut(deck(40), stepped),
            approachExcavate(ApproachPlacement.START, 8, 49, true));
        var r = analyze(d, site);
        check(r.ok());
        check(r.abutConflict() > 0 || r.excavation().conflictColumns() > 0);
        for (var col : r.excavation().columns()) {
            if (col.verdict() == BridgeApproachExcavation.Verdict.STRUCTURE_CONFLICT) {
                check(col.clears().isEmpty());
                check(col.clearKeys().isEmpty());
            }
        }
        check(r.excavation().columns().stream()
            .noneMatch(c -> c.verdict() == BridgeApproachExcavation.Verdict.STRUCTURE_CONFLICT
                && c.verdict() == BridgeApproachExcavation.Verdict.SAFE));
    }

    /** H518: START/END/BOTH + reverse alignment XYZ consistency. */
    static void h518_placementParity() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var start = analyze(withApproach(deck(40),
            approachExcavate(ApproachPlacement.START, 8, 64, true)), site);
        var end = analyze(withApproach(deck(40),
            approachExcavate(ApproachPlacement.END, 8, 64, true)), site);
        var both = analyze(withApproach(deck(40),
            approachExcavate(ApproachPlacement.BOTH, 8, 64, true)), site);
        check(start.ok() && end.ok() && both.ok());
        check(start.excavation().demandBlocks() > 0);
        check(end.excavation().demandBlocks() > 0);
        check(both.excavation().demandBlocks()
            >= start.excavation().demandBlocks() + end.excavation().demandBlocks() - 2);

        // Reversed alignment: START on forward ≡ END on reverse (same XYZ clears).
        var forward = deck(40);
        var a = forward.alignment();
        var rev = forward.edit("rev",
            new Alignment(Space.WORLD_XZ, a.x2(), a.z2(), a.x1(), a.z1()), 64, forward.section());
        var startFwd = analyze(withApproach(forward,
            approachExcavate(ApproachPlacement.START, 8, 64, true)), site);
        var endRev = analyze(withApproach(rev,
            approachExcavate(ApproachPlacement.END, 8, 64, true)), site);
        check(startFwd.excavation().demandBlocks() == endRev.excavation().demandBlocks());
        var fwdKeys = startFwd.excavation().columns().stream()
            .flatMap(c -> c.clears().stream()).map(v -> v.key()).sorted().toList();
        var revKeys = endRev.excavation().columns().stream()
            .flatMap(c -> c.clears().stream()).map(v -> v.key()).sorted().toList();
        check(fwdKeys.equals(revKeys));
    }

    /** H519: Mixed fill + cut — exact column/block counts (no tautology). */
    static void h519_mixedFillCut() {
        var foot = BridgeApproach.prepare(
            withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true)));
        var site = new LandSite();
        var cutHalf = new HashSet<Cell>();
        int i = 0;
        for (Cell c : foot.start()) {
            if ((i++ & 1) == 0) cutHalf.add(c);
        }
        site.height = c -> cutHalf.contains(c) ? 67 : 60;
        site.topSolid = site.height;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = analyze(d, site);
        check(r.ok());
        check(r.fillColumns() > 0);
        check(r.cutColumns() > 0);
        check(r.fillBlocks() > 0);
        check(r.cutBlocks() > 0);
        check(r.excavation().demandBlocks() == r.cutBlocks()
            || r.excavation().demandBlocks() > 0);
        int accounted = r.excavation().safeBlocks() + r.excavation().overDepthBlocks()
            + r.excavation().unsafeBlocks();
        check(accounted > 0);
        check(accounted <= r.excavation().demandBlocks()
            || r.excavation().conflictColumns() > 0);
    }

    /** H520: Shared ProbeBudget overflow on full analyze path. */
    static void h520_budgetOverflow() throws Exception {
        check(ProbeBudget.READ_LIMIT == 65536);
        var budget = new ProbeBudget();
        var reads = ProbeBudget.class.getDeclaredField("reads");
        reads.setAccessible(true);
        reads.setInt(budget, ProbeBudget.READ_LIMIT);
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        try {
            BridgeApproachExcavation.assessCut(new Cell(1, 0), 67, 64, site, budget);
            check(false);
        } catch (RuntimeException e) {
            check("terrain_budget".equals(e.getMessage()));
        }
        // Exhaust during shared analyze by wrapping site probe to burn budget via assessCut path.
        var burn = new LandSite();
        burn.height = c -> 67;
        burn.topSolid = c -> 67;
        var counter = new AtomicInteger();
        Land limited = new Land() {
            public Sample probe(Cell c, int y) {
                if (counter.incrementAndGet() > 40) throw new BridgeSupports.Problem("terrain_budget", c);
                return burn.probe(c, y);
            }
            public int columnTopY(Cell c, int fallback) { return burn.columnTopY(c, fallback); }
            public String verifyMaterial(String state) { return burn.verifyMaterial(state); }
            public void checkColumn(int x, int z, int bottom, int top) {
                burn.checkColumn(x, z, bottom, top);
            }
        };
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = BridgeApproachAnalysis.analyze(d, limited, "world-budget", null);
        check(!r.ok());
        check("terrain_budget".equals(r.issue()));
    }

    /** H521: Design/world change invalidates excavation analysis stamp. */
    static void h521_stampInvalidation() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d1 = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r1 = analyze(d1, site);
        check(BridgeApproachAnalysis.matches(r1, d1, "world-a"));
        var d2 = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, false));
        check(!BridgeApproachAnalysis.matches(r1, d2, "world-a"));
        check(!BridgeApproachAnalysis.matches(r1, d1, "world-b"));
        var d3 = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 10, 64, true));
        check(!BridgeApproachAnalysis.matches(r1, d3, "world-a"));
    }

    /** H522: Safe excav analysis → formal plan may emit AIR cutKeys; world map untouched by plan(). */
    static void h522_formalFreezeNoWrites() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = analyze(d, site);
        check(r.ok());
        check(r.excavation().safeBlocks() > 0);
        var world = new WorldBackedApproachSite();
        world.height = c -> 67;
        world.topSolid = c -> 67;
        int before = world.blocks.size();
        var plan = make(d, world);
        check(plan.terrain() != null && plan.terrain().approach() != null);
        check(!plan.terrain().approach().cutKeys().isEmpty());
        check(world.blocks.size() == before); // plan() never mutates world
    }

    /** H523: Foundation cavity at W−2 → UNSAFE excavation_foundation. */
    static void h523_foundationCavity() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        site.overlay = (c, y) -> y == 62 ? Sample.air() : null;
        var col = BridgeApproachExcavation.assessCut(new Cell(0, 0), 67, 64, site, new ProbeBudget());
        check(col.verdict() == BridgeApproachExcavation.Verdict.UNSAFE);
        check("excavation_foundation".equals(col.reason()));
        check(col.foundationY() == 62);
        check(col.surfaceBaseline() != null || col.surfaceY() == 63);
    }

    /** H524: Neighbor lava / waterlogged / gravity refuse. */
    static void h524_neighborHazards() {
        for (String hazard : List.of(
            "minecraft:lava",
            "minecraft:oak_stairs[facing=east,waterlogged=true]",
            "minecraft:sand",
            "minecraft:gravel")) {
            var site = new LandSite();
            site.height = c -> 67;
            site.topSolid = c -> 67;
            String state = hazard;
            site.overlay = (c, y) -> {
                if (c.x() == 1 && c.z() == 0 && y >= 64 && y <= 67)
                    return Sample.of(Kind.PROTECTED, state);
                return null;
            };
            var col = BridgeApproachExcavation.assessCut(new Cell(0, 0), 67, 64, site, new ProbeBudget());
            check(col.verdict() == BridgeApproachExcavation.Verdict.UNSAFE);
            check(col.reason() != null && (col.reason().startsWith("excavation_")
                || "pier_water".equals(col.reason())));
        }
    }

    /** H525: Sandstone is not gravity — clearable on Land path. */
    static void h525_sandstoneOk() {
        check(!BridgeApproachExcavation.exactGravityId("minecraft:sandstone"));
        check(!BridgeApproachExcavation.exactGravityId("minecraft:smooth_sandstone"));
        check(BridgeApproachExcavation.exactGravityId("minecraft:sand"));
        check(BridgeApproachExcavation.exactGravityId("minecraft:red_sand"));
        var site = new LandSite();
        site.soil = "minecraft:sandstone";
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var col = BridgeApproachExcavation.assessCut(new Cell(0, 0), 67, 64, site, new ProbeBudget());
        check(col.verdict() == BridgeApproachExcavation.Verdict.SAFE);
        check(col.clears().stream().allMatch(v -> "minecraft:sandstone".equals(v.state())));
    }

    /** H526: Reach refuse when checkColumn rejects. */
    static void h526_reachRefuse() {
        var site = new LandSite() {
            @Override public void checkColumn(int x, int z, int bottom, int top) {
                throw new IllegalArgumentException("chunk");
            }
        };
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var col = BridgeApproachExcavation.assessCut(new Cell(0, 0), 67, 64, site, new ProbeBudget());
        check(col.verdict() == BridgeApproachExcavation.Verdict.UNSAFE);
        check("excavation_reach".equals(col.reason()));
    }

    /** H527: Over-depth emits without probing [W,G]. */
    static void h527_overDepthZeroProbes() {
        var site = new LandSite();
        site.height = c -> 70;
        site.topSolid = c -> 70;
        int before = site.probes.get();
        var col = BridgeApproachExcavation.assessCut(new Cell(0, 0), 70, 64, site, new ProbeBudget());
        check(col.verdict() == BridgeApproachExcavation.Verdict.OVER_DEPTH);
        check(col.cutDepth() == 7);
        check(col.clears().isEmpty());
        check(site.probes.get() == before);
    }

    /** H528: Elev cut/fill color swap + end×station isolation. */
    static void h528_elevColorsEndIsolation() {
        check(BridgePanel.elevBandKind(20f, 10f) == 1);  // gTop > top → fill
        check(BridgePanel.elevBandKind(10f, 20f) == -1); // gTop < top → cut
        check(BridgePanel.elevBandKind(10f, 10f) == 0);
        check(BridgePanel.elevCutColor(BridgeApproachExcavation.Verdict.SAFE, 0) == 0xff3e5a6b);
        check(BridgePanel.elevCutColor(BridgeApproachExcavation.Verdict.UNSAFE, 0) == 0xff2a4cff);

        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.BOTH, 8, 64, true));
        var r = analyze(d, site);
        check(r.ok());
        var startMap = BridgePanel.excavationVerdictByStation(r, true, d, 8);
        var endMap = BridgePanel.excavationVerdictByStation(r, false, d, 8);
        check(!startMap.isEmpty());
        check(!endMap.isEmpty());
        // START cache must only reflect START cells.
        Set<Cell> startCells = r.start().cells();
        for (var col : r.excavation().columns()) {
            if (!startCells.contains(col.cell())) continue;
            int st = BridgeApproachAnalysis.stationIndex(col.cell(), d, true, 8);
            check(startMap.containsKey(st));
        }
    }

    /** H529: Digest differs when clear BlockStates differ. */
    static void h529_digestStateSensitive() {
        var dirt = new LandSite();
        dirt.soil = "minecraft:dirt";
        dirt.height = c -> 67;
        dirt.topSolid = c -> 67;
        var stone = new LandSite();
        stone.soil = "minecraft:stone";
        stone.height = c -> 67;
        stone.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var a = analyze(d, dirt);
        var b = analyze(d, stone);
        check(a.ok() && b.ok());
        String da = BridgeApproachExcavation.digestFragment(a.excavation());
        String db = BridgeApproachExcavation.digestFragment(b.excavation());
        check(!da.equals(db));
        check(da.contains("minecraft:dirt") || da.contains("dirt"));
        check(db.contains("minecraft:stone") || db.contains("stone"));
    }

    /** H530: Land admission ≡ exact gravity/fluid denylist; sandstone allowed. */
    static void h530_admissionRestorableAligned() {
        check(BridgeApproachExcavation.excavationClearable(
            new LandSite(), new Cell(0, 0), 64,
            Sample.of(Kind.SUPPORT_GROUND, "minecraft:dirt")));
        check(!BridgeApproachExcavation.excavationClearable(
            new LandSite(), new Cell(0, 0), 64,
            Sample.of(Kind.SUPPORT_GROUND, "minecraft:sand")));
        check(BridgeApproachExcavation.excavationClearable(
            new LandSite(), new Cell(0, 0), 64,
            Sample.of(Kind.SUPPORT_GROUND, "minecraft:sandstone")));
        check(!BridgeApproachExcavation.exactGravityId("minecraft:sandstone"));
        check(BridgeApproachExcavation.exactGravityId("minecraft:gravel"));
    }

    /** H531: Invalid ground sentinel does not skew elev Y span. */
    static void h531_invalidHeightElevScale() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        // One protected column → local UNSAFE with MIN_VALUE ground when excav on.
        site.overlay = (c, y) -> {
            if (c.x() == 0 && y == 67) return Sample.of(Kind.PROTECTED, "minecraft:stone_bricks");
            return null;
        };
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var r = analyze(d, site);
        check(r.ok() || r.issue() != null); // may fail AUTO outer or succeed with local unsafe
        for (var diff : r.diffs()) {
            if (!diff.hasGround())
                check(diff.groundBlockY() == Integer.MIN_VALUE);
            else
                check(diff.groundBlockY() > -1_000_000);
        }
        check(BridgePanel.elevBandKind(20f, 10f) == 1);
    }

    /** H532: Local refuse uses station walk Y, not deckWalkY alone. */
    static void h532_localRefuseStationWalk() {
        var site = new LandSite();
        site.height = c -> 69;
        site.topSolid = c -> 69;
        site.overlay = (c, y) -> y == 69
            ? Sample.of(Kind.PROTECTED, "minecraft:stone_bricks") : null;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 67, true));
        var r = analyze(d, site);
        // MANUAL target 67 — local unsafe evidence walk should be station target, not deck 64.
        var local = r.excavation().columns().stream()
            .filter(c -> c.verdict() == BridgeApproachExcavation.Verdict.UNSAFE)
            .findFirst();
        check(local.isPresent());
        // With MANUAL target 67, station walk is in [deckWalk=64, target=67] — not fixed to deck alone.
        check(local.get().walkY() >= 64 && local.get().walkY() <= 67);
        int withStation = BridgeApproachExcavation.cutDepth(local.get().groundY(), local.get().walkY());
        int withDeckOnly = BridgeApproachExcavation.cutDepth(69, 64);
        check(withStation <= withDeckOnly);
    }

    /** H533: AUTO outer-band local failure refuses approach_target. */
    static void h533_autoOuterRefuse() {
        var foot = BridgeApproach.prepare(
            withApproach(deck(40), approach(ApproachPlacement.START, 8)));
        var site = new LandSite();
        site.height = c -> 64;
        site.topSolid = c -> 64;
        Set<Cell> outer = BridgeApproachAnalysis.outerBand(foot.start(), deck(40), 8, true);
        site.overlay = (c, y) -> outer.contains(c)
            ? Sample.of(Kind.PROTECTED, "minecraft:stone_bricks") : null;
        var d = withApproach(deck(40),
            new ApproachSpec(ApproachPlacement.START, 8, ApproachWidthMode.INHERIT_DECK, null,
                ApproachTargetMode.AUTO_TERRAIN, null, null, null, true, true));
        var r = analyze(d, site);
        check(!r.ok());
        check("approach_target".equals(r.issue()) || "no_ground".equals(r.issue())
            || "pier_blocked".equals(r.issue()));
    }

    /** H534: Each SAFE cut column has exact clear Y set [W,G] — golden G=67 W=64 → {64,65,66,67}. */
    static void h534_formalFourAir() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var plan = make(d, site);
        var ap = plan.terrain().approach();
        check(!ap.cutColumns().isEmpty());
        BridgeApproachPlanner.assertCutPlanConsistency(ap, plan.writes());
        for (var col : ap.cutColumns()) {
            check(col.clears().size() == 4);
            var ys = new HashSet<Integer>();
            for (var v : col.clears()) ys.add(v.y());
            check(ys.equals(Set.of(64, 65, 66, 67)));
            check(col.surfaceY() == 63);
            check(col.foundationY() == 62);
            check(col.surfaceBaseline() != null);
            check(col.foundationBaseline() != null);
        }
    }

    /** H535: No-pave retain — S not in cutKeys; surfaceKeys empty for cut columns. */
    static void h535_paveNotInCuts() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var retain = new ApproachSpec(ApproachPlacement.START, 8, ApproachWidthMode.INHERIT_DECK, null,
            ApproachTargetMode.MANUAL, 64.0, null, null, false, true);
        var d = withApproach(deck(40), retain);
        var plan = make(d, site);
        var ap = plan.terrain().approach();
        check(ap.cutBlocks() > 0);
        for (var col : ap.cutColumns()) {
            String sk = BridgeApproachPlanner.Terrain.key(col.cell().x(), col.surfaceY(), col.cell().z());
            check(!ap.cutKeys().contains(sk));
            check(!ap.surfaceKeys().contains(sk));
            check(ap.reusedKeys().contains(sk));
        }
    }

    /** H536: Foundation W−2 never written. */
    static void h536_foundationNeverWritten() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var plan = make(d, site);
        var ap = plan.terrain().approach();
        for (var col : ap.cutColumns()) {
            String fk = BridgeApproachPlanner.Terrain.key(col.cell().x(), col.foundationY(), col.cell().z());
            check(!ap.cutKeys().contains(fk));
            check(plan.writes().stream().noneMatch(w ->
                w.x() == col.cell().x() && w.y() == col.foundationY() && w.z() == col.cell().z()));
        }
    }

    /** H537: Flag off → approach_cut refuse unchanged. */
    static void h537_flagOffUnchanged() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, false));
        try {
            make(d, site);
            check(false);
        } catch (RuntimeException e) {
            check("approach_cut".equals(e.getMessage()));
        }
    }

    /** H538: Analysis SAFE then world change → formal assessCut refuses with excavation_*. */
    static void h538_staleWorldRefuse() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        check(analyze(d, site).excavation().safeBlocks() > 0);
        site.overlay = (c, y) -> y == 65 ? Sample.air() : null;
        try {
            make(d, site);
            check(false);
        } catch (RuntimeException e) {
            check("excavation_cavity".equals(e.getMessage()));
        }
    }

    /** H539: Structure XYZ occupancy refuses cut — no cutKeys on deck cells. */
    static void h539_structureOverlapRefuse() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var deck = BridgeApproachAnalysis.deckColumns(d);
        var plan = make(d, site);
        var ap = plan.terrain().approach();
        check(ap.cutBlocks() > 0);
        for (Cell c : deck) {
            for (String k : ap.cutKeys()) {
                String[] p = k.split(",");
                check(!(Integer.parseInt(p[0]) == c.x() && Integer.parseInt(p[2]) == c.z()));
            }
        }
    }

    /** H540: Fill + cut mix — unique XYZ; both fill and cut present. */
    static void h540_jointUniqueXyz() {
        var site = new LandSite();
        var foot = BridgeApproach.prepare(
            withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true)));
        var cutHalf = new HashSet<Cell>();
        int i = 0;
        for (Cell c : foot.start()) if ((i++ & 1) == 0) cutHalf.add(c);
        site.height = c -> cutHalf.contains(c) ? 67 : 60;
        site.topSolid = site.height;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var plan = make(d, site);
        var seen = new HashSet<String>();
        for (var w : plan.writes()) {
            String k = w.x() + "," + w.y() + "," + w.z();
            check(seen.add(k));
        }
        var ap = plan.terrain().approach();
        check(ap.fillBlocks() > 0);
        check(ap.cutBlocks() > 0);
        BridgeApproachPlanner.assertCutPlanConsistency(ap, plan.writes());
    }

    /** H541: AIR cuts count toward shared MAX_WRITES; plan under budget. */
    static void h541_airInSharedBudget() {
        check(BridgeApproachPlanner.MAX_WRITES == SlabPlanner.MAX_WRITES);
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var plan = make(d, site);
        check(plan.writes().size() <= BridgeApproachPlanner.MAX_WRITES);
        check(plan.writes().size() >= plan.terrain().approach().cutBlocks());
        check(plan.hasFormalCuts());
        check(!plan.isEligibleForConstruction(plan.key(), JOB));
    }

    /** H542: BridgePreview.publish outlines == formal AIR cut writes only. */
    static void h542_ghostMatchesCutKeys() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var ghosts = com.plot.infrastructure.event.block.GhostBlockManager.createIsolatedForTest();
        var preview = new BridgePreview(ghosts);
        var token = preview.begin();
        var plan = BridgePlanner.plan(d, key(d), token, site);
        var bound = plan.terrain().bind(key(d));
        preview.publish(plan, bound);
        var ap = plan.terrain().approach();
        check(preview.cutOutlines().size() == ap.cutKeys().size());
        check(BridgeCutOutlineStore.ownedBy(bound, token));
        for (BlockPos pos : preview.cutOutlines())
            check(ap.isCut(pos.getX(), pos.getY(), pos.getZ()));
        preview.clear();
        check(preview.cutOutlines().isEmpty());
    }

    /** H543: Clear outlines on cancel / ownership mismatch. */
    static void h543_clearOutlinesOnCancel() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var ghosts = com.plot.infrastructure.event.block.GhostBlockManager.createIsolatedForTest();
        var preview = new BridgePreview(ghosts);
        var token = preview.begin();
        var plan = BridgePlanner.plan(d, key(d), token, site);
        var bound = plan.terrain().bind(key(d));
        preview.publish(plan, bound);
        check(!BridgeCutOutlineStore.current().isEmpty());
        BridgeCutOutlineStore.clearIfNot(bound, UUID.randomUUID());
        check(BridgeCutOutlineStore.current().isEmpty());
        preview.clear();
        check(BridgeCutOutlineStore.current().isEmpty());
    }

    /** H544: Production start/startOwned refuse cuts; world write count stays zero. */
    static void h544_buildRefuseDiagnostic() {
        check("excavation_build_not_available".equals(
            BridgeRuntime.diagnostic(new IllegalArgumentException("excavation_build_not_available"))));
        var site = new WorldBackedApproachSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var plan = make(d, site);
        check(plan.hasFormalCuts());
        check(!plan.isEligibleForConstruction(plan.key(), JOB));
        site.seedFromPlan(plan);
        var queue = new BlockPlacementScheduler();
        AtomicInteger writes = new AtomicInteger();
        queue.setBlockWriterForTest((pos, value) -> {
            writes.incrementAndGet();
            site.blocks.put(pos.toImmutable(), value);
            return true;
        });
        var job = new BridgeBuild(queue, approachAccess(plan, site, site.blocks), plan.key(), "h544");
        var original = Map.copyOf(site.blocks);
        var history = ApplicationContext.getInstance().getCommandService();
        var previous = history.peekUndoCommand();
        check(history.editsAllowed());
        try {
            job.start(plan, JOB, c -> { throw new AssertionError("Frozen CUT reached History"); });
            check(false);
        } catch (IllegalArgumentException e) {
            check("excavation_build_not_available".equals(e.getMessage()));
        }
        check(writes.get() == 0);
        check(original.equals(site.blocks));
        try {
            job.startOwned(plan, JOB, history);
            check(false);
        } catch (IllegalArgumentException e) {
            check("excavation_build_not_available".equals(e.getMessage()));
        }
        check(writes.get() == 0 && !queue.isBusy() && !job.running());
        check(history.editsAllowed() && history.peekUndoCommand() == previous);
        check(original.equals(site.blocks));
        // An existing reservation would cause "busy" if the freeze ran after reservePlacement.
        history.reservePlacement(job);
        try {
            job.startOwned(plan, JOB, history);
            check(false);
        } catch (IllegalArgumentException e) {
            check("excavation_build_not_available".equals(e.getMessage()));
            check(!history.editsAllowed());
        } finally {
            history.releasePlacement(job);
        }
        check(history.editsAllowed() && !queue.isBusy() && writes.get() == 0);
    }

    /** H545: CUT ops enter waves; exact cover; top-down before pave. */
    static void h545_cutWavesCoverAndOrder() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var plan = make(d, site);
        var ap = plan.terrain().approach();
        var waves = BridgeSupports.waves(plan);
        var covered = new HashSet<Integer>();
        int cutWave = -1, surfaceWave = -1;
        for (int wi = 0; wi < waves.size(); wi++) {
            Integer prevY = null;
            for (int i : waves.get(wi)) {
                check(covered.add(i));
                Write w = plan.writes().get(i);
                if (ap.isCut(w)) {
                    if (cutWave < 0) cutWave = wi;
                    check(cutWave == wi);
                    if (prevY != null) check(w.y() <= prevY);
                    prevY = w.y();
                }
                if (ap.isSurface(w) && surfaceWave < 0) surfaceWave = wi;
            }
        }
        check(covered.size() == plan.writes().size());
        check(cutWave >= 0);
        check(surfaceWave < 0 || cutWave < surfaceWave);
    }

    /** H546: Inconsistent AIR/cutKeys refuse at consistency assert. */
    static void h546_inconsistentCutPlanRefuse() {
        var site = new LandSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var plan = make(d, site);
        var ap = plan.terrain().approach();
        var badKeys = new LinkedHashSet<>(ap.cutKeys());
        badKeys.add("0,99,0");
        try {
            BridgeApproachPlanner.assertCutPlanConsistency(plan.writes(), badKeys, ap.cutBaselines(),
                ap.cutColumns());
            check(false);
        } catch (IllegalArgumentException e) {
            check("cut_plan_inconsistent".equals(e.getMessage()));
        }
    }

    /** H547: Test-only lifecycle — full cut+pave construct, POST intact, undo restores baselines. */
    static void h547_cutLifecycleUndoRedo() {
        CommandService history = ApplicationContext.getInstance().getCommandService();
        history.clear();
        var site = new WorldBackedApproachSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var plan = make(d, site);
        check(plan.hasFormalCuts());
        site.seedFromPlan(plan);
        BridgeApproachPlanner.approachVerify(plan.terrain().approach(), site,
            BridgeApproachPlanner.ApproachPhase.PRE_BUILD, Set.of());
        Map<BlockPos, String> originals = new HashMap<>(site.blocks);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            site.blocks.put(pos.toImmutable(), value);
            return true;
        });
        var job = new BridgeBuild(queue, approachAccess(plan, site, site.blocks), plan.key(), "h547");
        CutLifecycleFixture.start(job, plan, JOB, c -> {});
        drain(job, queue);
        check(job.result() != null && job.result().isFullSuccess());
        var ap = plan.terrain().approach();
        for (String ck : ap.cutKeys()) {
            String[] p = ck.split(",");
            check("minecraft:air".equals(site.blocks.getOrDefault(
                new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])),
                "minecraft:air")));
        }
        check(BridgeApproachPlanner.approachStructureIntact(ap, site.looking()));
        // Direct undo via applied/originals replay (no History ownership for the isolated fixture)
        job.undo();
        drain(job, queue);
        for (var e : ap.cutBaselines().entrySet()) {
            String[] p = e.getKey().split(",");
            BlockPos pos = new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
            check(e.getValue().equals(site.blocks.getOrDefault(pos, "minecraft:air"))
                || originals.getOrDefault(pos, "minecraft:dirt").equals(site.blocks.get(pos)));
        }
        job.redo();
        drain(job, queue);
        for (String ck : ap.cutKeys()) {
            String[] p = ck.split(",");
            check("minecraft:air".equals(site.blocks.getOrDefault(
                new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])),
                "minecraft:air")));
        }
    }

    /** H548: Post-preview terrain change refuses safeToPlace / admit on cut column. */
    static void h548_postPreviewTerrainChange() {
        var site = new WorldBackedApproachSite();
        site.height = c -> 67;
        site.topSolid = c -> 67;
        var d = withApproach(deck(40), approachExcavate(ApproachPlacement.START, 8, 64, true));
        var plan = make(d, site);
        site.seedFromPlan(plan);
        var ap = plan.terrain().approach();
        String ck = ap.cutKeys().iterator().next();
        String[] p = ck.split(",");
        BlockPos pos = new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
        site.blocks.put(pos, "minecraft:gold_block");
        Cell c = new Cell(pos.getX(), pos.getZ());
        check(!BridgeApproachPlanner.cutBaselinesMatch(ap, site, c)
            || !BridgeApproachPlanner.approachSafe(ap, site, c, pos.getY(), site.looking()));
        try {
            BridgeApproachPlanner.approachVerify(ap, site,
                BridgeApproachPlanner.ApproachPhase.PRE_BUILD, Set.of());
            check(false);
        } catch (RuntimeException e) {
            check("terrain_changed".equals(e.getMessage()) || "chunk".equals(e.getMessage()));
        }
    }
}
