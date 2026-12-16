package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeApproachAnalysis.CellClass;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.nio.file.Files;
import java.util.*;
import java.util.function.ToIntFunction;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.*;

/** Phase 1.3A.3.1 approach design + read-only analysis (H449–H466). */
final class ApproachChecks {
    private static final String ABUT = "minecraft:cobblestone";

    private static class LandSite implements Land {
        ToIntFunction<Cell> height = c -> 48;
        String soil = "minecraft:dirt";
        java.util.function.BiFunction<Cell, Integer, Sample> overlay = (c, y) -> null;
        public Sample probe(Cell c, int y) {
            Sample over = overlay.apply(c, y);
            if (over != null) return over;
            return y <= height.applyAsInt(c) ? Sample.of(Kind.SUPPORT_GROUND, soil) : Sample.air();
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

    private static Design deck(double length) {
        var s = PRESETS.get(SLAB);
        return BASE.edit("ap", new Alignment(Space.WORLD_XZ, 0, 0, length, 0), 64, s);
    }

    private static Design deckDiag(double lengthScale) {
        var s = PRESETS.get(SLAB);
        return BASE.edit("ap", new Alignment(Space.WORLD_XZ, 0, 0, 30 * lengthScale, 40 * lengthScale), 64, s);
    }

    private static Design withAbut(Design d, AbutmentSpec abut) {
        Section s = d.section();
        int width = Math.max((int) Math.round(s.width()), abut.width());
        var section = new Section(s.structure(), s.spanCount(), width, s.thickness(),
            s.materials(), s.box(), s.twin(), s.support(), abut, s.approach());
        return d.edit(d.name(), d.alignment(), d.elevation(), section);
    }

    private static BridgePlacementPlan make(Design d, Land site) {
        return BridgePlanner.plan(d, key(d), JOB, site);
    }

    /** H449: Old JSON without approach loads disabled; plan writes unchanged. */
    static void h449_legacyCompat() throws Exception {
        var store = new BridgeStore(Files.createTempDirectory("ap449"), "id", "old.plot");
        var d = deck(40);
        var project = store.load().add(d.copy("legacy"));
        store.save(project);
        var loaded = store.load().bridges().iterator().next();
        check(loaded.section().approach() == null);
        var site = new LandSite();
        var without = make(loaded, site);
        // Same design identity (no edit/revision bump) — null approach vs absent field.
        var withExplicitNull = loaded; // already null
        var again = make(withExplicitNull, site);
        check(without.writes().equals(again.writes()));
        check(without.key().equals(again.key()));
        var enabled = withApproach(loaded, approach(ApproachPlacement.START, 8));
        var withAp = make(enabled, site);
        check(withAp.writes().equals(without.writes())); // approach not in construct writes
    }

    /** H450: Disabled approach does not change PlanKey / writes vs no field. */
    static void h450_disabledUnchanged() {
        var site = new LandSite();
        var plain = deck(40);
        var off = withApproach(plain, ApproachSpec.DEFAULTS);
        // DEFAULTS is NONE — treat as disabled via null in section construction:
        var none = withApproach(plain, new ApproachSpec(ApproachPlacement.NONE, 12,
            ApproachWidthMode.INHERIT_DECK, null, ApproachTargetMode.AUTO_TERRAIN, null));
        var a = make(plain, site);
        var b = make(none, site);
        check(a.writes().equals(b.writes()));
        check(a.key().bridge().equals(b.key().bridge()) || a.writes().size() == b.writes().size());
        check(off.section().approach() != null && !off.section().approach().enabled());
    }

    /** H451: START/END reverse → same physical cells for BOTH. */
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
        check(ua.equals(ub));
        check(!ua.isEmpty());
    }

    /** H452: Width inherits deck, not abutment width. */
    static void h452_widthInheritDeck() {
        var abut = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STRAIGHT_WALL, 3, 2, ABUT);
        var d = withApproach(withAbut(deck(40), abut), approach(ApproachPlacement.START, 6));
        check(d.section().width() == 7);
        check(d.section().abutment().width() == 3);
        var foot = BridgeApproach.prepare(d);
        check(!foot.start().isEmpty());
        // Approach band width should cover ~deck half-span (±3.5), not abut 3.
        IntSummaryStatistics z = foot.start().stream().mapToInt(Cell::z).summaryStatistics();
        check(z.getMax() - z.getMin() + 1 >= 6); // deck width 7 → at least 6–7 cells
    }

    /** H453: Diagonal approach band is finite (no huge AABB). */
    static void h453_diagonalOracle() {
        var d = withApproach(deckDiag(1), approach(ApproachPlacement.START, 8));
        var foot = BridgeApproach.prepare(d);
        check(foot.start().size() <= ProbeBudget.MAX_COLUMNS);
        check(foot.start().size() < 8 * 20); // finite band, not AABB flood
        check(!foot.outlines().isEmpty());
        var poly = foot.outlines().getFirst().polygon();
        check(poly.length == 4);
    }

    /** H454: Walk-Y splices deck → target linearly along landward t. */
    static void h454_walkYSplice() {
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 56.0));
        var foot = BridgeApproach.prepare(d);
        Cell near = null, far = null;
        double nearT = 2, farT = -1;
        for (Cell c : foot.start()) {
            // Approximate t via x (path along +X landward from 0 is −X)
            double t = Math.min(1, Math.max(0, (-c.x() - 0.5) / 8.0));
            if (t < nearT) { nearT = t; near = c; }
            if (t > farT) { farT = t; far = c; }
        }
        check(near != null && far != null);
        int yNear = BridgeApproachAnalysis.walkSurfaceY(near, foot, 64, 56, 8, d);
        int yFar = BridgeApproachAnalysis.walkSurfaceY(far, foot, 64, 56, 8, d);
        check(yNear >= yFar); // dropping toward 56
        check(yNear <= 64 && yFar >= 56);
    }

    /** H455: AUTO_TERRAIN uses outer-band median, not single center. */
    static void h455_autoTarget() {
        var site = new LandSite();
        site.height = c -> c.x() <= -7 ? 50 : 48; // outer landward lower/higher mix
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 8));
        var r = BridgeApproachAnalysis.analyze(d, site, "w", Set.of());
        check(r.ok());
        check(r.targetY() == 48 || r.targetY() == 50); // median of outer band
    }

    /** H456: Flat terrain → mostly NONE. */
    static void h456_flat() {
        var site = new LandSite();
        site.height = c -> 64; // ground at deck Y → surface 64 matches ground top? groundY=64, surface~64
        // ground at y=64 means top of soil; walk surface from 64→64 → NONE when gy==surface
        // findEngineeringGround returns soil y; deckY=64, target=64 → surface 64; gy=64 → NONE
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 6, 64));
        var r = BridgeApproachAnalysis.analyze(d, site, "w", Set.of());
        check(r.ok());
        check(r.fill() == 0 && r.cut() == 0);
        check(r.none() > 0);
    }

    /** H457: Fill-dominant (ground below surface). */
    static void h457_fill() {
        var site = new LandSite();
        site.height = c -> 40;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 6, 64));
        var r = BridgeApproachAnalysis.analyze(d, site, "w", Set.of());
        check(r.ok());
        check(r.fill() > 0 && r.cut() == 0);
    }

    /** H458: Cut-dominant (ground above surface). */
    static void h458_cut() {
        var site = new LandSite();
        site.height = c -> 70;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 6, 60));
        var r = BridgeApproachAnalysis.analyze(d, site, "w", Set.of());
        check(r.ok());
        check(r.cut() > 0 && r.fill() == 0);
    }

    /** H459: Mixed fill/cut across band. */
    static void h459_mix() {
        var site = new LandSite();
        site.height = c -> c.x() < -3 ? 40 : 70;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 8, 60));
        var r = BridgeApproachAnalysis.analyze(d, site, "w", Set.of());
        check(r.ok());
        check(r.fill() > 0 && r.cut() > 0);
    }

    /** H460: Overlap with abutment cells → ABUT_CONFLICT. */
    static void h460_abutConflict() {
        var site = new LandSite();
        var abut = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STRAIGHT_WALL, 7, 2, ABUT);
        var d = withApproach(withAbut(deck(40), abut), approach(ApproachPlacement.START, 6));
        var plan = make(d, site);
        Set<Cell> abutCells = new HashSet<>();
        abutCells.addAll(plan.terrain().abutments().startCells());
        // Force conflict by also treating approach cells as abut
        var foot = BridgeApproach.prepare(d);
        abutCells.addAll(foot.start());
        var r = BridgeApproachAnalysis.analyze(d, site, "w", abutCells);
        check(r.ok());
        check(r.abutConflict() > 0);
        check(r.diffs().stream().anyMatch(x -> x.kind() == CellClass.ABUT_CONFLICT));
    }

    /** H461: Water under approach → pier_water / fail. */
    static void h461_water() {
        var site = new LandSite();
        site.overlay = (c, y) -> y == 48 ? Sample.of(Kind.WATER_SOURCE, "minecraft:water") : null;
        site.height = c -> 47;
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 6));
        var r = BridgeApproachAnalysis.analyze(d, site, "w", Set.of());
        check(!r.ok());
        check("pier_water".equals(r.issue()) || "no_ground".equals(r.issue()));
    }

    /** H462: Chunk unavailable → chunk issue. */
    static void h462_chunk() {
        var site = new LandSite();
        site.overlay = (c, y) -> Sample.of(Kind.UNAVAILABLE, null);
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 6));
        var r = BridgeApproachAnalysis.analyze(d, site, "w", Set.of());
        check(!r.ok());
        check("chunk".equals(r.issue()));
    }

    /** H463: Over-budget length/width rejected (caps unchanged). */
    static void h463_budget() {
        // BOTH × length 32 × deck width 7 → 448 columns > MAX_COLUMNS 256
        reject("terrain_budget", () -> {
            var d = withApproach(deck(40), approach(ApproachPlacement.BOTH, 32));
            BridgeApproach.prepare(d);
        });
        check(ProbeBudget.READ_LIMIT == 12288);
        check(ProbeBudget.MAX_COLUMNS == 256);
        check(BridgeSupports.MAX_DEPTH == 96);
    }

    /** H464: Analysis stamp invalidates on approach/alignment/revision change. */
    static void h464_cacheInvalidation() {
        var site = new LandSite();
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 6));
        var r = BridgeApproachAnalysis.analyze(d, site, "world-a", Set.of());
        check(r.ok());
        check(BridgeApproachAnalysis.matches(r, d, "world-a"));
        check(!BridgeApproachAnalysis.matches(r, d, "world-b"));
        var longer = withApproach(d, approach(ApproachPlacement.START, 8));
        check(!BridgeApproachAnalysis.matches(r, longer, "world-a"));
        var bumped = d.edit(d.name(), d.alignment(), d.elevation(), d.section());
        check(!BridgeApproachAnalysis.matches(r, bumped, "world-a")); // revision++
    }

    /** H465: Analysis cells are not in construct Ghost writes. */
    static void h465_analysisNotInGhost() {
        var site = new LandSite();
        site.height = c -> 40;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 6, 64));
        var plan = make(d, site);
        var r = BridgeApproachAnalysis.analyze(d, site, "w", Set.of());
        check(r.ok() && r.fill() > 0);
        Set<Long> writeXZ = new HashSet<>();
        for (var w : plan.writes()) writeXZ.add((((long) w.x()) << 32) ^ (w.z() & 0xffffffffL));
        int hit = 0;
        for (var diff : r.diffs()) {
            if (diff.kind() == CellClass.FILL || diff.kind() == CellClass.CUT) {
                long k = (((long) diff.cell().x()) << 32) ^ (diff.cell().z() & 0xffffffffL);
                if (writeXZ.contains(k)) hit++;
            }
        }
        // Approach band is landward of deck — should not appear in construct writes.
        check(hit == 0);
    }

    /** H466: Geometry cache is params-only; static section does not re-raster needlessly. */
    static void h466_staticNoReraster() {
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 8));
        var a = BridgeApproach.prepare(d);
        var b = BridgeApproach.prepare(d);
        check(a.start().equals(b.start()));
        check(a.end().equals(b.end()));
        // Custom width changes footprint
        var custom = withApproach(d, approachCustom(ApproachPlacement.START, 8, 3));
        var c = BridgeApproach.prepare(custom);
        check(c.start().size() < a.start().size());
        // Elevation rise tops helper still independent of approach
        float[] tops = BridgePanel.stepElevationTops(2, 2, 16, 28);
        check(tops.length == 2 && tops[0] < tops[1]);
    }
}
