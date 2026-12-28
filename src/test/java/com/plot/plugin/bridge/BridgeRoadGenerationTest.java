package com.plot.plugin.bridge;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.RoadSectionView;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadSectionSnapshot;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.CenterLineStyle;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeRoadGenerationTest {
    private static final Map<String, String> ROAD_WRITES = Map.of(
        "diagonal/1", "4283e36c2f930c67768d88b2a363db2a94b2fc40febd1650ad45fd05ceb4080f",
        "diagonal/-1", "450ef8d30d5d630a5143125817b4ea59e84225fea2b75c8486309f5abea0b52a",
        "bands/1", "3eff9faed34b2df5a83e66baa97fa82e404a7b9c085451314642d5d6470dabd4",
        "bands/-1", "4bb1d12ca6231d10012b8dde4d427a6becedb0ebfcc350dc88e7f3a216275825",
        "grade/1", "660475f796860b4f18166d710be369647cb7d5ab7d6a7d7699a6e0256716fcab",
        "grade/-1", "81554ee9c3caecd33dd3eca3dcac76898ebfe9bdb6c6a953bb169b98d8762461");

    private static String roadWrites(com.plot.plugin.road.solid.RoadGenerationResult result) throws Exception {
        var ordered = com.plot.core.command.commands.GenerateRoadCommand.orderForWorldConstruction(
            List.copyOf(result.placementRecords.values()));
        assertFalse(ordered.isEmpty());
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        try (var out = new java.io.DataOutputStream(new java.security.DigestOutputStream(
                java.io.OutputStream.nullOutputStream(), digest))) {
            for (var record : ordered) {
                out.writeInt(record.pos.getX());
                out.writeInt(record.pos.getY());
                out.writeInt(record.pos.getZ());
                out.writeBoolean(record.previousBlockId != null);
                if (record.previousBlockId != null) out.writeUTF(record.previousBlockId);
                out.writeUTF(record.newBlockId);
            }
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    @Test void diagonalGradeAndOuterBandsUseGeneratedSurfaces(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        for (var mode : List.of("diagonal", "bands", "grade")) for (int sign : new int[]{1, -1}) {
            var config = new RoadSystemConfig("road_system");
            config.setLaneCount(2);
            config.setDefaultLaneWidth(4);
            config.setCenterLineStyle(CenterLineStyle.NONE);
            config.setLaneDividers(false);
            config.setIncludeMedian(false);
            config.setIncludeSidewalk(mode.equals("bands"));
            config.setSidewalkWidth(2);
            config.setIncludeBikeLane(mode.equals("bands"));
            config.setBikeLaneWidth(1);
            config.setIncludeShoulder(mode.equals("bands"));
            config.setShoulderWidth(1);
            config.setSelectedMaterial("minecraft:stone");
            var network = new RoadNetwork();
            var road = network.createRoadForAdopt(config);
            var a = new Vec2d(0, 0);
            var b = mode.equals("diagonal") ? new Vec2d(sign * 48, sign * 64) : new Vec2d(sign * 80, 0);
            var start = network.createNode(a);
            var end = network.createNode(b);
            var edge = network.createEdge(start.getId(), end.getId(), List.of(a, b), road.getId());
            var generator = new RoadGenerator(config, SnapshotCoordinateService.uniformScale(1),
                BlockProjectionHandler.getInstance());
            var terrain = new com.plot.core.terrain.TerrainSampler() {
                public int sampleSurfaceY(Vec2d p) { return 64 + (int) Math.round(sign * p.x / 16); }
                public boolean isSolidBlock(int x, int y, int z) { return y <= sampleSurfaceY(new Vec2d(x,z)); }
            };
            var outcome = generator.generateEdgeOutcome(network, edge, start, end,
                mode.equals("grade") ? terrain : new FlatTerrainSampler(64), null);
            assertTrue(outcome.isSuccess());
            var result = outcome.geometry();
            var originalWrites = roadWrites(result);
            assertEquals(ROAD_WRITES.get(mode + "/" + sign), originalWrites, mode + "/" + sign);
            var section = road.getCrossSection().copy().resolve(config);
            var levels = new java.util.ArrayList<Integer>();
            for (int i = 0; i < 80; i++) levels.add(result.buildProfile.elevationAtWorldStation(i));
            levels.add(result.buildProfile.endElevation());
            if (mode.equals("grade")) assertNotEquals(levels.getFirst(), levels.getLast());
            var view = new RoadSectionView("p", "a.plot", "w", "dim", "proj", road.getId(), edge.getId(),
                1, 0, 0, b.x, b.y, levels.getFirst(), section.carriagewayWidth, 0, 80,
                RoadSectionSnapshot.bands(section, "test"), levels);
            var snapshot = new RoadSectionSnapshot(view, 1, result);
            var design = BridgeRoadImport.create("sample", snapshot.current(1, 1).slice(16, 64));
            var session = new BridgeSession(temp.resolve(mode + sign), view.project(), view.file());
            var key = new BridgePlacementPlan.Key(session.identity().toString(), design.id(), design.revision(),
                view.world(), view.dimension(), "session", view.projection(), "flat", "palette", "slab", "checked");
            var plan = BridgePlanner.plan(design, key, SlabChecks.JOB, new ApproachChecks.LandSite());
            var detach = RoadSectionView.register(new RoadSectionView.Reader() {
                public RoadSectionView get() { return snapshot.current(1, 1); }
                public java.util.Optional<Set<RoadSectionView.Position>> surfaces() {
                    return java.util.Optional.of(snapshot.surfaces());
                }
                public java.util.Optional<Map<RoadSectionView.Position, RoadSectionView.Cell>> planCells() {
                    return java.util.Optional.of(snapshot.planCells());
                }
                public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return snapshot.inspect(p); }
                public Map<RoadSectionView.Position, RoadSectionView.Cell> columns(Set<RoadSectionView.Column> c) {
                    return snapshot.columns(c);
                }
            });
            try {
                var report = BridgeRoadImport.compare(design, plan);
                var seams = BridgeRoadSeams.inspect(BridgeProject.empty().add(design), design, plan);
                var project = BridgeProject.empty().add(design);
                var journal = new BridgeOwnership.Journal(1, BridgeOwnership.Scope.of(view), List.of());
                var binding = new BridgeOwnership.BoundReview(journal, new BridgeOwnership.Review(0, 0, 0, false));
                var review = new BridgeRuntime.RoadReview(plan.job(), project, view, report, seams, binding, null, plan, 1);
                var repeated = BridgeRoadImport.compare(design, plan);
                assertTrue(review.sameInputs(new BridgeRuntime.RoadReview(plan.job(), project, view, repeated,
                    seams, binding, new BridgeRoadCandidates.Survey(0, 0, 0, null), plan, 1)));
                assertFalse(review.sameInputs(new BridgeRuntime.RoadReview(plan.job(), project, view, repeated,
                    seams, binding, null, plan, 2)));
                assertFalse(review.sameInputs(new BridgeRuntime.RoadReview(plan.job(), project, view, repeated,
                    seams, binding, null, BeamSectionTest.plan(design), 1)));
                var missing = new java.util.HashSet<RoadSectionView.Position>();
                int deckCount = 0;
                for (var w : plan.writes()) {
                    if (plan.roles().get(w) != BridgeProject.Role.DECK_SURFACE) continue;
                    deckCount++;
                    var pos = new net.minecraft.util.math.BlockPos(w.x(), w.y(), w.z());
                    var surface = result.expectedRoadSurfaces.get(pos);
                    if (surface == null || !edge.getId().equals(surface.roadId()))
                        missing.add(new RoadSectionView.Position(w.x(), w.y(), w.z()));
                    else assertEquals(surface.materialId(), w.state(), pos::toString);
                }
                assertEquals(missing.size(), report.unmatchedSurfaces());
                var coverage = report.coverage().orElseThrow();
                var deck = new java.util.HashSet<net.minecraft.util.math.BlockPos>();
                for (var w : plan.writes()) if (plan.roles().get(w) == BridgeProject.Role.DECK_SURFACE)
                    deck.add(new net.minecraft.util.math.BlockPos(w.x(), w.y(), w.z()));
                int expected = 0;
                var uncovered = new java.util.HashSet<RoadSectionView.Position>();
                for (var cell : result.expectedRoadSurfaces.values()) {
                    if (!edge.getId().equals(cell.roadId())) continue;
                    var p = cell.position();
                    int x = 2 * p.getX() + 1, z = 2 * p.getZ() + 1;
                    int station10 = sign * (mode.equals("diagonal") ? 3 * x + 4 * z : 5 * x);
                    if (station10 < 160 || station10 >= 640) continue;
                    expected++;
                    if (!deck.contains(p)) uncovered.add(new RoadSectionView.Position(p.getX(), p.getY(), p.getZ()));
                }
                assertEquals(expected, coverage.expected());
                assertEquals(uncovered.size(), coverage.roadOnly());
                if (uncovered.isEmpty()) assertNull(coverage.firstRoadOnly());
                else assertTrue(uncovered.contains(coverage.firstRoadOnly()));
                var split = report.partition().orElseThrow();
                var pair = report.candidates().orElseThrow();
                var originalRoad = snapshot.planCells();
                var union = new java.util.HashSet<RoadSectionView.Position>();
                originalRoad.forEach((p, cell) -> { if (cell.target() != null) union.add(p); });
                for (var w : plan.writes()) union.add(new RoadSectionView.Position(w.x(), w.y(), w.z()));
                var combined = new java.util.HashSet<>(pair.bridge().keySet());
                combined.addAll(pair.road().keySet());
                assertTrue(pair.heldOutside().isEmpty());
                assertEquals(mode.equals("diagonal") ? 12 : 0, pair.clippedBody().size());
                assertThrows(UnsupportedOperationException.class, pair.clippedBody()::clear);
                for (var held : pair.clippedBody().values()) {
                    var top = new RoadSectionView.Position(held.x(), held.y() + 1, held.z());
                    assertEquals(BridgeRoadImport.Boundary.END_SHARED, split.cells().get(top));
                    assertEquals(originalRoad.get(top), pair.road().get(top));
                    assertFalse(pair.bridge().containsKey(top));
                    assertEquals(BridgeProject.Role.DECK_BODY, plan.roles().get(held));
                    int station10 = sign * (3 * (2 * held.x() + 1) + 4 * (2 * held.z() + 1));
                    assertTrue(station10 < 160 || station10 >= 640);
                }
                combined.addAll(pair.clippedBody().keySet());
                assertEquals(union, combined);
                if (mode.equals("diagonal")) {
                    var body = pair.clippedBody().keySet().iterator().next();
                    var top = new RoadSectionView.Position(body.x(), body.y() + 1, body.z());
                    var changed = new java.util.HashMap<>(originalRoad);
                    var surface = originalRoad.get(top);
                    changed.put(top, new RoadSectionView.Cell("minecraft:air", surface.role(),
                        surface.surfaceRoad(), surface.expectedMaterial(), surface.expectedLayer()));
                    var mismatch = BridgeRoadCandidates.derive(design.source(), plan, split, changed, changed);
                    assertTrue(mismatch.unresolved().contains(top));
                    assertTrue(mismatch.heldOutside().containsKey(body));
                    assertFalse(mismatch.clippedBody().containsKey(body));
                    changed.put(top, surface);
                    changed.put(body, new RoadSectionView.Cell("minecraft:stone", "ROAD", null,
                        "minecraft:stone", "ROAD"));
                    var crossing = BridgeRoadCandidates.derive(design.source(), plan, split, changed, changed);
                    assertTrue(crossing.heldOutside().containsKey(body));
                    assertEquals(changed.get(body), crossing.road().get(body));
                    assertEquals(body, crossing.firstConflict());
                }
                assertTrue(pair.unresolved().isEmpty());
                assertEquals(split.otherOverlaps(), pair.duplicates());
                assertTrue(pair.excludedSubgrade().isEmpty());
                if (!mode.equals("grade")) {
                    var checked = pair.recheck(p -> fail("no clearance expected"), () -> true);
                    var audit = BridgeRoadAudit.verify(plan, originalRoad, split, pair, checked);
                    assertEquals(pair.road().size(), audit.roadWrites());
                    assertEquals(pair.bridge().size(), audit.bridgeWrites());
                    assertEquals(split.count(BridgeRoadImport.Boundary.SHARED), audit.sharedSurfaces());
                    var shared = pair.sharedPavement().keySet().iterator().next();
                    var pavement = originalRoad.get(shared);
                    var altered = new java.util.HashMap<>(originalRoad);
                    altered.put(shared, new RoadSectionView.Cell(pavement.target(), "MARKING",
                        pavement.surfaceRoad(), pavement.expectedMaterial(), pavement.expectedLayer()));
                    assertThrows(IllegalArgumentException.class, () ->
                        BridgeRoadAudit.verify(plan, altered, split, pair, checked));
                    altered.put(shared, new RoadSectionView.Cell("minecraft:air", pavement.role(),
                        pavement.surfaceRoad(), pavement.expectedMaterial(), pavement.expectedLayer()));
                    assertThrows(IllegalArgumentException.class, () ->
                        BridgeRoadAudit.verify(plan, altered, split, pair, checked));
                }
                if (mode.equals("grade")) {
                    var aggregate = new com.plot.plugin.road.solid.RoadGenerationResult(80);
                    aggregate.mergeFrom(result);
                    var generated = com.plot.plugin.road.BridgePreviewFixture.single(edge.getId(), outcome);
                    var verified = new RoadSectionSnapshot(view, 1, aggregate, network, generated).planCells();
                    var resolved = BridgeRoadCandidates.derive(design.source(), plan, split, verified, verified);
                    assertEquals(24, resolved.excludedSubgrade().size());
                    assertEquals(pair.duplicates(), resolved.excludedSubgrade().keySet());
                    assertTrue(resolved.duplicates().isEmpty());
                    assertEquals(112, resolved.protectedWrites().size());
                    var sorted = resolved.protectedWrites().stream().sorted(java.util.Comparator
                        .comparingInt(RoadSectionView.Position::x).thenComparingInt(RoadSectionView.Position::y)
                        .thenComparingInt(RoadSectionView.Position::z)).toList();
                    var mixed = resolved.survey(p -> p.equals(sorted.get(1)) ? BridgeRoadCandidates.Occupancy.UNKNOWN
                        : p.equals(sorted.get(2)) ? BridgeRoadCandidates.Occupancy.OCCUPIED
                        : BridgeRoadCandidates.Occupancy.AIR);
                    assertEquals(new BridgeRoadCandidates.Survey(110, 1, 1, sorted.get(1)), mixed);
                    assertEquals(new BridgeRoadCandidates.Survey(112, 0, 0, null),
                        resolved.survey(p -> BridgeRoadCandidates.Occupancy.AIR));
                    assertEquals(112, resolved.protectedWrites().size());
                    assertTrue(resolved.road().keySet().containsAll(sorted));
                    var clear = resolved.recheck(p -> BridgeRoadCandidates.Occupancy.AIR, () -> true);
                    assertEquals(resolved.protectedWrites(), clear.omittedClears());
                    var audit = BridgeRoadAudit.verify(plan, verified, split, resolved, clear);
                    var roleless = new BridgePlacementPlan(plan.key(), plan.job(), plan.writes(), List.of(),
                        plan.materialStatus(), plan.terrain(), Map.of(), true);
                    var unverified = new BridgePlacementPlan(plan.key(), plan.job(), plan.writes(), List.of(),
                        BridgePlacementPlan.MaterialStatus.UNVERIFIED, plan.terrain(), plan.roles(), true);
                    for (var invalid : List.of(roleless, unverified)) {
                        assertThrows(IllegalArgumentException.class, () ->
                            BridgeRoadAudit.verify(invalid, verified, split, resolved, clear));
                    }
                    assertEquals(resolved.road().size() - 112, audit.roadWrites());
                    assertEquals(resolved.bridge().size(), audit.bridgeWrites());
                    session.commit(session.project().add(design));
                    var store = session.ownership(view);
                    var live = snapshot.current(1, 1);
                    store.commit(store.read(), design, BridgeOwnership.Action.TAKE, () -> live, () -> {});
                    var claim = store.new Reservation(design, store.bindReview(design), live, () -> snapshot.current(1, 1));
                    BridgeRoadBatchChecks.interrupt(plan, verified, split, resolved, clear, temp.resolve("grade-" + sign), claim);
                    var incomplete = new java.util.HashMap<>(verified);
                    incomplete.remove(sorted.getFirst());
                    assertThrows(IllegalArgumentException.class, () ->
                        BridgeRoadAudit.verify(plan, incomplete, split, resolved, clear));
                    var corrupt = aggregate.copyForIncrementalReuse();
                    var firstPos = corrupt.placementRecords.keySet().iterator().next();
                    corrupt.placementRecords.put(firstPos, new com.plot.core.command.BlockRecord(
                        firstPos.up(), "minecraft:air", "minecraft:stone"));
                    assertThrows(IllegalArgumentException.class, () ->
                        new RoadSectionSnapshot(view, 1, corrupt, network, generated));
                    assertThrows(UnsupportedOperationException.class, clear.omittedClears()::clear);
                    for (var changedState : List.of(BridgeRoadCandidates.Occupancy.OCCUPIED,
                            BridgeRoadCandidates.Occupancy.UNKNOWN)) {
                        var blocked = resolved.recheck(p -> p.equals(sorted.getLast()) ? changedState
                            : BridgeRoadCandidates.Occupancy.AIR, () -> true);
                        assertTrue(blocked.omittedClears().isEmpty());
                        assertThrows(IllegalArgumentException.class, () ->
                            BridgeRoadAudit.verify(plan, verified, split, resolved, blocked));
                        assertEquals(sorted.getLast(), blocked.observed().firstBlocked());
                    }
                    assertTrue(pair.recheck(p -> BridgeRoadCandidates.Occupancy.AIR, () -> true)
                        .omittedClears().isEmpty());
                    var current = new java.util.concurrent.atomic.AtomicBoolean(true);
                    assertThrows(IllegalArgumentException.class, () -> resolved.recheck(p -> {
                        current.set(false);
                        return BridgeRoadCandidates.Occupancy.AIR;
                    }, current::get));
                    assertThrows(IllegalArgumentException.class, () -> resolved.recheck(
                        p -> fail("expired review must not read"), current::get));
                    assertEquals(pair.clearCounts(), resolved.clearCounts());
                    assertThrows(UnsupportedOperationException.class, resolved.excludedSubgrade()::clear);
                    for (var p : resolved.excludedSubgrade().keySet()) {
                        assertEquals(verified.get(p), resolved.excludedSubgrade().get(p));
                        assertTrue(resolved.bridge().containsKey(p));
                        assertFalse(resolved.road().containsKey(p));
                    }
                    var sample = pair.duplicates().iterator().next();
                    var pos = new net.minecraft.util.math.BlockPos(sample.x(), sample.y(), sample.z());
                    var changed = aggregate.copyForIncrementalReuse();
                    changed.placementLayers.remove(pos);
                    var mismatch = new RoadSectionSnapshot(view, 1, changed, network, generated).planCells();
                    assertNull(mismatch.get(sample).matchedEdge());
                    var missingSurface = aggregate.copyForIncrementalReuse();
                    missingSurface.expectedRoadSurfaces.remove(pos.up());
                    assertNull(new RoadSectionSnapshot(view, 1, missingSurface, network, generated)
                        .planCells().get(sample).matchedEdge());
                    assertEquals(Set.of(sample), BridgeRoadCandidates.derive(design.source(), plan, split,
                        mismatch, mismatch).duplicates());
                    var tunnel = aggregate.copyForIncrementalReuse();
                    tunnel.expectedTunnelLining.add(pos);
                    var guarded = new RoadSectionSnapshot(view, 1, tunnel, network, generated).planCells();
                    assertTrue(guarded.values().stream().noneMatch(c -> c.matchedEdge() != null));
                    assertEquals(pair.duplicates(), BridgeRoadCandidates.derive(design.source(), plan, split,
                        guarded, guarded).duplicates());
                    // Incremental snapshots may retain only membership, a layer or the structure count.
                    for (var evidence : List.of("tunnel", "bridge", "tunnel_layer", "bridge_layer",
                            "tunnel_count", "bridge_count", "interior", "separated")) {
                        var partial = aggregate.copyForIncrementalReuse();
                        switch (evidence) {
                            case "tunnel" -> partial.tunnelBlocks.add(pos);
                            case "bridge" -> partial.bridgeBlocks.add(pos);
                            case "tunnel_layer" -> partial.placementLayers.put(pos,
                                com.plot.plugin.road.solid.RoadSolidLayer.TUNNEL);
                            case "bridge_layer" -> partial.placementLayers.put(pos,
                                com.plot.plugin.road.solid.RoadSolidLayer.BRIDGE);
                            case "tunnel_count" -> partial.tunnelCount++;
                            case "bridge_count" -> partial.bridgeCount++;
                            case "interior" -> partial.placementClearancePurposes.put(pos,
                                com.plot.plugin.road.pipeline.corridor.ClearancePurpose.TUNNEL_INTERIOR);
                            case "separated" -> partial.placementClearancePurposes.put(pos,
                                com.plot.plugin.road.pipeline.corridor.ClearancePurpose.GRADE_SEPARATION);
                        }
                        var cells = new RoadSectionSnapshot(view, 1, partial, network, generated).planCells();
                        assertTrue(cells.values().stream().noneMatch(c -> c.matchedEdge() != null), evidence);
                        assertEquals(originalRoad.keySet(), cells.keySet(), evidence);
                    }
                    var preview = new com.plot.plugin.road.RoadNetworkGenerator(generator).generatePreview(network, terrain);
                    var captured = new RoadSectionSnapshot(view, 1, preview.aggregate(), network, preview.networkResult());
                    assertTrue(captured.planCells().values().stream().anyMatch(c ->
                        "SUBGRADE".equals(c.role()) && edge.getId().equals(c.matchedEdge())));
                    var at = new Vec2d(sign * 32, 0);
                    network.registerCrossing(new com.plot.plugin.road.crossing.RoadCrossing(
                        "cross", road.getId(), 32, "other", 16, at,
                        com.plot.plugin.road.crossing.CrossingType.AT_GRADE, null, null, 64.0, null));
                    assertTrue(new RoadSectionSnapshot(view, 1, preview.aggregate(), network, preview.networkResult())
                        .planCells().values().stream().noneMatch(c -> c.matchedEdge() != null));
                    network.removeCrossing("cross");
                    network.registerStackCrossing(new com.plot.plugin.road.crossing.RoadStackCrossing(
                        "stack", road.getId(), at, 32, 64,
                        com.plot.plugin.road.crossing.CrossingType.GRADE_SEPARATED, 32.0, 64.0, 8.0, null));
                    assertTrue(new RoadSectionSnapshot(view, 1, preview.aggregate(), network, preview.networkResult())
                        .planCells().values().stream().noneMatch(c -> c.matchedEdge() != null));
                    network.removeStackCrossing("stack");
                    var extension = new Vec2d(sign * 100, 0);
                    network.createEdge(end.getId(), network.createNode(extension).getId(), List.of(b, extension), road.getId());
                    var multiple = new RoadSectionSnapshot(view, 1, aggregate, network, generated).planCells();
                    assertTrue(multiple.values().stream().noneMatch(c -> c.matchedEdge() != null));
                }
                assertEquals(mode.equals("grade") ? 136 : 0, pair.protectedWrites().size());
                assertEquals(mode.equals("grade") ? 112 : 0, pair.protectedClears());
                if (mode.equals("grade")) {
                    assertEquals(java.util.Map.of(RoadSectionView.Clearance.ROAD_HEADROOM, 84,
                        RoadSectionView.Clearance.SLOPE_EXCAVATION, 28), pair.clearCounts());
                    assertThrows(UnsupportedOperationException.class, pair.clearCounts()::clear);
                }
                assertEquals(!mode.equals("grade"), pair.firstConflict() == null);
                assertEquals(mode.equals("grade") ? 112 : 0, pair.protectedWrites().stream()
                    .map(pair.road()::get).filter(c -> "TUNNEL".equals(c.role()) && "minecraft:air".equals(c.target())).count());
                assertEquals(seams.below(), pair.protectedWrites().stream()
                    .map(pair.road()::get).filter(c -> "SUBGRADE".equals(c.role()) && "minecraft:coarse_dirt".equals(c.target())).count());
                assertTrue(pair.road().keySet().containsAll(pair.protectedWrites()));
                assertEquals(originalRoad, snapshot.planCells());
                assertThrows(UnsupportedOperationException.class, pair.bridge()::clear);
                assertEquals(deckCount + uncovered.size(), split.cells().size());
                assertEquals(expected - uncovered.size(), split.count(BridgeRoadImport.Boundary.SHARED));
                assertEquals(missing.size(), split.count(BridgeRoadImport.Boundary.END_EXTRA)
                    + split.count(BridgeRoadImport.Boundary.DECK_EXTRA)
                    + split.count(BridgeRoadImport.Boundary.HEIGHT_MISMATCH));
                assertEquals(0, split.count(BridgeRoadImport.Boundary.HEIGHT_MISMATCH));
                assertEquals(mode.equals("grade") ? 24 : 0, split.otherOverlaps().size());
                for (var p : deck) {
                    int x = 2 * p.getX() + 1, z = 2 * p.getZ() + 1;
                    int station10 = sign * (mode.equals("diagonal") ? 3 * x + 4 * z : 5 * x);
                    boolean inside = station10 >= 160 && station10 < 640;
                    var surface = result.expectedRoadSurfaces.get(p);
                    boolean shared = surface != null && edge.getId().equals(surface.roadId());
                    var kind = inside
                        ? (shared ? BridgeRoadImport.Boundary.SHARED : BridgeRoadImport.Boundary.DECK_EXTRA)
                        : (shared ? BridgeRoadImport.Boundary.END_SHARED : BridgeRoadImport.Boundary.END_EXTRA);
                    var xyz = new RoadSectionView.Position(p.getX(), p.getY(), p.getZ());
                    assertEquals(kind, split.cells().get(xyz));
                    assertEquals(inside, pair.bridge().containsKey(xyz));
                    assertEquals(!inside, pair.road().containsKey(xyz));
                    if (!inside) assertEquals(originalRoad.get(xyz), pair.road().get(xyz));
                }
                if (mode.equals("diagonal")) {
                    // Supercover includes partial edge cells that the road stamps can omit.
                    assertEquals(413, split.count(BridgeRoadImport.Boundary.SHARED));
                    assertEquals(39, split.count(BridgeRoadImport.Boundary.DECK_EXTRA));
                    assertEquals(12, split.count(BridgeRoadImport.Boundary.END_SHARED));
                    assertEquals(0, split.count(BridgeRoadImport.Boundary.END_EXTRA));
                    assertTrue(deckCount - missing.size() >= 48 * section.carriagewayWidth);
                    if (!missing.isEmpty()) assertTrue(missing.contains(report.firstGap()));
                } else {
                    assertEquals(48 * section.totalHardSurfaceWidthBlocks(), deckCount);
                    assertTrue(missing.isEmpty(), report::toString);
                    assertNull(report.firstGap());
                    assertEquals(0, coverage.roadOnly());
                }
                assertEquals(0, report.differentSurfaceMaterials());
                assertEquals(0, report.changedRoadTargets());
                assertEquals(0, report.changedRoadLayers());
                assertTrue(seams.seamColumns() > 0);
                assertEquals(0, seams.missing());
                assertEquals(0, seams.steps());
                assertEquals(0, seams.overhead());
                if (mode.equals("grade")) assertTrue(seams.below() > 0);
                assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
            } finally {
                detach.run();
            }
            assertEquals(originalWrites, roadWrites(result), mode + "/" + sign);
        }
    }
    @Test void flatRoadPlanMatchesInteriorDeckInBothDirections() {
        for (int lanes : new int[]{1, 2}) for (boolean alongX : new boolean[]{true, false})
        for (int sign : new int[]{1, -1}) {
            var config = new RoadSystemConfig("road_system");
            config.setLaneCount(lanes);
            config.setDefaultLaneWidth(lanes == 1 ? 5 : 4);
            config.setCenterLineStyle(CenterLineStyle.NONE);
            config.setLaneDividers(false);
            config.setIncludeSidewalk(false);
            config.setIncludeBikeLane(false);
            config.setIncludeShoulder(false);
            config.setIncludeMedian(false);
            config.setSelectedMaterial("minecraft:stone");
            var network = new RoadNetwork();
            var road = network.createRoadForAdopt(config);
            var a = new Vec2d(0, 0);
            var b = alongX ? new Vec2d(sign * 64, 0) : new Vec2d(0, sign * 64);
            var start = network.createNode(a);
            var end = network.createNode(b);
            var edge = network.createEdge(start.getId(), end.getId(), List.of(a, b), road.getId());
            var generator = new RoadGenerator(config, SnapshotCoordinateService.uniformScale(1),
                BlockProjectionHandler.getInstance());
            var outcome = generator.generateEdgeOutcome(network, edge, start, end, new FlatTerrainSampler(64), null);
            assertTrue(outcome.isSuccess());
            var result = outcome.geometry();
            var section = road.getCrossSection().copy().resolve(config);
            var view = new RoadSectionView("p", "a.plot", "w", "dim", "proj", road.getId(), edge.getId(),
                1, 0, 0, b.x, b.y, result.buildProfile.elevationAtWorldStation(0),
                section.carriagewayWidth, 0, 64, RoadSectionSnapshot.bands(section, "test"), List.of());
            var snapshot = new RoadSectionSnapshot(view, 1, result);
            assertEquals(lanes == 1 ? 5 : 8, section.carriagewayWidth);
            var design = BridgeRoadImport.create("interior", snapshot.current(1, 1).slice(16, 48));
            var plan = BeamSectionTest.plan(design);
            var detach = RoadSectionView.register(new RoadSectionView.Reader() {
                public RoadSectionView get() { return snapshot.current(1, 1); }
                public java.util.Optional<Set<RoadSectionView.Position>> surfaces() {
                    return java.util.Optional.of(snapshot.surfaces());
                }
                public java.util.Optional<Map<RoadSectionView.Position, RoadSectionView.Cell>> planCells() {
                    return java.util.Optional.of(snapshot.planCells());
                }
                public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return snapshot.inspect(p); }
                public Map<RoadSectionView.Position, RoadSectionView.Cell> columns(Set<RoadSectionView.Column> c) {
                    return snapshot.columns(c);
                }
            });
            try {
                var report = BridgeRoadImport.compare(design, plan);
                assertEquals(0, report.unmatchedSurfaces(), report::toString);
                var pair = report.candidates().orElseThrow();
                assertEquals(plan.writes().size(), pair.bridge().size());
                assertTrue(pair.duplicates().isEmpty());
                assertTrue(pair.protectedWrites().isEmpty());
                assertNull(pair.firstConflict());
                assertTrue(pair.unresolved().isEmpty());
                assertEquals(new BridgeRoadImport.Coverage(32 * section.carriagewayWidth, 0, null),
                    report.coverage().orElseThrow());
                assertEquals(0, report.differentSurfaceMaterials(), report::toString);
                assertEquals(0, report.changedRoadTargets(), report::toString);
                assertEquals(0, report.changedRoadLayers(), report::toString);
                assertTrue(report.overlappingWrites() >= 32 * section.carriagewayWidth);
                var seams = BridgeRoadSeams.inspect(BridgeProject.empty().add(design), design, plan);
                assertEquals(2 * section.carriagewayWidth, seams.seamColumns());
                assertEquals(0, seams.missing());
                assertEquals(0, seams.steps());
                assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
            } finally {
                detach.run();
            }
            // Removing even one expected interior position must disable inferred centering.
            var hole = result.expectedRoadSurfaces.keySet().stream()
                .filter(p -> (alongX ? p.getX() : p.getZ()) == sign * 25).findFirst().orElseThrow();
            result.expectedRoadSurfaces.remove(hole);
            var incomplete = new RoadSectionSnapshot(view, 1, result);
            assertNull(incomplete.current(1, 1).bands().rasterCenter());
        }
    }
}
