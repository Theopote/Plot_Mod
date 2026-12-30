package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.api.world.IBlockPlacementService.ExecutionResult;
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

/** Phase 1.2B Recovery Closure regressions (R371–R380). */
final class RecoveryClosureChecks {
    private static final String CAP = "minecraft:red_concrete", POST = "minecraft:oak_planks";
    private static final String WATER = "minecraft:water";

    private static class Site implements Land {
        int bed = 48;
        Integer waterTop = null;
        String soil = "minecraft:dirt";
        public Sample probe(Cell c, int y) {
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

    private static Design bridge(SupportSpec spec) {
        var s = PRESETS.get(BOX);
        var section = new Section(s.structure(), 2, s.width(), s.thickness(), s.materials(), s.box(), s.twin(), spec);
        return BASE.edit("recovery", new Alignment(Space.WORLD_XZ, 0, 0, 48, 0), 64, section);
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

    private static void drainJob(BridgeBuild job, BlockPlacementScheduler queue) {
        for (int i = 0; i < 2500 && (queue.isBusy() || job.running()); i++) queue.tickForTest();
    }

    private static BridgeBuild.Access access(BridgePlacementPlan p, Site site, Map<BlockPos, String> blocks) {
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

    private static void assertCounts(ExecutionResult r) {
        check(r.unexecuted() >= 0);
        check(r.success() + r.unchanged() + r.failed() + r.unconfirmedIndices().size() + r.unexecuted() == r.total());
    }

    private static void assertOpIndices(ExecutionResult r) {
        check(r.capturedBaselinesAtWriteTime().size() == r.total());
        for (int i : r.successfulWriteIndices()) check(i >= 0 && i < r.total());
        for (int i : r.unconfirmedIndices()) check(i >= 0 && i < r.total());
    }

    private static boolean samePos(BridgeRecovery.Change c, Write w) {
        return c.x() == w.x() && c.y() == w.y() && c.z() == w.z();
    }

    /** R371: Partial first-build journal indices match plan. */
    static void r371_partialJournalPlanIndices() throws Exception {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        Path dir = Files.createTempDirectory("r371");
        var recovery = new BridgeRecovery(dir);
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
                int y = upcoming.getFirst().pos().getY();
                if (y >= p.terrain().layout().bottom()) {
                    waves[0]++;
                    return false;
                }
                return true;
            }
        }, p.key(), "r371").withJournal(recovery);
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        drainJob(job, queue);
        check(waves[0] > 0);
        check(job.result() != null && job.result().success() > 0 && !job.result().isFullSuccess());
        Path path;
        try (var files = Files.list(dir)) {
            path = files.filter(pth -> pth.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        var entry = recovery.read(path);
        check(!entry.confirmedWrites().isEmpty());
        Set<BlockPos> planPos = new HashSet<>();
        for (Write w : p.writes()) planPos.add(new BlockPos(w.x(), w.y(), w.z()));
        for (var c : entry.confirmedWrites()) {
            check(planPos.contains(c.position()));
            check(c.before() != null && c.target() != null);
        }
        for (int i : job.result().successfulWriteIndices()) {
            check(i >= 0 && i < p.writes().size());
            check(job.result().capturedBaselinesAtWriteTime().size() == p.writes().size());
        }
    }

    /** R372: Undo unconfirmed — pos + before + restore target in log. */
    static void r372_undoUnconfirmedLog() throws Exception {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        Path dir = Files.createTempDirectory("r372");
        var recovery = new BridgeRecovery(dir);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        boolean[] observe = {true};
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) {
                return observe[0] && before(pos).equals(state);
            }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), looking(blocks));
            }
            public boolean stageReady(List<BlockWrite> upcoming) { return true; }
            public boolean structureIntactFor(List<BlockWrite> scope) { return true; }
        }, p.key(), "r372").withJournal(recovery);
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        drainJob(job, queue);
        check(job.result().isFullSuccess());
        observe[0] = false;
        job.undo();
        drainJob(job, queue);
        check(job.result() != null && !job.result().unconfirmedIndices().isEmpty());
        assertOpIndices(job.result());
        Path path;
        try (var files = Files.list(dir)) {
            path = files.filter(f -> {
                try {
                    return "undo_action".equals(recovery.read(f).operationType());
                } catch (Exception e) { return false; }
            }).findFirst().orElseThrow();
        }
        var entry = recovery.read(path);
        check("undo_action".equals(entry.operationType()));
        var u = entry.unconfirmedWrites().getFirst();
        Write matched = p.writes().stream().filter(w -> samePos(u, w)).findFirst().orElseThrow();
        check(u.x() == matched.x() && u.y() == matched.y() && u.z() == matched.z());
        check(u.before().equals(matched.state()));
        check(u.target().equals("minecraft:air"));
    }

    /** R373: Redo unconfirmed — log correct. */
    static void r373_redoUnconfirmedLog() throws Exception {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        Path dir = Files.createTempDirectory("r373");
        var recovery = new BridgeRecovery(dir);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        boolean[] observe = {true};
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) {
                return observe[0] && before(pos).equals(state);
            }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), looking(blocks));
            }
            public boolean stageReady(List<BlockWrite> upcoming) { return true; }
            public boolean structureIntactFor(List<BlockWrite> scope) { return true; }
            public void admitRedo(List<BlockWrite> remaining) {}
        }, p.key(), "r373").withJournal(recovery);
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        drainJob(job, queue);
        check(job.result().isFullSuccess());
        Write sample = p.writes().stream()
            .filter(w -> p.terrain().pierLayer(w) > 0).findFirst().orElse(p.writes().getFirst());
        for (Write w : p.writes())
            blocks.put(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air");
        observe[0] = false;
        job.redo();
        drainJob(job, queue);
        check(job.result() != null && !job.result().unconfirmedIndices().isEmpty());
        assertOpIndices(job.result());
        Path path;
        try (var files = Files.list(dir)) {
            path = files.filter(f -> {
                try {
                    return "redo_action".equals(recovery.read(f).operationType());
                } catch (Exception e) { return false; }
            }).findFirst().orElseThrow();
        }
        var entry = recovery.read(path);
        check("redo_action".equals(entry.operationType()));
        var u = entry.unconfirmedWrites().stream()
            .filter(c -> samePos(c, sample)).findFirst().orElseThrow();
        check(u.before().equals("minecraft:air"));
        check(u.target().equals(sample.state()));
        check(u.x() == sample.x() && u.y() == sample.y() && u.z() == sample.z());
    }

    /** R374: Load saved journal; conflict positions protected. */
    static void r374_journalProtectsConflict() throws Exception {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        Path dir = Files.createTempDirectory("r374");
        var recovery = new BridgeRecovery(dir);
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return false; }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), looking(blocks));
            }
        }, p.key(), "r374").withJournal(recovery);
        job.start(p, JOB, c -> {});
        drain(queue, 800);
        check(!job.result().unconfirmedIndices().isEmpty());
        Path journalFile;
        try (var files = Files.list(dir)) {
            journalFile = files.filter(pth -> pth.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        var entry = recovery.read(journalFile);
        check(!entry.unconfirmedWrites().isEmpty());
        var next = new BridgeBuild(queue, access(p, site, blocks), p.key(), "r374b").withJournal(recovery);
        try {
            next.start(p, JOB, c -> {});
            throw new AssertionError("accepted review_writes");
        } catch (IllegalStateException expected) {
            check("review_writes".equals(expected.getMessage()));
        }
    }

    /** R375: Pier-only history undo/redo settles OK. */
    static void r375_pierOnlyHistorySettle() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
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
                return upcoming.getFirst().pos().getY() < p.terrain().layout().bottom();
            }
            public boolean structureIntactFor(List<BlockWrite> scope) {
                if (scope == null || scope.isEmpty()) return true;
                var writes = scope.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                return p.terrain().supportsFor(site, looking(blocks), writes);
            }
            public void admitRedo(List<BlockWrite> remaining) {
                var writes = remaining.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                p.terrain().admit(site, looking(blocks), writes);
            }
        }, p.key(), "r375");
        var history = new ArrayList<Command>();
        job.start(p, JOB, history::add);
        drainJob(job, queue);
        check(job.result().success() > 0 && !job.result().isFullSuccess());
        check(!history.isEmpty());
        Map<BlockPos, String> pierState = new HashMap<>(blocks);
        job.undo();
        drainJob(job, queue);
        check(job.result().failed() == 0);
        assertOpIndices(job.result());
        job.redo();
        drainJob(job, queue);
        check(job.result().failed() == 0 && !job.result().cancelled());
        assertOpIndices(job.result());
        for (var e : pierState.entrySet())
            check(e.getValue().equals(blocks.get(e.getKey())));
    }

    /** R376: Full piers, no caps in history → redo OK. */
    static void r376_fullPiersNoCapsRedo() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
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
                int y = upcoming.getFirst().pos().getY();
                return y < p.terrain().layout().bottom();
            }
            public boolean structureIntactFor(List<BlockWrite> scope) {
                var writes = (scope == null ? List.<BlockWrite>of() : scope).stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                return p.terrain().supportsFor(site, looking(blocks), writes);
            }
            public void admitRedo(List<BlockWrite> remaining) {
                var writes = remaining.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                p.terrain().admit(site, looking(blocks), writes);
            }
        }, p.key(), "r376");
        job.start(p, JOB, c -> {});
        drainJob(job, queue);
        check(job.result().success() > 0);
        for (Write w : p.writes()) {
            if (w.y() < p.terrain().layout().bottom())
                check(w.state().equals(blocks.get(new BlockPos(w.x(), w.y(), w.z()))));
            else
                check(!blocks.containsKey(new BlockPos(w.x(), w.y(), w.z()))
                    || "minecraft:air".equals(blocks.get(new BlockPos(w.x(), w.y(), w.z()))));
        }
        for (Write w : p.writes()) {
            if (w.y() < p.terrain().layout().bottom())
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air");
        }
        job.redo();
        drainJob(job, queue);
        check(!job.result().cancelled() && job.result().failed() == 0);
        assertOpIndices(job.result());
        for (Write w : p.writes()) {
            if (w.y() < p.terrain().layout().bottom())
                check(w.state().equals(blocks.get(new BlockPos(w.x(), w.y(), w.z()))));
        }
    }

    /** R377: All confirmed + structure conflict → non-negative consistent counts. */
    static void r377_structureConflictCounts() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        boolean[] strip = {false};
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return before(pos).equals(state); }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), looking(blocks));
            }
            public boolean stageReady(List<BlockWrite> upcoming) { return true; }
            public boolean structureIntact() {
                if (!strip[0]) {
                    strip[0] = true;
                    blocks.keySet().removeIf(pos -> {
                        for (Write w : p.writes())
                            if (w.x() == pos.getX() && w.y() == pos.getY() && w.z() == pos.getZ()
                                    && p.terrain().pierLayer(w) > 0) return true;
                        return false;
                    });
                }
                return p.terrain().structureIntact(site, looking(blocks));
            }
        }, p.key(), "r377");
        job.start(p, JOB, c -> {});
        drainJob(job, queue);
        var r = job.result();
        check(r.cancelled() && r.failed() == 0);
        assertCounts(r);
        check(r.success() == p.writes().size() || r.success() + r.unchanged() == p.writes().size()
            || r.success() > 0);
    }

    /** R378: Empty remaining redo still final-checks; matched-target drift / stripped caps fail. */
    static void r378_emptyRedoFinalCheck() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        int[] settleCalls = {0};
        boolean[] rejectStructure = {false};
        boolean[] stripMatchedCap = {false};
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
            public boolean observed(BlockPos pos, String state) { return before(pos).equals(state); }
            public boolean safeToPlace(BlockPos pos) {
                return p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), looking(blocks));
            }
            public boolean stageReady(List<BlockWrite> upcoming) { return true; }
            public boolean structureIntact() { return true; }
            public boolean structureIntactFor(List<BlockWrite> scope) {
                settleCalls[0]++;
                if (rejectStructure[0]) return false;
                if (stripMatchedCap[0]) {
                    for (Write w : p.writes()) {
                        if (w.y() >= p.terrain().layout().bottom() && w.y() < p.terrain().layout().top()) {
                            blocks.put(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air");
                            break;
                        }
                    }
                }
                return p.terrain().supportsFor(site, looking(blocks),
                    scope.stream().map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId())).toList());
            }
            public void admitRedo(List<BlockWrite> remaining) {
                var writes = remaining.stream()
                    .map(w -> new Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                    .toList();
                p.terrain().admit(site, looking(blocks), writes);
            }
        }, p.key(), "r378");
        job.start(p, JOB, c -> {});
        drainJob(job, queue);
        check(job.result().isFullSuccess());
        // World already matches applied — empty remaining redo still final-checks.
        job.redo();
        check(settleCalls[0] > 0);
        check(job.result() != null && !job.result().cancelled());
        // Empty-want settle that fails structure must cancel without rewriting.
        rejectStructure[0] = true;
        job.redo();
        check(job.result().cancelled());
        rejectStructure[0] = false;
        // Partial upper redo: strip an already-matching cap mid-settle → not full success.
        for (Write w : p.writes()) {
            if (w.y() >= p.terrain().layout().top())
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air");
            else
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        stripMatchedCap[0] = true;
        job.redo();
        drainJob(job, queue);
        check(job.result() != null && !job.result().isFullSuccess());
    }

    /** R379: Preview/build upper occupancy aligned (restorable solids OK). */
    static void r379_upperOccupancyAligned() {
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        Write upper = p.writes().stream()
            .filter(w -> w.y() >= p.terrain().layout().top())
            .findFirst().orElseThrow();
        BlockPos pos = new BlockPos(upper.x(), upper.y(), upper.z());
        blocks.put(pos, "minecraft:oak_log");
        var look = looking(blocks);
        check(p.terrain().safe(site, new Cell(pos.getX(), pos.getZ()), pos.getY(), look));
        // Pier layer still uses clearance — planned water / air rules unchanged.
        Write pier = p.writes().stream()
            .filter(w -> p.terrain().pierLayer(w) > 0)
            .findFirst().orElseThrow();
        check(p.terrain().safe(site, new Cell(pier.x(), pier.z()), pier.y(), looking(Map.of())));
    }

    /** R380: Multi-wave partial redo moves CommandService cursor only after settle. */
    static void r380_cursorAfterPartialRedo() {
        CommandService history = ApplicationContext.getInstance().getCommandService();
        history.clear();
        var site = new Site();
        var p = make(bridge(land(Pier.SINGLE)), site);
        var blocks = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((pos, value) -> { blocks.put(pos, value); return true; });
        var job = new BridgeBuild(queue, access(p, site, blocks), p.key(), "r380");
        job.startOwned(p, JOB, history);
        drainJob(job, queue);
        check(job.result().isFullSuccess() && history.size() == 1);
        check(history.getCurrentIndex() == 0);
        check(history.undo() && history.replayPending());
        check(history.getCurrentIndex() == 0);
        drainJob(job, queue);
        check(!history.replayPending());
        check(history.getCurrentIndex() == -1);
        // Leave supports in place; clear only upper so redo is a multi-wave partial remainder.
        for (Write w : p.writes()) {
            if (w.y() >= p.terrain().layout().top())
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), "minecraft:air");
            else
                blocks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        }
        check(history.redo() && history.replayPending());
        check(history.getCurrentIndex() == -1);
        check(history.pendingCommand() == job);
        drainJob(job, queue);
        check(!history.replayPending());
        check(history.getCurrentIndex() == 0);
        check(job.result() != null && job.result().failed() == 0 && !job.result().cancelled());
        assertOpIndices(job.result());
        for (Write w : p.writes())
            check(w.state().equals(blocks.get(new BlockPos(w.x(), w.y(), w.z()))));
    }
}
