package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.core.command.Command;
import com.plot.core.command.CommandService;
import com.plot.core.context.ApplicationContext;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Looking;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.util.math.BlockPos;
import static com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.SlabChecks.BASE;
import static com.plot.plugin.bridge.SlabChecks.JOB;
import static com.plot.plugin.bridge.SlabChecks.check;
import static com.plot.plugin.bridge.SlabChecks.key;
import static com.plot.plugin.bridge.SlabChecks.reject;

/** Phase 1.2B.2 Final Closure regressions (C359–C370) — real BridgeBuild + delayed writer. */
final class FinalClosureChecks {
    private static final String CAP = "minecraft:red_concrete", POST = "minecraft:oak_planks";
    private static final String WATER = "minecraft:water";

    private static class Site implements Land {
        int bed = 48;
        Integer waterTop = null;
        String soil = "minecraft:dirt";
        int probes;
        Site wetBed() { bed = 40; waterTop = 50; return this; }
        public Sample probe(Cell c, int y) {
            probes++;
            if (y <= bed) return Sample.of(Kind.SUPPORT_GROUND, soil);
            if (waterTop != null && y <= waterTop) return Sample.of(Kind.WATER_SOURCE, WATER);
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
        return BASE.edit("closure", new Alignment(Space.WORLD_XZ, 0, 0, 48, 0), 64, section);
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

    private static void seedWater(BridgePlacementPlan p, Map<BlockPos, String> blocks) {
        if (p.terrain() == null) return;
        for (var e : p.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            blocks.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])), e.getValue());
        }
    }

    private static final class LagWorld {
        final Map<BlockPos, String> sent = new HashMap<>();
        final Map<BlockPos, Integer> readyAt = new HashMap<>();
        int clock;
        final int lag;
        LagWorld(int lag) { this.lag = lag; }
        void tick() { clock++; }
        boolean visible(BlockPos pos) { return clock >= readyAt.getOrDefault(pos, Integer.MAX_VALUE); }
    }

    private static BridgeBuild.Access access(BridgePlacementPlan p, Site site, Map<BlockPos, String> blocks,
                                             LagWorld lag) {
        var look = looking(blocks);
        return new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) {
                String water = p.terrain() == null ? null
                    : p.terrain().waterAt(pos.getX(), pos.getY(), pos.getZ());
                if (blocks.containsKey(pos)) return blocks.get(pos);
                return water != null ? water : "minecraft:air";
            }
            public boolean observed(BlockPos pos, String state) {
                if (lag != null) {
                    if (!lag.visible(pos)) return false;
                    String value = lag.sent.getOrDefault(pos, before(pos));
                    blocks.put(pos, value);
                    return value.equals(state);
                }
                return before(pos).equals(state);
            }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain() == null
                    || p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                if (p.terrain() == null || upcoming.isEmpty()) return true;
                int y = upcoming.getFirst().pos().getY();
                if (y < p.terrain().layout().bottom()) return true;
                if (y >= p.terrain().layout().top()) return p.terrain().structureIntact(site, look);
                return p.terrain().supportsIntact(site, look);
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

    private static void lagDrain(BridgeBuild job, BlockPlacementScheduler queue, LagWorld lag,
                                 Map<BlockPos, String> blocks) {
        for (int i = 0; i < 2500 && (queue.isBusy() || job.running()); i++) {
            lag.tick();
            queue.tickForTest();
            for (var e : lag.sent.entrySet())
                if (lag.visible(e.getKey())) blocks.put(e.getKey(), e.getValue());
        }
    }

    static void c359_landRedoWaves() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var lag = new LagWorld(4);
        var history = new ArrayList<Command>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            lag.sent.put(pos, value);
            lag.readyAt.put(pos, lag.clock + lag.lag);
            return true;
        });
        var job = new BridgeBuild(queue, access(p, site, blocks, lag), p.key(), "c359");
        job.start(p, JOB, history::add);
        lagDrain(job, queue, lag, blocks);
        check(job.result().isFullSuccess() && history.size() == 1);
        Map<BlockPos, String> built = new HashMap<>(blocks);
        job.undo();
        lagDrain(job, queue, lag, blocks);
        for (Write w : p.writes())
            check("minecraft:air".equals(blocks.getOrDefault(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air")));
        job.redo();
        lagDrain(job, queue, lag, blocks);
        for (var e : built.entrySet()) check(e.getValue().equals(blocks.get(e.getKey())));
    }

    static void c360_waterRedoWaves() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        seedWater(p, blocks);
        var lag = new LagWorld(4);
        var history = new ArrayList<Command>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            lag.sent.put(pos, value);
            lag.readyAt.put(pos, lag.clock + lag.lag);
            return true;
        });
        var job = new BridgeBuild(queue, access(p, site, blocks, lag), p.key(), "c360");
        job.start(p, JOB, history::add);
        lagDrain(job, queue, lag, blocks);
        check(job.result().isFullSuccess() && history.size() == 1);
        job.undo();
        lagDrain(job, queue, lag, blocks);
        for (var e : p.terrain().water().entrySet()) {
            String[] parts = e.getKey().split(",");
            var pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
            check(e.getValue().equals(blocks.get(pos)));
        }
        job.redo();
        lagDrain(job, queue, lag, blocks);
        check(job.result() != null && job.result().failed() == 0);
    }

    static void c361_partialRedo() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var lag = new LagWorld(3);
        var history = new ArrayList<Command>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> {
            lag.sent.put(pos, value);
            lag.readyAt.put(pos, lag.clock + lag.lag);
            return true;
        });
        var job = new BridgeBuild(queue, access(p, site, blocks, lag), p.key(), "c361");
        job.start(p, JOB, history::add);
        lagDrain(job, queue, lag, blocks);
        check(job.result().isFullSuccess());
        for (Write w : p.writes()) {
            if (w.y() >= p.terrain().layout().top()) {
                var pos = new BlockPos(w.x(), w.y(), w.z());
                blocks.put(pos, "minecraft:air");
                lag.sent.put(pos, "minecraft:air");
            }
        }
        job.redo();
        lagDrain(job, queue, lag, blocks);
        for (Write w : p.writes())
            check(w.state().equals(blocks.get(new BlockPos(w.x(), w.y(), w.z()))));
    }

    static void c362_missingCapRejectsUpper() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        for (Write w : p.writes()) {
            if (w.y() < p.terrain().layout().bottom())
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        var upper = p.writes().stream()
            .filter(w -> w.y() >= p.terrain().layout().top())
            .map(w -> new BlockWrite(new BlockPos(w.x(), w.y(), w.z()), w.state()))
            .toList();
        check(!upper.isEmpty());
        check(!p.terrain().structureIntact(site, looking(blocks)));
        check(!access(p, site, blocks, null).stageReady(upper));
    }

    static void c363_upperRedoMissingCap() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        for (Write w : p.writes()) {
            if (w.y() < p.terrain().layout().bottom())
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        var upper = p.writes().stream().filter(w -> w.y() >= p.terrain().layout().top()).toList();
        reject("terrain_changed", () -> p.terrain().admit(site, looking(blocks), upper));
    }

    static void c364_finalStructureBroken() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        boolean[] strippedAtSettle = {false};
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        var look = looking(blocks);
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return before(pos).equals(state); }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look);
            }
            public boolean stageReady(List<BlockWrite> upcoming) {
                // Allow all waves including upper — conflict happens at final settle.
                if (upcoming.isEmpty()) return true;
                int y = upcoming.getFirst().pos().getY();
                if (y < p.terrain().layout().bottom()) return true;
                if (y >= p.terrain().layout().top()) return true;
                return p.terrain().supportsIntact(site, look);
            }
            public boolean structureIntact() {
                if (!strippedAtSettle[0]) {
                    strippedAtSettle[0] = true;
                    blocks.keySet().removeIf(pos -> {
                        for (Write w : p.writes())
                            if (w.x() == pos.getX() && w.y() == pos.getY() && w.z() == pos.getZ()
                                    && p.terrain().pierLayer(w) > 0) return true;
                        return false;
                    });
                }
                return p.terrain().structureIntact(site, look);
            }
        }, p.key(), "c364");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        drain(queue, 2500);
        var r = job.result();
        check(strippedAtSettle[0]);
        check(r != null && !r.isFullSuccess() && r.cancelled());
        check(r.failed() == 0 && r.unexecuted() >= 0);
        check(r.success() + r.unchanged() + r.failed() + r.unconfirmedIndices().size() + r.unexecuted() == r.total());
        check(r.success() > 0);
    }

    static void c365_waterDrainedStops() {
        var site = new Site().wetBed();
        var p = make(bridge(wet(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        seedWater(p, blocks);
        Write wetCell = p.writes().stream()
            .filter(w -> p.terrain().waterAt(w.x(), w.y(), w.z()) != null)
            .findFirst().orElseThrow();
        var pos = new BlockPos(wetCell.x(), wetCell.y(), wetCell.z());
        Set<BlockPos> planned = new HashSet<>();
        for (Write w : p.writes()) planned.add(new BlockPos(w.x(), w.y(), w.z()));
        var queue = new BlockPlacementScheduler();
        int[] n = {0};
        Set<BlockPos> written = new HashSet<>();
        queue.setBlockWriterForTest((pos2, value) -> {
            n[0]++;
            written.add(pos2);
            if (n[0] == 2) blocks.put(pos, "minecraft:air");
            blocks.put(pos2, value);
            return true;
        });
        var job = new BridgeBuild(queue, access(p, site, blocks, null), p.key(), "c365");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        drain(queue, 2500);
        check(job.result() != null && !job.result().isFullSuccess());
        check(planned.containsAll(written));
        check("minecraft:air".equals(blocks.get(pos)) || job.result().cancelled() || job.result().failed() > 0
            || !job.result().unconfirmedIndices().isEmpty());
    }

    static void c366_progressAggregate() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        var job = new BridgeBuild(queue, access(p, site, blocks, null), p.key(), "c366");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        Integer lastSuccess = null;
        for (int i = 0; i < 2500 && (queue.isBusy() || job.running()); i++) {
            queue.tickForTest();
            var snap = job.progress();
            if (snap != null) {
                if (lastSuccess != null) check(snap.success() >= lastSuccess);
                lastSuccess = snap.success();
                check(snap.processed() <= snap.total() + 40);
            }
        }
        check(job.result().isFullSuccess());
        for (Write w : p.writes())
            blocks.put(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air");
        job.redo();
        var first = job.progress();
        if (first != null) check(first.processed() <= first.total());
        drain(queue, 2500);
    }

    static void c367_waveSubmitException() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        int[] waves = {0};
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        CommandService history = ApplicationContext.getInstance().getCommandService();
        history.clear();
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) {
                if (waves[0] > 0 && building) return false;
                return true;
            }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) {
                boolean ok = before(pos).equals(state);
                if (ok) waves[0] = 1;
                return ok;
            }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), looking(blocks));
            }
            public boolean stageReady(List<BlockWrite> upcoming) { return true; }
        }, p.key(), "c367");
        try {
            job.startOwned(p, JOB, history);
        } catch (RuntimeException ignored) { }
        drain(queue, 2500);
        check(history.editsAllowed());
        check(job.result() != null);
        check(!blocks.isEmpty());
    }

    static void c368_unconfirmedJournal() throws Exception {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        Path dir = Files.createTempDirectory("closure-journal");
        var recovery = new BridgeRecovery(dir);
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return false; }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), looking(blocks));
            }
        }, p.key(), "c368").withJournal(recovery);
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        drain(queue, 800);
        check(job.result() != null && !job.result().unconfirmedIndices().isEmpty());
        Path path;
        try (var files = Files.list(dir)) {
            path = files.filter(pth -> pth.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        var entry = recovery.read(path);
        check("UNCONFIRMED".equals(entry.recoveryStatus()));
        check(!entry.unconfirmedWrites().isEmpty());
        var u = entry.unconfirmedWrites().getFirst();
        check(u.before() != null && u.target() != null);
        check(entry.belongsTo(p.key()) && entry.planHash().equals(p.writeHash()));
    }

    static void c369_supportQueryBound() {
        var site = new Site();
        var s = PRESETS.get(SLAB);
        var section = new Section(s.structure(), 8, s.width(), s.thickness(), s.materials(),
            null, null, land(Pier.SINGLE));
        var d = BASE.edit("budget", new Alignment(Space.WORLD_XZ, 0, 0, 96, 0), 64, section);
        var p = make(d, site);
        check(p.terrain() != null);
        int upper = (int) p.writes().stream().filter(w -> w.y() >= p.terrain().layout().top()).count();
        int piers = (int) p.writes().stream().filter(w -> p.terrain().pierLayer(w) > 0).count();
        var blocks = new HashMap<BlockPos, String>();
        for (Write w : p.writes()) {
            if (w.y() < p.terrain().layout().top())
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        int before = site.probes;
        var look = looking(blocks);
        check(p.terrain().structureIntact(site, look));
        check(p.terrain().structureIntact(site, look));
        int probes = site.probes - before;
        check(probes < upper * Math.max(1, piers) / 10 || probes < 50_000);
        check(upper > 0 && piers > 0);
    }

    static void c370_cursorAfterRedo() {
        new SafetyChecks().cursor();
    }
}
