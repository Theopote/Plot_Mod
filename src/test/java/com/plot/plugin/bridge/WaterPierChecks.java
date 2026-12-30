package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Looking;
import com.plot.plugin.bridge.BridgeSupports.Problem;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.util.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.check;
import static com.plot.plugin.bridge.SlabChecks.reject;
import static com.plot.plugin.bridge.SlabChecks.key;
import static com.plot.plugin.bridge.SlabChecks.JOB;
import static com.plot.plugin.bridge.SlabChecks.BASE;

/** Phase 1.2B.2 underwater pier and construction-safety regressions (W325–W343). */
final class WaterPierChecks {
    private static final String CAP = "minecraft:red_concrete", POST = "minecraft:oak_planks";
    private static final String WATER = "minecraft:water";

    private static class Site implements Land {
        int bed = 48;
        Integer waterTop = null; // inclusive still-water top when set
        String soil = "minecraft:dirt";
        Kind special = null;
        int reads;
        Map<String, Sample> cells = new HashMap<>();
        public Sample probe(BridgeSupports.Cell c, int y) {
            reads++;
            Sample forced = cells.get(c.x() + "," + y + "," + c.z());
            if (forced != null) return forced;
            if (special == Kind.UNAVAILABLE) throw new Problem("chunk", c);
            if (y <= bed) return Sample.of(Kind.SUPPORT_GROUND, soil);
            if (waterTop != null && y <= waterTop) {
                if (special == Kind.FLOWING_WATER) return Sample.of(Kind.FLOWING_WATER, WATER);
                if (special == Kind.PROTECTED) return Sample.of(Kind.PROTECTED, "minecraft:magma_block");
                return Sample.of(Kind.WATER_SOURCE, WATER);
            }
            if (special == Kind.AIR && y > bed) return Sample.air();
            return Sample.air();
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

    private static SupportSpec land(Pier type) {
        return new SupportSpec(LayoutMode.MANUAL, 0, type,
            switch (type) { case SINGLE -> 3; case DOUBLE -> 1; case WALL -> 5; case Y -> 2; },
            2, type == Pier.DOUBLE ? 4 : 0, 7, 2, 1, CAP, POST, false);
    }

    private static SupportSpec wet(Pier type) {
        return new SupportSpec(LayoutMode.MANUAL, 0, type,
            switch (type) { case SINGLE -> 3; case DOUBLE -> 1; case WALL -> 5; case Y -> 2; },
            2, type == Pier.DOUBLE ? 4 : 0, 7, 2, 1, CAP, POST, true);
    }

    private static Design bridge(SupportSpec spec) {
        var s = PRESETS.get(BOX);
        var section = new Section(s.structure(), 2, s.width(), s.thickness(), s.materials(), s.box(), s.twin(), spec);
        return BASE.edit("water", new Alignment(Space.WORLD_XZ, 0, 0, 48, 0), 64, section);
    }

    private static BridgePlacementPlan make(Design d, Land site) {
        return BridgePlanner.plan(d, key(d), JOB, site);
    }

    private static Looking looking(Map<net.minecraft.util.math.BlockPos, String> blocks) {
        return (cell, y) -> {
            String value = blocks.getOrDefault(new net.minecraft.util.math.BlockPos(cell.x(), y, cell.z()), "minecraft:air");
            return value.equals("minecraft:air") ? null : value;
        };
    }

    /** W325: mid-build missing pier shaft fails continuity for later writes. */
    static void w325_missingShaft() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<net.minecraft.util.math.BlockPos, String>();
        var look = looking(blocks);
        BridgeSupports.Cell foot = p.terrain().ground().keySet().iterator().next();
        int start = p.terrain().ground().get(foot).y() + 1;
        int mid = start + 2;
        for (int y = start; y < mid; y++)
            blocks.put(new net.minecraft.util.math.BlockPos(foot.x(), y, foot.z()), POST);
        // Gap at mid, then pretend higher pier exists — writing above the gap must fail.
        blocks.put(new net.minecraft.util.math.BlockPos(foot.x(), mid + 1, foot.z()), POST);
        check(!p.terrain().safe(site, foot, mid + 2, look));
        // Cap requires continuous shaft.
        BridgeSupports.Cell cap = p.terrain().layout().stations().getFirst().cap().iterator().next();
        check(!p.terrain().safe(site, cap, p.terrain().layout().bottom(), look));
    }

    /** W326: full redo admission rejects changed ground. */
    static void w326_redoGround() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var remaining = p.writes().stream().filter(w -> w.y() < p.terrain().layout().top()).toList();
        site.soil = "minecraft:stone";
        reject("terrain_changed", () -> p.terrain().admit(site, (c, y) -> null, remaining));
    }

    /** W327: partial redo keeps already-matching positions out of the remaining set. */
    static void w327_partialRedo() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<net.minecraft.util.math.BlockPos, String>();
        for (Write w : p.writes()) {
            if (w.y() < p.terrain().layout().bottom())
                blocks.put(new net.minecraft.util.math.BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        var remaining = new ArrayList<Write>();
        for (Write w : p.writes()) {
            var pos = new net.minecraft.util.math.BlockPos(w.x(), w.y(), w.z());
            if (!w.state().equals(blocks.getOrDefault(pos, "minecraft:air"))) remaining.add(w);
        }
        check(!remaining.isEmpty());
        p.terrain().admit(site, looking(blocks), remaining);
        check(remaining.stream().noneMatch(w -> w.y() < p.terrain().layout().bottom()));
    }

    /** W328: cave air is buildable; void/unavailable stays rejected. */
    static void w328_caveAir() {
        var site = new Site();
        site.cells.put("24,50,0", Sample.air());
        var p = make(bridge(land(Pier.SINGLE)), site);
        check(p.terrain() != null);
        var bad = new Site();
        bad.special = Kind.UNAVAILABLE;
        reject("chunk", () -> make(bridge(land(Pier.SINGLE)), bad));
    }

    /** W329: still water + riverbed. */
    static void w329_sourceBed() {
        var site = new Site();
        site.bed = 40;
        site.waterTop = 55;
        var p = make(bridge(wet(Pier.SINGLE)), site);
        check(p.terrain().allowWater() && p.terrain().waterBlocks() > 0 && p.terrain().wetColumns() > 0);
        for (var g : p.terrain().ground().values()) check(g.y() == 40);
    }

    /** W330: water surface is not support. */
    static void w330_notSurface() {
        var site = new Site();
        site.bed = 40;
        site.waterTop = 55;
        var p = make(bridge(wet(Pier.SINGLE)), site);
        for (var g : p.terrain().ground().values()) check(g.y() != 55 && g.y() == 40);
    }

    /** W331: stepped riverbed per column. */
    static void w331_steppedBed() {
        var site = new Site() {
            public Sample probe(BridgeSupports.Cell c, int y) {
                reads++;
                int local = 38 + Math.abs(c.z());
                if (y <= local) return Sample.of(Kind.SUPPORT_GROUND, soil);
                if (y <= 55) return Sample.of(Kind.WATER_SOURCE, WATER);
                return Sample.air();
            }
        };
        var p = make(bridge(wet(Pier.SINGLE)), site);
        for (var e : p.terrain().ground().entrySet())
            check(e.getValue().y() == 38 + Math.abs(e.getKey().z()));
    }

    /** W332: water away from feet does not change dry pier output. */
    static void w332_spanWater() {
        var dry = make(bridge(land(Pier.DOUBLE)), new Site());
        var wetSite = new Site() {
            public Sample probe(BridgeSupports.Cell c, int y) {
                if (Math.abs(c.z()) == 0 && y == 50) return Sample.of(Kind.WATER_SOURCE, WATER);
                return super.probe(c, y);
            }
        };
        var wetPlan = make(bridge(land(Pier.DOUBLE)), wetSite);
        check(dry.writes().equals(wetPlan.writes()));
    }

    /** W333: lava / protected rejected when allowWater=true; flowing water rejected when allowWater=false. */
    static void w333_rejectedFluids() {
        var site = new Site();
        site.bed = 40;
        site.waterTop = 55;
        site.special = Kind.PROTECTED;
        reject("pier_blocked", () -> make(bridge(wet(Pier.SINGLE)), site));
        site.special = Kind.FLOWING_WATER;
        reject("pier_water", () -> make(bridge(land(Pier.SINGLE)), site));
    }

    /** W334: empty column / no bed / unloaded. */
    static void w334_noBed() {
        var empty = new Site();
        empty.bed = -100;
        empty.waterTop = 55;
        reject("no_ground", () -> make(bridge(wet(Pier.SINGLE)), empty));
        var chunk = new Site();
        chunk.special = Kind.UNAVAILABLE;
        reject("chunk", () -> make(bridge(wet(Pier.SINGLE)), chunk));
    }

    /** W335: only pier shafts overlay water; caps stay dry. */
    static void w335_pierOnly() {
        var site = new Site();
        site.bed = 40;
        site.waterTop = 55;
        var p = make(bridge(wet(Pier.SINGLE)), site);
        for (Write w : p.writes()) {
            if (w.state().equals(CAP)) check(p.terrain().waterAt(w.x(), w.y(), w.z()) == null);
        }
        check(p.terrain().waterBlocks() > 0);
        var floodedCap = new Site();
        floodedCap.bed = 40;
        floodedCap.waterTop = 57; // reaches cap band for elev 64 / girder 4 / thick 2
        reject("pier_water", () -> make(bridge(wet(Pier.SINGLE)), floodedCap));
    }

    /** W336: water/bed change invalidates verify. */
    static void w336_staleWater() {
        var site = new Site();
        site.bed = 40;
        site.waterTop = 55;
        var p = make(bridge(wet(Pier.SINGLE)), site);
        p.terrain().verify(site);
        site.waterTop = 54;
        reject("terrain_changed", () -> p.terrain().verify(site));
    }

    /** W337: terrain change during underwater construction. */
    static void w337_buildChange() {
        var site = new Site();
        site.bed = 40;
        site.waterTop = 50;
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var blocks = new HashMap<net.minecraft.util.math.BlockPos, String>();
        var look = looking(blocks);
        BridgeSupports.Cell foot = p.terrain().ground().keySet().iterator().next();
        check(p.terrain().safe(site, foot, 41, look));
        site.soil = "minecraft:stone";
        check(!p.terrain().safe(site, foot, 41, look));
    }

    /** W338: undo restores captured water baselines through Access. */
    static void w338_undoWater() {
        var site = new Site();
        site.bed = 40;
        site.waterTop = 50;
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var queue = new com.plot.infrastructure.event.block.BlockPlacementScheduler();
        var blocks = new HashMap<net.minecraft.util.math.BlockPos, String>();
        for (var e : p.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            blocks.put(new net.minecraft.util.math.BlockPos(
                Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])), e.getValue());
        }
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        var look = looking(blocks);
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(net.minecraft.util.math.BlockPos pos) {
                // Production-like observe: return the actual cell (water or built pier), never null after build.
                String water = p.terrain().waterAt(pos.getX(), pos.getY(), pos.getZ());
                if (blocks.containsKey(pos)) return blocks.get(pos);
                return water != null ? water : "minecraft:air";
            }
            public boolean observed(net.minecraft.util.math.BlockPos pos, String state) {
                return before(pos).equals(state);
            }
            public boolean safeToPlace(net.minecraft.util.math.BlockPos pos) {
                return p.terrain().safe(site, new BridgeSupports.Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
        }, p.key(), "water");
        var history = new ArrayList<com.plot.core.command.Command>();
        job.start(p, JOB, history::add);
        for (int i = 0; i < 400 && queue.isBusy(); i++) queue.tickForTest();
        check(job.result().isFullSuccess() && history.size() == 1);
        history.getFirst().undo();
        for (int i = 0; i < 400 && queue.isBusy(); i++) queue.tickForTest();
        for (var e : p.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            var pos = new net.minecraft.util.math.BlockPos(
                Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
            check(e.getValue().equals(blocks.get(pos)));
        }
    }

    /** W339: partial redo admits upper-only remainders only when shafts stay intact. */
    static void w339_redoPartial() {
        var site = new Site();
        site.bed = 40;
        site.waterTop = 50;
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var blocks = new HashMap<net.minecraft.util.math.BlockPos, String>();
        for (var w : p.writes()) {
            if (w.y() < p.terrain().layout().top())
                blocks.put(new net.minecraft.util.math.BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        var upperOnly = p.writes().stream().filter(w -> w.y() >= p.terrain().layout().top()).toList();
        check(!upperOnly.isEmpty());
        p.terrain().admit(site, looking(blocks), upperOnly);
        blocks.clear();
        reject("terrain_changed", () -> p.terrain().admit(site, looking(blocks), upperOnly));
    }

    /** W340: unconfirmed positions block blind redo resend. */
    static void w340_unconfirmed() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var queue = new com.plot.infrastructure.event.block.BlockPlacementScheduler();
        var blocks = new HashMap<net.minecraft.util.math.BlockPos, String>();
        queue.setBlockWriterForTest((pos, value) -> {
            blocks.put(pos, value);
            return true;
        });
        var look = looking(blocks);
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(net.minecraft.util.math.BlockPos pos) {
                return blocks.getOrDefault(pos, "minecraft:air");
            }
            public boolean observed(net.minecraft.util.math.BlockPos pos, String state) {
                // Never confirm — forces unconfirmed retention.
                return false;
            }
            public boolean safeToPlace(net.minecraft.util.math.BlockPos pos) {
                return p.terrain().safe(site, new BridgeSupports.Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
        }, p.key(), "unc");
        var history = new ArrayList<com.plot.core.command.Command>();
        job.start(p, JOB, history::add);
        for (int i = 0; i < 500 && queue.isBusy(); i++) queue.tickForTest();
        check(job.result() != null && !job.result().unconfirmedIndices().isEmpty());
    }

    /** W341: combined write and sample budgets still enforced. */
    static void w341_budget() {
        var s = PRESETS.get(BOX);
        var section = new Section(s.structure(), 2, s.width(), s.thickness(), s.materials(),
            s.box(), s.twin(), wet(Pier.SINGLE));
        var d = BASE.edit("budget", new Alignment(Space.WORLD_XZ, 0, 0, 1700, 0), 64, section);
        reject("budget", () -> make(d, new Site()));
        var slab = PRESETS.get(SLAB);
        var crowded = new Section(slab.structure(), 115, slab.width(), slab.thickness(), slab.materials(),
            null, null, wet(Pier.WALL));
        reject("terrain_budget", () -> make(BASE.edit("crowd",
            new Alignment(Space.WORLD_XZ, 0, 0, 600, 0), 64, crowded), new Site()));
    }

    /** W342: land piers complete through scheduler waves for all three decks. */
    static void w342_landRegression() {
        for (String id : List.of(SLAB, BOX, TWIN)) for (Pier type : Pier.values()) {
            var s = PRESETS.get(id);
            var section = new Section(s.structure(), 2, s.width(), s.thickness(), s.materials(), s.box(), s.twin(), land(type));
            var d = BASE.edit(id, new Alignment(Space.WORLD_XZ, 0, 0, 48, 0), 64, section);
            var site = new Site();
            var p = make(d, site);
            check(p.terrain() != null && p.terrain().waterBlocks() == 0);
            var queue = new com.plot.infrastructure.event.block.BlockPlacementScheduler();
            var blocks = new HashMap<net.minecraft.util.math.BlockPos, String>();
            queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
            var look = looking(blocks);
            var job = new BridgeBuild(queue, new BridgeBuild.Access() {
                public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
                public String before(net.minecraft.util.math.BlockPos pos) {
                    return blocks.getOrDefault(pos, "minecraft:air");
                }
                public boolean observed(net.minecraft.util.math.BlockPos pos, String state) {
                    return before(pos).equals(state);
                }
                public boolean safeToPlace(net.minecraft.util.math.BlockPos pos) {
                    return p.terrain().safe(site, new BridgeSupports.Cell(pos.getX(), pos.getZ()), pos.getY(), look);
                }
            }, p.key(), id);
            var history = new ArrayList<com.plot.core.command.Command>();
            job.start(p, JOB, history::add);
            for (int i = 0; i < 800 && queue.isBusy(); i++) queue.tickForTest();
            check(job.result().isFullSuccess() && history.size() == 1);
            check(blocks.size() == p.writes().size());
        }
    }

    /** W343: Ghost-equivalent plan waves match construction index mapping. */
    static void w343_order() {
        var p = make(bridge(land(Pier.SINGLE)), new Site());
        int last = -1;
        for (Write w : p.writes()) {
            int rank = p.terrain().rank(w);
            check(rank >= last);
            last = rank;
        }
        var waves = BridgeSupports.waves(p);
        check(!waves.isEmpty());
        var seen = new HashSet<Integer>();
        for (var wave : waves) for (int i : wave) check(seen.add(i));
        check(seen.size() == p.writes().size());
    }

    public static void main(String[] args) {
        w325_missingShaft(); System.out.println("W325 passed");
        w326_redoGround(); System.out.println("W326 passed");
        w327_partialRedo(); System.out.println("W327 passed");
        w328_caveAir(); System.out.println("W328 passed");
        w329_sourceBed(); System.out.println("W329 passed");
        w330_notSurface(); System.out.println("W330 passed");
        w331_steppedBed(); System.out.println("W331 passed");
        w332_spanWater(); System.out.println("W332 passed");
        w333_rejectedFluids(); System.out.println("W333 passed");
        w334_noBed(); System.out.println("W334 passed");
        w335_pierOnly(); System.out.println("W335 passed");
        w336_staleWater(); System.out.println("W336 passed");
        w337_buildChange(); System.out.println("W337 passed");
        w338_undoWater(); System.out.println("W338 passed");
        w339_redoPartial(); System.out.println("W339 passed");
        w340_unconfirmed(); System.out.println("W340 passed");
        w341_budget(); System.out.println("W341 passed");
        w342_landRegression(); System.out.println("W342 passed");
        w343_order(); System.out.println("W343 passed");
    }
}
