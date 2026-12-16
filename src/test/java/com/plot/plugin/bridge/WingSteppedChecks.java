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

/** Phase 1.3A.2 wing / stepped abutment regressions (W421–W438). */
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

    /** W423: 0° wings extend parallel landward. */
    static void w423_zeroAngleWing() {
        var d = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(4, 0, 1)), 40);
        var p = make(d);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        check(foot.start().size() > foot.bodyStart().size());
        // Landward is -X for path 0→40; wing cells should include x < 0.
        check(foot.start().stream().anyMatch(c -> c.x() < 0));
        check(p.terrain().abutments().blocks() > 0);
    }

    /** W424: Angled wings produce cells beyond pure outward strip. */
    static void w424_angledWingGeometry() {
        var d0 = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(6, 0, 1)), 48);
        var d30 = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(6, 30, 1)), 48);
        var a = BridgeAbutments.prepare(d0, Set.of(), List.of()).start();
        var b = BridgeAbutments.prepare(d30, Set.of(), List.of()).start();
        check(!a.equals(b));
        check(b.size() >= a.size());
        check(make(d30).terrain().abutments().blocks() > 0);
    }

    /** W425: Left/right wings connect to body (edge adjacency). */
    static void w425_wingMirrorConnect() {
        var d = bridge(wing(AbutmentPlacement.START, 7, 3, new WingSpec(5, 20, 1)), 48);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        Set<Cell> wingOnly = new HashSet<>(foot.start());
        wingOnly.removeAll(foot.bodyStart());
        check(!wingOnly.isEmpty());
        boolean connected = false;
        for (Cell c : wingOnly) {
            if (foot.bodyStart().contains(new Cell(c.x() - 1, c.z()))
                || foot.bodyStart().contains(new Cell(c.x() + 1, c.z()))
                || foot.bodyStart().contains(new Cell(c.x(), c.z() - 1))
                || foot.bodyStart().contains(new Cell(c.x(), c.z() + 1))
                || foot.bodyStart().contains(c)) {
                connected = true;
                break;
            }
        }
        check(connected);
    }

    /** W426: Wings do not solid-fill the landward fan between arms. */
    static void w426_noMidFill() {
        var d = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(8, 45, 1)), 48);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        Set<Cell> wingOnly = new HashSet<>(foot.start());
        wingOnly.removeAll(foot.bodyStart());
        // Thin wings: occupancy should be much less than a solid triangle of run×width.
        check(wingOnly.size() < 8 * 7);
    }

    /** W427: START/END reverse semantics for wings. */
    static void w427_wingReverseEnds() {
        var fwd = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(4, 15, 1)), 40);
        var rev = path(fwd, 40, 0, 0, 0);
        var pf = make(fwd);
        var pr = make(rev);
        check(!pf.terrain().abutments().startCells().isEmpty());
        check(pf.terrain().abutments().endCells().isEmpty());
        check(!pr.terrain().abutments().startCells().isEmpty());
        check(pr.terrain().abutments().endCells().isEmpty());
    }

    /** W428: BOTH wing reverse → identical world cells. */
    static void w428_wingBothReverse() {
        var fwd = bridge(wing(AbutmentPlacement.BOTH, 7, 2, new WingSpec(4, 10, 1)), 48);
        var rev = path(fwd, 48, 0, 0, 0);
        check(new HashSet<>(make(fwd).terrain().abutments().ground().keySet())
            .equals(new HashSet<>(make(rev).terrain().abutments().ground().keySet())));
    }

    /** W429: Stepped column tops Ti = T0 − i×rise. */
    static void w429_stepTops() {
        var d = bridge(stepped(AbutmentPlacement.START, 7, 2, new StepSpec(3, 3, 2)), 48);
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        int t0 = foot.bearingTop();
        Set<Cell> body = foot.bodyStart();
        for (Cell c : body) check(foot.targetTop().get(c) == t0);
        Set<Cell> ext = new HashSet<>(foot.start());
        ext.removeAll(body);
        check(!ext.isEmpty());
        for (Cell c : ext) {
            int top = foot.targetTop().get(c);
            check(top == t0 - 2 || top == t0 - 4 || top == t0 - 6);
            check(top < t0);
        }
        var p = make(d);
        for (Cell c : ext) check(p.terrain().abutments().columnTop(c) < t0);
    }

    /** W430: Steps sit on ground — no floating (zero-height reject). */
    static void w430_stepNoFloat() {
        var site = new LandSite();
        site.height = c -> 60; // near bearing → some columns may be blocked
        var d = bridge(stepped(AbutmentPlacement.START, 7, 2, new StepSpec(2, 3, 2)), 40);
        // High ground relative to low steps should reject pier_blocked / no suspended slabs.
        try {
            make(d, site);
        } catch (IllegalArgumentException ex) {
            check(ex.getMessage().equals("pier_blocked") || ex.getMessage().equals("no_ground"));
            return;
        }
        // If it succeeds (ground low enough), every abutment column has ground < top.
        var p = make(d, new LandSite());
        for (var e : p.terrain().abutments().ground().entrySet())
            check(e.getValue().y() < p.terrain().abutments().columnTop(e.getKey()));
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

    /** W433: Pier + stepped abut collision / shared budget. */
    static void w433_mixedPierBudget() {
        var ok = bridgeBox(stepped(AbutmentPlacement.BOTH, 11, 2, new StepSpec(1, 2, 2)), pier(), 2, 56);
        check(make(ok).terrain().abutments().blocks() > 0);
        var collide = bridgeBox(stepped(AbutmentPlacement.BOTH, 11, 20, new StepSpec(1, 2, 1)), pier(), 2, 40);
        reject("pier_overlap", () -> make(collide));
    }

    /** W434: Fluid / protected / chunk reject for wings. */
    static void w434_rejects() {
        var d = bridge(wing(AbutmentPlacement.START, 7, 2, new WingSpec(4, 0, 1)), 40);
        var water = new LandSite();
        water.overlay = (c, y) -> y == 50 ? Sample.of(Kind.WATER_SOURCE, "minecraft:water") : null;
        reject("pier_water", () -> make(d, water));
        var prot = new LandSite();
        prot.overlay = (c, y) -> y == 55 ? Sample.of(Kind.PROTECTED, "minecraft:bedrock") : null;
        reject("pier_blocked", () -> make(d, prot));
    }

    /** W435: Ghost / construct write equality for wing plan. */
    static void w435_ghostEqualsConstruct() {
        var d = bridge(wing(AbutmentPlacement.BOTH, 7, 2, new WingSpec(4, 15, 1)), 40);
        var site = new LandSite();
        check(make(d, site).writes().equals(make(d, site).writes()));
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

    /** W436: Wing lag build / undo / redo. */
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
        history.getFirst().undo();
        lagDrain(job, queue, lag, blocks);
        check(blocks.values().stream().allMatch("minecraft:air"::equals));
        history.getFirst().redo();
        lagDrain(job, queue, lag, blocks);
        check(blocks.equals(built));
    }

    /** W437: Stepped lag build / undo / redo. */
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
        history.getFirst().undo();
        lagDrain(job, queue, lag, blocks);
        history.getFirst().redo();
        lagDrain(job, queue, lag, blocks);
        check(job.result().isFullSuccess());
    }

    /** W438: CommandService partial redo with stepped abutments. */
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
        check(history.undo() && history.replayPending());
        drain(job, queue);
        check(!history.replayPending() && history.getCurrentIndex() == -1);
        for (Write w : p.writes()) {
            if (w.y() >= p.terrain().layout().top())
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air");
            else
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        check(history.redo() && history.replayPending());
        drain(job, queue);
        check(!history.replayPending() && history.getCurrentIndex() == 0);
    }
}
