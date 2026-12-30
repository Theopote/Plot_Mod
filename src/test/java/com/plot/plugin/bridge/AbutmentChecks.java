package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.core.command.Command;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Looking;
import com.plot.plugin.bridge.BridgeSupports.Problem;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.nio.file.Files;
import java.util.*;
import java.util.IntSummaryStatistics;
import java.util.function.ToIntFunction;
import net.minecraft.util.math.BlockPos;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.*;

/** Phase 1.3A.1 straight-wall abutment regressions (A381–A398). */
final class AbutmentChecks {
    private static final String ABUT = "minecraft:cobblestone";
    private static final String CAP = "minecraft:red_concrete", POST = "minecraft:oak_planks";

    private static class LandSite implements Land {
        ToIntFunction<Cell> height = c -> 48;
        String soil = "minecraft:dirt";
        int reads;
        java.util.function.BiFunction<Cell, Integer, Sample> overlay = (c, y) -> null;
        public Sample probe(Cell c, int y) {
            reads++;
            Sample over = overlay.apply(c, y);
            if (over != null) return over;
            return y <= height.applyAsInt(c)
                ? Sample.of(Kind.SUPPORT_GROUND, soil) : Sample.air();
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

    private static AbutmentSpec abut(AbutmentPlacement place, int width, int depth) {
        return new AbutmentSpec(place, AbutmentType.STRAIGHT_WALL, width, depth, ABUT);
    }

    private static SupportSpec pier(Pier type) {
        return new SupportSpec(LayoutMode.MANUAL, 0, type,
            switch (type) { case SINGLE -> 3; case DOUBLE -> 1; case WALL -> 5; case Y -> 2; },
            2, type == Pier.DOUBLE ? 4 : 0, 7, 2, 1, CAP, POST, false);
    }

    private static Design bridge(String id, SupportSpec support, AbutmentSpec abutment, int spans, double length) {
        var s = PRESETS.get(id);
        int width = abutment != null && abutment.enabled()
            ? Math.max((int) Math.round(s.width()), abutment.width()) : (int) Math.round(s.width());
        var section = new Section(s.structure(), spans, width, s.thickness(), s.materials(),
            s.box(), s.twin(), support, abutment);
        return BASE.edit("abut", new Alignment(Space.WORLD_XZ, 0, 0, length, 0), 64, section);
    }

    private static Design path(Design d, double x, double z, double u, double v) {
        return d.edit(d.name(), new Alignment(Space.WORLD_XZ, x, z, u, v), 64, d.section());
    }

    private static BridgePlacementPlan make(Design d, Land site) {
        return BridgePlanner.plan(d, key(d), JOB, site);
    }

    private static BridgePlacementPlan make(Design d) {
        return make(d, new LandSite());
    }

    private static long count(BridgePlacementPlan p, String state) {
        return p.writes().stream().filter(w -> state.equals(w.state())).count();
    }

    private static Looking looking(Map<BlockPos, String> blocks) {
        return (cell, y) -> {
            String value = blocks.getOrDefault(new BlockPos(cell.x(), y, cell.z()), "minecraft:air");
            return value.equals("minecraft:air") ? null : value;
        };
    }

    private static BridgeBuild.Access access(BridgePlacementPlan p, LandSite site, Map<BlockPos, String> blocks) {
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
                if (p.terrain().abutments() != null && !p.terrain().abutments().isEmpty()
                    && p.terrain().abutments().ground().containsKey(cell) && y < p.terrain().layout().top())
                    return true;
                if (y < p.terrain().layout().bottom()) return true;
                return y >= p.terrain().layout().top()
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

    private static void drain(BridgeBuild job, BlockPlacementScheduler queue) {
        for (int i = 0; i < 2500 && (queue.isBusy() || job.running()); i++) queue.tickForTest();
    }

    /** A381: Abutment off → hash/writes unchanged. */
    static void a381_disabledUnchanged() {
        for (String id : List.of(SLAB, BOX, TWIN)) {
            var off = bridge(id, null, null, 1, 24);
            var none = bridge(id, null, new AbutmentSpec(AbutmentPlacement.NONE, AbutmentType.STRAIGHT_WALL, 0, 0, null), 1, 24);
            var pOff = make(off);
            var pNone = make(none);
            check(pOff.writes().equals(pNone.writes()));
            check(Objects.equals(pOff.key().terrain(), pNone.key().terrain()));
            check(pOff.terrain() == null && pNone.terrain() == null);
        }
    }

    /** A382: Slab BOTH ends. */
    static void a382_slabBoth() {
        var d = bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, 2), 1, 32);
        var p = make(d);
        check(p.terrain() != null && !p.terrain().abutments().isEmpty());
        check(!p.terrain().abutments().startCells().isEmpty());
        check(!p.terrain().abutments().endCells().isEmpty());
        check(count(p, ABUT) == p.terrain().abutments().blocks());
        check(count(p, ABUT) > 0);
        var waves = BridgeSupports.waves(p);
        check(!waves.isEmpty());
        Write firstAbut = p.writes().stream().filter(w -> ABUT.equals(w.state())).findFirst().orElseThrow();
        check(waves.getFirst().stream().anyMatch(i -> p.writes().get(i).equals(firstAbut)
            || ABUT.equals(p.writes().get(i).state())));
    }

    /** A383: Box bearing contact. */
    static void a383_boxBearing() {
        var d = bridge(BOX, null, abut(AbutmentPlacement.BOTH, 11, 2), 1, 40);
        var p = make(d);
        int top = (int) (d.elevation() - d.section().thickness() - d.section().girderHeight());
        // At least one abutment column shares XZ with a bearing (girder) cell.
        boolean contact = false;
        for (Cell c : p.terrain().abutments().ground().keySet()) {
            for (Write w : p.writes()) {
                if (w.x() == c.x() && w.z() == c.z() && w.y() == top) { contact = true; break; }
            }
            if (contact) break;
        }
        check(contact && p.terrain().abutments().blocks() > 0);
    }

    /** A384: Twin — both girders contacted (real bearing intersection). */
    static void a384_twinBothGirders() {
        var d = bridge(TWIN, null, abut(AbutmentPlacement.BOTH, 11, 2), 1, 40);
        var p = make(d);
        int top = (int) (d.elevation() - d.section().thickness() - d.section().girderHeight());
        Set<Integer> girderZ = new HashSet<>();
        for (Write w : p.writes()) {
            if (w.y() == top && !ABUT.equals(w.state())) girderZ.add(w.z());
        }
        check(girderZ.size() >= 2);
        for (int gz : girderZ) {
            boolean hit = false;
            for (Cell c : p.terrain().abutments().startCells())
                if (c.z() == gz) { hit = true; break; }
            check(hit);
        }
        // Narrow wall under only one flange must reject.
        reject("contact", () -> make(bridge(TWIN, null, abut(AbutmentPlacement.BOTH, 3, 2), 1, 40)));
    }

    /** A385: START only. */
    static void a385_startOnly() {
        var d = bridge(SLAB, null, abut(AbutmentPlacement.START, 7, 2), 1, 32);
        var p = make(d);
        check(!p.terrain().abutments().startCells().isEmpty());
        check(p.terrain().abutments().endCells().isEmpty());
        for (Cell c : p.terrain().abutments().startCells()) check(c.x() < 16);
    }

    /** A386: END only. */
    static void a386_endOnly() {
        var d = bridge(SLAB, null, abut(AbutmentPlacement.END, 7, 2), 1, 32);
        var p = make(d);
        check(p.terrain().abutments().startCells().isEmpty());
        check(!p.terrain().abutments().endCells().isEmpty());
        for (Cell c : p.terrain().abutments().endCells()) check(c.x() > 16);
    }

    /** A387: Path reverse swaps physical START/END with user endpoints. */
    static void a387_reverse() {
        var forward = bridge(SLAB, null, abut(AbutmentPlacement.START, 7, 2), 1, 32);
        var reverse = path(forward, 32, 0, 0, 0);
        var pf = make(forward);
        var pr = make(reverse);
        check(pf.terrain().abutments().endCells().isEmpty());
        check(pr.terrain().abutments().endCells().isEmpty());
        double fwd = pf.terrain().abutments().startCells().stream().mapToInt(Cell::x).average().orElseThrow();
        double rev = pr.terrain().abutments().startCells().stream().mapToInt(Cell::x).average().orElseThrow();
        // User START=(x1,z1): forward near 0, reverse near 32.
        check(fwd < 16 && rev > 16);
    }

    /** A388: Diagonal path. */
    static void a388_diagonal() {
        var d = path(bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, 2), 1, 40), 0, 0, 30, 30);
        var p = make(d);
        check(p.terrain().abutments().blocks() > 0);
        check(!p.terrain().abutments().startCells().isEmpty() && !p.terrain().abutments().endCells().isEmpty());
    }

    /** A389: Negative / fractional endpoints. */
    static void a389_fractional() {
        var d = path(bridge(BOX, null, abut(AbutmentPlacement.BOTH, 11, 2), 1, 40),
            -12.5, 3.25, 27.5, 3.25);
        var p = make(d);
        check(p.terrain().abutments().blocks() > 0);
        for (Write w : p.writes()) if (ABUT.equals(w.state()))
            check(w.y() >= -64 && w.y() < 320);
    }

    /** A390: Variable column heights. */
    static void a390_variableHeights() {
        var site = new LandSite();
        site.height = c -> 40 + Math.floorMod(c.x(), 5);
        var d = bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, 2), 1, 36);
        var p = make(d, site);
        var abut = p.terrain().abutments();
        check(abut.startMin() != abut.startMax() || abut.endMin() != abut.endMax()
            || abut.startMin() != abut.endMin());
        for (var e : abut.ground().entrySet()) {
            int expected = 62 - e.getValue().y() - 1; // slab thickness 2 → bearing top 62
            long n = p.writes().stream()
                .filter(w -> w.x() == e.getKey().x() && w.z() == e.getKey().z() && ABUT.equals(w.state()))
                .count();
            check(n == expected);
        }
    }

    /** A391: Pier / mutual abutment overlap rejects. */
    static void a391_overlap() {
        reject("abutment_overlap", () -> make(bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, 8), 1, 10)));
        var withPier = bridge(BOX, pier(Pier.SINGLE), abut(AbutmentPlacement.BOTH, 11, 12), 2, 24);
        reject("pier_overlap", () -> make(withPier));
    }

    /** A392: Water / fluid reject. */
    static void a392_water() {
        var site = new LandSite();
        site.overlay = (c, y) -> y == 50 ? Sample.of(Kind.WATER_SOURCE, "minecraft:water") : null;
        reject("pier_water", () -> make(bridge(SLAB, null, abut(AbutmentPlacement.START, 7, 2), 1, 32), site));
    }

    /** A393: Protected / obstructed reject. */
    static void a393_protected() {
        var site = new LandSite();
        site.overlay = (c, y) -> y == 55 ? Sample.of(Kind.PROTECTED, "minecraft:bedrock") : null;
        reject("pier_blocked", () -> make(bridge(SLAB, null, abut(AbutmentPlacement.START, 7, 2), 1, 32), site));
    }

    /** A394: Chunk / depth / budget rejects. */
    static void a394_chunkDepthBudget() {
        reject("chunk", () -> make(bridge(SLAB, null, abut(AbutmentPlacement.START, 7, 2), 1, 32), new LandSite() {
            public Sample probe(Cell c, int y) { throw new Problem("chunk", c); }
        }));
        var deep = new LandSite();
        deep.height = c -> -100;
        reject("no_ground", () -> make(bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, 2), 1, 32), deep));
        reject("terrain_budget", () -> make(bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 64, 32), 1, 200),
            new LandSite() {
                { height = c -> 0; }
            }));
    }

    /** A395: Legacy JSON + new field persist. */
    static void a395_store() throws Exception {
        var store = new BridgeStore(Files.createTempDirectory("abut"), "id", "old.plot");
        var project = store.load();
        project = project.add(bridge(SLAB, null, null, 1, 20).copy("legacy"));
        store.save(project);
        check(!Files.readString(store.file()).contains("abutment"));
        check(store.load().equals(project));
        project = project.add(bridge(BOX, null, abut(AbutmentPlacement.BOTH, 11, 2), 1, 40).copy("with"));
        store.save(project);
        var loaded = store.load();
        check(loaded.equals(project));
        var with = loaded.bridges().stream().filter(b -> b.name().equals("with")).findFirst().orElseThrow();
        check(with.section().abutment() != null && with.section().abutment().enabled());
        check(with.section().abutment().material().equals(ABUT));
    }

    /** A396: Preview writes == construct plan writes. */
    static void a396_previewEqualsConstruct() {
        var d = bridge(BOX, null, abut(AbutmentPlacement.BOTH, 11, 2), 1, 40);
        var site = new LandSite();
        var a = make(d, site);
        var b = make(d, site);
        check(a.writes().equals(b.writes()));
        check(a.terrain().abutments().digest().equals(b.terrain().abutments().digest()));
        var ghosts = com.plot.infrastructure.event.block.GhostBlockManager.createIsolatedForTest();
        var preview = new BridgePreview(ghosts);
        var token = preview.begin();
        var plan = BridgePlanner.plan(d, key(d), token, site);
        var bound = plan.terrain().bind(key(d));
        preview.publish(plan, bound);
        check(preview.require(bound) == plan);
        var visible = new HashMap<BlockPos, String>();
        for (var g : ghosts.getVisibleGhostBlocks(com.plot.api.world.GhostBlockOwners.BRIDGE)) {
            var p = g.getPosition();
            visible.put(new BlockPos((int) p.x, (int) g.getHeight(), (int) p.y), g.getBlockType());
        }
        check(visible.size() == plan.writes().size());
        for (var w : plan.writes())
            check(w.state().equals(visible.get(new BlockPos(w.x(), w.y(), w.z()))));
    }

    private static final class Lag {
        final Map<BlockPos, String> sent = new HashMap<>();
        final Map<BlockPos, Integer> readyAt = new HashMap<>();
        int clock;
        final int lag;
        Lag(int lag) { this.lag = lag; }
        void tick() { clock++; }
        boolean visible(BlockPos pos) { return clock >= readyAt.getOrDefault(pos, Integer.MAX_VALUE); }
    }

    private static BridgeBuild.Access lagAccess(BridgePlacementPlan p, LandSite site,
                                                Map<BlockPos, String> blocks, Lag lag) {
        var look = looking(blocks);
        return new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) {
                if (!lag.visible(pos)) return false;
                String value = lag.sent.getOrDefault(pos, before(pos));
                blocks.put(pos, value);
                return value.equals(state);
            }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (upcoming.isEmpty()) return true;
                var first = upcoming.getFirst().pos();
                int y = first.getY();
                var cell = new Cell(first.getX(), first.getZ());
                if (p.terrain().abutments().containsBody(cell, y)) return true;
                if (y < p.terrain().layout().bottom()) return true;
                return y >= p.terrain().layout().top()
                    ? p.terrain().structureIntact(site, look)
                    : p.terrain().supportsIntact(site, look);
            }
            public boolean structureIntact() {
                return p.terrain().structureIntact(site, look);
            }
            public boolean structureIntactFor(List<BlockWrite> scope) {
                if (scope == null || scope.isEmpty()) return structureIntact();
                var writes = scope.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                return p.terrain().supportsFor(site, look, writes);
            }
            public void admitRedo(List<BlockWrite> remaining) {
                var writes = remaining.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                p.terrain().admit(site, look, writes);
            }
        };
    }

    private static void lagDrain(BridgeBuild job, BlockPlacementScheduler queue, Lag lag,
                                 Map<BlockPos, String> blocks) {
        for (int i = 0; i < 3000 && (queue.isBusy() || job.running()); i++) {
            lag.tick();
            queue.tickForTest();
            for (var e : lag.sent.entrySet())
                if (lag.visible(e.getKey())) blocks.put(e.getKey(), e.getValue());
        }
    }

    /** A397: Delayed-visibility build / undo / redo with piers + abutments. */
    static void a397_buildUndoRedo() {
        var site = new LandSite();
        var d = bridge(BOX, pier(Pier.SINGLE), abut(AbutmentPlacement.BOTH, 11, 2), 2, 48);
        var p = make(d, site);
        var blocks = new HashMap<BlockPos, String>();
        var lag = new Lag(4);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            lag.sent.put(pos, value);
            lag.readyAt.put(pos, lag.clock + lag.lag);
            return true;
        });
        var job = new BridgeBuild(queue, lagAccess(p, site, blocks, lag), p.key(), "a397");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        lagDrain(job, queue, lag, blocks);
        check(job.result() != null && job.result().isFullSuccess());
        check(count(p, ABUT) > 0 && count(p, POST) > 0);
        check(history.size() == 1);
        Map<BlockPos, String> built = new HashMap<>(blocks);
        history.getFirst().undo();
        lagDrain(job, queue, lag, blocks);
        check(blocks.values().stream().allMatch("minecraft:air"::equals));
        history.getFirst().redo();
        lagDrain(job, queue, lag, blocks);
        check(job.result().isFullSuccess());
        check(blocks.equals(built));
    }

    /** A398: Partial build then undo/redo remaining indices. */
    static void a398_partialHistoryIndices() {
        var site = new LandSite();
        var d = bridge(BOX, pier(Pier.SINGLE), abut(AbutmentPlacement.BOTH, 11, 2), 2, 48);
        var p = make(d, site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        int[] waves = {0};
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return before(pos).equals(state); }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), looking(blocks));
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (upcoming.isEmpty()) return true;
                var first = upcoming.getFirst().pos();
                var cell = new Cell(first.getX(), first.getZ());
                if (p.terrain().abutments().containsBody(cell, first.getY())) return true;
                if (first.getY() >= p.terrain().layout().bottom()) {
                    waves[0]++;
                    return false;
                }
                return true;
            }
        }, p.key(), "a398");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        drain(job, queue);
        check(waves[0] > 0);
        check(job.result() != null && job.result().success() > 0 && !job.result().isFullSuccess());
        Set<Integer> ok = new HashSet<>(job.result().successfulWriteIndices());
        for (int i : ok) check(i >= 0 && i < p.writes().size());
        check(history.size() == 1);
        history.getFirst().undo();
        drain(job, queue);
        for (int i : ok) {
            Write w = p.writes().get(i);
            check("minecraft:air".equals(blocks.getOrDefault(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air")));
        }
        history.getFirst().redo();
        drain(job, queue);
        for (int i : ok) {
            Write w = p.writes().get(i);
            check(w.state().equals(blocks.get(new BlockPos(w.x(), w.y(), w.z()))));
        }
    }

    /** A399: Only body Y range yields positive abutmentLayer; body writes are ABUT and in waves. */
    static void a399_bodyLayerYBounded() {
        var p = make(bridge(BOX, null, abut(AbutmentPlacement.BOTH, 11, 2), 1, 40));
        var abut = p.terrain().abutments();
        int top = abut.top();
        var waves = BridgeSupports.waves(p);
        var waveOf = new int[p.writes().size()];
        Arrays.fill(waveOf, -1);
        for (int wi = 0; wi < waves.size(); wi++)
            for (int i : waves.get(wi)) waveOf[i] = wi;
        for (int i = 0; i < p.writes().size(); i++) {
            Write w = p.writes().get(i);
            int layer = abut.abutmentLayer(w);
            if (layer > 0) {
                check(abut.containsBody(new Cell(w.x(), w.z()), w.y()));
                check(w.y() < top);
                check(ABUT.equals(w.state()));
                check(waveOf[i] >= 0);
            } else if (abut.ground().containsKey(new Cell(w.x(), w.z())) && w.y() >= top) {
                check(layer < 0);
            }
        }
    }

    /** A400: Girder/deck above abutments only in upper waves. */
    static void a400_upperNotInAbutWaves() {
        var p = make(bridge(BOX, pier(Pier.SINGLE), abut(AbutmentPlacement.BOTH, 11, 2), 2, 48));
        int top = p.terrain().abutments().top();
        var waves = BridgeSupports.waves(p);
        for (var wave : waves) {
            boolean anyAbut = false, anyUpper = false;
            for (int i : wave) {
                Write w = p.writes().get(i);
                if (p.terrain().abutmentLayer(w) > 0) anyAbut = true;
                if (w.y() >= top && p.terrain().abutmentLayer(w) < 0
                    && w.y() >= p.terrain().layout().top()) anyUpper = true;
            }
            check(!(anyAbut && anyUpper));
        }
        for (Write w : p.writes()) {
            if (w.y() >= top && p.terrain().abutments().ground().containsKey(new Cell(w.x(), w.z())))
                check(p.terrain().abutmentLayer(w) < 0);
        }
    }

    /** A401: Slab/box/twin with piers+BOTH abutments, delayed full construction. */
    static void a401_mixedDelayedBuild() {
        for (String id : List.of(SLAB, BOX, TWIN)) {
            var site = new LandSite();
            int width = id.equals(SLAB) ? 7 : 11;
            var d = bridge(id, pier(Pier.SINGLE), abut(AbutmentPlacement.BOTH, width, 2), 2, 48);
            var p = make(d, site);
            var blocks = new HashMap<BlockPos, String>();
            var lag = new Lag(3);
            var queue = new BlockPlacementScheduler();
            queue.setBlockWriterForTest((pos, value) -> {
                lag.sent.put(pos, value);
                lag.readyAt.put(pos, lag.clock + lag.lag);
                return true;
            });
            var job = new BridgeBuild(queue, lagAccess(p, site, blocks, lag), p.key(), "a401-" + id);
            var history = new ArrayList<Command>();
            job.start(p, JOB, history::add);
            lagDrain(job, queue, lag, blocks);
            check(job.result().isFullSuccess());
            check(count(p, ABUT) > 0);
        }
    }

    /** A402: Lag delayed full construct on variable ground. */
    static void a402_variableWaveComplete() {
        var site = new LandSite();
        site.height = c -> 42 + Math.floorMod(c.x() + c.z(), 7);
        var d = bridge(BOX, pier(Pier.SINGLE), abut(AbutmentPlacement.BOTH, 11, 2), 2, 48);
        var p = make(d, site);
        a403_uniqueWaveMembership(p);
        check(p.terrain().abutments().blocks() > 0);
        var blocks = new HashMap<BlockPos, String>();
        var lag = new Lag(3);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            lag.sent.put(pos, value);
            lag.readyAt.put(pos, lag.clock + lag.lag);
            return true;
        });
        var job = new BridgeBuild(queue, lagAccess(p, site, blocks, lag), p.key(), "a402");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        lagDrain(job, queue, lag, blocks);
        check(job.result() != null && job.result().isFullSuccess());
        check(count(p, ABUT) > 0 && count(p, POST) > 0);
    }

    /** A403: Every plan index appears in exactly one wave. */
    static void a403_uniqueWaveMembership() {
        a403_uniqueWaveMembership(make(bridge(BOX, pier(Pier.SINGLE),
            abut(AbutmentPlacement.BOTH, 11, 2), 2, 48)));
    }

    private static void a403_uniqueWaveMembership(BridgePlacementPlan p) {
        var waves = BridgeSupports.waves(p);
        int[] seen = new int[p.writes().size()];
        for (var wave : waves) for (int i : wave) {
            check(i >= 0 && i < seen.length);
            seen[i]++;
        }
        for (int n : seen) check(n == 1);
    }

    /** A404: Lengths 2–128, depths 1–8, START/END/BOTH, X/Z, reverse — exact along span == depth. */
    static void a404_oddEvenDepth() {
        for (int length : new int[]{2, 7, 22, 25, 32, 39, 41, 50, 69, 128}) {
            for (int depth = 1; depth <= 8 && depth < length; depth++) {
                for (AbutmentPlacement place : AbutmentPlacement.values()) {
                    if (place == AbutmentPlacement.NONE) continue;
                    if (place == AbutmentPlacement.BOTH && depth * 2 >= length) continue;
                    for (boolean alongZ : new boolean[]{false, true}) {
                        for (boolean reverse : new boolean[]{false, true}) {
                            Design base = bridge(SLAB, null, abut(place, 7, depth), 1, length);
                            Design d = alongZ
                                ? path(base, 0, reverse ? length : 0, 0, reverse ? 0 : length)
                                : path(base, reverse ? length : 0, 0, reverse ? 0 : length, 0);
                            var p = make(d);
                            var abut = p.terrain().abutments();
                            if (place == AbutmentPlacement.START || place == AbutmentPlacement.BOTH)
                                check(alongSpan(abut.startCells(), alongZ) == depth);
                            if (place == AbutmentPlacement.END || place == AbutmentPlacement.BOTH)
                                check(alongSpan(abut.endCells(), alongZ) == depth);
                        }
                    }
                }
            }
        }
    }

    private static int alongSpan(Set<Cell> cells, boolean alongZ) {
        check(!cells.isEmpty());
        IntSummaryStatistics s = cells.stream()
            .mapToInt(c -> alongZ ? c.z() : c.x()).summaryStatistics();
        return s.getMax() - s.getMin() + 1;
    }

    /** Positive-area cells for continuous axis-aligned rect [x0,x1)×[z0,z1). */
    private static Set<Cell> positiveArea(double x0, double z0, double x1, double z1) {
        int xl = (int) Math.floor(Math.min(x0, x1));
        int xh = (int) Math.ceil(Math.max(x0, x1));
        int zl = (int) Math.floor(Math.min(z0, z1));
        int zh = (int) Math.ceil(Math.max(z0, z1));
        var cells = new LinkedHashSet<Cell>();
        for (int z = zl; z < zh; z++) for (int x = xl; x < xh; x++) {
            double ix0 = Math.max(x, Math.min(x0, x1)), ix1 = Math.min(x + 1, Math.max(x0, x1));
            double iz0 = Math.max(z, Math.min(z0, z1)), iz1 = Math.min(z + 1, Math.max(z0, z1));
            if (ix1 > ix0 && iz1 > iz0) cells.add(new Cell(x, z));
        }
        return cells;
    }

    /** A405: Independent positive-area reference vs plan cells (neg/fractional/diagonal/large). */
    static void a405_fractionalEnds() {
        record Case(double x, double z, double u, double v, int depth) {}
        for (Case c : List.of(
            new Case(0.25, 0, 32.25, 0, 3),
            new Case(-12.5, 4, 20.5, 4, 4),
            new Case(1000, -3.25, 1040, -3.25, 5),
            new Case(0, 0, 0, 30, 3),
            new Case(2, 2, 28, 18, 3)
        )) {
            var d = path(bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, c.depth), 1, 40),
                c.x, c.z, c.u, c.v);
            var p = make(d);
            check(p.terrain().abutments().blocks() > 0);
            if (!BridgePlanner.cardinal(d.alignment())) continue;
            boolean swap = d.alignment().x1() > d.alignment().x2()
                || (d.alignment().x1() == d.alignment().x2() && d.alignment().z1() > d.alignment().z2());
            var startPoly = SlabPlanner.endOutline(d, !swap, 7, c.depth);
            var endPoly = SlabPlanner.endOutline(d, swap, 7, c.depth);
            check(p.terrain().abutments().startCells().equals(
                positiveArea(minX(startPoly), minZ(startPoly), maxX(startPoly), maxZ(startPoly))));
            check(p.terrain().abutments().endCells().equals(
                positiveArea(minX(endPoly), minZ(endPoly), maxX(endPoly), maxZ(endPoly))));
        }
    }

    private static double minX(SlabPlanner.Point[] p) {
        return Math.min(Math.min(p[0].x(), p[1].x()), Math.min(p[2].x(), p[3].x()));
    }
    private static double maxX(SlabPlanner.Point[] p) {
        return Math.max(Math.max(p[0].x(), p[1].x()), Math.max(p[2].x(), p[3].x()));
    }
    private static double minZ(SlabPlanner.Point[] p) {
        return Math.min(Math.min(p[0].z(), p[1].z()), Math.min(p[2].z(), p[3].z()));
    }
    private static double maxZ(SlabPlanner.Point[] p) {
        return Math.max(Math.max(p[0].z(), p[1].z()), Math.max(p[2].z(), p[3].z()));
    }

    /** A406: Twin missing one girder contact rejected. */
    static void a406_twinMissingContact() {
        reject("contact", () -> make(bridge(TWIN, null, abut(AbutmentPlacement.START, 2, 2), 1, 40)));
    }

    /** A407: BOTH reverse → identical abutment cell sets. */
    static void a407_bothReverseEqual() {
        var fwd = bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, 3), 1, 32);
        var rev = path(fwd, 32, 0, 0, 0);
        var pf = make(fwd);
        var pr = make(rev);
        Set<Cell> a = new HashSet<>(pf.terrain().abutments().ground().keySet());
        Set<Cell> b = new HashSet<>(pr.terrain().abutments().ground().keySet());
        check(a.equals(b));
    }

    /** A408: Outline centers lie in local abutment ranges (no half-span shift). */
    static void a408_outlineLocal() {
        var d = bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, 3), 1, 32);
        var outlines = BridgeAbutments.outlineRects(d);
        check(outlines.size() == 2);
        for (var o : outlines) {
            double cx = 0;
            for (var pt : o.polygon()) cx += pt.x();
            cx /= 4;
            if ("START".equals(o.label())) check(cx >= 0 && cx <= 3);
            else check(cx >= 29 && cx <= 32);
        }
    }

    /** A409: Own mixed pier+abut lag undo/redo (does not call A397). */
    static void a409_fullDelayedHistory() {
        var site = new LandSite();
        site.height = c -> 45 + Math.floorMod(c.x() * 3 + c.z(), 5);
        var d = bridge(TWIN, pier(Pier.SINGLE), abut(AbutmentPlacement.BOTH, 11, 3), 2, 56);
        var p = make(d, site);
        var blocks = new HashMap<BlockPos, String>();
        var lag = new Lag(5);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            lag.sent.put(pos, value);
            lag.readyAt.put(pos, lag.clock + lag.lag);
            return true;
        });
        var job = new BridgeBuild(queue, lagAccess(p, site, blocks, lag), p.key(), "a409");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        lagDrain(job, queue, lag, blocks);
        check(job.result() != null && job.result().isFullSuccess());
        check(count(p, ABUT) > 0 && count(p, POST) > 0 && count(p, CAP) > 0);
        check(history.size() == 1);
        Map<BlockPos, String> built = new HashMap<>(blocks);
        history.getFirst().undo();
        lagDrain(job, queue, lag, blocks);
        check(blocks.values().stream().allMatch("minecraft:air"::equals));
        history.getFirst().redo();
        lagDrain(job, queue, lag, blocks);
        check(job.result().isFullSuccess());
        check(blocks.equals(built));
    }

    /** A410: CommandService cursor / pending / settle / indices (RecoveryClosure R380 pattern). */
    static void a410_partialCommandHistory() {
        var history = com.plot.core.context.ApplicationContext.getInstance().getCommandService();
        history.clear();
        var site = new LandSite();
        var d = bridge(BOX, pier(Pier.SINGLE), abut(AbutmentPlacement.BOTH, 11, 2), 2, 48);
        var p = make(d, site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        var job = new BridgeBuild(queue, access(p, site, blocks), p.key(), "a410");
        job.startOwned(p, JOB, history);
        drain(job, queue);
        check(job.result().isFullSuccess() && history.size() == 1);
        check(history.getCurrentIndex() == 0);
        check(history.undo() && history.replayPending());
        check(history.getCurrentIndex() == 0);
        drain(job, queue);
        check(!history.replayPending());
        check(history.getCurrentIndex() == -1);
        for (Write w : p.writes()) {
            if (w.y() >= p.terrain().layout().top())
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air");
            else
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        check(history.redo() && history.replayPending());
        check(history.getCurrentIndex() == -1);
        check(history.pendingCommand() == job);
        drain(job, queue);
        check(!history.replayPending());
        check(history.getCurrentIndex() == 0);
        check(job.result() != null && job.result().failed() == 0 && !job.result().cancelled());
        for (int i : job.result().successfulWriteIndices())
            check(i >= 0 && i < p.writes().size());
        for (Write w : p.writes())
            check(w.state().equals(blocks.get(new BlockPos(w.x(), w.y(), w.z()))));
    }

    /** A411: Orthogonal float counterexamples — along span == depth before/after occupancy. */
    static void a411_orthogonalFloatCounterexamples() {
        record Case(int length, int depth, AbutmentPlacement place) {}
        for (Case c : List.of(
            new Case(22, 7, AbutmentPlacement.END),
            new Case(25, 7, AbutmentPlacement.START),
            new Case(39, 8, AbutmentPlacement.END),
            new Case(41, 7, AbutmentPlacement.START),
            new Case(50, 7, AbutmentPlacement.START),
            new Case(69, 6, AbutmentPlacement.END)
        )) {
            var d = bridge(SLAB, null, abut(c.place, 7, c.depth), 1, c.length);
            var p = make(d);
            var abut = p.terrain().abutments();
            Set<Cell> cells = c.place == AbutmentPlacement.START ? abut.startCells() : abut.endCells();
            check(alongSpan(cells, false) == c.depth);
            int height = abut.top() - 49; // ground Y=48 → body [49, top)
            check(height > 0);
            long body = p.writes().stream().filter(w -> abut.abutmentLayer(w) > 0).count();
            check(body == (long) cells.size() * height);
        }
    }

    /** Deck width forced (for parity snap cases); abutment may be narrower than deck. */
    private static Design deckBridge(int deckWidth, AbutmentSpec abutment, double x, double z, double u, double v) {
        var s = PRESETS.get(SLAB);
        var section = new Section(s.structure(), 1, deckWidth, s.thickness(), s.materials(),
            null, null, null, abutment);
        return BASE.edit("abut", new Alignment(Space.WORLD_XZ, x, z, u, v), 64, section);
    }

    /** A412: Diagonal endRect matches independent polygon-clip positive-area reference. */
    static void a412_diagonalEndExact() {
        var d = path(bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, 4), 1, 40), 0, 0, 36, 24);
        var p = make(d);
        boolean swap = d.alignment().x1() > d.alignment().x2()
            || (d.alignment().x1() == d.alignment().x2() && d.alignment().z1() > d.alignment().z2());
        check(p.terrain().abutments().startCells().equals(clipEndCells(d, !swap, 7, 4)));
        check(p.terrain().abutments().endCells().equals(clipEndCells(d, swap, 7, 4)));
    }

    /**
     * Independent continuous abutment quad (normalized path frame) — does not call endRect/Cut.
     * Corners: along {0,depth} or {L−depth,L} × transverse ±width/2.
     */
    private static double[][] independentEndQuad(Design design, boolean atNormalizedStart, int width, int depth) {
        Alignment a = design.alignment();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x0 = swap ? a.x2() : a.x1(), z0 = swap ? a.z2() : a.z1();
        double x1 = swap ? a.x1() : a.x2(), z1 = swap ? a.z1() : a.z2();
        double dx = x1 - x0, dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        double ux = dx / len, uz = dz / len;
        double nx = -uz, nz = ux;
        double half = width / 2.0;
        double s0 = atNormalizedStart ? 0 : len - depth;
        double s1 = atNormalizedStart ? depth : len;
        // CCW: near-left, far-left, far-right, near-right
        return new double[][]{
            {x0 + s0 * ux - half * nx, z0 + s0 * uz - half * nz},
            {x0 + s1 * ux - half * nx, z0 + s1 * uz - half * nz},
            {x0 + s1 * ux + half * nx, z0 + s1 * uz + half * nz},
            {x0 + s0 * ux + half * nx, z0 + s0 * uz + half * nz}
        };
    }

    /** Positive-area unit squares overlapping the independent quad (Sutherland–Hodgman + shoelace). */
    private static Set<Cell> clipEndCells(Design design, boolean atNormalizedStart, int width, int depth) {
        double[][] quad = independentEndQuad(design, atNormalizedStart, width, depth);
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (double[] p : quad) {
            minX = Math.min(minX, p[0]); maxX = Math.max(maxX, p[0]);
            minZ = Math.min(minZ, p[1]); maxZ = Math.max(maxZ, p[1]);
        }
        int xl = (int) Math.floor(minX), xh = (int) Math.ceil(maxX);
        int zl = (int) Math.floor(minZ), zh = (int) Math.ceil(maxZ);
        var cells = new LinkedHashSet<Cell>();
        for (int cz = zl; cz < zh; cz++) for (int cx = xl; cx < xh; cx++) {
            double[][] square = {
                {cx, cz}, {cx + 1, cz}, {cx + 1, cz + 1}, {cx, cz + 1}
            };
            if (polygonArea(clipConvex(square, quad)) > 0) cells.add(new Cell(cx, cz));
        }
        return cells;
    }

    /** Clip subject polygon to the inside of a convex CCW clip polygon. */
    private static double[][] clipConvex(double[][] subject, double[][] clip) {
        List<double[]> out = new ArrayList<>(Arrays.asList(subject));
        for (int i = 0; i < clip.length; i++) {
            double[] a = clip[i], b = clip[(i + 1) % clip.length];
            List<double[]> inp = out;
            out = new ArrayList<>();
            if (inp.isEmpty()) break;
            double[] prev = inp.get(inp.size() - 1);
            for (double[] cur : inp) {
                boolean curIn = cross(a, b, cur) >= 0, prevIn = cross(a, b, prev) >= 0;
                if (curIn) {
                    if (!prevIn) out.add(intersect(a, b, prev, cur));
                    out.add(cur);
                } else if (prevIn) {
                    out.add(intersect(a, b, prev, cur));
                }
                prev = cur;
            }
        }
        return out.toArray(new double[0][]);
    }

    private static double cross(double[] a, double[] b, double[] p) {
        return (b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0]);
    }

    private static double[] intersect(double[] a, double[] b, double[] p, double[] q) {
        double dx = b[0] - a[0], dz = b[1] - a[1];
        double ex = q[0] - p[0], ez = q[1] - p[1];
        double den = dx * ez - dz * ex;
        double t = ((p[0] - a[0]) * ez - (p[1] - a[1]) * ex) / den;
        return new double[]{a[0] + t * dx, a[1] + t * dz};
    }

    private static double polygonArea(double[][] poly) {
        if (poly.length < 3) return 0;
        double sum = 0;
        for (int i = 0; i < poly.length; i++) {
            double[] p = poly[i], q = poly[(i + 1) % poly.length];
            sum += p[0] * q[1] - q[0] * p[1];
        }
        return Math.abs(sum) * 0.5;
    }

    /** A413: Shared probe budget exhausts once across pier feet + abutment columns. */
    static void a413_sharedProbeBudget() {
        // 102 pier stations × 5×2 feet = 1020 columns; BOTH abut add more → >1024 on one budget.
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.WALL, 5, 2, 0, 7, 2, 1, CAP, POST, false);
        var d = bridge(SLAB, support, abut(AbutmentPlacement.BOTH, 7, 2), 103, 800);
        reject("terrain_budget", () -> make(d));
        // Reads: seed near READ_LIMIT then abut append on shared budget.
        var site = new LandSite();
        var simple = bridge(SLAB, null, abut(AbutmentPlacement.START, 7, 2), 1, 32);
        var foot = BridgeAbutments.prepare(simple, Set.of(), List.of());
        var palette = BridgePlanner.materials(simple, site);
        var writes = new ArrayList<Write>();
        var budget = new ProbeBudget().seed(ProbeBudget.READ_LIMIT - 3, 0);
        reject("terrain_budget", () -> BridgeAbutments.append(simple, foot, site, palette, writes, Set.of(), budget));
    }

    /** A414: Canvas outline end position matches formal Footprint / Layout abutments. */
    static void a414_outlineFormalConsistent() {
        var d = bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, 5), 1, 40);
        var layout = BridgePlanner.prepare(d);
        check(layout.abutments() != null);
        var outlines = BridgeAbutments.outlineRects(d);
        check(outlines.size() == 2);
        for (var o : outlines) {
            Set<Cell> formal = "START".equals(o.label()) ? layout.abutments().start() : layout.abutments().end();
            Set<Cell> fromOutline = positiveArea(minX(o.polygon()), minZ(o.polygon()),
                maxX(o.polygon()), maxZ(o.polygon()));
            check(formal.equals(fromOutline));
        }
        var p = layout.finish(key(d), JOB, new LandSite());
        check(p.terrain().abutments().startCells().equals(layout.abutments().start()));
        check(p.terrain().abutments().endCells().equals(layout.abutments().end()));
    }

    /** A415: Golden diagonal (0,0)→(30,40) START depth 1 width 7 → 17 cells, excludes (−3,3). */
    static void a415_diagonalGolden17() {
        var d = path(bridge(SLAB, null, abut(AbutmentPlacement.START, 7, 1), 1, 50), 0, 0, 30, 40);
        var p = make(d);
        Set<Cell> start = p.terrain().abutments().startCells();
        check(start.size() == 17);
        check(!start.contains(new Cell(-3, 3)));
        check(start.equals(clipEndCells(d, true, 7, 1)));
    }

    /** A416: Deck width 8 × abutment widths 1–8 — transverse span equals setting. */
    static void a416_lateralParitySnap() {
        for (int w = 1; w <= 8; w++) {
            var d = deckBridge(8, abut(AbutmentPlacement.START, w, 2), 0, 0, 40, 0);
            var p = make(d);
            Set<Cell> cells = p.terrain().abutments().startCells();
            check(alongSpan(cells, true) == w); // along X path → transverse is Z
            check(alongSpan(cells, false) == 2);
            var outline = SlabPlanner.endOutline(d, true, w, 2);
            check(positiveArea(minX(outline), minZ(outline), maxX(outline), maxZ(outline)).equals(cells));
        }
    }

    /** A417: Orthogonal X/Z, reverse, negative/fractional ends — exact occupancy. */
    static void a417_orthogonalExactOccupancy() {
        record Case(double x, double z, double u, double v, int depth, int width, boolean integerEnds) {}
        for (Case c : List.of(
            new Case(0, 0, 32, 0, 3, 7, true),
            new Case(0, 0, 0, 32, 4, 5, true),
            new Case(32, 0, 0, 0, 3, 7, true),
            new Case(-10.25, 2, 22.25, 2, 3, 7, false),
            new Case(5, -8.5, 5, 24.5, 2, 6, false)
        )) {
            var d = deckBridge(Math.max(8, c.width), abut(AbutmentPlacement.BOTH, c.width, c.depth),
                c.x, c.z, c.u, c.v);
            var p = make(d);
            boolean alongZ = d.alignment().x1() == d.alignment().x2();
            boolean swap = d.alignment().x1() > d.alignment().x2()
                || (d.alignment().x1() == d.alignment().x2() && d.alignment().z1() > d.alignment().z2());
            if (c.integerEnds) {
                check(alongSpan(p.terrain().abutments().startCells(), alongZ) == c.depth);
                check(alongSpan(p.terrain().abutments().endCells(), alongZ) == c.depth);
            }
            check(alongSpan(p.terrain().abutments().startCells(), !alongZ) == c.width);
            check(alongSpan(p.terrain().abutments().endCells(), !alongZ) == c.width);
            var startPoly = SlabPlanner.endOutline(d, !swap, c.width, c.depth);
            var endPoly = SlabPlanner.endOutline(d, swap, c.width, c.depth);
            check(p.terrain().abutments().startCells().equals(
                positiveArea(minX(startPoly), minZ(startPoly), maxX(startPoly), maxZ(startPoly))));
            check(p.terrain().abutments().endCells().equals(
                positiveArea(minX(endPoly), minZ(endPoly), maxX(endPoly), maxZ(endPoly))));
        }
    }

    /** A418: Multi-quadrant / angle / depth / width vs clip oracle. */
    static void a418_diagonalClipOracle() {
        record Case(double x, double z, double u, double v, int width, int depth) {}
        for (Case c : List.of(
            new Case(0, 0, 30, 40, 7, 1),
            new Case(0, 0, -30, 40, 5, 2),
            new Case(0, 0, 40, -30, 7, 3),
            new Case(10, -5, 50, 35, 6, 2),
            new Case(-20, -20, 10, 20, 7, 4)
        )) {
            var d = path(bridge(SLAB, null, abut(AbutmentPlacement.BOTH, c.width, c.depth), 1, 80),
                c.x, c.z, c.u, c.v);
            var p = make(d);
            boolean swap = d.alignment().x1() > d.alignment().x2()
                || (d.alignment().x1() == d.alignment().x2() && d.alignment().z1() > d.alignment().z2());
            check(p.terrain().abutments().startCells().equals(clipEndCells(d, !swap, c.width, c.depth)));
            check(p.terrain().abutments().endCells().equals(clipEndCells(d, swap, c.width, c.depth)));
        }
    }

    /** A419: Large translation, BOTH reverse, outline↔Footprint consistency. */
    static void a419_translateReverseOutline() {
        var base = path(bridge(SLAB, null, abut(AbutmentPlacement.BOTH, 7, 3), 1, 40), 1000, -500, 1030, -460);
        var rev = path(base, 1030, -460, 1000, -500);
        var pf = make(base);
        var pr = make(rev);
        check(new HashSet<>(pf.terrain().abutments().ground().keySet())
            .equals(new HashSet<>(pr.terrain().abutments().ground().keySet())));
        var layout = BridgePlanner.prepare(base);
        for (var o : BridgeAbutments.outlineRects(base)) {
            Set<Cell> formal = "START".equals(o.label()) ? layout.abutments().start() : layout.abutments().end();
            boolean swap = base.alignment().x1() > base.alignment().x2()
                || (base.alignment().x1() == base.alignment().x2() && base.alignment().z1() > base.alignment().z2());
            boolean atStart = "START".equals(o.label()) ? !swap : swap;
            check(formal.equals(clipEndCells(base, atStart, 7, 3)));
        }
    }

    /** A420: Mixed pier/cap/abutment delayed construct unchanged (strengthens A401). */
    static void a420_mixedConstructUnchanged() {
        a401_mixedDelayedBuild();
        var site = new LandSite();
        site.height = c -> 44 + Math.floorMod(c.x() + 2 * c.z(), 6);
        var p = make(bridge(BOX, pier(Pier.SINGLE), abut(AbutmentPlacement.BOTH, 11, 2), 2, 48), site);
        check(count(p, ABUT) > 0 && count(p, POST) > 0 && count(p, CAP) > 0);
        a403_uniqueWaveMembership(p);
        check(p.terrain().abutments().blocks() > 0);
    }

    public static void main(String[] args) throws Exception {
        a381_disabledUnchanged(); System.out.println("A381 passed");
        a382_slabBoth(); System.out.println("A382 passed");
        a383_boxBearing(); System.out.println("A383 passed");
        a384_twinBothGirders(); System.out.println("A384 passed");
        a385_startOnly(); System.out.println("A385 passed");
        a386_endOnly(); System.out.println("A386 passed");
        a387_reverse(); System.out.println("A387 passed");
        a388_diagonal(); System.out.println("A388 passed");
        a389_fractional(); System.out.println("A389 passed");
        a390_variableHeights(); System.out.println("A390 passed");
        a391_overlap(); System.out.println("A391 passed");
        a392_water(); System.out.println("A392 passed");
        a393_protected(); System.out.println("A393 passed");
        a394_chunkDepthBudget(); System.out.println("A394 passed");
        a395_store(); System.out.println("A395 passed");
        a396_previewEqualsConstruct(); System.out.println("A396 passed");
        a397_buildUndoRedo(); System.out.println("A397 passed");
        a398_partialHistoryIndices(); System.out.println("A398 passed");
        a399_bodyLayerYBounded(); System.out.println("A399 passed");
        a400_upperNotInAbutWaves(); System.out.println("A400 passed");
        a401_mixedDelayedBuild(); System.out.println("A401 passed");
        a402_variableWaveComplete(); System.out.println("A402 passed");
        a403_uniqueWaveMembership(); System.out.println("A403 passed");
        a404_oddEvenDepth(); System.out.println("A404 passed");
        a405_fractionalEnds(); System.out.println("A405 passed");
        a406_twinMissingContact(); System.out.println("A406 passed");
        a407_bothReverseEqual(); System.out.println("A407 passed");
        a408_outlineLocal(); System.out.println("A408 passed");
        a409_fullDelayedHistory(); System.out.println("A409 passed");
        a410_partialCommandHistory(); System.out.println("A410 passed");
        a411_orthogonalFloatCounterexamples(); System.out.println("A411 passed");
        a412_diagonalEndExact(); System.out.println("A412 passed");
        a413_sharedProbeBudget(); System.out.println("A413 passed");
        a414_outlineFormalConsistent(); System.out.println("A414 passed");
        a415_diagonalGolden17(); System.out.println("A415 passed");
        a416_lateralParitySnap(); System.out.println("A416 passed");
        a417_orthogonalExactOccupancy(); System.out.println("A417 passed");
        a418_diagonalClipOracle(); System.out.println("A418 passed");
        a419_translateReverseOutline(); System.out.println("A419 passed");
        a420_mixedConstructUnchanged(); System.out.println("A420 passed");
    }
}
