package com.plot.plugin.bridge;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.*;
import com.plot.api.world.IBlockPlacementService.*;
import com.plot.api.world.RoadSectionView.Position;
import com.plot.plugin.bridge.BridgeRoadCandidates.Occupancy;
import com.plot.plugin.bridge.BridgeRoadBatch.Mode;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.*;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.CenterLineStyle;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.command.argument.BlockArgumentParser;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import java.util.*;

/** Isolated synchronous transport. All plan coordinates are local to the test yard. */
final class BridgeRoadServerChecks {
    private final TestContext test;

    BridgeRoadServerChecks(TestContext test) { this.test = test; }

    private BlockPos local(BlockPos p) {
        var q = p.add(4, -46, 12);
        if (q.getX() < 0 || q.getX() >= 88 || q.getY() < 0 || q.getY() >= 52
                || q.getZ() < 0 || q.getZ() >= 25) throw new AssertionError("Outside bridge yard " + q);
        return q;
    }

    private Occupancy inspect(Position p) {
        return test.getBlockState(local(new BlockPos(p.x(), p.y(), p.z()))).isAir()
            ? Occupancy.AIR : Occupancy.OCCUPIED;
    }

    void run() {
        var config = new RoadSystemConfig("road_system");
        config.setLaneCount(2);
        config.setDefaultLaneWidth(4);
        config.setCenterLineStyle(CenterLineStyle.NONE);
        config.setLaneDividers(false);
        config.setIncludeMedian(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setIncludeShoulder(false);
        config.setSelectedMaterial("minecraft:stone");
        var network = new RoadNetwork();
        var road = network.createRoadForAdopt(config);
        var a = new Vec2d(0, 0);
        var b = new Vec2d(80, 0);
        var edge = network.createEdge(network.createNode(a).getId(), network.createNode(b).getId(),
            List.of(a, b), road.getId());
        var projection = new IBlockProjectionService() {
            public PlacementReadiness checkWorldModificationReadiness() { return PlacementReadiness.ok(); }
            public String getBlockIdAt(BlockPos p) { return BlockArgumentParser.stringifyBlockState(test.getBlockState(local(p))); }
            public boolean setBlockAt(BlockPos p, String id) { throw new AssertionError("Preview wrote " + p); }
        };
        var generator = new RoadGenerator(config, SnapshotCoordinateService.uniformScale(1), projection);
        var preview = new RoadNetworkGenerator(generator).generatePreview(network, new com.plot.core.terrain.TerrainSampler() {
            public int sampleSurfaceY(Vec2d p) { return 64 + (int) Math.round(p.x / 16); }
            public boolean isSolidBlock(int x, int y, int z) { return y <= sampleSurfaceY(new Vec2d(x, z)); }
        });
        var profile = preview.networkResult().getEdgeResults().get(edge.getId()).buildProfile;
        var heights = new ArrayList<Integer>();
        for (int i = 0; i < 80; i++) heights.add(profile.elevationAtWorldStation(i));
        heights.add(profile.endElevation());
        var section = road.getCrossSection().copy().resolve(config);
        var view = new RoadSectionView("test", "test.plot", "yard", "dim", "projection", road.getId(),
            edge.getId(), 1, 0, 0, 80, 0, heights.getFirst(), section.carriagewayWidth, 0, 80,
            RoadSectionSnapshot.bands(section, "test"), heights);
        var snapshot = new RoadSectionSnapshot(view, 1, preview.aggregate(), network, preview.networkResult());
        var design = BridgeRoadImport.create("grade", snapshot.current(1, 1).slice(16, 64));
        var key = new BridgePlacementPlan.Key("test", design.id(), design.revision(), "yard", "dim",
            "session", "projection", "flat", "palette", "slab", "checked");
        var plan = BridgePlanner.plan(design, key, UUID.randomUUID(), new BridgeSupports.Land() {
            public BridgeSupports.Sample probe(BridgeSupports.Cell c, int y) {
                return y <= 48 ? BridgeSupports.Sample.of(BridgeSupports.Kind.SUPPORT_GROUND, "minecraft:dirt")
                    : BridgeSupports.Sample.air();
            }
            public int columnTopY(BridgeSupports.Cell c, int fallback) { return 48; }
            public String verifyMaterial(String state) { BridgeSite.parse(state); return state; }
            public void checkColumn(int x, int z, int bottom, int top) {
                local(new BlockPos(x, bottom, z));
                local(new BlockPos(x, top, z));
            }
        });
        if (plan.isEligibleForConstruction(key, plan.job())) throw new AssertionError("Import granted construction");
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return snapshot.current(1, 1); }
            public Optional<Set<Position>> surfaces() { return Optional.of(snapshot.surfaces()); }
            public Optional<Map<Position, RoadSectionView.Cell>> planCells() { return Optional.of(snapshot.planCells()); }
            public RoadSectionView.Cell inspect(Position p) { return snapshot.inspect(p); }
            public Map<Position, RoadSectionView.Cell> columns(Set<RoadSectionView.Column> c) { return snapshot.columns(c); }
        });
        try {
            var report = BridgeRoadImport.compare(design, plan);
            var seams = BridgeRoadSeams.inspect(BridgeProject.empty().add(design), design, plan);
            if (seams.missing() != 0 || seams.steps() != 0 || seams.seamColumns() == 0)
                throw new AssertionError("Seams " + seams);
            var pair = report.candidates().orElseThrow();
            var check = pair.recheck(this::inspect, () -> true);
            if (check.omittedClears().isEmpty() || pair.sharedPavement().isEmpty())
                throw new AssertionError("Missing shared or protected positions");
            var batch = new BridgeRoadBatch(plan, snapshot.planCells(), report.partition().orElseThrow(),
                pair, check, () -> true, this::inspect);
            replay(batch, check.omittedClears(), pair.sharedPavement());
        } finally {
            detach.run();
        }
    }

    private void replay(BridgeRoadBatch batch, Set<Position> protectedAir,
                        Map<Position, RoadSectionView.Cell> shared) {
        var before = new HashMap<BlockPos, BlockState>();
        var after = new HashMap<BlockPos, BlockState>();
        for (var write : batch.completePlan()) {
            var p = local(write.pos());
            var state = test.getBlockState(p);
            if (!state.isAir() || before.put(p, state) != null) throw new AssertionError("Occupied or repeated " + p);
            after.put(p, BridgeSite.parse(write.blockId()));
        }
        shared.forEach((p, cell) -> {
            var pos = local(new BlockPos(p.x(), p.y(), p.z()));
            if (!BridgeSite.parse(cell.target()).equals(after.get(pos)))
                throw new AssertionError("Road surface lost at " + p);
        });
        rejectOccupiedClearance(batch, protectedAir.iterator().next());
        verify(before, protectedAir);
        execute(batch, Mode.BUILD);
        test.runAtTick(5, () -> { verify(after, protectedAir); execute(batch, Mode.UNDO); });
        test.runAtTick(10, () -> { verify(before, protectedAir); execute(batch, Mode.REDO); });
        test.runAtTick(15, () -> { verify(after, protectedAir); execute(batch, Mode.UNDO); });
        test.runAtTick(20, () -> { verify(before, protectedAir); test.complete(); });
    }

    private void rejectOccupiedClearance(BridgeRoadBatch batch, Position protectedPosition) {
        var p = local(new BlockPos(protectedPosition.x(), protectedPosition.y(), protectedPosition.z()));
        if (!test.getBlockState(p).isAir()) throw new AssertionError("Unexpected fixture " + p);
        var writes = batch.completePlan();
        var attempt = batch.begin(Mode.BUILD, writes, new WriteGuard() {
            public boolean cancelled() { return false; }
            public boolean beforeBatch(List<BlockWrite> upcoming) { throw new AssertionError("Reached writer"); }
            public String baseline(BlockWrite w) { throw new AssertionError("Read baseline"); }
            public boolean observed(BlockWrite w) { throw new AssertionError("Sent write"); }
        });
        test.setBlockState(p, Blocks.GOLD_BLOCK);
        var first = writes.subList(0, Math.min(40, writes.size()));
        if (attempt.beforeBatch(first.subList(0, attempt.batchSize(first))))
            throw new AssertionError("Occupied clearance admitted");
        attempt.settle(new ExecutionResult(0, 0, writes.size(), true, List.of(),
            Collections.nCopies(writes.size(), ""), 0, List.of()));
        if (!batch.receipt().originals().isEmpty() || !batch.receipt().applied().isEmpty()
                || !test.getBlockState(p).isOf(Blocks.GOLD_BLOCK))
            throw new AssertionError("Rejected batch changed world or ledger");
        test.setBlockState(p, Blocks.AIR);
    }

    private void verify(Map<BlockPos, BlockState> expected, Set<Position> protectedAir) {
        expected.forEach((p, state) -> {
            if (!test.getBlockState(p).equals(state)) throw new AssertionError("State mismatch " + p + " " + state);
        });
        for (var p : protectedAir) if (inspect(p) != Occupancy.AIR) throw new AssertionError("Blocked " + p);
    }

    private void execute(BridgeRoadBatch batch, Mode mode) {
        var writes = mode == Mode.BUILD ? batch.completePlan() : batch.remaining(mode == Mode.UNDO);
        var attempt = batch.begin(mode, writes, new WriteGuard() {
            public boolean cancelled() { return false; }
            public String baseline(BlockWrite w) {
                return BlockArgumentParser.stringifyBlockState(test.getBlockState(local(w.pos())));
            }
            public boolean observed(BlockWrite w) {
                return test.getBlockState(local(w.pos())).equals(BridgeSite.parse(w.blockId()));
            }
        });
        var indices = new ArrayList<Integer>();
        var originals = new ArrayList<String>();
        for (int i = 0; i < writes.size();) {
            var next = writes.subList(i, Math.min(i + 40, writes.size()));
            int size = attempt.batchSize(next);
            if (size <= 0 || !attempt.beforeBatch(next.subList(0, size))) throw new AssertionError("Guard " + mode);
            for (int end = i + size; i < end; i++) {
                var write = writes.get(i);
                var baseline = attempt.baseline(write);
                if (baseline == null) throw new AssertionError("Baseline " + mode + " " + write);
                originals.add(baseline);
                if (baseline.equals(write.blockId())) continue;
                test.setBlockState(local(write.pos()), BridgeSite.parse(write.blockId()));
                if (!attempt.observed(write)) throw new AssertionError("Readback " + write);
                indices.add(i);
            }
        }
        if (indices.isEmpty()) throw new AssertionError("Empty " + mode);
        attempt.settle(new ExecutionResult(indices.size(), 0, writes.size(), false, indices, originals,
            writes.size() - indices.size(), List.of()));
    }
}
