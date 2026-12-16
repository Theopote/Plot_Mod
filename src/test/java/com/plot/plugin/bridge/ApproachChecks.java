package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeApproachAnalysis.CellClass;
import com.plot.plugin.bridge.BridgeApproachAnalysis.EndAnalysis;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ToIntFunction;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.*;

/** Phase 1.3A.3.1 approach analysis closure (H449–H476). */
final class ApproachChecks {
    private static final String ABUT = "minecraft:cobblestone";

    private static class LandSite implements Land {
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

    private static Design deckDiag() {
        var s = PRESETS.get(SLAB);
        return BASE.edit("ap", new Alignment(Space.WORLD_XZ, 0, 0, 30, 40), 64, s);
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

    private static BridgeApproachAnalysis.Result analyze(Design d, LandSite site) {
        BridgeAbutments.Footprint abut = null;
        try {
            abut = BridgePlanner.prepare(d).abutments();
        } catch (RuntimeException ignored) {}
        return BridgeApproachAnalysis.analyze(d, site, "world-a", abut);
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
        check(make(enabled, site).writes().equals(without.writes()));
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

    /** H460: Real wing/step join — XZ overlap alone is not always conflict. */
    static void h460_abutConflict() {
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var wing = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.WING_WALL, 7, 2, ABUT,
            new WingSpec(4, 0, 1), null);
        var d = withApproach(withAbut(deck(40), wing), approachManual(ApproachPlacement.START, 6, 64));
        var r = analyze(d, site);
        check(r.ok());
        // Flat join atop abutment should not mark every overlapping column as conflict.
        check(r.abutConflict() < r.diffs().size());
        // Forced cut into abutment body → conflict
        var cutD = withApproach(withAbut(deck(40), wing), approachManual(ApproachPlacement.START, 6, 50));
        var cutR = analyze(cutD, site);
        check(cutR.ok() && cutR.abutConflict() > 0);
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
            var d = withApproach(deck(40), approach(ApproachPlacement.BOTH, 32));
            BridgeApproach.prepare(d);
        });
        // Probe budget exhaustion on oversized band that passes column pre-check then probes.
        var site = new LandSite();
        site.height = c -> 48;
        site.topSolid = c -> 48;
        // Force many reads: deep columns still within MAX_COLUMNS for START length 32 width 7 = 224.
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 32));
        var before = site.probes.get();
        analyze(d, site);
        check(site.probes.get() > before);
        check(ProbeBudget.READ_LIMIT == 12288);
        check(ProbeBudget.MAX_COLUMNS == 256);
        check(BridgeSupports.MAX_DEPTH == 96);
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
        var site = new LandSite();
        site.height = c -> 40;
        site.topSolid = c -> 40;
        var d = withApproach(deck(40), approachManual(ApproachPlacement.START, 6, 64));
        var plan = make(d, site);
        var r = analyze(d, site);
        check(r.ok() && r.fillBlocks() > 0);
        Set<Long> writeXZ = new HashSet<>();
        for (var w : plan.writes()) writeXZ.add((((long) w.x()) << 32) ^ (w.z() & 0xffffffffL));
        int hit = 0;
        for (var diff : r.diffs()) {
            if (diff.kind() == CellClass.FILL || diff.kind() == CellClass.CUT) {
                long k = (((long) diff.cell().x()) << 32) ^ (diff.cell().z() & 0xffffffffL);
                if (writeXZ.contains(k)) hit++;
            }
        }
        check(hit == 0);
    }

    static void h466_staticNoReraster() {
        var d = withApproach(deck(40), approach(ApproachPlacement.START, 8));
        var a = BridgeApproach.prepare(d);
        var b = BridgeApproach.prepare(d);
        check(a.start().equals(b.start()));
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

    /** H472: Up/down profile endpoints. */
    static void h472_profileEndpoints() {
        h454_walkYSplice();
        int[] flat = BridgeApproachAnalysis.stationWalkYs(64, 64, 5);
        check(flat[0] == 64 && flat[4] == 64);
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

    /** H474: Wing/step legal join vs real conflict. */
    static void h474_wingStepJoin() {
        h460_abutConflict();
        var site = new LandSite();
        site.height = c -> 63;
        site.topSolid = c -> 63;
        var stepped = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STEPPED, 7, 2, ABUT,
            null, new StepSpec(2, 3, 2));
        var d = withApproach(withAbut(deck(40), stepped), approachManual(ApproachPlacement.START, 8, 64));
        var r = analyze(d, site);
        check(r.ok());
        // Flat walk 64 on groundWalk 64 should be mostly NONE, not blanket conflict.
        check(r.noneColumns() + r.fillColumns() + r.cutColumns() >= r.abutConflict());
    }

    /** H475: Elevation L_view uses max(E,A), approach shows without abut. */
    static void h475_elevationConsistency() {
        var onlyAp = withApproach(deck(40), approach(ApproachPlacement.BOTH, 12));
        var layout = BridgePanel.elevationLayout(onlyAp, 200);
        check(layout.approachStart() == 12 && layout.eStart() == 0);
        check(layout.deck0() == 12 * layout.scale());

        var abut = new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STEPPED, 7, 2, ABUT,
            null, new StepSpec(2, 3, 2));
        var both = withApproach(withAbut(deck(40), abut), approach(ApproachPlacement.BOTH, 12));
        var L = BridgePanel.elevationLayout(both, 200);
        // max(6, 12)=12 not 6+12
        check(L.eStart() == 6 && L.approachStart() == 12);
        float pad = Math.max(L.eStart(), L.approachStart());
        check(Math.abs(L.deck0() - pad * L.scale()) < 1e-3f);
        // END approach still present with START-only abut
        check(L.approachEnd() == 12 && L.eEnd() == 0);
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
    }
}
