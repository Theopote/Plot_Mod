package com.plot.plugin.bridge;

import com.plot.api.world.RoadSectionView;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeRoadImportTest {
    private static RoadSectionView source(String project, int y) {
        return new RoadSectionView(project, "a.plot", "server", "overworld", "projection",
            "road", "edge", 1, -20, 0, 20, 0, y, 7, 0, 40, new RoadSectionView.Bands(1, 1, 2, 3, 1, "road"), java.util.List.of());
    }

    @Test void reportsSeamsAndMultiLevelConflictsWithoutTakingOwnership() {
        var view = source("p", 63);
        var design = BridgeRoadImport.create("bridge", view.slice(5, 35));
        var plan = BeamSectionTest.plan(design);
        var project = BridgeProject.empty().add(design)
            .add(BridgeRoadImport.create("other", view.slice(4, 6)))
            .add(BridgeRoadImport.create("touch", view.slice(35, 40)));
        var entries = new java.util.HashMap<RoadSectionView.Position, RoadSectionView.Cell>();
        var road = new RoadSectionView.Cell("minecraft:stone", "ROAD", "road");
        for (int z = -7; z <= 7; z++) {
            entries.put(new RoadSectionView.Position(-16, 63, z), road);
            if (z != 0) entries.put(new RoadSectionView.Position(15, z == 1 ? 66 : 63, z), road);
        }
        entries.put(new RoadSectionView.Position(0, 40, 0), new RoadSectionView.Cell("minecraft:air", "CUT", null));
        entries.put(new RoadSectionView.Position(0, 64, 0), road);
        entries.put(new RoadSectionView.Position(0, 65, 0), new RoadSectionView.Cell("minecraft:air", "CLEAR", null));
        entries.put(new RoadSectionView.Position(0, 90, 0), road);
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return view; }
            public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return entries.get(p); }
            public java.util.Map<RoadSectionView.Position, RoadSectionView.Cell> columns(
                    java.util.Set<RoadSectionView.Column> columns) {
                assertTrue(entries.keySet().stream().allMatch(p -> columns.contains(p.column())));
                return entries;
            }
        });
        try {
            var report = BridgeRoadSeams.inspect(project, design, plan);
            assertEquals(new BridgeRoadSeams.Report(1, 1, 30, 1, 1, 1), report);
            assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
            assertThrows(IllegalArgumentException.class, () -> BridgeRoadSeams.inspect(BridgeProject.empty(), design, plan));
        } finally {
            detach.run();
        }
    }
    @Test void polylineSlicePreservesStationsAndPersistsOnlyActualBends(@TempDir Path dir) throws Exception {
        var via = java.util.List.of(new RoadSectionView.Vertex(0, 0, 30));
        var road = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1, -30, 0,
            0, 30, 63, 7, 0, 60, new RoadSectionView.Bands(0, 0, 0, 0, 0, "road"), java.util.List.of(), via);
        var bent = BridgeRoadImport.create("bend", road.slice(5, 50));
        assertEquals(-25, bent.alignment().x1(), 1e-8);
        assertEquals(20, bent.alignment().z2(), 1e-8);
        assertEquals(java.util.List.of(new BridgePath.Point(0, 0)), bent.alignment().shape().via());
        assertEquals(45, BridgePath.resolve(bent.alignment(), 7).length(), 1e-8);
        assertTrue(BeamSectionTest.plan(bent).importOnly());
        var leg = BridgeRoadImport.create("leg", road.slice(30, 50));
        assertNull(leg.alignment().shape());
        assertEquals(0, leg.alignment().z1());
        var store = new BridgeStore(dir, "p", "a.plot");
        var project = store.load().add(bent).add(leg);
        store.save(project);
        assertEquals(project, store.load());
        assertThrows(IllegalArgumentException.class, () -> new RoadSectionView("p", "a", "w", "d",
            "proj", "r", "edge", 1, -30, 0, 0, 30, 63, 7, 0, 60, road.bands(),
            java.util.List.of(), java.util.List.of(new RoadSectionView.Vertex(0, 0, 31))));
    }
    @Test void exportedCellsSurviveRoadPreviewCleanupButExpireOnRevisionAndTerrainChange() {
        var source = source("p", 63);
        var road = new com.plot.plugin.road.solid.RoadGenerationResult(40);
        var p = new net.minecraft.util.math.BlockPos(3, 63, 0);
        var layer = com.plot.plugin.road.solid.RoadSolidLayer.ROAD;
        road.placementRecords.put(p, new com.plot.core.command.BlockRecord(p, "minecraft:air", "minecraft:stone"));
        road.placementLayers.put(p, layer);
        road.expectedRoadSurfaces.put(p, new com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface(
            p, "minecraft:stone", layer, "road"));
        var captured = new com.plot.plugin.road.RoadSectionSnapshot(source, 11, road);
        road.placementRecords.clear();
        road.placementLayers.clear();
        road.expectedRoadSurfaces.clear();
        assertSame(source, captured.current(1, 11));
        assertNull(captured.current(2, 11));
        assertNull(captured.current(1, 12));
        var pos = new RoadSectionView.Position(3, 63, 0);
        assertEquals(new RoadSectionView.Cell("minecraft:stone", "ROAD", "road"), captured.inspect(pos));
        for (int i = 0; i <= 32768; i++) {
            var block = p.east(i);
            road.placementRecords.put(block, new com.plot.core.command.BlockRecord(block, "minecraft:air", "minecraft:stone"));
        }
        var large = new com.plot.plugin.road.RoadSectionSnapshot(source, 11, road);
        assertSame(source, large.current(1, 11));
        assertThrows(IllegalArgumentException.class, () -> large.inspect(pos));
    }
    @Test void diagonalSlicePreservesDirectionAndProviderReplacementCannotLeak() {
        var bands = source("p", 63).bands();
        var diagonal = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1, 30, 40,
            0, 0, 63, 7, 0, 50, bands, java.util.List.of());
        var d = BridgeRoadImport.create("diagonal", diagonal.slice(10, 40));
        assertEquals(24, d.alignment().x1(), 1e-9);
        assertEquals(32, d.alignment().z1(), 1e-9);
        assertEquals(6, d.alignment().x2(), 1e-9);
        assertEquals(8, d.alignment().z2(), 1e-9);
        assertTrue(BeamSectionTest.plan(d).importOnly());
        var old = RoadSectionView.register(reader(source("other", 80)));
        var current = RoadSectionView.register(reader(diagonal));
        try {
            old.run();
            assertSame(diagonal, RoadSectionView.selected());
        } finally {
            current.run();
        }
        assertNull(RoadSectionView.selected());
    }

    private static RoadSectionView.Reader reader(RoadSectionView view) {
        return new RoadSectionView.Reader() {
            public RoadSectionView get() { return view; }
            public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return null; }
        };
    }
    @Test void refusesCrowdedAndOverBudgetChangesWithoutFlattening() {
        for (int spacing : new int[]{2, 4}) {
            int changes = spacing == 2 ? 2 : 32;
            int length = (changes + 1) * spacing;
            var levels = new java.util.ArrayList<Integer>();
            for (int i = 0; i <= length; i++)
                levels.add(63 + Math.min(changes, i / spacing) % 2);
            var road = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1,
                0, 0, length, 0, 63, 7, 0, length, source("p", 63).bands(), levels);
            var failure = assertThrows(IllegalArgumentException.class,
                () -> BridgeRoadImport.create("dense", road));
            assertEquals("road_grade", failure.getMessage());
        }
    }

    @Test void isolatedCrestAndDipMatchEveryColumnAfterSyncAndReload(@TempDir Path dir) throws Exception {
        for (int sign : new int[]{-1, 1}) {
            var levels = new java.util.ArrayList<Integer>();
            for (int i = 0; i <= 40; i++)
                levels.add(63 + (i >= 8 && i < 16 ? 1 : i >= 22 && i < 33 ? -1 : 0));
            var road = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1,
                0, 0, sign * 40, 0, 63, 7, 0, 40, source("p", 63).bands(), levels);
            var original = BridgeRoadImport.create("hills", road.slice(4, 36));
            var synced = BridgeRoadImport.resync(original, road);
            assertEquals(8, synced.profile().controls().size());
            var store = new BridgeStore(dir.resolve("sign" + sign), "p", "a.plot");
            var project = store.load().add(synced);
            store.save(project);
            assertEquals(project, store.load());
            var plan = BeamSectionTest.plan(store.load().bridges().getFirst());
            assertTrue(plan.importOnly());
            assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
            var columns = new java.util.HashSet<Integer>();
            plan.roles().forEach((w, role) -> {
                if (role == BridgeProject.Role.DECK_SURFACE) {
                    int i = sign > 0 ? w.x() : -1 - w.x();
                    columns.add(i);
                    assertEquals(levels.get(i).intValue(), w.y());
                }
            });
            assertEquals(32, columns.size());
        }
    }

    @Test void gradedSourcesRequireExactColumnAgreementInBothDirections() {
        var levels = new java.util.ArrayList<Integer>();
        for (int i = 0; i <= 32; i++) levels.add(63 + (i + 4) / 8);
        var bands = source("p", 63).bands();
        for (int sign : new int[]{-1, 1}) {
            var road = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1, 0, 0,
                sign * 32, 0, 63, 7, 0, 32, bands, levels);
            var d = BridgeRoadImport.create("grade", road);
            assertEquals(68, d.profile().endY());
            var plan = BeamSectionTest.plan(d);
            plan.roles().forEach((w, role) -> {
                if (role == BridgeProject.Role.DECK_SURFACE)
                    assertEquals(road.surfaceAt((w.x() + .5) * sign), w.y());
            });
        }
        levels.set(10, 67);
        var broken = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1, 0, 0,
            32, 0, 63, 7, 0, 32, bands, levels);
        assertThrows(IllegalArgumentException.class, () -> BridgeRoadImport.create("broken", broken));
    }
    @Test void exactCellComparisonIsReadOnlyAndRefusesStaleSelections() {
        var live = new java.util.concurrent.atomic.AtomicReference<>(source("p", 63));
        var design = BridgeRoadImport.create("test", live.get());
        var plan = BeamSectionTest.plan(design);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return live.get(); }
            public RoadSectionView.Cell inspect(RoadSectionView.Position pos) {
                calls.incrementAndGet();
                if (pos.y() != 63) return null;
                return new RoadSectionView.Cell("minecraft:air", "CUT", pos.x() < 0 ? "road" : "other");
            }
        });
        try {
            var result = BridgeRoadImport.compare(design, plan);
            assertEquals(600, result.overlappingWrites());
            assertEquals(600, result.differingTargets());
            assertEquals(300, result.unmatchedSurfaces());
            assertEquals(plan.writes().size(), calls.get());
            live.set(source("other", 63));
            assertThrows(IllegalArgumentException.class, () -> BridgeRoadImport.compare(design, plan));
            live.set(source("p", 64));
            assertThrows(IllegalArgumentException.class, () -> BridgeRoadImport.compare(design, plan));
            assertEquals(plan.writes().size(), calls.get());
        } finally {
            detach.run();
        }
        assertNull(RoadSectionView.selected());
        assertThrows(IllegalArgumentException.class, () -> BridgeRoadImport.compare(design, plan));
        assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
    }
    @Test void importNeverGrantsConstructionEvenOnCopyOrReload(@TempDir Path dir) throws Exception {
        var slice = source("p", 63).slice(4, 36);
        var d = BridgeRoadImport.create("read", slice);
        assertEquals(-16, d.alignment().x1());
        assertEquals(16, d.alignment().x2());
        assertEquals(64, d.elevation());
        assertEquals(15, d.section().width());
        assertEquals(BridgeCrossSection.Kind.MEDIAN, d.section().crossSection().bands().get(4).kind());
        var store = new BridgeStore(dir, "p", "a.plot");
        store.save(store.load().add(d).add(d.copy("copy").applyPreset(BridgeProject.BOX)));
        for (var saved : store.load().bridges()) {
            assertEquals(slice, saved.source());
            var plan = BeamSectionTest.plan(saved);
            assertTrue(plan.isUsableForPreview(plan.key(), plan.job()));
            assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
            var queue = new com.plot.infrastructure.event.block.BlockPlacementScheduler();
            var job = new BridgeBuild(queue, ApproachChecks.approachAccess(plan,
                new ApproachChecks.WorldBackedApproachSite(), new java.util.HashMap<>()), plan.key(), "blocked");
            assertThrows(IllegalStateException.class, () -> job.start(plan, plan.job(), cmd -> fail()));
            assertFalse(queue.isBusy());
        }
    }

    @Test void sliceAndResyncAreExplicitAndScoped() {
        var source = source("p", 63);
        var d = BridgeRoadImport.create("demo", source.slice(2, 30)).applyPreset(BridgeProject.TWIN);
        assertThrows(IllegalArgumentException.class, () -> source.slice(-1, 5));
        assertThrows(IllegalArgumentException.class, () -> source.slice(4, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> BridgeRoadImport.resync(d, source("other", 70)));
        var synced = BridgeRoadImport.resync(d, source("p", 70));
        assertEquals(71, synced.elevation());
        assertEquals(64, d.elevation());
        assertEquals(BridgeProject.PRESETS.get(BridgeProject.TWIN), synced.section());
        assertEquals(d.id(), synced.id());
        assertEquals(d.section(), synced.section());
        assertEquals(d.alignment(), synced.alignment());
        assertNotEquals(d.source().digest(), synced.source().digest());
    }
}
