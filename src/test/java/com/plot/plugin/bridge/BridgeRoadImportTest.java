package com.plot.plugin.bridge;

import com.plot.api.world.RoadSectionView;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeRoadImportTest {
    @Test void oversizedClearanceSurveyReadsNothingAndPreservesUnknowns() {
        var cells = new java.util.HashMap<RoadSectionView.Position, RoadSectionView.Cell>();
        for (int i = 0; i <= 4096; i++) cells.put(new RoadSectionView.Position(i, 64, 0),
            new RoadSectionView.Cell("minecraft:air", "TUNNEL", null));
        var pair = new BridgeRoadCandidates(java.util.Map.copyOf(cells), java.util.Map.of(), java.util.Map.of(),
            java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Set.of(), cells.keySet(), java.util.Set.of(),
            java.util.Map.of(RoadSectionView.Clearance.UNKNOWN, cells.size()), null);
        assertEquals(new BridgeRoadCandidates.Survey(0, 0, cells.size(), new RoadSectionView.Position(0, 64, 0)),
            pair.survey(p -> fail("over-budget survey must not read the world")));
    }

    private static RoadSectionView source(String project, int y) {
        return new RoadSectionView(project, "a.plot", "server", "overworld", "projection",
            "road", "edge", 1, -20, 0, 20, 0, y, 7, 0, 40, new RoadSectionView.Bands(1, 1, 2, 3, 1, "road"), java.util.List.of());
    }

    @Test void candidatesPreserveOverlaysAndForeignClearsAndRefuseChangedEvidence() {
        var road = source("p", 63);
        var d = BridgeRoadImport.create("conflict", road.slice(5, 35));
        var plan = BeamSectionTest.plan(d);
        var mark = new RoadSectionView.Position(0, 63, 0);
        var clear = new RoadSectionView.Position(0, 50, 0);
        var outside = new RoadSectionView.Position(19, 63, 0);
        var overlay = new RoadSectionView.Cell("minecraft:white_concrete", "MARKING", "road", "minecraft:stone", "ROAD");
        var cut = new RoadSectionView.Cell("minecraft:air", "CUT", null);
        var other = new RoadSectionView.Cell("minecraft:stone", "ROAD", "other");
        var full = new java.util.HashMap<>(java.util.Map.of(mark, overlay, clear, cut, outside, other));
        var points = java.util.Map.copyOf(full);
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return road; }
            public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return points.get(p); }
            public java.util.Optional<java.util.Set<RoadSectionView.Position>> surfaces() {
                return java.util.Optional.of(java.util.Set.of(mark));
            }
            public java.util.Optional<java.util.Map<RoadSectionView.Position, RoadSectionView.Cell>> planCells() {
                return java.util.Optional.of(full);
            }
        });
        try {
            var pair = BridgeRoadImport.compare(d, plan).candidates().orElseThrow();
            assertEquals(points, pair.road());
            assertEquals(java.util.Set.of(clear), pair.protectedWrites());
            assertEquals(1, pair.protectedClears());
            assertEquals(java.util.Map.of(RoadSectionView.Clearance.UNKNOWN, 1), pair.clearCounts());
            assertEquals(clear, pair.firstConflict());
            assertEquals(java.util.Set.of(mark), pair.duplicates());
            assertEquals(java.util.Set.of(mark), pair.unresolved());
            full.remove(mark);
            assertEquals(overlay, pair.road().get(mark));
            assertThrows(IllegalArgumentException.class, () -> BridgeRoadImport.compare(d, plan));
            assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
        } finally {
            detach.run();
        }
    }

    @Test void reverseCoverageUsesHalfOpenSliceAndExactDeckHeight() {
        var road = source("p", 63);
        var design = BridgeRoadImport.create("slice", road.slice(5.5, 35.5));
        var plan = BeamSectionTest.plan(design);
        var first = new RoadSectionView.Position(-15, 64, 0);
        var entries = java.util.Set.of(first,
            new RoadSectionView.Position(-15, 63, 0), // exact start
            new RoadSectionView.Position(-16, 63, 12), // before start
            new RoadSectionView.Position(15, 63, 12), // exact end
            new RoadSectionView.Position(14, 63, 12)); // outside deck width
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return road; }
            public RoadSectionView.Cell inspect(RoadSectionView.Position p) {
                return entries.contains(p) ? new RoadSectionView.Cell("minecraft:stone", "ROAD", "road") : null;
            }
            public java.util.Optional<java.util.Set<RoadSectionView.Position>> surfaces() {
                return java.util.Optional.of(entries);
            }
        });
        try {
            var report = BridgeRoadImport.compare(design, plan);
            assertEquals(new BridgeRoadImport.Coverage(3, 2, first), report.coverage().orElseThrow());
            var split = report.partition().orElseThrow();
            assertEquals(BridgeRoadImport.Boundary.ROAD_ONLY, split.cells().get(first));
            assertEquals(BridgeRoadImport.Boundary.SHARED, split.cells().get(new RoadSectionView.Position(-15, 63, 0)));
            assertThrows(UnsupportedOperationException.class, split.cells()::clear);
            assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
        } finally {
            detach.run();
        }
    }

    @Test void partitionSeparatesHeightConflictAndRejectsInconsistentEdgeEvidence() {
        var road = source("p", 63);
        var design = BridgeRoadImport.create("sample", road.slice(5, 35));
        var plan = BeamSectionTest.plan(design);
        var upper = new RoadSectionView.Position(0, 64, 0);
        var lower = new RoadSectionView.Position(0, 63, 0);
        var inconsistent = new java.util.concurrent.atomic.AtomicBoolean();
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return road; }
            public RoadSectionView.Cell inspect(RoadSectionView.Position p) {
                if (!p.equals(lower)) return null;
                return new RoadSectionView.Cell("minecraft:air", "CUT", inconsistent.get() ? "road" : null);
            }
            public java.util.Optional<java.util.Set<RoadSectionView.Position>> surfaces() {
                return java.util.Optional.of(java.util.Set.of(upper));
            }
        });
        try {
            var split = BridgeRoadImport.compare(design, plan).partition().orElseThrow();
            assertEquals(BridgeRoadImport.Boundary.HEIGHT_MISMATCH, split.cells().get(lower));
            assertEquals(BridgeRoadImport.Boundary.ROAD_ONLY, split.cells().get(upper));
            assertEquals(java.util.Set.of(lower), split.otherOverlaps());
            inconsistent.set(true);
            assertThrows(IllegalArgumentException.class, () -> BridgeRoadImport.compare(design, plan));
            assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
        } finally {
            detach.run();
        }
    }

    @Test void reverseCoverageDoesNotAssignEquidistantBendToEitherSlice() {
        var road = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1,
            -30, 0, 0, 30, 63, 7, 0, 60, new RoadSectionView.Bands(0, 0, 0, 0, 0, "road"),
            java.util.List.of(), java.util.List.of(new RoadSectionView.Vertex(0, 0, 30)));
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return road; }
            public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return null; }
            public java.util.Optional<java.util.Set<RoadSectionView.Position>> surfaces() {
                return java.util.Optional.of(java.util.Set.of(new RoadSectionView.Position(-2, 63, 1)));
            }
        });
        try {
            for (var slice : java.util.List.of(road.slice(0, 30), road.slice(30, 60))) {
                var d = BridgeRoadImport.create("bend", slice);
                assertTrue(BridgeRoadImport.compare(d, BeamSectionTest.plan(d)).coverage().isEmpty());
            }
        } finally {
            detach.run();
        }
    }

    @Test void reverseCoverageRejectsSnapshotReplacementDuringEnumeration() {
        var live = new java.util.concurrent.atomic.AtomicReference<>(source("p", 63));
        var before = live.get();
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return live.get(); }
            public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return null; }
            public java.util.Optional<java.util.Set<RoadSectionView.Position>> surfaces() {
                live.set(source("p", 63));
                return java.util.Optional.of(java.util.Set.of());
            }
        });
        try {
            assertThrows(IllegalArgumentException.class, before::selectedSurfaces);
        } finally {
            detach.run();
        }
    }

    @Test void comparisonExpiresOnRecaptureOrCompetingDesignEvenWithSameGeometry() {
        var road = source("p", 63);
        var project = BridgeProject.empty().add(BridgeRoadImport.create("first", road));
        var job = java.util.UUID.randomUUID();
        var review = new BridgeRuntime.RoadReview(job, project, road, null, null, null, null, null, 1);
        assertTrue(review.matches(job, project, road));
        assertFalse(review.matches(job, project, null));
        assertFalse(review.matches(java.util.UUID.randomUUID(), project, road));
        var recaptured = source("p", 63);
        assertEquals(road, recaptured);
        assertFalse(review.matches(job, project, recaptured));
        assertFalse(review.matches(job, project.add(BridgeRoadImport.create("second", road)), road));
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
            assertEquals(new BridgeRoadSeams.Report(1, 1, 30, 1, 1, 1, 0, 0), report);
            assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
            assertThrows(IllegalArgumentException.class, () -> BridgeRoadSeams.inspect(BridgeProject.empty(), design, plan));
        } finally {
            detach.run();
        }
    }
    @Test void foldedSourceUsesEachEndTangentAndCountsOnlyItsOwnDetails(@TempDir Path dir) throws Exception {
        var palette = new RoadSectionView.Palette("minecraft:stone", "minecraft:stone", "minecraft:stone",
            "minecraft:stone", "minecraft:stone", new RoadSectionView.Accent("minecraft:andesite", .25f));
        var road = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1, -30, 0,
            0, 30, 63, 7, 0, 60, new RoadSectionView.Bands(0, 0, 0, 0, 0, "road", palette),
            java.util.List.of(), java.util.List.of(new RoadSectionView.Vertex(0, 0, 30)));
        var d = BridgeRoadImport.create("bend", road.slice(5, 50));
        var plan = BeamSectionTest.plan(d);
        var store = new BridgeStore(dir, "p", "a.plot");
        var project = store.load().add(d);
        store.save(project);
        assertEquals(project, store.load());
        var entries = new java.util.HashMap<RoadSectionView.Position, RoadSectionView.Cell>();
        var paving = new RoadSectionView.Cell("minecraft:stone", "ROAD", "r");
        for (int k = -3; k <= 3; k++) {
            entries.put(new RoadSectionView.Position(-26, 63, k), paving);
            entries.put(new RoadSectionView.Position(k, 63, 20), paving);
        }
        entries.put(new RoadSectionView.Position(-15, 63, 0), new RoadSectionView.Cell(
            "minecraft:white_concrete", "MARKING", "r", "minecraft:andesite", "ROAD"));
        for (int y = 64; y <= 65; y++) entries.put(new RoadSectionView.Position(-15, y, 2),
            new RoadSectionView.Cell("minecraft:stone", "SIDEWALK", "r", "minecraft:stone", "SIDEWALK"));
        entries.put(new RoadSectionView.Position(-16, 64, 2), new RoadSectionView.Cell(
            "minecraft:stone", "SIDEWALK", "other", "minecraft:stone", "SIDEWALK"));
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return road; }
            public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return entries.get(p); }
            public java.util.Map<RoadSectionView.Position, RoadSectionView.Cell> columns(
                    java.util.Set<RoadSectionView.Column> columns) {
                var selected = new java.util.HashMap<RoadSectionView.Position, RoadSectionView.Cell>();
                entries.forEach((p, cell) -> { if (columns.contains(p.column())) selected.put(p, cell); });
                return selected;
            }
        });
        try {
            var result = BridgeRoadSeams.inspect(project, d, plan);
            assertEquals(14, result.seamColumns());
            assertEquals(0, result.missing());
            assertEquals(1, result.accentColumns());
            assertEquals(1, result.raisedEdges());
            assertEquals(3, result.overhead());
            assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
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
    @Test void projectReplacementDuringSelectionOrFinalValidationCannotReturnOldSnapshot() {
        var old = source("p", 63);
        var other = source("replacement", 63);
        for (int switchAt : new int[]{1, 2}) {
            var replacement = new java.util.concurrent.atomic.AtomicReference<Runnable>();
            var detach = RoadSectionView.register(new RoadSectionView.Reader() {
                int reads;
                public RoadSectionView get() {
                    if (++reads == switchAt) replacement.set(RoadSectionView.register(reader(other)));
                    return old;
                }
                public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return null; }
            });
            try {
                if (switchAt == 1) assertNull(RoadSectionView.selected());
                else assertEquals("road_source", assertThrows(IllegalArgumentException.class, old::planCells).getMessage());
                assertSame(other, RoadSectionView.selected());
                assertThrows(IllegalArgumentException.class, old::selectedSurfaces);
            } finally {
                detach.run();
                if (replacement.get() != null) replacement.get().run();
            }
        }
    }

    @Test void equalGeometryRecaptureDuringCellOrColumnReadInvalidatesResults() {
        var original = source("p", 63);
        var live = new java.util.concurrent.atomic.AtomicReference<>(original);
        var pos = new RoadSectionView.Position(0, 63, 0);
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return live.get(); }
            public RoadSectionView.Cell inspect(RoadSectionView.Position p) {
                live.set(source("p", 63));
                return new RoadSectionView.Cell("minecraft:stone", "ROAD", "edge");
            }
            public java.util.Map<RoadSectionView.Position, RoadSectionView.Cell> columns(
                    java.util.Set<RoadSectionView.Column> columns) {
                return java.util.Map.of(pos, inspect(pos));
            }
        });
        try {
            assertEquals("road_source", assertThrows(IllegalArgumentException.class,
                () -> original.inspect(java.util.Set.of(pos))).getMessage());
            assertEquals(original, live.get());
            assertNotSame(original, live.get());
            live.set(original);
            assertEquals("road_source", assertThrows(IllegalArgumentException.class,
                () -> original.inspectColumns(java.util.Set.of(new RoadSectionView.Column(0, 0)))).getMessage());
        } finally {
            detach.run();
        }
    }

    @Test void deletedNetworkEdgeInvalidatesAssociationButKeepsSavedDesign(@TempDir Path dir) throws Exception {
        var manager = new com.plot.plugin.road.manager.RoadNetworkManager(
            new com.plot.plugin.config.RoadSystemConfig("test"), new com.plot.plugin.road.manager.RoadProjectStatus());
        var network = manager.getNetwork();
        var a = new com.plot.api.geometry.Vec2d(-20, 0);
        var b = new com.plot.api.geometry.Vec2d(20, 0);
        var edge = network.createEdge(network.createNode(a).getId(), network.createNode(b).getId(),
            java.util.List.of(a, b), network.createRoad().getId());
        var road = new RoadSectionView("p", "a.plot", "server", "overworld", "projection",
            edge.getRoadId(), edge.getId(), manager.getNetworkRevision(), -20, 0, 20, 0, 63, 7, 0, 40,
            source("p", 63).bands(), java.util.List.of());
        var captured = new com.plot.plugin.road.RoadSectionSnapshot(road, 11,
            new com.plot.plugin.road.solid.RoadGenerationResult(40));
        var design = BridgeRoadImport.create("saved", road.slice(4, 36));
        var store = new BridgeStore(dir, "p", "a.plot");
        store.save(store.load().add(design));
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return captured.current(manager.getNetworkRevision(), 11); }
            public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return captured.inspect(p); }
        });
        try {
            assertSame(road, RoadSectionView.selected());
            var plan = BeamSectionTest.plan(design);
            BridgeRoadImport.compare(design, plan);
            manager.deleteEdge(edge.getId());
            assertNull(manager.getNetwork().getEdge(edge.getId()));
            assertNull(RoadSectionView.selected());
            assertThrows(IllegalArgumentException.class, () -> BridgeRoadImport.compare(design, plan));
            var saved = store.load().bridges().getFirst();
            assertEquals(design, saved);
            assertThrows(IllegalArgumentException.class, () -> BridgeRoadImport.resync(saved, RoadSectionView.selected()));
            assertTrue(BeamSectionTest.plan(saved).importOnly());
        } finally {
            detach.run();
        }
    }

    @Test void exportedCellsSurviveRoadPreviewCleanupButExpireOnRevisionAndTerrainChange() {
        var source = source("p", 63);
        var road = new com.plot.plugin.road.solid.RoadGenerationResult(40);
        var p = new net.minecraft.util.math.BlockPos(3, 63, 0);
        var layer = com.plot.plugin.road.solid.RoadSolidLayer.ROAD;
        road.placementRecords.put(p, new com.plot.core.command.BlockRecord(p, "minecraft:air", "minecraft:stone"));
        road.placementLayers.put(p, layer);
        road.expectedRoadSurfaces.put(p, new com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface(
            p, "minecraft:stone", layer, "edge"));
        var captured = new com.plot.plugin.road.RoadSectionSnapshot(source, 11, road);
        road.placementRecords.clear();
        road.placementLayers.clear();
        road.expectedRoadSurfaces.clear();
        assertSame(source, captured.current(1, 11));
        assertNull(captured.current(2, 11));
        assertNull(captured.current(1, 12));
        var pos = new RoadSectionView.Position(3, 63, 0);
        assertEquals(new RoadSectionView.Cell("minecraft:stone", "ROAD", "road", "minecraft:stone", "ROAD"),
            captured.inspect(pos));
        for (int i = 0; i <= 32768; i++) {
            var block = p.east(i);
            road.placementRecords.put(block, new com.plot.core.command.BlockRecord(block, "minecraft:air", "minecraft:stone"));
        }
        var large = new com.plot.plugin.road.RoadSectionSnapshot(source, 11, road);
        assertSame(source, large.current(1, 11));
        assertThrows(IllegalArgumentException.class, () -> large.inspect(pos));
    }
    @Test void resolvedRoadPaletteSurvivesReloadAndExplicitSync(@TempDir Path dir) throws Exception {
        var config = new com.plot.plugin.config.RoadSystemConfig("road_system");
        config.setSelectedMaterial("minecraft:bricks");
        config.setIncludeShoulder(true);
        config.setShoulderWidth(1);
        config.setIncludeBikeLane(true);
        config.setBikeLaneWidth(1);
        config.setIncludeSidewalk(true);
        config.setSidewalkWidth(2);
        config.setSelectedSidewalkMaterial("minecraft:quartz_block");
        var section = com.plot.plugin.road.model.section.ResolvedCrossSection.fromConfig(config);
        var bands = com.plot.plugin.road.RoadSectionSnapshot.bands(section, "test");
        var road = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1,
            0, 0, 32, 0, 63, section.carriagewayWidth, 0, 32, bands, java.util.List.of());
        var d = BridgeRoadImport.create("palette", road);
        assertEquals(section.totalHardSurfaceWidthBlocks(), d.section().width());
        var materials = d.section().crossSection().bands().stream().map(BridgeCrossSection.Band::material).toList();
        assertEquals(java.util.List.of("minecraft:quartz_block", section.bikeLaneMaterial,
            section.shoulderMaterial, "minecraft:bricks", section.shoulderMaterial,
            section.bikeLaneMaterial, "minecraft:quartz_block"), materials);
        var store = new BridgeStore(dir, "p", "a.plot");
        var project = store.load().add(d);
        store.save(project);
        assertEquals(project, store.load());
        var plan = BeamSectionTest.plan(d);
        for (var state : materials) assertTrue(plan.writes().stream().anyMatch(w -> state.equals(w.state())));
        config.setSelectedMaterial("minecraft:granite");
        var changed = com.plot.plugin.road.model.section.ResolvedCrossSection.fromConfig(config);
        var live = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1,
            0, 0, 32, 0, 63, changed.carriagewayWidth, 0, 32,
            com.plot.plugin.road.RoadSectionSnapshot.bands(changed, "test"), java.util.List.of());
        assertNotEquals(road.digest(), live.digest());
        var synced = BridgeRoadImport.resync(d, live);
        assertEquals(d.section(), synced.section());
        assertEquals("minecraft:granite", synced.source().bands().palette().travel());
        config.setSelectedMaterial(new com.plot.core.material.MaterialMix(
            "minecraft:granite", "minecraft:andesite", .25f));
        var mixed = com.plot.plugin.road.model.section.ResolvedCrossSection.fromConfig(config);
        var mixedBands = com.plot.plugin.road.RoadSectionSnapshot.bands(mixed, "test");
        assertEquals(new RoadSectionView.Accent("minecraft:andesite", .25f), mixedBands.palette().accent());
        var mixedSource = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1,
            0, 0, 32, 0, 63, mixed.carriagewayWidth, 0, 32, mixedBands, java.util.List.of());
        assertNotEquals(live.digest(), mixedSource.digest());
        assertThrows(IllegalArgumentException.class, () -> new RoadSectionView.Accent("minecraft:stone", Float.NaN));
    }

    @Test void diagonalSeamCountsExteriorColumnsOnceAndExcludesSideEdges() {
        for (int sign : new int[]{-1, 1}) {
            var road = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1,
                0, 0, sign * 30, sign * 40, 63, 7, 0, 50, source("p", 63).bands(), java.util.List.of());
            var d = BridgeRoadImport.create("seam", road.slice(10, 40));
            var plan = BeamSectionTest.plan(d);
            var deck = new java.util.HashSet<RoadSectionView.Column>();
            plan.roles().forEach((w, role) -> {
                if (role == BridgeProject.Role.DECK_SURFACE) deck.add(new RoadSectionView.Column(w.x(), w.z()));
            });
            var expected = new java.util.HashSet<RoadSectionView.Column>();
            // Scan the full source rectangle independently of the boundary walker.
            for (int x = -50; x < 50; x++) for (int z = -50; z < 50; z++) {
                int station10 = sign * (3 * (2*x+1) + 4 * (2*z+1));
                if (station10 < 0 || station10 >= 500 || (station10 >= 100 && station10 < 400)) continue;
                if (Math.abs(3 * (2*z+1) - 4 * (2*x+1)) >= 75) continue;
                var c = new RoadSectionView.Column(x, z);
                if (!deck.contains(c) && deck.stream().anyMatch(p ->
                        Math.abs(c.x()-p.x()) + Math.abs(c.z()-p.z()) == 1)) expected.add(c);
            }
            assertFalse(expected.isEmpty());
            var detach = RoadSectionView.register(new RoadSectionView.Reader() {
                public RoadSectionView get() { return road; }
                public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return null; }
                public java.util.Map<RoadSectionView.Position, RoadSectionView.Cell> columns(
                        java.util.Set<RoadSectionView.Column> columns) {
                    var actual = new java.util.HashSet<>(columns);
                    actual.removeAll(deck);
                    assertEquals(expected, actual);
                    return java.util.Map.of();
                }
            });
            try {
                var report = BridgeRoadSeams.inspect(BridgeProject.empty().add(d), d, plan);
                assertEquals(expected.size(), report.seamColumns());
                assertEquals(expected.size(), report.missing());
            } finally {
                detach.run();
            }
        }
    }

    @Test void diagonalGradeMatchesIndependentCenterProjection() {
        var levels = new java.util.ArrayList<Integer>();
        for (int i = 0; i <= 50; i++) levels.add(i >= 17 && i < 34 ? 64 : 63);
        for (int sign : new int[]{-1, 1}) {
            var road = new RoadSectionView("p", "a", "w", "d", "proj", "r", "edge", 1,
                0, 0, sign * 30, sign * 40, 63, 7, 0, 50, source("p", 63).bands(), levels);
            var plan = BeamSectionTest.plan(BridgeRoadImport.create("diagonal", road.slice(5, 45)));
            var heights = new java.util.HashSet<Integer>();
            plan.roles().forEach((w, role) -> {
                if (role == BridgeProject.Role.DECK_SURFACE) {
                    double station = sign * (3 * (w.x() + .5) + 4 * (w.z() + .5)) / 5;
                    assertEquals(station >= 17 && station < 34 ? 64 : 63, w.y());
                    heights.add(w.y());
                }
            });
            assertEquals(java.util.Set.of(63, 64), heights);
            assertTrue(plan.importOnly());
        }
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
    @Test void expectedPavementIsIndependentOfOverlaysAndMissingWrites() {
        var view = source("p", 63);
        var d = BridgeRoadImport.create("compare", view);
        var plan = BeamSectionTest.plan(d);
        var road = new com.plot.plugin.road.solid.RoadGenerationResult(40);
        var pavement = com.plot.plugin.road.solid.RoadSolidLayer.ROAD;
        var marking = com.plot.plugin.road.solid.RoadSolidLayer.MARKING;
        var deck = plan.writes().stream().filter(w -> plan.roles().get(w) == BridgeProject.Role.DECK_SURFACE).toList();
        for (int i = 0; i < 4; i++) {
            var w = deck.get(i);
            var p = new net.minecraft.util.math.BlockPos(w.x(), w.y(), w.z());
            road.expectedRoadSurfaces.put(p, new com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface(
                p, i == 2 ? "minecraft:gold_block" : w.state(), pavement, i == 3 ? "road" : "edge"));
            if (i == 1) continue;
            road.placementRecords.put(p, new com.plot.core.command.BlockRecord(p, "minecraft:air",
                i == 2 ? "minecraft:gold_block" : "minecraft:white_concrete"));
            road.placementLayers.put(p, i == 2 ? pavement : marking);
        }
        var snapshot = new com.plot.plugin.road.RoadSectionSnapshot(view, 11, road);
        var detach = RoadSectionView.register(new RoadSectionView.Reader() {
            public RoadSectionView get() { return snapshot.current(1, 11); }
            public RoadSectionView.Cell inspect(RoadSectionView.Position pos) { return snapshot.inspect(pos); }
        });
        try {
            var result = BridgeRoadImport.compare(d, plan);
            assertEquals(deck.size() - 3, result.unmatchedSurfaces());
            assertEquals(1, result.differentSurfaceMaterials());
            assertEquals(2, result.changedRoadTargets());
            assertEquals(2, result.changedRoadLayers());
            assertEquals(3, result.overlappingWrites());
            assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
        } finally {
            detach.run();
        }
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
            assertTrue(result.coverage().isEmpty());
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

    @Test void resyncKeepsStyleStationLocksAndWorldExclusionsAfterReload(@TempDir Path dir) throws Exception {
        var initial = BridgeRoadImport.create("custom", source("p", 63).slice(4, 36))
            .applyPreset(BridgeProject.WALL);
        var zone = new BridgeSpans.Zone(-10, 9, -6, 11, null, null);
        var marks = new java.util.ArrayList<>(BridgeSpans.equal(3, java.util.List.of()).marks());
        marks.set(1, new BridgeSpans.Mark(marks.get(1).id(), 250000, true));
        marks.set(2, new BridgeSpans.Mark(marks.get(2).id(), 700000, false));
        var spans = new BridgeSpans(marks, java.util.List.of(zone));
        var custom = initial.edit(initial.name(), initial.alignment(), initial.elevation(),
            initial.section(), initial.profile(), spans);
        var store = new BridgeStore(dir, "p", "a.plot");
        store.save(store.load().add(custom));
        var loaded = store.load().bridges().getFirst();
        var updated = BridgeRoadImport.resync(loaded, source("p", 65));
        assertEquals(custom.revision() + 1, updated.revision());
        assertEquals(66, updated.elevation());
        assertEquals(custom.section(), updated.section());
        assertEquals(spans, updated.spans());
        assertTrue(BeamSectionTest.plan(updated).importOnly());

        // A moved road now places the locked quarter-span pier inside the world exclusion.
        var moved = new RoadSectionView("p", "a.plot", "server", "overworld", "projection",
            "road", "edge", 2, -20, 10, 20, 10, 65, 7, 0, 40, source("p", 65).bands(), java.util.List.of());
        var conflict = BridgeRoadImport.resync(updated, moved);
        assertEquals(spans, conflict.spans());
        assertEquals("span_locked", assertThrows(IllegalArgumentException.class,
            () -> BridgePlanner.prepare(conflict)).getMessage());
        assertEquals(custom, store.load().bridges().getFirst());
    }

    @Test void syncStatusRejectsEitherTruncatedEndpointBeforePanelSlices() {
        var full = source("p", 63);
        var design = BridgeRoadImport.create("range", full.slice(4, 36));
        var old = design.source();
        for (var range : java.util.List.of(full.slice(5, 40), full.slice(0, 35))) {
            assertEquals(BridgeRoadImport.SyncStatus.OUT_OF_RANGE, BridgeRoadImport.syncStatus(old, range));
            assertEquals("road_range", assertThrows(IllegalArgumentException.class,
                () -> BridgeRoadImport.resync(design, range)).getMessage());
        }
        assertEquals(BridgeRoadImport.SyncStatus.UNAVAILABLE, BridgeRoadImport.syncStatus(old, null));
        assertEquals(BridgeRoadImport.SyncStatus.UNAVAILABLE, BridgeRoadImport.syncStatus(old, source("other", 63)));
        assertEquals(BridgeRoadImport.SyncStatus.CURRENT, BridgeRoadImport.syncStatus(old, full.slice(4, 36)));
        assertEquals(BridgeRoadImport.SyncStatus.CHANGED, BridgeRoadImport.syncStatus(old, source("p", 64)));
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
