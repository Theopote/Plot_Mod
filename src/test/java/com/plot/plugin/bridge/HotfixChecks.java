package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Looking;
import com.plot.plugin.bridge.BridgeSupports.Problem;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.util.*;
import net.minecraft.util.math.BlockPos;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.BASE;
import static com.plot.plugin.bridge.SlabChecks.JOB;
import static com.plot.plugin.bridge.SlabChecks.check;
import static com.plot.plugin.bridge.SlabChecks.key;
import static com.plot.plugin.bridge.SlabChecks.reject;

/**
 * Phase 1.2B.2.1 underwater construction integration hotfix (U345–U358).
 * Delayed-writer tests use {@link BlockPlacementScheduler#setBlockWriterForTest}.
 */
final class HotfixChecks {
    private static final String CAP = "minecraft:red_concrete", POST = "minecraft:oak_planks";
    private static final String WATER = "minecraft:water";

    /** Mirrors production {@link BridgeSite} observe / overlay / matches / water-aware baseline. */
    static final class SiteAdapter {
        final Map<BlockPos, String> world = new HashMap<>();
        BridgeSupports.Snapshot snapshot;

        String observe(BlockPos pos) {
            return world.getOrDefault(pos, "minecraft:air");
        }

        boolean authorizeOverlay(BlockPos pos) {
            if (snapshot == null) return false;
            String water = snapshot.waterAt(pos.getX(), pos.getY(), pos.getZ());
            if (water == null) return false;
            return water.equals(observe(pos));
        }

        boolean matchesExpected(BlockPos pos, String expected) {
            return expected.equals(observe(pos));
        }

        /** Water-planned cells use observe (pier remains readable after overlay). */
        String baseline(BlockPos pos) {
            if (snapshot != null && snapshot.waterAt(pos.getX(), pos.getY(), pos.getZ()) != null)
                return observe(pos);
            String value = observe(pos);
            if (value.equals("minecraft:air") || value.equals("minecraft:cave_air")
                    || value.equals(POST) || value.equals(CAP) || value.startsWith("minecraft:oak_"))
                return value;
            if (value.equals(WATER)) return null; // unplanned water is not restorable globally
            return value;
        }
    }

    private static class Site implements Land {
        int bed = 48;
        Integer waterTop = null;
        String soil = "minecraft:dirt";
        Kind special = null;
        final Set<String> reachable = new HashSet<>();
        final Map<String, Sample> cells = new HashMap<>();

        Site wetBed() {
            bed = 40;
            waterTop = 50;
            return this;
        }

        public Sample probe(Cell c, int y) {
            Sample forced = cells.get(c.x() + "," + y + "," + c.z());
            if (forced != null) return forced;
            if (special == Kind.UNAVAILABLE) throw new Problem("chunk", c);
            if (y <= bed) return Sample.of(Kind.SUPPORT_GROUND, soil);
            if (waterTop != null && y <= waterTop) {
                if (special == Kind.FLOWING_WATER) return Sample.of(Kind.FLOWING_WATER, WATER);
                if (special == Kind.PROTECTED) return Sample.of(Kind.PROTECTED, "minecraft:magma_block");
                return Sample.of(Kind.WATER_SOURCE, WATER);
            }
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

        @Override public void checkReachable(int x, int z, int y) {
            reachable.add(x + "," + y + "," + z);
            checkColumn(x, z, y, y + 1);
        }
    }

    private static SupportSpec wet(Pier type) {
        return new SupportSpec(LayoutMode.MANUAL, 0, type,
            switch (type) { case SINGLE -> 3; case DOUBLE -> 1; case WALL -> 5; case Y -> 2; },
            2, type == Pier.DOUBLE ? 4 : 0, 7, 2, 1, CAP, POST, true);
    }

    private static SupportSpec land(Pier type) {
        return new SupportSpec(LayoutMode.MANUAL, 0, type,
            switch (type) { case SINGLE -> 3; case DOUBLE -> 1; case WALL -> 5; case Y -> 2; },
            2, type == Pier.DOUBLE ? 4 : 0, 7, 2, 1, CAP, POST, false);
    }

    private static Design bridge(SupportSpec spec) {
        var s = PRESETS.get(BOX);
        var section = new Section(s.structure(), 2, s.width(), s.thickness(), s.materials(), s.box(), s.twin(), spec);
        return BASE.edit("hotfix", new Alignment(Space.WORLD_XZ, 0, 0, 48, 0), 64, section);
    }

    private static BridgePlacementPlan make(Design d, Land site) {
        return BridgePlanner.plan(d, key(d), JOB, site);
    }

    private static Looking looking(Map<BlockPos, String> blocks) {
        return (cell, y) -> {
            String value = blocks.getOrDefault(new BlockPos(cell.x(), y, cell.z()), "minecraft:air");
            return value.equals("minecraft:air") ? null : value;
        };
    }

    private static void drain(BlockPlacementScheduler queue, int max) {
        for (int i = 0; i < max && queue.isBusy(); i++) queue.tickForTest();
    }

    private static BridgeBuild.Access access(BridgePlacementPlan p, Site site, Map<BlockPos, String> blocks,
                                             SiteAdapter adapter) {
        var look = looking(blocks);
        return new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) {
                if (adapter != null) return adapter.baseline(pos);
                String water = p.terrain().waterAt(pos.getX(), pos.getY(), pos.getZ());
                if (blocks.containsKey(pos)) return blocks.get(pos);
                return water != null ? water : "minecraft:air";
            }
            public boolean observed(BlockPos pos, String state) {
                if (adapter != null) return adapter.matchesExpected(pos, state);
                return before(pos).equals(state);
            }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (upcoming.isEmpty() || upcoming.getFirst().pos().getY() < p.terrain().layout().bottom())
                    return true;
                if (upcoming.getFirst().pos().getY() >= p.terrain().layout().top())
                    return p.terrain().structureIntact(site, look);
                return p.terrain().supportsIntact(site, look);
            }
            public boolean structureIntact() {
                return p.terrain().structureIntact(site, look);
            }
        };
    }

    /** U345: after overlay, water-aware baseline returns pier (never stuck on water / null). */
    static void u345_observeAfterBuild() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var adapter = new SiteAdapter();
        adapter.snapshot = p.terrain();
        for (var e : p.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            adapter.world.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])), e.getValue());
        }
        Write pier = p.writes().stream().filter(w -> p.terrain().pierLayer(w) == 1).findFirst().orElseThrow();
        var pos = new BlockPos(pier.x(), pier.y(), pier.z());
        check(WATER.equals(adapter.baseline(pos)));
        adapter.world.put(pos, pier.state());
        check(pier.state().equals(adapter.observe(pos)));
        check(pier.state().equals(adapter.baseline(pos)));
        check(adapter.matchesExpected(pos, pier.state()));
        check(!adapter.authorizeOverlay(pos)); // pier occupies former water — overlay no longer applies
    }

    /** U346: authorizeOverlay only for planned still water; dry cells stay strict. */
    static void u346_authorizeOverlay() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var adapter = new SiteAdapter();
        adapter.snapshot = p.terrain();
        var waterPos = p.terrain().water().keySet().iterator().next();
        String[] parts = waterPos.split(",");
        var pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        adapter.world.put(pos, WATER);
        check(adapter.authorizeOverlay(pos));
        adapter.world.put(pos, "minecraft:kelp");
        check(!adapter.authorizeOverlay(pos));
        var dry = new BlockPos(0, 70, 0);
        adapter.world.put(dry, WATER);
        check(p.terrain().waterAt(dry.getX(), dry.getY(), dry.getZ()) == null);
        check(!adapter.authorizeOverlay(dry));
    }

    /** U347: observe distinguishes air / water / pier for continuity. */
    static void u347_observeKinds() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var adapter = new SiteAdapter();
        adapter.snapshot = p.terrain();
        var air = new BlockPos(1, 70, 1);
        check("minecraft:air".equals(adapter.observe(air)));
        var waterKey = p.terrain().water().keySet().iterator().next();
        String[] parts = waterKey.split(",");
        var wet = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        adapter.world.put(wet, WATER);
        check(WATER.equals(adapter.observe(wet)));
        adapter.world.put(wet, POST);
        check(POST.equals(adapter.observe(wet)));
        check(adapter.matchesExpected(wet, POST));
        check(!adapter.matchesExpected(wet, WATER));
    }

    /** U348: delayed visibility — higher pier layer not sent until lower layer confirms. */
    static void u348_dependencyWait() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var waves = BridgeSupports.waves(p);
        check(waves.size() >= 2);
        var visible = new HashMap<BlockPos, String>();
        var sent = new HashMap<BlockPos, String>();
        var readyAt = new HashMap<BlockPos, Integer>();
        int[] clock = {0};
        int lag = 4;
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            int layer = -1;
            for (Write w : p.writes()) {
                if (w.x() == pos.getX() && w.y() == pos.getY() && w.z() == pos.getZ()) {
                    layer = p.terrain().pierLayer(w);
                    break;
                }
            }
            if (layer > 1) {
                for (Write w : p.writes()) {
                    if (p.terrain().pierLayer(w) == layer - 1) {
                        var lower = new BlockPos(w.x(), w.y(), w.z());
                        check(sent.containsKey(lower));
                        check(clock[0] >= readyAt.getOrDefault(lower, Integer.MAX_VALUE));
                        check(visible.getOrDefault(lower, "").equals(w.state())
                            || sent.get(lower).equals(w.state()));
                    }
                }
            }
            sent.put(pos, value);
            readyAt.put(pos, clock[0] + lag);
            return true;
        });
        var adapter = new SiteAdapter();
        adapter.snapshot = p.terrain();
        for (var e : p.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            adapter.world.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])), e.getValue());
        }
        var look = looking(visible);
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return adapter.baseline(pos); }
            public boolean observed(BlockPos pos, String state) {
                if (clock[0] < readyAt.getOrDefault(pos, Integer.MAX_VALUE)) return false;
                visible.put(pos, sent.getOrDefault(pos, adapter.observe(pos)));
                adapter.world.put(pos, visible.get(pos));
                return adapter.matchesExpected(pos, state);
            }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (upcoming.isEmpty() || upcoming.getFirst().pos().getY() < p.terrain().layout().bottom())
                    return true;
                return p.terrain().supportsIntact(site, look);
            }
        }, p.key(), "u348");
        var history = new ArrayList<com.plot.core.command.Command>();
        job.start(p, JOB, history::add);
        for (int i = 0; i < 2000 && queue.isBusy(); i++) {
            clock[0]++;
            queue.tickForTest();
        }
        check(job.result() != null && job.result().isFullSuccess());
        check(history.size() == 1);
        check(sent.size() == p.writes().size());
    }

    /** U349: same pier layer shares one wave (column-parallel). */
    static void u349_sameLayerParallel() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.DOUBLE)), site);
        var waves = BridgeSupports.waves(p);
        var layer1 = new ArrayList<Integer>();
        for (int i = 0; i < p.writes().size(); i++)
            if (p.terrain().pierLayer(p.writes().get(i)) == 1) layer1.add(i);
        check(layer1.size() > 1);
        boolean found = false;
        for (var wave : waves) {
            if (wave.containsAll(layer1) && new HashSet<>(wave).containsAll(layer1)) {
                check(wave.size() == layer1.size() || wave.containsAll(layer1));
                var only = new ArrayList<>(wave);
                only.retainAll(layer1);
                check(only.size() == layer1.size());
                found = true;
                break;
            }
        }
        check(found);
    }

    /** U350: lower-layer write failure stops later waves. */
    static void u350_lowerFailureStops() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        Write fail = p.writes().stream().filter(w -> p.terrain().pierLayer(w) == 1).findFirst().orElseThrow();
        var failPos = new BlockPos(fail.x(), fail.y(), fail.z());
        var blocks = new HashMap<BlockPos, String>();
        for (var e : p.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            blocks.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])), e.getValue());
        }
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            if (pos.equals(failPos)) return false;
            blocks.put(pos, value);
            return true;
        });
        var job = new BridgeBuild(queue, access(p, site, blocks, null), p.key(), "u350");
        var history = new ArrayList<com.plot.core.command.Command>();
        job.start(p, JOB, history::add);
        drain(queue, 1500);
        check(job.result() != null && !job.result().isFullSuccess());
        int maxLayerWritten = 0;
        for (Write w : p.writes()) {
            var pos = new BlockPos(w.x(), w.y(), w.z());
            if (blocks.containsKey(pos) && POST.equals(blocks.get(pos)))
                maxLayerWritten = Math.max(maxLayerWritten, p.terrain().pierLayer(w));
        }
        check(maxLayerWritten <= 1);
        boolean anyCap = p.writes().stream().anyMatch(w ->
            p.terrain().rank(w) == 1 && CAP.equals(blocks.get(new BlockPos(w.x(), w.y(), w.z()))));
        check(!anyCap);
    }

    /** U351: ground change mid-wave stops further sends. */
    static void u351_crossBatchGround() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        int[] writes = {0};
        queue.setBlockWriterForTest((pos, value) -> {
            writes[0]++;
            if (writes[0] == 3) site.soil = "minecraft:stone";
            blocks.put(pos, value);
            return true;
        });
        var job = new BridgeBuild(queue, access(p, site, blocks, null), p.key(), "u351");
        var history = new ArrayList<com.plot.core.command.Command>();
        job.start(p, JOB, history::add);
        drain(queue, 1500);
        check(job.result() != null && !job.result().isFullSuccess());
        check(blocks.size() < p.writes().size());
    }

    /** U352: unconfirmed settlement retains plan indices. */
    static void u352_unconfirmedSettlement() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            blocks.put(pos, value);
            return true;
        });
        var look = looking(blocks);
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return false; }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
        }, p.key(), "u352");
        var history = new ArrayList<com.plot.core.command.Command>();
        job.start(p, JOB, history::add);
        drain(queue, 800);
        check(job.result() != null && !job.result().unconfirmedIndices().isEmpty());
        for (int i : job.result().unconfirmedIndices()) {
            check(i >= 0 && i < p.writes().size());
            var w = p.writes().get(i);
            check(blocks.containsKey(new BlockPos(w.x(), w.y(), w.z())));
        }
    }

    /** U353: successful indices map to plan positions after wave reordering. */
    static void u353_indexMapping() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var waves = BridgeSupports.waves(p);
        var order = new ArrayList<Integer>();
        for (var wave : waves) order.addAll(wave);
        check(order.size() == p.writes().size());
        check(new HashSet<>(order).size() == p.writes().size());
        var blocks = new HashMap<BlockPos, String>();
        for (var e : p.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            blocks.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])), e.getValue());
        }
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        var adapter = new SiteAdapter();
        adapter.snapshot = p.terrain();
        adapter.world.putAll(blocks);
        var look = looking(blocks);
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) {
                adapter.world.putAll(blocks);
                return adapter.baseline(pos);
            }
            public boolean observed(BlockPos pos, String state) {
                adapter.world.putAll(blocks);
                return adapter.matchesExpected(pos, state);
            }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (upcoming.isEmpty() || upcoming.getFirst().pos().getY() < p.terrain().layout().bottom())
                    return true;
                return p.terrain().supportsIntact(site, look);
            }
        }, p.key(), "u353");
        var history = new ArrayList<com.plot.core.command.Command>();
        job.start(p, JOB, history::add);
        drain(queue, 2000);
        check(job.result().isFullSuccess());
        check(job.result().successfulWriteIndices().size() == p.writes().size());
        for (int i : job.result().successfulWriteIndices()) {
            var w = p.writes().get(i);
            check(w.state().equals(blocks.get(new BlockPos(w.x(), w.y(), w.z()))));
        }
    }

    /** U354: stage gate fails when shaft removed after lower wave confirms. */
    static void u354_stageGate() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        boolean[] sabotaged = {false};
        queue.setBlockWriterForTest((pos, value) -> {
            blocks.put(pos, value);
            return true;
        });
        var look = looking(blocks);
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) {
                boolean ok = before(pos).equals(state);
                if (ok && !sabotaged[0] && p.terrain().pierLayer(
                        new Write(pos.getX(), pos.getY(), pos.getZ(), state)) >= 1) {
                    // After first pier confirms, wait until a full lower wave may finish then strip shaft.
                }
                return ok;
            }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (upcoming.isEmpty()) return true;
                int y = upcoming.getFirst().pos().getY();
                if (y >= p.terrain().layout().bottom() && !sabotaged[0]) {
                    sabotaged[0] = true;
                    blocks.keySet().removeIf(pos -> {
                        for (Write w : p.writes())
                            if (w.x() == pos.getX() && w.y() == pos.getY() && w.z() == pos.getZ()
                                    && p.terrain().pierLayer(w) > 0) return true;
                        return false;
                    });
                }
                if (y < p.terrain().layout().bottom()) return true;
                return p.terrain().supportsIntact(site, look);
            }
        }, p.key(), "u354");
        var history = new ArrayList<com.plot.core.command.Command>();
        job.start(p, JOB, history::add);
        drain(queue, 2000);
        check(sabotaged[0]);
        check(job.result() != null && !job.result().isFullSuccess());
    }

    /** U355: planned water cells still run checkReachable (admission vs overlay). */
    static void u355_waterReachable() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        check(!p.terrain().water().isEmpty());
        for (String key : p.terrain().water().keySet())
            check(site.reachable.contains(key));
    }

    /** U356: upper-only redo admits when supports intact, rejects when stripped. */
    static void u356_upperRedoAdmit() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        for (Write w : p.writes()) {
            if (w.y() < p.terrain().layout().top())
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        var upper = p.writes().stream().filter(w -> w.y() >= p.terrain().layout().top()).toList();
        check(!upper.isEmpty());
        p.terrain().admit(site, looking(blocks), upper);
        Cell foot = p.terrain().ground().keySet().iterator().next();
        int shaftY = p.terrain().ground().get(foot).y() + 1;
        blocks.remove(new BlockPos(foot.x(), shaftY, foot.z()));
        reject("terrain_changed", () -> p.terrain().admit(site, looking(blocks), upper));
    }

    /** U357: no Batch feet cache — soil change is seen immediately on next safe check. */
    static void u357_noBatchCache() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        Cell foot = p.terrain().ground().keySet().iterator().next();
        int y = p.terrain().ground().get(foot).y() + 1;
        check(p.terrain().safe(site, foot, y, looking(blocks)));
        site.soil = "minecraft:stone";
        check(!p.terrain().safe(site, foot, y, looking(blocks)));
        check(!p.terrain().safe(site, foot, y, looking(blocks))); // second call still fails (no stale true)
    }

    /** U358: underwater waves complete; undo restores captured water via observe-like baseline. */
    static void u358_underwaterUndo() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        for (var e : p.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            blocks.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])), e.getValue());
        }
        var adapter = new SiteAdapter();
        adapter.snapshot = p.terrain();
        adapter.world.putAll(blocks);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            blocks.put(pos, value);
            adapter.world.put(pos, value);
            return true;
        });
        var look = looking(blocks);
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return adapter.baseline(pos); }
            public boolean observed(BlockPos pos, String state) { return adapter.matchesExpected(pos, state); }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (upcoming.isEmpty() || upcoming.getFirst().pos().getY() < p.terrain().layout().bottom())
                    return true;
                return p.terrain().supportsIntact(site, look);
            }
        }, p.key(), "u358");
        var history = new ArrayList<com.plot.core.command.Command>();
        job.start(p, JOB, history::add);
        drain(queue, 2000);
        check(job.result().isFullSuccess() && history.size() == 1);
        history.getFirst().undo();
        drain(queue, 2000);
        for (var e : p.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            var pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
            check(e.getValue().equals(blocks.get(pos)));
            check(e.getValue().equals(adapter.observe(pos)));
        }
    }

    public static void main(String[] args) {
        u345_observeAfterBuild(); System.out.println("U345 passed");
        u346_authorizeOverlay(); System.out.println("U346 passed");
        u347_observeKinds(); System.out.println("U347 passed");
        u348_dependencyWait(); System.out.println("U348 passed");
        u349_sameLayerParallel(); System.out.println("U349 passed");
        u350_lowerFailureStops(); System.out.println("U350 passed");
        u351_crossBatchGround(); System.out.println("U351 passed");
        u352_unconfirmedSettlement(); System.out.println("U352 passed");
        u353_indexMapping(); System.out.println("U353 passed");
        u354_stageGate(); System.out.println("U354 passed");
        u355_waterReachable(); System.out.println("U355 passed");
        u356_upperRedoAdmit(); System.out.println("U356 passed");
        u357_noBatchCache(); System.out.println("U357 passed");
        u358_underwaterUndo(); System.out.println("U358 passed");
    }
}
