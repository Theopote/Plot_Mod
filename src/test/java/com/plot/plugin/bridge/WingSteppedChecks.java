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
import java.util.function.ToIntFunction;
import net.minecraft.util.math.BlockPos;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.*;

/** Phase 1.3A.2 wing / stepped abutment regressions (W421–W444). */
final class WingSteppedChecks {
    private static final String ABUT = "minecraft:cobblestone";
    private static final String CAP = "minecraft:red_concrete", POST = "minecraft:oak_planks";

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

    private static AbutmentSpec straight(AbutmentPlacement place, int width, int depth) {
        return new AbutmentSpec(place, AbutmentType.STRAIGHT_WALL, width, depth, ABUT);
    }

    private static AbutmentSpec wing(AbutmentPlacement place, int width, int depth, WingSpec w) {
        return new AbutmentSpec(place, AbutmentType.WING_WALL, width, depth, ABUT, w, null);
    }

    private static AbutmentSpec stepped(AbutmentPlacement place, int width, int depth, StepSpec s) {
        return new AbutmentSpec(place, AbutmentType.STEPPED, width, depth, ABUT, null, s);
    }

    private static SupportSpec pier() {
        return new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 3, 2, 0, 7, 2, 1, CAP, POST, false);
    }

    private static Design bridge(AbutmentSpec abutment, double length) {
        var s = PRESETS.get(SLAB);
        int width = Math.max((int) Math.round(s.width()), abutment.width());
        var section = new Section(s.structure(), 1, width, s.thickness(), s.materials(),
            null, null, null, abutment);
        return BASE.edit("wing", new Alignment(Space.WORLD_XZ, 0, 0, length, 0), 64, section);
    }

    private static Design deckBridge(int deckWidth, AbutmentSpec abutment, double length) {
        var s = PRESETS.get(SLAB);
        var section = new Section(s.structure(), 1, deckWidth, s.thickness(), s.materials(),
            null, null, null, abutment);
        return BASE.edit("wing", new Alignment(Space.WORLD_XZ, 0, 0, length, 0), 64, section);
    }

    private static Design bridgeBox(AbutmentSpec abutment, SupportSpec support, int spans, double length) {
        var s = PRESETS.get(BOX);
        int width = Math.max((int) Math.round(s.width()), abutment.width());
        var section = new Section(s.structure(), spans, width, s.thickness(), s.materials(),
            s.box(), null, support, abutment);
        return BASE.edit("wing", new Alignment(Space.WORLD_XZ, 0, 0, length, 0), 64, section);
    }

    private static Design path(Design d, double x, double z, double u, double v) {
        return d.edit(d.name(), new Alignment(Space.WORLD_XZ, x, z, u, v), 64, d.section());
    }

    private static int alongSpan(Set<Cell> cells, boolean alongZ) {
        check(!cells.isEmpty());
        IntSummaryStatistics s = cells.stream()
            .mapToInt(c -> alongZ ? c.z() : c.x()).summaryStatistics();
        return s.getMax() - s.getMin() + 1;
    }

    private static boolean touches(Cell c, Set<Cell> body) {
        return body.contains(c)
            || body.contains(new Cell(c.x() - 1, c.z())) || body.contains(new Cell(c.x() + 1, c.z()))
            || body.contains(new Cell(c.x(), c.z() - 1)) || body.contains(new Cell(c.x(), c.z() + 1));
    }

    private static void requireFullyConnected(Set<Cell> body, Set<Cell> wingOnly) {
        if (wingOnly.isEmpty()) return;
        var visited = new HashSet<Cell>();
        var q = new ArrayDeque<Cell>();
        for (Cell c : wingOnly) if (touches(c, body) && visited.add(c)) q.add(c);
        check(!q.isEmpty());
        while (!q.isEmpty()) {
            Cell c = q.removeFirst();
            for (Cell n : List.of(new Cell(c.x() - 1, c.z()), new Cell(c.x() + 1, c.z()),
                new Cell(c.x(), c.z() - 1), new Cell(c.x(), c.z() + 1)))
                if (wingOnly.contains(n) && visited.add(n)) q.add(n);
        }
        check(visited.containsAll(wingOnly));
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

    private static void drain(BridgeBuild job, BlockPlacementScheduler queue) {
        for (int i = 0; i < 2500 && (queue.isBusy() || job.running()); i++) queue.tickForTest();
    }

    /** W421: Straight-wall legacy JSON + formal cells unchanged vs prior. */
    static void w421_straightLegacyUnchanged() throws Exception {
        var store = new BridgeStore(Files.createTempDirectory("wing"), "id", "old.plot");
        var project = store.load().add(bridge(straight(AbutmentPlacement.BOTH, 7, 2), 32).copy("s"));
        store.save(project);
        var loaded = store.load();
        check(loaded.equals(project));
        var d = loaded.bridges().iterator().next();
        check(d.section().abutment().type() == AbutmentType.STRAIGHT_WALL);
        check(d.section().abutment().wing() == null && d.section().abutment().step() == null);
        var p = make(d);
        check(p.terrain().abutments().tops().values().stream().allMatch(t -> t == p.terrain().abutments().top()));
        AbutmentChecks.a415_diagonalGolden17();
        AbutmentChecks.a416_lateralParitySnap();
    }

    /** W422: Type switch + wing/step persistence. */
    static void w422_typePersist() throws Exception {
        var store = new BridgeStore(Files.createTempDirectory("wing2"), "id", "w.plot");
        var w = wing(AbutmentPlacement.START, 7, 2, new WingSpec(6, 30, 1));
        var s = stepped(AbutmentPlacement.END, 7, 2, new StepSpec(2, 3, 2));
        var project = store.load().add(bridge(w, 40).copy("w")).add(bridge(s, 40).copy("s"));
        store.save(project);
        var loaded = store.load();
        var dw = loaded.bridges().stream().filter(b -> b.name().equals("w")).findFirst().orElseThrow();
        var ds = loaded.bridges().stream().filter(b -> b.name().equals("s")).findFirst().orElseThrow();
        check(dw.section().abutment().wing().length() == 6);
        check(ds.section().abutment().step().count() == 2);
        reject("abutment_type", () -> new AbutmentSpec(AbutmentPlacement.START, AbutmentType.STRAIGHT_WALL,
            7, 2, ABUT, WingSpec.DEFAULTS, null));
    }

    /** W423: 0° wings extend parallel landward; orthogonal thickness == setting. */
    static void w423_zeroAngleWing() {
        var d = deckBridge(8, wing(AbutmentPlacement.START, 8, 2, new WingSpec(4, 0, 1)), 40);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        check(foot.start().size() > foot.bodyStart().size());
        check(foot.start().stream().anyMatch(c -> c.x() < 0));
        Set<Cell> wingOnly = new HashSet<>(foot.start());
        wingOnly.removeAll(foot.bodyStart());
        IntSummaryStatistics leftZ = wingOnly.stream().filter(c -> c.z() > 0).mapToInt(Cell::z).summaryStatistics();
        IntSummaryStatistics rightZ = wingOnly.stream().filter(c -> c.z() < 0).mapToInt(Cell::z).summaryStatistics();
        check(leftZ.getCount() > 0 && rightZ.getCount() > 0);
        check(leftZ.getMax() - leftZ.getMin() + 1 == 1);
        check(rightZ.getMax() - rightZ.getMin() + 1 == 1);
        check(alongSpan(wingOnly, false) >= 4); // length reach landward
        check(make(d).terrain().abutments().blocks() > 0);
        check(wingOnly.equals(clipWingCells(d, true, new WingSpec(4, 0, 1))));
    }

    /** W424: Flared wings on diagonal vs independent clip oracle. */
    static void w424_angledWingGeometry() {
        var d0 = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(6, 0, 1)), 48);
        var d30 = path(bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(6, 30, 1)), 50), 0, 0, 30, 40);
        var a = BridgeAbutments.prepare(d0, Set.of(), List.of()).start();
        var foot = BridgeAbutments.prepare(d30, Set.of(), List.of());
        var b = foot.start();
        check(!a.equals(b));
        Set<Cell> wingOnly = new HashSet<>(b);
        wingOnly.removeAll(foot.bodyStart());
        check(!wingOnly.isEmpty());
        check(wingOnly.equals(clipWingCells(d30, true, new WingSpec(6, 30, 1))));
        check(make(d30).terrain().abutments().blocks() > 0);
    }

    /** W425: Left/right wings fully 4-neighbor-connect to body (both sides). */
    static void w425_wingMirrorConnect() {
        var d = bridge(wing(AbutmentPlacement.START, 7, 3, new WingSpec(5, 20, 1)), 48);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        Set<Cell> wingOnly = new HashSet<>(foot.start());
        wingOnly.removeAll(foot.bodyStart());
        check(!wingOnly.isEmpty());
        // Split by which outer edge is nearer (Z for path along X).
        IntSummaryStatistics zs = wingOnly.stream().mapToInt(Cell::z).summaryStatistics();
        double mid = (zs.getMin() + zs.getMax()) / 2.0;
        Set<Cell> left = new HashSet<>(), right = new HashSet<>();
        for (Cell c : wingOnly) {
            if (c.z() >= mid) left.add(c); else right.add(c);
        }
        requireFullyConnected(foot.bodyStart(), left);
        requireFullyConnected(foot.bodyStart(), right);
    }

    /** W426: Wings do not solid-fill the landward fan between arms. */
    static void w426_noMidFill() {
        var d = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(8, 45, 1)), 48);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        Set<Cell> wingOnly = new HashSet<>(foot.start());
        wingOnly.removeAll(foot.bodyStart());
        check(wingOnly.size() < 8 * 7);
        // Shared cells away from body are forbidden (production already rejects).
        check(make(d).terrain().abutments().blocks() > 0);
    }

    /** W427: START/END reverse — physical landward ends flip with path reverse. */
    static void w427_wingReverseEnds() {
        var fwd = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(4, 15, 1)), 40);
        var rev = path(fwd, 40, 0, 0, 0);
        var ff = BridgeAbutments.prepare(fwd, Set.of(), List.of());
        var rf = BridgeAbutments.prepare(rev, Set.of(), List.of());
        check(!ff.start().isEmpty() && ff.end().isEmpty());
        check(!rf.start().isEmpty() && rf.end().isEmpty());
        // User START placement follows (x1,z1): reverse path still places at geometric start of alignment.
        check(ff.start().stream().anyMatch(c -> c.x() < 0));
        check(rf.start().stream().anyMatch(c -> c.x() > 40));
        var pf = make(fwd);
        var pr = make(rev);
        check(!pf.terrain().abutments().startCells().isEmpty());
        check(pf.terrain().abutments().endCells().isEmpty());
        check(!pr.terrain().abutments().startCells().isEmpty());
        check(pr.terrain().abutments().endCells().isEmpty());
    }

    /** W428: BOTH wing reverse → identical full write / abutment cell sets. */
    static void w428_wingBothReverse() {
        var fwd = bridge(wing(AbutmentPlacement.BOTH, 7, 2, new WingSpec(4, 10, 1)), 48);
        var rev = path(fwd, 48, 0, 0, 0);
        var pf = make(fwd);
        var pr = make(rev);
        check(new HashSet<>(pf.terrain().abutments().ground().keySet())
            .equals(new HashSet<>(pr.terrain().abutments().ground().keySet())));
        check(new HashSet<>(pf.writes()).equals(new HashSet<>(pr.writes())));
    }

    /** W429: Stepped tops Ti = T0 − i×rise; per-step XYZ span + topY. */
    static void w429_stepTops() {
        var d = bridge(stepped(AbutmentPlacement.START, 7, 2, new StepSpec(3, 3, 2)), 48);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        int t0 = foot.bearingTop();
        Set<Cell> body = foot.bodyStart();
        for (Cell c : body) check(foot.targetTop().get(c) == t0);
        int bodyW = alongSpan(body, true);
        for (int i = 1; i <= 3; i++) {
            Set<Cell> band = new HashSet<>();
            SlabPlanner.stepBand(d, true, 7, 3, i, (z, start, end) -> {
                for (int x = start; x < end; x++) band.add(new Cell(x, z));
            });
            check(alongSpan(band, true) == bodyW);
            for (Cell c : band) {
                if (body.contains(c)) continue;
                check(foot.start().contains(c));
                check(foot.targetTop().get(c) == t0 - i * 2);
            }
        }
        Set<Cell> ext = new HashSet<>(foot.start());
        ext.removeAll(body);
        check(!ext.isEmpty());
        var p = make(d);
        for (Cell c : ext) check(p.terrain().abutments().columnTop(c) < t0);
    }

    /** W430: Forced high-ground reject — no floating steps. */
    static void w430_stepNoFloat() {
        var site = new LandSite();
        site.height = c -> 62; // above bearing top → blocked
        var d = bridge(stepped(AbutmentPlacement.START, 7, 2, new StepSpec(2, 3, 2)), 40);
        reject("pier_blocked", () -> make(d, site));
        var ok = make(d, new LandSite());
        for (var e : ok.terrain().abutments().ground().entrySet())
            check(e.getValue().y() < ok.terrain().abutments().columnTop(e.getKey()));
    }

    /** W431: Deck/girder writes are not classified as abutment body. */
    static void w431_occupancyNotDeck() {
        var d = bridgeBox(stepped(AbutmentPlacement.BOTH, 11, 2, new StepSpec(2, 2, 2)), null, 1, 40);
        var p = make(d);
        var abut = p.terrain().abutments();
        for (Write w : p.writes()) {
            if (abut.abutmentLayer(w) > 0) check(ABUT.equals(w.state()));
            if (w.y() >= abut.top() && !ABUT.equals(w.state()))
                check(abut.abutmentLayer(w) < 0);
        }
    }

    /** W432: Unique wave membership with varying column tops. */
    static void w432_waveUniqueness() {
        var d = bridgeBox(stepped(AbutmentPlacement.BOTH, 11, 2, new StepSpec(2, 3, 2)), pier(), 2, 48);
        var p = make(d);
        var waves = BridgeSupports.waves(p);
        int[] seen = new int[p.writes().size()];
        for (var wave : waves) for (int i : wave) seen[i]++;
        for (int n : seen) check(n == 1);
    }

    /** W433: Pier + stepped abut collision / shared budget exhaust. */
    static void w433_mixedPierBudget() {
        var ok = bridgeBox(stepped(AbutmentPlacement.BOTH, 11, 2, new StepSpec(1, 2, 2)), pier(), 2, 56);
        check(make(ok).terrain().abutments().blocks() > 0);
        var collide = bridgeBox(stepped(AbutmentPlacement.BOTH, 11, 20, new StepSpec(1, 2, 1)), pier(), 2, 40);
        reject("pier_overlap", () -> make(collide));
        // Shared probe budget: seed near READ_LIMIT then abut append.
        var simple = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(4, 0, 1)), 32);
        var foot = BridgeAbutments.prepare(simple, Set.of(), List.of());
        var site = new LandSite();
        var palette = BridgePlanner.materials(simple, site);
        var writes = new ArrayList<Write>();
        var budget = new ProbeBudget().seed(ProbeBudget.READ_LIMIT - 3, 0);
        reject("terrain_budget", () -> BridgeAbutments.append(simple, foot, site, palette, writes, Set.of(), budget));
    }

    /** W434: Fluid / protected / UNAVAILABLE chunk reject for wings. */
    static void w434_rejects() {
        var d = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(4, 0, 1)), 40);
        var water = new LandSite();
        water.overlay = (c, y) -> y == 50 ? Sample.of(Kind.WATER_SOURCE, "minecraft:water") : null;
        reject("pier_water", () -> make(d, water));
        var prot = new LandSite();
        prot.overlay = (c, y) -> y == 55 ? Sample.of(Kind.PROTECTED, "minecraft:bedrock") : null;
        reject("pier_blocked", () -> make(d, prot));
        var chunk = new LandSite();
        chunk.overlay = (c, y) -> Sample.of(Kind.UNAVAILABLE, "minecraft:void_air");
        reject("chunk", () -> make(d, chunk));
    }

    /** W435: Real BridgePreview + isolated Ghost vs plan writes. */
    static void w435_ghostEqualsConstruct() {
        var d = bridge(wing(AbutmentPlacement.BOTH, 7, 2, new WingSpec(4, 15, 1)), 40);
        var site = new LandSite();
        var plan = make(d, site);
        check(plan.writes().equals(make(d, site).writes()));
        var ghosts = com.plot.infrastructure.event.block.GhostBlockManager.createIsolatedForTest();
        var preview = new BridgePreview(ghosts);
        var token = preview.begin();
        var ghostPlan = BridgePlanner.plan(d, key(d), token, site);
        var bound = ghostPlan.terrain().bind(key(d));
        preview.publish(ghostPlan, bound);
        check(preview.require(bound) == ghostPlan);
        var visible = new HashMap<BlockPos, String>();
        for (var g : ghosts.getVisibleGhostBlocks(com.plot.api.world.GhostBlockOwners.BRIDGE)) {
            var p = g.getPosition();
            visible.put(new BlockPos((int) p.x, (int) g.getHeight(), (int) p.y), g.getBlockType());
        }
        check(visible.size() == ghostPlan.writes().size());
        for (var w : ghostPlan.writes())
            check(w.state().equals(visible.get(new BlockPos(w.x(), w.y(), w.z()))));
    }

    private static class Lag {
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
        Looking look = (cell, y) -> {
            String value = blocks.getOrDefault(new BlockPos(cell.x(), y, cell.z()), "minecraft:air");
            return value.equals("minecraft:air") ? null : value;
        };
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
            public boolean structureIntact() { return p.terrain().structureIntact(site, look); }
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

    /** W436: Wing lag build / undo / redo — full world equality after undo. */
    static void w436_wingLagHistory() {
        var site = new LandSite();
        var d = bridge(wing(AbutmentPlacement.BOTH, 7, 2, new WingSpec(4, 10, 1)), 40);
        var p = make(d, site);
        var blocks = new HashMap<BlockPos, String>();
        var lag = new Lag(3);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            lag.sent.put(pos, value);
            lag.readyAt.put(pos, lag.clock + lag.lag);
            return true;
        });
        var job = new BridgeBuild(queue, lagAccess(p, site, blocks, lag), p.key(), "w436");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        lagDrain(job, queue, lag, blocks);
        check(job.result().isFullSuccess());
        Map<BlockPos, String> built = new HashMap<>(blocks);
        check(built.size() == p.writes().size());
        history.getFirst().undo();
        lagDrain(job, queue, lag, blocks);
        check(blocks.values().stream().allMatch("minecraft:air"::equals));
        check(blocks.keySet().equals(built.keySet()));
        history.getFirst().redo();
        lagDrain(job, queue, lag, blocks);
        check(blocks.equals(built));
    }

    /** W437: Stepped lag build / undo / redo — full world equality. */
    static void w437_stepLagHistory() {
        var site = new LandSite();
        var d = bridge(stepped(AbutmentPlacement.START, 7, 2, new StepSpec(2, 3, 2)), 40);
        var p = make(d, site);
        var blocks = new HashMap<BlockPos, String>();
        var lag = new Lag(3);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            lag.sent.put(pos, value);
            lag.readyAt.put(pos, lag.clock + lag.lag);
            return true;
        });
        var job = new BridgeBuild(queue, lagAccess(p, site, blocks, lag), p.key(), "w437");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        lagDrain(job, queue, lag, blocks);
        check(job.result().isFullSuccess() && count(p, ABUT) > 0);
        Map<BlockPos, String> built = new HashMap<>(blocks);
        history.getFirst().undo();
        lagDrain(job, queue, lag, blocks);
        check(blocks.values().stream().allMatch("minecraft:air"::equals));
        history.getFirst().redo();
        lagDrain(job, queue, lag, blocks);
        check(blocks.equals(built) && job.result().isFullSuccess());
    }

    /** W438: CommandService true partial redo with stepped abutments. */
    static void w438_commandServicePartial() {
        var history = com.plot.core.context.ApplicationContext.getInstance().getCommandService();
        history.clear();
        var site = new LandSite();
        var d = bridgeBox(stepped(AbutmentPlacement.BOTH, 11, 2, new StepSpec(1, 2, 2)), pier(), 2, 48);
        var p = make(d, site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        Looking look = (cell, y) -> {
            String value = blocks.getOrDefault(new BlockPos(cell.x(), y, cell.z()), "minecraft:air");
            return value.equals("minecraft:air") ? null : value;
        };
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return before(pos).equals(state); }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (upcoming.isEmpty()) return true;
                int y = upcoming.getFirst().pos().getY();
                var cell = new Cell(upcoming.getFirst().pos().getX(), upcoming.getFirst().pos().getZ());
                if (p.terrain().abutments().containsBody(cell, y)) return true;
                if (y < p.terrain().layout().bottom()) return true;
                return y >= p.terrain().layout().top()
                    ? p.terrain().structureIntact(site, look)
                    : p.terrain().supportsIntact(site, look);
            }
            public boolean structureIntact() { return p.terrain().structureIntact(site, look); }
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
        }, p.key(), "w438");
        job.startOwned(p, JOB, history);
        drain(job, queue);
        check(job.result().isFullSuccess() && history.size() == 1);
        Map<BlockPos, String> full = new HashMap<>(blocks);
        check(history.undo() && history.replayPending());
        drain(job, queue);
        check(!history.replayPending() && history.getCurrentIndex() == -1);
        check(blocks.values().stream().allMatch("minecraft:air"::equals));
        // True partial: keep abut/pier shafts, clear only deck/girder (y >= layout.top).
        for (Write w : p.writes()) {
            if (w.y() >= p.terrain().layout().top())
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air");
            else
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        check(history.redo() && history.replayPending());
        drain(job, queue);
        check(!history.replayPending() && history.getCurrentIndex() == 0);
        check(blocks.equals(full));
    }

    /** W439: Step transverse span == body width (deck 8 / abut 7 → 7==7). */
    static void w439_stepWidthMatchesBody() {
        var d = deckBridge(8, stepped(AbutmentPlacement.START, 7, 2, new StepSpec(2, 3, 2)), 40);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        check(alongSpan(foot.bodyStart(), true) == 7);
        Set<Cell> steps = new HashSet<>(foot.start());
        steps.removeAll(foot.bodyStart());
        check(alongSpan(steps, true) == 7);
        int t0 = foot.bearingTop();
        for (Cell c : steps) {
            int top = foot.targetTop().get(c);
            check(top == t0 - 2 || top == t0 - 4);
        }
    }

    /** W440: Wing 0° orthogonal thickness == 1 (not 2). */
    static void w440_wingZeroThicknessOne() {
        var d = deckBridge(8, wing(AbutmentPlacement.START, 8, 2, new WingSpec(5, 0, 1)), 40);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        Set<Cell> wingOnly = new HashSet<>(foot.start());
        wingOnly.removeAll(foot.bodyStart());
        // Two arms; each has thickness 1 — overall Z span may be body edges only.
        IntSummaryStatistics leftZ = wingOnly.stream().filter(c -> c.z() > 0).mapToInt(Cell::z).summaryStatistics();
        IntSummaryStatistics rightZ = wingOnly.stream().filter(c -> c.z() < 0).mapToInt(Cell::z).summaryStatistics();
        check(leftZ.getCount() > 0 && rightZ.getCount() > 0);
        check(leftZ.getMax() - leftZ.getMin() + 1 == 1);
        check(rightZ.getMax() - rightZ.getMin() + 1 == 1);
    }

    /** W441: EndFrame parity — wings/steps/outlines share landward corners. */
    static void w441_endFrameParity() {
        var d = deckBridge(8, wing(AbutmentPlacement.START, 7, 2, new WingSpec(4, 0, 1)), 40);
        int bearing = (int) (d.elevation() - d.section().thickness() - d.section().girderHeight());
        var frame = BridgeAbutments.endFrame(d, true, bearing);
        var outline = SlabPlanner.endOutline(d, true, 7, 2);
        check(frame.landLeft().equals(outline[0]) || frame.landLeft().equals(outline[3]));
        check(frame.landRight().equals(outline[0]) || frame.landRight().equals(outline[3]));
        check(Math.abs(frame.halfWidth() * 2 - 7) < 1e-9);
        var labels = BridgeAbutments.outlineRects(d).stream().map(BridgeAbutments.Outline::label).distinct().toList();
        check(labels.equals(List.of("START")));
    }

    /** W442: Orthogonal + diagonal + multi-quadrant wing clip vs independent oracle. */
    static void w442_wingClipNeighbor() {
        for (var c : List.of(
            new double[]{0, 0, 40, 0, 0},
            new double[]{0, 0, 30, 40, 15},
            new double[]{0, 0, -30, 40, 30},
            new double[]{10, -8, 50, -8, 0}
        )) {
            var wing = new WingSpec(4, c[4], 1);
            var d = path(deckBridge(8, wing(AbutmentPlacement.START, 7, 2, wing), 50),
                c[0], c[1], c[2], c[3]);
            boolean swap = d.alignment().x1() > d.alignment().x2()
                || (d.alignment().x1() == d.alignment().x2() && d.alignment().z1() > d.alignment().z2());
            var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
            Set<Cell> wingOnly = new HashSet<>(foot.start());
            wingOnly.removeAll(foot.bodyStart());
            check(wingOnly.equals(clipWingCells(d, !swap, wing)));
            requireFullyConnected(foot.bodyStart(), wingOnly);
        }
    }

    /** W443: Step envelope vs independent oracle (orthogonal + diagonal). */
    static void w443_stepEnvelopeOracle() {
        var ortho = deckBridge(8, stepped(AbutmentPlacement.START, 7, 2, new StepSpec(2, 3, 2)), 40);
        var foot = BridgeAbutments.prepare(ortho, Set.of(), List.of());
        Set<Cell> steps = new HashSet<>(foot.start());
        steps.removeAll(foot.bodyStart());
        check(steps.equals(clipStepCells(ortho, true, new StepSpec(2, 3, 2))));
        var diag = path(deckBridge(8, stepped(AbutmentPlacement.START, 2, 1, new StepSpec(1, 2, 1)), 50),
            0, 0, 30, 40);
        var df = BridgeAbutments.prepare(diag, Set.of(), List.of());
        Set<Cell> ds = new HashSet<>(df.start());
        ds.removeAll(df.bodyStart());
        check(!ds.isEmpty());
        check(!ds.contains(new Cell(-3, -1)) && !ds.contains(new Cell(-3, -2)));
        check(ds.stream().noneMatch(c -> c.x() <= -3));
    }

    /** W444: Translate XYZ equality, BOTH reverse, canvas covers arm+band. */
    static void w444_translateReversePreview() {
        var base = deckBridge(8, wing(AbutmentPlacement.BOTH, 7, 2, new WingSpec(4, 10, 1)), 40);
        var moved = path(base, 100, -50, 140, -50);
        var origin = make(base);
        var shifted = make(moved);
        Set<Write> expect = new HashSet<>();
        for (Write w : origin.writes())
            expect.add(new Write(w.x() + 100, w.y(), w.z() - 50, w.state()));
        check(new HashSet<>(shifted.writes()).equals(expect));
        var rev = path(moved, 140, -50, 100, -50);
        check(new HashSet<>(make(moved).terrain().abutments().ground().keySet())
            .equals(new HashSet<>(make(rev).terrain().abutments().ground().keySet())));
        var outlines = BridgeAbutments.outlineRects(moved);
        check(outlines.stream().map(BridgeAbutments.Outline::label).distinct().toList()
            .equals(List.of("START", "END")));
        // Arm + band per side → at least 4 wing outlines for BOTH (2 ends × 2 sides × arm+band / labels shared)
        check(outlines.size() >= 2 + 8);
        AbutmentChecks.a415_diagonalGolden17();
        AbutmentChecks.a416_lateralParitySnap();
    }

    /** W445: Diagonal step rational golden — no X=-3 extras. */
    static void w445_diagonalStepRational() {
        var d = path(deckBridge(8, stepped(AbutmentPlacement.START, 2, 1, new StepSpec(1, 2, 2)), 50),
            0, 0, 30, 40);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        Set<Cell> steps = new HashSet<>(foot.start());
        steps.removeAll(foot.bodyStart());
        check(!steps.isEmpty());
        check(!steps.contains(new Cell(-3, -1)));
        check(!steps.contains(new Cell(-3, -2)));
        check(steps.stream().noneMatch(c -> c.x() <= -3));
        // Independent continuous outline must also stay at theoretical min X = -2.
        var outline = SlabPlanner.stepBandOutline(d, true, 2, 2, 1);
        double minX = Math.min(Math.min(outline[0].x(), outline[1].x()),
            Math.min(outline[2].x(), outline[3].x()));
        check(minX >= -2 - 1e-9);
    }

    /** W446: Wing connection band present in canvas outlines. */
    static void w446_wingBandOutline() {
        var d = deckBridge(8, wing(AbutmentPlacement.START, 8, 2, new WingSpec(5, 0, 1)), 40);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        Set<Cell> wingOnly = new HashSet<>(foot.start());
        wingOnly.removeAll(foot.bodyStart());
        check(wingOnly.equals(clipWingCells(d, true, new WingSpec(5, 0, 1))));
        var outlines = BridgeAbutments.outlineRects(d);
        check(outlines.stream().filter(o -> o.label().equals("START")).count() >= 5); // body + 2 arms + 2 bands
    }

    /** W447: Elevation rise response + L_view contains extensions. */
    static void w447_elevationRiseLayout() {
        var rise1 = deckBridge(8, stepped(AbutmentPlacement.BOTH, 7, 2, new StepSpec(3, 3, 1)), 40);
        var rise4 = deckBridge(8, stepped(AbutmentPlacement.BOTH, 7, 2, new StepSpec(3, 3, 4)), 40);
        var a = BridgePanel.elevationLayout(rise1, 200);
        var b = BridgePanel.elevationLayout(rise4, 200);
        check(a.eStart() == 9 && a.eEnd() == 9);
        check(a.deck0() > 0 && a.deck1() < 200);
        check(Math.abs(a.bridgePx() - b.bridgePx()) < 1e-3f); // same L_view geometry
        check(a.scale() == b.scale());
        // rise affects theory Y only — horizontal layout identical for same run/count.
        check(a.eStart() == b.eStart());
        float[] t1 = BridgePanel.stepElevationTops(3, 1, BridgePanel.REF_ABUT_HEIGHT, BridgePanel.ELEV_SPAN_PX);
        float[] t4 = BridgePanel.stepElevationTops(3, 4, BridgePanel.REF_ABUT_HEIGHT, BridgePanel.ELEV_SPAN_PX);
        check(t1.length == 3 && t4.length == 3);
        check(t1[0] < t4[0] && t1[2] < t4[2]); // rise changes tops
        check(t1[2] < BridgePanel.ELEV_SPAN_PX); // last step still has positive height
        check(Math.abs(t4[0] - 4 * BridgePanel.ELEV_SPAN_PX / BridgePanel.REF_ABUT_HEIGHT) < 1e-4f);
        // WingGeom projection: angled wing reach > L*cos(θ) for thickness flare at tip.
        var wingD = deckBridge(8, wing(AbutmentPlacement.START, 7, 2, new WingSpec(6, 30, 2)), 40);
        float reach = BridgePanel.extensionWorld(wingD, wingD.section().abutment(), true);
        float naive = (float) (6 * Math.cos(Math.toRadians(30)));
        check(reach >= naive - 1e-3f);
    }

    /** W448: True mid-build cancel — history records only successes. */
    static void w448_midBuildPartialHistory() {
        var site = new LandSite();
        var d = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(4, 0, 1)), 40);
        var p = make(d, site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        Looking look = (cell, y) -> {
            String value = blocks.getOrDefault(new BlockPos(cell.x(), y, cell.z()), "minecraft:air");
            return value.equals("minecraft:air") ? null : value;
        };
        var access = new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return before(pos).equals(state); }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) { return true; }
            public boolean structureIntact() { return p.terrain().structureIntact(site, look); }
            public boolean structureIntactFor(List<BlockWrite> scope) { return structureIntact(); }
            public void admitRedo(List<BlockWrite> remaining) {
                var writes = remaining.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                p.terrain().admit(site, look, writes);
            }
        };
        var job = new BridgeBuild(queue, access, p.key(), "w448");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        for (int i = 0; i < 50 && job.running() && blocks.size() < 6; i++) queue.tickForTest();
        check(blocks.size() > 0 && job.running());
        job.cancel();
        drain(job, queue);
        check(job.result() != null && job.result().cancelled());
        check(job.result().success() > 0 && job.result().success() < p.writes().size());
        check(history.size() == 1);
        Map<BlockPos, String> partial = new HashMap<>(blocks);
        history.getFirst().undo();
        drain(job, queue);
        check(blocks.values().stream().allMatch("minecraft:air"::equals));
        history.getFirst().redo();
        drain(job, queue);
        check(blocks.equals(partial));
        // CommandService mid-cancel path (owned history).
        var svc = com.plot.core.context.ApplicationContext.getInstance().getCommandService();
        svc.clear();
        var blocks2 = new HashMap<BlockPos, String>();
        var queue2 = new BlockPlacementScheduler();
        queue2.setBlockWriterForTest((pos, value) -> { blocks2.put(pos, value); return true; });
        Looking look2 = (cell, y) -> {
            String v = blocks2.getOrDefault(new BlockPos(cell.x(), y, cell.z()), "minecraft:air");
            return v.equals("minecraft:air") ? null : v;
        };
        var job2 = new BridgeBuild(queue2, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks2.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return before(pos).equals(state); }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look2);
            }
            public boolean stageReady(List<BlockWrite> upcoming) { return true; }
            public boolean structureIntact() { return p.terrain().structureIntact(site, look2); }
            public boolean structureIntactFor(List<BlockWrite> scope) { return structureIntact(); }
            public void admitRedo(List<BlockWrite> remaining) {
                var writes = remaining.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                p.terrain().admit(site, look2, writes);
            }
        }, p.key(), "w448c");
        job2.startOwned(p, JOB, svc);
        for (int i = 0; i < 50 && job2.running() && blocks2.size() < 6; i++) queue2.tickForTest();
        check(blocks2.size() > 0 && job2.running());
        Map<BlockPos, String> partial2 = new HashMap<>(blocks2);
        job2.cancel();
        drain(job2, queue2);
        check(job2.result().cancelled() && svc.size() == 1);
        check(job2.result().success() == partial2.size()
            || blocks2.equals(partial2)); // recorded successes == world at cancel
        int idx = svc.getCurrentIndex();
        check(svc.undo());
        drain(job2, queue2);
        check(svc.getCurrentIndex() < idx || svc.getCurrentIndex() == -1);
        check(blocks2.values().stream().allMatch("minecraft:air"::equals));
        check(svc.redo());
        drain(job2, queue2);
        check(svc.size() == 1);
        check(blocks2.equals(partial2));
    }

    // --- Independent clip oracle (Alignment + snap rules; not production EndFrame) ---

    private record RefFrame(SlabPlanner.Point landLeft, SlabPlanner.Point landRight,
                            double ox, double oz, double lx, double lz) {
        SlabPlanner.Point landCenter() {
            return new SlabPlanner.Point((landLeft.x() + landRight.x()) / 2, (landLeft.z() + landRight.z()) / 2);
        }
        double halfWidth() {
            return Math.hypot(landRight.x() - landLeft.x(), landRight.z() - landLeft.z()) / 2;
        }
    }

    /** Independent frame: endOutline snap + raw Alignment outward (not BridgeAbutments.endFrame). */
    private static RefFrame independentFrame(Design d, boolean atNormalizedStart) {
        AbutmentSpec spec = d.section().abutment();
        var poly = SlabPlanner.endOutline(d, atNormalizedStart, spec.width(), spec.depth());
        SlabPlanner.Point landLeft = atNormalizedStart ? poly[0] : poly[1];
        SlabPlanner.Point landRight = atNormalizedStart ? poly[3] : poly[2];
        Alignment a = d.alignment();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x0 = swap ? a.x2() : a.x1(), z0 = swap ? a.z2() : a.z1();
        double x1 = swap ? a.x1() : a.x2(), z1 = swap ? a.z1() : a.z2();
        double dx = x1 - x0, dz = z1 - z0, len = Math.hypot(dx, dz);
        double ox = atNormalizedStart ? -dx / len : dx / len;
        double oz = atNormalizedStart ? -dz / len : dz / len;
        double tx = landRight.x() - landLeft.x(), tz = landRight.z() - landLeft.z();
        double tlen = Math.hypot(tx, tz);
        double lx = tlen < 1e-9 ? -oz : tx / tlen, lz = tlen < 1e-9 ? ox : tz / tlen;
        return new RefFrame(landLeft, landRight, ox, oz, lx, lz);
    }

    private static Set<Cell> clipWingCells(Design d, boolean atNormalizedStart, WingSpec wing) {
        var frame = independentFrame(d, atNormalizedStart);
        Set<Cell> cells = new LinkedHashSet<>();
        cells.addAll(clipOriented(wingQuad(frame, wing, true)));
        cells.addAll(clipOriented(wingQuad(frame, wing, false)));
        cells.addAll(clipOriented(stubQuad(frame, wing, true)));
        cells.addAll(clipOriented(stubQuad(frame, wing, false)));
        Set<Cell> body = new LinkedHashSet<>();
        SlabPlanner.endRect(d, atNormalizedStart, d.section().abutment().width(),
            d.section().abutment().depth(), (z, start, end) -> {
                for (int x = start; x < end; x++) body.add(new Cell(x, z));
            });
        cells.removeAll(body);
        return cells;
    }

    private static Set<Cell> clipStepCells(Design d, boolean atNormalizedStart, StepSpec step) {
        Set<Cell> cells = new LinkedHashSet<>();
        for (int i = 1; i <= step.count(); i++) {
            var poly = SlabPlanner.stepBandOutline(d, atNormalizedStart,
                d.section().abutment().width(), step.run(), i);
            cells.addAll(clipOriented(new double[][]{
                {poly[0].x(), poly[0].z()}, {poly[1].x(), poly[1].z()},
                {poly[2].x(), poly[2].z()}, {poly[3].x(), poly[3].z()}
            }));
        }
        Set<Cell> body = new LinkedHashSet<>();
        SlabPlanner.endRect(d, atNormalizedStart, d.section().abutment().width(),
            d.section().abutment().depth(), (z, start, end) -> {
                for (int x = start; x < end; x++) body.add(new Cell(x, z));
            });
        cells.removeAll(body);
        return cells;
    }

    private static double[][] wingQuad(RefFrame frame, WingSpec wing, boolean left) {
        double ox = frame.ox(), oz = frame.oz(), lx = frame.lx(), lz = frame.lz();
        double ang = Math.toRadians(wing.angleDeg());
        double cos = Math.cos(ang), sin = Math.sin(ang);
        double wx = left ? ox * cos - lx * sin : ox * cos + lx * sin;
        double wz = left ? oz * cos - lz * sin : oz * cos + lz * sin;
        double wlen = Math.hypot(wx, wz);
        wx = wx / wlen * wing.length();
        wz = wz / wlen * wing.length();
        var outer = left ? frame.landLeft() : frame.landRight();
        double ix = left ? lx : -lx, iz = left ? lz : -lz;
        double halfT = wing.thickness() / 2.0;
        return orientedCorners(outer.x() + ix * halfT, outer.z() + iz * halfT, wx, wz, halfT);
    }

    private static double[][] stubQuad(RefFrame frame, WingSpec wing, boolean left) {
        double lx = frame.lx(), lz = frame.lz();
        var outer = left ? frame.landLeft() : frame.landRight();
        double ix = left ? lx : -lx, iz = left ? lz : -lz;
        double halfT = wing.thickness() / 2.0;
        return orientedCorners(outer.x() + ix * halfT, outer.z() + iz * halfT, frame.ox(), frame.oz(), halfT);
    }

    private static double[][] orientedCorners(double ox, double oz, double ax, double az, double halfW) {
        double len = Math.hypot(ax, az);
        double nx = -az / len * halfW, nz = ax / len * halfW;
        // CCW matching SlabPlanner.orientedOutline vertex order for clip inside-test.
        return new double[][]{
            {ox - nx, oz - nz}, {ox + ax - nx, oz + az - nz},
            {ox + ax + nx, oz + az + nz}, {ox + nx, oz + nz}
        };
    }

    /** Ensure clip polygon is CCW (positive shoelace). */
    private static double[][] ensureCcw(double[][] quad) {
        double sum = 0;
        for (int i = 0; i < quad.length; i++) {
            double[] p = quad[i], q = quad[(i + 1) % quad.length];
            sum += p[0] * q[1] - q[0] * p[1];
        }
        if (sum >= 0) return quad;
        var rev = new double[quad.length][];
        for (int i = 0; i < quad.length; i++) rev[i] = quad[quad.length - 1 - i];
        return rev;
    }

    /** Positive-area unit squares overlapping a convex quad (Sutherland–Hodgman). */
    private static Set<Cell> clipOriented(double[][] quad) {
        double[][] ccw = ensureCcw(quad);
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (double[] p : ccw) {
            minX = Math.min(minX, p[0]); maxX = Math.max(maxX, p[0]);
            minZ = Math.min(minZ, p[1]); maxZ = Math.max(maxZ, p[1]);
        }
        int xl = (int) Math.floor(minX), xh = (int) Math.ceil(maxX);
        int zl = (int) Math.floor(minZ), zh = (int) Math.ceil(maxZ);
        var cells = new LinkedHashSet<Cell>();
        for (int cz = zl; cz < zh; cz++) for (int cx = xl; cx < xh; cx++) {
            double[][] square = {{cx, cz}, {cx + 1, cz}, {cx + 1, cz + 1}, {cx, cz + 1}};
            if (polygonArea(clipConvex(square, ccw)) > 0) cells.add(new Cell(cx, cz));
        }
        return cells;
    }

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
}
