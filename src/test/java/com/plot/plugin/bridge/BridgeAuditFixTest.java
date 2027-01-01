package com.plot.plugin.bridge;

import com.plot.api.world.RoadSectionView;
import com.plot.plugin.bridge.BridgeCrossSection.*;
import com.plot.plugin.bridge.BridgeProject.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeAuditFixTest {
    private static final String STONE = "minecraft:stone";

    @Test void writeLedgerNormalizesCaveAirAndVoidAirToAir() {
        assertEquals("minecraft:air", BridgeWriteLedger.normalizeAir("minecraft:cave_air"));
        assertEquals("minecraft:air", BridgeWriteLedger.normalizeAir("minecraft:void_air"));
        assertEquals("minecraft:air", BridgeWriteLedger.normalizeAir("minecraft:air"));
        assertEquals(STONE, BridgeWriteLedger.normalizeAir(STONE));
        assertNull(BridgeWriteLedger.normalizeAir(null));
    }

    @Test void bridgeRoadSeamsThrowsWhenAlignmentDivergesFromSource() {
        var road = new RoadSectionView("p", "a.plot", "server", "overworld", "projection",
            "road", "edge", 1, -20, 0, 20, 0, 63, 7, 0, 40,
            new RoadSectionView.Bands(1, 1, 2, 3, 1, "road"), List.of());
        var slice = road.slice(5, 35);
        var imported = BridgeRoadImport.create("moved", slice);
        var shifted = new Alignment(Space.WORLD_XZ, 10, 0, 40, 0);
        var moved = imported.edit("moved", shifted, imported.elevation(), imported.section());
        var project = BridgeProject.empty().add(moved);
        var movedPlan = plan(moved);
        var ex = assertThrows(IllegalArgumentException.class,
            () -> BridgeRoadSeams.inspect(project, moved, movedPlan));
        assertEquals("road_source", ex.getMessage());
    }

    @Test void multiSpanStoneArchViaductPlansWithPiersAndArches() {
        var base = PRESETS.get(ARCH_PRESETS.getFirst());
        var wallSupport = PRESETS.get(WALL).support();
        int spans = wallSupport.mode() == LayoutMode.AUTO ? 1 : 2;
        var multi = new Section(Structure.ARCH, spans, base.width(), base.thickness(), base.materials(),
            null, null, wallSupport, base.abutment(), null, null, base.arch());
        var d = design(multi, 0, 0, 68, 0);
        var plan = plan(d);
        assertTrue(plan.count(Role.ARCH_RING) > 0, "expected arch ring blocks");
        assertTrue(plan.count(Role.ARCH_LINK) > 0, "expected arch spandrel/link blocks");
        assertTrue(plan.count(Role.PIER) > 0, "expected intermediate pier blocks");
        assertTrue(plan.count(Role.ABUTMENT_BODY) > 0, "expected abutment blocks");
    }

    @Test void customLampMaterialPlansAndRoundTrips(@TempDir Path dir) throws Exception {
        var edge = new Band(Kind.EDGE, 1, STONE);
        var bands = List.of(edge, new Band(Kind.WALK, 5, STONE), edge);
        var customLights = new Lights(LightsSide.BOTH, 8, "minecraft:glowstone");
        var cross = new BridgeCrossSection(Use.FOOT, bands, STONE, STONE, customLights);
        var d = design(CrossSectionTest.section(cross), -16, 0, 16, 0);
        var p = plan(d);
        assertTrue(p.count(Role.LIGHT) > 0);
        p.roles().forEach((w, role) -> {
            if (role == Role.LIGHT) assertEquals("minecraft:glowstone", w.state());
        });
        var store = new BridgeStore(dir, "custom-lights", "custom-lights.plot");
        var project = store.load().add(d);
        store.save(project);
        assertEquals(project, store.load());
    }

    @Test void orientPillarStateAlignsHorizontalMembersAlongCardinalAxis() {
        var eastWest = new Alignment(Space.WORLD_XZ, 0, 0, 20, 0);
        var northSouth = new Alignment(Space.WORLD_XZ, 0, 0, 0, 20);
        assertEquals("minecraft:oak_log[axis=x]",
            BridgePlanner.orientPillarState("minecraft:oak_log[axis=y]", Role.MAIN_GIRDER, eastWest));
        assertEquals("minecraft:oak_log[axis=z]",
            BridgePlanner.orientPillarState("minecraft:oak_log[axis=y]", Role.DECK_SURFACE, northSouth));
        // Vertical members stay vertical
        assertEquals("minecraft:oak_log[axis=y]",
            BridgePlanner.orientPillarState("minecraft:oak_log[axis=y]", Role.PIER, eastWest));
        // Explicit user axis is preserved
        assertEquals("minecraft:oak_log[axis=z]",
            BridgePlanner.orientPillarState("minecraft:oak_log[axis=z]", Role.MAIN_GIRDER, eastWest));
    }

    @Test void detailStateMatchesToleratesAutoConnectPropertiesOnly() {
        String plannedWall = "minecraft:stone_brick_wall[east=none,north=none,south=none,up=true,waterlogged=false,west=none]";
        String connectedWall = "minecraft:stone_brick_wall[east=low,north=none,south=none,up=false,waterlogged=false,west=low]";
        String waterloggedWall = "minecraft:stone_brick_wall[east=low,north=none,south=none,up=false,waterlogged=true,west=low]";
        assertTrue(BridgeSite.detailStateMatches(connectedWall, plannedWall));
        assertFalse(BridgeSite.detailStateMatches(waterloggedWall, plannedWall));

        String plannedStairs = "minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]";
        String cornerStairs = "minecraft:oak_stairs[facing=north,half=bottom,shape=inner_left,waterlogged=false]";
        String flippedStairs = "minecraft:oak_stairs[facing=south,half=bottom,shape=straight,waterlogged=false]";
        assertTrue(BridgeSite.detailStateMatches(cornerStairs, plannedStairs));
        assertFalse(BridgeSite.detailStateMatches(flippedStairs, plannedStairs));
        assertFalse(BridgeSite.detailStateMatches("minecraft:stone", plannedWall));
    }

    @Test void floatingSkyArchPlansWithoutAbutmentsAndSupportsCurves() {
        var skyArch = PRESETS.get(SKY_ARCH);
        var straight = design(skyArch, -18, 0, 18, 0);
        var pStraight = plan(straight);
        assertTrue(pStraight.count(Role.ARCH_RING) > 0);
        assertEquals(0, pStraight.count(Role.ABUTMENT_BODY));

        var curved = Design.draft("curved-arch").edit("curved-arch", BridgeCurveTest.bend(12), 64, skyArch);
        var pCurved = plan(curved);
        assertTrue(pCurved.count(Role.ARCH_RING) > 0);
        assertTrue(pCurved.count(Role.ARCH_LINK) > 0);
    }

    @Test void curvedGlassSkybridgePlansCleanly() {
        var glass = PRESETS.get("bridge.cover.skybridge");
        var curved = Design.draft("curved-glass").edit("curved-glass", BridgeCurveTest.bend(12), 64, glass);
        var p = plan(curved);
        assertTrue(p.count(Role.COVER_POST) > 0);
        assertTrue(p.count(Role.ROOF) > 0);
        assertEquals(0, p.count(Role.PIER));
        assertEquals(0, p.count(Role.ABUTMENT_BODY));
    }

    @Test void seaStayedBridgeSupportsFlowingWaterWithoutAbutments() {
        var sea = PRESETS.get("bridge.stay.sea");
        var d = design(sea, -36, 0, 36, 0);
        var site = new ApproachChecks.LandSite();
        site.overlay = (c, y) -> y >= 50 && y <= 58
            ? BridgeSupports.Sample.of(BridgeSupports.Kind.FLOWING_WATER, "minecraft:water[level=2]") : null;
        var p = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site);
        assertTrue(p.count(Role.TOWER) > 0);
        assertTrue(p.count(Role.STAY) > 0);
        assertTrue(p.count(Role.PIER) > 0);
        assertEquals(0, p.count(Role.ABUTMENT_BODY));
    }

    @Test void raisedBudgetAllowsLargeLandmarkBridgeOver8192Blocks() {
        var box = PRESETS.get(BOX);
        // 220m long * 11m wide box girder > 8192 blocks
        var d = design(box, 0, 0, 220, 0);
        var p = plan(d);
        assertTrue(p.writes().size() > 8192, "expected > 8192 blocks, got " + p.writes().size());
    }

    @Test void pierFlushWithGroundAtCapBottomSucceedsWithZeroHeightShaft() {
        var wall = PRESETS.get(WALL);
        var d = design(wall, 0, 0, 36, 0);
        // Deck Y=64, thickness=2 -> bearingY=62, capHeight=1 -> cap occupies Y=61, ground flush at Y=60
        var site = new ApproachChecks.LandSite();
        site.height = c -> 60;
        var p = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site);
        assertTrue(p.count(Role.PIER_CAP) > 0);
        assertEquals(0, p.count(Role.PIER));
    }

    @Test void deckAndCoverAutoClearNaturalTerrainWhileBlockingProtected() {
        var foot = PRESETS.get(FOOT);
        var d = design(foot, -16, 0, 16, 0);
        var naturalObstacle = new ApproachChecks.LandSite();
        naturalObstacle.overlay = (c, y) -> c.x() == 0 && c.z() == 0 && y == 65
            ? BridgeSupports.Sample.of(BridgeSupports.Kind.SUPPORT_GROUND, "minecraft:dirt") : null;
        var p = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, naturalObstacle);
        assertTrue(p.count(Role.APPROACH_CUT) > 0, "expected natural obstacle cleared to air");
        assertTrue(p.isEligibleForConstruction(p.key(), p.job()));

        var protectedObstacle = new ApproachChecks.LandSite();
        protectedObstacle.overlay = (c, y) -> c.x() == 0 && c.z() == 0 && y == 65
            ? BridgeSupports.Sample.of(BridgeSupports.Kind.PROTECTED, "minecraft:chest") : null;
        var ex = assertThrows(BridgeSupports.Problem.class,
            () -> BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, protectedObstacle));
        assertEquals("clearance", ex.getMessage());
        assertEquals(65, ex.y);
        assertEquals("minecraft:chest", ex.detail);
    }

    @Test void pierCapEmbedsIntoShoreNaturalGround() {
        var wall = PRESETS.get(WALL);
        var d = design(wall, 0, 0, 36, 0);
        // Deck Y=64, thickness=2 -> cap at Y=61; shore rises to Y=61 (embeds cap into natural soil)
        var site = new ApproachChecks.LandSite();
        site.height = c -> 61;
        var p = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site);
        assertTrue(p.count(Role.PIER_CAP) > 0);
    }

    @Test void detachCopyCreatesIndependentConstructibleBridgeWithoutMutatingRoadImport() {
        var road = new RoadSectionView("p", "a.plot", "server", "overworld", "projection",
            "road", "edge", 1, -20, 0, 20, 0, 64, 7, 0, 40,
            new RoadSectionView.Bands(1, 1, 2, 3, 1, "road"), List.of());
        var imported = BridgeRoadImport.create("road-bridge", road.slice(4, 36));
        var importedPlan = plan(imported);
        assertFalse(importedPlan.isEligibleForConstruction(importedPlan.key(), importedPlan.job()));

        var independent = BridgeRoadImport.detachCopy(imported, "road-bridge (independent)");
        assertNull(independent.source());
        assertEquals(imported.alignment(), independent.alignment());
        assertEquals(imported.elevation(), independent.elevation());
        assertEquals(imported.section(), independent.section());
        var independentPlan = plan(independent);
        assertTrue(independentPlan.isEligibleForConstruction(independentPlan.key(), independentPlan.job()));
    }

    @Test void previewPublishesClearanceCutOutlinesForNaturalDeckObstacles() {
        var foot = PRESETS.get(FOOT);
        var d = design(foot, -16, 0, 16, 0);
        var site = new ApproachChecks.LandSite();
        site.overlay = (c, y) -> c.x() == 0 && c.z() == 0 && y == 65
            ? BridgeSupports.Sample.of(BridgeSupports.Kind.SUPPORT_GROUND, "minecraft:dirt") : null;
        var ghosts = com.plot.infrastructure.event.block.GhostBlockManager.createIsolatedForTest();
        var preview = new BridgePreview(ghosts);
        var token = preview.begin();
        var plan = BridgePlanner.plan(d, SlabChecks.key(d), token, site);
        preview.publish(plan, plan.key());
        assertTrue(preview.cutOutlines().contains(new net.minecraft.util.math.BlockPos(0, 65, 0)),
            "expected clearance cut cell to appear in red cut outlines");
        preview.clear();
    }

    @Test void bridgeDecorAddsSmoothGradeSlabsPierFootingsAndPortalLights(@TempDir Path dir) throws Exception {
        var wall = PRESETS.get(WALL);
        var decor = new BridgeDecor(true, true, true, "minecraft:glowstone");
        var section = new Section(wall.structure(), wall.spanCount(), wall.width(), wall.thickness(),
            wall.materials(), wall.box(), wall.twin(), wall.support(), wall.abutment(), wall.approach(),
            wall.crossSection(), wall.arch(), wall.frame(), wall.truss(), wall.stay(), wall.trestle(),
            wall.cover(), decor);
        var plain = Design.draft("grade-plain").edit("grade-plain",
            new Alignment(Space.WORLD_XZ, 0, 0, 32, 0), 64, wall, new BridgeProfile(68, List.of()));
        var decorated = Design.draft("grade-decor").edit("grade-decor",
            new Alignment(Space.WORLD_XZ, 0, 0, 32, 0), 64, section, new BridgeProfile(68, List.of()));
        var pPlain = plan(plain);
        var pDecor = plan(decorated);
        assertTrue(pDecor.count(Role.PIER) > pPlain.count(Role.PIER), "expected widened pier footings");
        assertTrue(pDecor.count(Role.LIGHT) > 0, "expected bridgehead portal lights");
        assertTrue(pDecor.writes().stream().anyMatch(w -> w.state().contains("_slab")),
            "expected smooth grade transition slabs");
        var store = new BridgeStore(dir, "decor", "decor.plot");
        var project = store.load().add(decorated);
        store.save(project);
        assertEquals(project, store.load());
    }

    @Test void autoFitElevationClearsWaterAndHandlesBankDifference() {
        var slab = design(PRESETS.get(SLAB), 0, 0, 30, 0);
        var overWater = BridgeRuntime.computeAutoElevation(slab,
            new double[]{64, 58, 56, 64}, new double[]{Double.NaN, 62, 62, Double.NaN});
        assertEquals(66, overWater.elevation());
        assertNull(overWater.profile());

        var sloped = BridgeRuntime.computeAutoElevation(slab,
            new double[]{64, 65, 67, 70}, new double[]{Double.NaN, Double.NaN, Double.NaN, Double.NaN});
        assertEquals(64, sloped.elevation());
        assertNotNull(sloped.profile());
        assertEquals(70, sloped.profile().endY());
    }

    @Test void customPresetsSaveReloadAndDelete(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("custom_presets.json");
        var store = new BridgeCustomPresets(file);
        assertTrue(store.all().isEmpty());
        var saved = store.save("My Stone Viaduct", PRESETS.get(WALL));
        assertTrue(saved.id().startsWith(BridgeCustomPresets.ID_PREFIX));

        var reloaded = new BridgeCustomPresets(file);
        assertEquals(1, reloaded.all().size());
        assertEquals("My Stone Viaduct", reloaded.all().getFirst().name());
        assertEquals(PRESETS.get(WALL), reloaded.all().getFirst().section());
        assertTrue(reloaded.delete(saved.id()));
        assertTrue(new BridgeCustomPresets(file).all().isEmpty());
    }

    @Test void freeBuildAllowsMidAirBridgeWithPiersAndAbutmentsAndEmitsWarnings() {
        var wall = PRESETS.get(WALL);
        var withAbut = new Section(wall.structure(), wall.spanCount(), wall.width(), wall.thickness(),
            wall.materials(), wall.box(), wall.twin(), wall.support(),
            new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, (int) wall.width(), 2, "minecraft:stone_bricks"),
            wall.approach(), wall.crossSection(), wall.arch(), wall.frame(), wall.truss(),
            wall.stay(), wall.trestle(), wall.cover(), wall.decor());
        var d = design(withAbut, 0, 0, 48, 0);
        var airOnly = new ApproachChecks.LandSite();
        airOnly.overlay = (c, y) -> BridgeSupports.Sample.air();

        assertThrows(BridgeSupports.Problem.class,
            () -> BridgePlanner.plan(d, SlabChecks.key(d), UUID.randomUUID(), airOnly, false));

        var job = UUID.randomUUID();
        var plan = BridgePlanner.plan(d, SlabChecks.key(d), job, airOnly, true);
        assertTrue(plan.count(Role.DECK_SURFACE) > 0, "deck should still be built in mid-air");
        assertEquals(0, plan.count(Role.PIER), "floating piers should be skipped");
        assertEquals(0, plan.count(Role.ABUTMENT_BODY), "floating abutments should be skipped");
        assertTrue(plan.warnings().contains("warn_free_build_piers_skipped"));
        assertTrue(plan.warnings().contains("warn_free_build_abutments_skipped"));
        assertTrue(plan.isEligibleForConstruction(plan.key(), job));
        assertFalse(BridgeSupports.waves(plan).isEmpty());
    }

    @Test void freeBuildKeepsGroundedEndAndSkipsOverhangingEnd() {
        var wall = PRESETS.get(WALL);
        var withAbut = new Section(wall.structure(), wall.spanCount(), wall.width(), wall.thickness(),
            wall.materials(), wall.box(), wall.twin(), wall.support(),
            new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, (int) wall.width(), 2, "minecraft:stone_bricks"),
            wall.approach(), wall.crossSection(), wall.arch(), wall.frame(), wall.truss(),
            wall.stay(), wall.trestle(), wall.cover(), wall.decor());
        var d = design(withAbut, 0, 0, 48, 0);
        // x <= 24 has solid ground at Y=54; x > 24 is open void air
        var halfCliff = new ApproachChecks.LandSite();
        halfCliff.overlay = (c, y) -> c.x() > 24 ? BridgeSupports.Sample.air() : null;

        var job = UUID.randomUUID();
        var plan = BridgePlanner.plan(d, SlabChecks.key(d), job, halfCliff, true);
        assertTrue(plan.count(Role.PIER) > 0, "grounded pier on cliff side should be kept");
        assertTrue(plan.count(Role.ABUTMENT_BODY) > 0, "grounded start abutment should be kept");
        assertTrue(plan.terrain().abutments().startCells().size() > 0);
        assertTrue(plan.terrain().abutments().endCells().isEmpty(), "overhanging end abutment should be skipped");
        assertTrue(plan.warnings().contains("warn_free_build_piers_skipped"));
        assertTrue(plan.warnings().contains("warn_free_build_abutments_skipped"));
        assertTrue(plan.isEligibleForConstruction(plan.key(), job));
        assertFalse(BridgeSupports.waves(plan).isEmpty());
    }

    @Test void freeBuildStillEnforcesHardChunkAndProtectedBoundaries() {
        var wall = PRESETS.get(WALL);
        var d = design(wall, 0, 0, 32, 0);
        var unloadedChunk = new ApproachChecks.LandSite();
        unloadedChunk.overlay = (c, y) -> BridgeSupports.Sample.of(BridgeSupports.Kind.UNAVAILABLE, "minecraft:void_air");
        var err = assertThrows(BridgeSupports.Problem.class,
            () -> BridgePlanner.plan(d, SlabChecks.key(d), UUID.randomUUID(), unloadedChunk, true));
        assertEquals("chunk", err.getMessage());

        var protectedSite = new ApproachChecks.LandSite() {
            @Override public void checkColumn(int x, int z, int bottom, int top) {
                throw new BridgeSupports.Problem("protected", new BridgeSupports.Cell(x, z), bottom, "minecraft:chest");
            }
        };
        var pErr = assertThrows(BridgeSupports.Problem.class,
            () -> BridgePlanner.plan(d, SlabChecks.key(d), UUID.randomUUID(), protectedSite, true));
        assertEquals("protected", pErr.getMessage());
    }

    @Test void newArchitecturalPresetsAndUpgradedShapesPlanCleanly() {
        assertEquals(50, PRESETS.size());
        for (String id : List.of(ROMAN_VIADUCT, GARDEN_ARCH, CASTLE, STEEL_RAIL_TRUSS,
                "bridge.suspension.golden", "bridge.suspension.canyon")) {
            var section = PRESETS.get(id);
            assertNotNull(section, "missing preset " + id);
            int half = id.contains("suspension") ? 36 : 24;
            var p = plan(design(section, -half, 0, half, 0));
            assertTrue(p.count(Role.DECK_SURFACE) > 0, "expected deck for " + id);
        }
        // Gabled covered bridge should have overhanging eaves beyond deck lateral bounds
        var woodCover = plan(design(PRESETS.get("bridge.cover.wood"), -16, 0, 16, 0));
        int maxDeckZ = woodCover.roles().entrySet().stream()
            .filter(e -> e.getValue() == Role.DECK_SURFACE)
            .mapToInt(e -> Math.abs(e.getKey().z())).max().orElse(0);
        int maxRoofZ = woodCover.roles().entrySet().stream()
            .filter(e -> e.getValue() == Role.ROOF)
            .mapToInt(e -> Math.abs(e.getKey().z())).max().orElse(0);
        assertTrue(maxRoofZ > maxDeckZ, "gabled roof should overhang deck sides");

        // Cable-stayed H-tower should have mid-height crossbeam and iron_bars stays
        var fan = plan(design(PRESETS.get("bridge.stay.fan"), -36, 0, 36, 0));
        assertTrue(fan.roles().entrySet().stream()
            .anyMatch(e -> e.getValue() == Role.STAY && e.getKey().state().contains("iron_bars")));
        assertTrue(fan.roles().entrySet().stream()
            .anyMatch(e -> e.getValue() == Role.TOWER && e.getKey().z() == 0 && e.getKey().y() >= 70 && e.getKey().y() <= 76),
            "H-tower should include mid-height crossbeam");
    }

    @Test void reversedGradedBridgeWithAbutmentsMatchesForwardWrites() {
        var slab = PRESETS.get(SLAB);
        var withAbut = new Section(slab.structure(), slab.spanCount(), slab.width(), slab.thickness(),
            slab.materials(), slab.box(), slab.twin(), slab.support(),
            new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, (int) slab.width(), 2, "minecraft:stone_bricks"),
            null, null);
        var fwd = Design.draft("grade-fwd").edit("grade-fwd",
            new Alignment(Space.WORLD_XZ, 0, 0, 32, 0), 64, withAbut, new BridgeProfile(68, List.of()));
        var rev = Design.draft("grade-rev").edit("grade-rev",
            new Alignment(Space.WORLD_XZ, 32, 0, 0, 0), 68, withAbut, new BridgeProfile(64, List.of()));
        var pFwd = plan(fwd);
        var pRev = plan(rev);
        assertTrue(pFwd.count(Role.ABUTMENT_BODY) > 0);
        assertEquals(pFwd.writes(), pRev.writes(),
            "reversed graded bridge with abutments must produce identical writes");
    }

    @Test void profileClearanceAndFitEndsAccountForWaterSurface() {
        double[] ground = {58, 55, 55, 58};
        double[] water = {Double.NaN, 62, 62, Double.NaN};
        var withoutWater = BridgeProfileEditor.analyzeClearance(62, null, 2.0, 30.0, ground, null);
        assertFalse(withoutWater.hasConflict());
        assertEquals(2.0, withoutWater.minClearance(), 1e-6);

        var submerged = BridgeProfileEditor.analyzeClearance(62, null, 2.0, 30.0, ground, water);
        assertTrue(submerged.hasConflict(), "soffit below water surface must report conflict");
        assertEquals(-2.0, submerged.minClearance(), 1e-6);

        var clear = BridgeProfileEditor.analyzeClearance(64, null, 2.0, 30.0, ground, water);
        assertFalse(clear.hasConflict());
        assertEquals(0.0, clear.minClearance(), 1e-6);

        double[] wetStartGround = {55, 55, 64};
        double[] wetStartWater = {62, 62, Double.NaN};
        int[] ends = BridgeProfileEditor.fitTerrainEnds(wetStartGround, wetStartWater, 60, 60);
        assertEquals(62, ends[0], "wet start end should fit to water level rather than riverbed");
        assertEquals(64, ends[1]);
    }

    @Test void pathEditorCCurveSCurveAndMirrorGenerateBuildableCurvedBridges() {
        var a = new BridgePath.Point(0, 0);
        var b = new BridgePath.Point(60, 0);
        var slab = PRESETS.get(SLAB);

        var cTpl = BridgePathEditor.buildCCurve(a, b, slab.width());
        assertEquals(3, cTpl.points().size());
        assertTrue(cTpl.radius() > slab.width() / 2 + 0.5);
        var cAlign = new Alignment(Space.WORLD_XZ, a.x(), a.z(), b.x(), b.z(),
            new BridgePath.Shape(cTpl.points().subList(1, 2), cTpl.radius()));
        var cPlan = plan(Design.draft("c-bridge").edit("c-bridge", cAlign, 64, slab));
        assertTrue(cPlan.count(Role.DECK_SURFACE) > 0);

        var sTpl = BridgePathEditor.buildSCurve(a, b, slab.width());
        assertEquals(4, sTpl.points().size());
        assertTrue(sTpl.radius() > slab.width() / 2 + 0.5);
        assertTrue(sTpl.points().get(1).z() * sTpl.points().get(2).z() < 0,
            "S-curve interior nodes should offset to opposite sides");
        var sAlign = new Alignment(Space.WORLD_XZ, a.x(), a.z(), b.x(), b.z(),
            new BridgePath.Shape(sTpl.points().subList(1, 3), sTpl.radius()));
        var sPlan = plan(Design.draft("s-bridge").edit("s-bridge", sAlign, 64, slab));
        assertTrue(sPlan.count(Role.DECK_SURFACE) > 0);

        var mirrored = BridgePathEditor.mirrorInterior(sTpl.points());
        assertEquals(-sTpl.points().get(1).z(), mirrored.get(1).z(), 1e-6);
        assertEquals(-sTpl.points().get(2).z(), mirrored.get(2).z(), 1e-6);
    }

    @Test void smoothVerticalCurveTemplatesBuildArchedBeamAndCoveredBridges() {
        var crown = BridgeProfileEditor.buildCrownCurve(64, 64, 48.0);
        assertTrue(crown.controls().size() >= 3, "parabolic crown should have smooth multi-point arc");
        crown.validate(64, 48.0);
        int midCrownY = crown.controls().get(crown.controls().size() / 2).y();
        assertTrue(midCrownY > 64, "parabolic crown midpoint should arch upward");

        var sag = BridgeProfileEditor.buildSagCurve(64, 64, 48.0);
        assertTrue(sag.controls().size() >= 3);
        sag.validate(64, 48.0);
        assertTrue(sag.controls().get(sag.controls().size() / 2).y() < 64, "sag midpoint should dip downward");

        var wave = BridgeProfileEditor.buildWaveCurve(64, 64, 48.0);
        assertTrue(wave.controls().size() >= 4);
        wave.validate(64, 48.0);

        // Covered bridge follows parabolic arched deck cleanly (roof rises along the vertical curve).
        var coverSection = PRESETS.get("bridge.cover.wood");
        var archedCover = Design.draft("arched-cover").edit("arched-cover",
            new Alignment(Space.WORLD_XZ, 0, 0, 48, 0), 64, coverSection, crown);
        var p = plan(archedCover);
        assertTrue(p.count(Role.ROOF) > 0 && p.count(Role.COVER_POST) > 0);
        int minRoofY = p.roles().entrySet().stream()
            .filter(e -> e.getValue() == Role.ROOF).mapToInt(e -> e.getKey().y()).min().orElse(0);
        int maxRoofY = p.roles().entrySet().stream()
            .filter(e -> e.getValue() == Role.ROOF).mapToInt(e -> e.getKey().y()).max().orElse(0);
        assertTrue(maxRoofY - minRoofY >= 4, "covered bridge roof should follow arched deck elevation");
    }

    @Test void materialThemesSwapMaterialsWithoutChangingGeometry() {
        var base = PRESETS.get("bridge.stay.fan");
        assertEquals(7, BridgeMaterialThemes.ALL.size());
        for (var theme : BridgeMaterialThemes.ALL) {
            var themed = BridgeMaterialThemes.apply(base, theme);
            assertEquals(base.structure(), themed.structure());
            assertEquals(base.spanCount(), themed.spanCount());
            assertEquals(base.width(), themed.width());
            assertEquals(base.thickness(), themed.thickness());
            assertEquals(base.stay(), themed.stay());
            assertEquals(theme.tower(), themed.materials().get(Role.TOWER));
            var p = plan(design(themed, -36, 0, 36, 0));
            assertTrue(p.count(Role.TOWER) > 0 && p.count(Role.STAY) > 0);
        }
    }

    @Test void diamondAndInvertedYPylonsPlanSymmetrically() {
        var base = PRESETS.get("bridge.stay.fan");
        for (var tower : List.of(BridgeStay.Tower.DIAMOND, BridgeStay.Tower.INVERTED_Y)) {
            var s = new Section(base.structure(), base.spanCount(), base.width(), base.thickness(),
                base.materials(), base.box(), base.twin(), base.support(), base.abutment(), base.approach(),
                base.crossSection(), base.arch(), base.frame(), base.truss(),
                new BridgeStay(tower, BridgeStay.Pattern.FAN, 18, 3), base.trestle(), base.cover(), base.decor());
            var d = design(s, -36, 0, 36, 0);
            var p = plan(d);
            assertTrue(p.count(Role.TOWER) > 0 && p.count(Role.STAY) > 0);
            assertEquals(p.writes(), plan(d.edit("rev", d.alignment().reversed(), 64, s)).writes(),
                tower + " must be reversal-symmetric");
            if (tower == BridgeStay.Tower.INVERTED_Y) {
                // Top shaft should merge to centerline z == 0
                assertTrue(p.roles().entrySet().stream()
                    .anyMatch(e -> e.getValue() == Role.TOWER && e.getKey().z() == 0 && e.getKey().y() >= 78),
                    "inverted-Y tower should merge into central upper shaft");
            }
        }
    }

    @Test void yPierAddsSymmetricalFlaredBranchesUnderCap() {
        var slab = PRESETS.get(SLAB);
        var singleSupport = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 2, 2, 0, 7, 2, 1,
            "minecraft:smooth_stone", "minecraft:stone_bricks", true);
        var ySupport = new SupportSpec(LayoutMode.MANUAL, 0, Pier.Y, 2, 2, 0, 7, 2, 1,
            "minecraft:smooth_stone", "minecraft:stone_bricks", true);
        var sSingle = new Section(slab.structure(), 2, 7, 2, slab.materials(), null, null, singleSupport);
        var sY = new Section(slab.structure(), 2, 7, 2, slab.materials(), null, null, ySupport);
        var dSingle = design(sSingle, -18, 0, 18, 0);
        var dY = design(sY, -18, 0, 18, 0);
        var pSingle = plan(dSingle);
        var pY = plan(dY);
        assertTrue(pY.count(Role.PIER) > pSingle.count(Role.PIER), "Y-pier should emit flared upper branches");
        assertEquals(pY.writes(), plan(dY.edit("rev", dY.alignment().reversed(), 64, sY)).writes());
        BridgeSupports.assertWaveCover(pY.writes().size(), BridgeSupports.waves(pY));
    }

    @Test void autoFitIfNeededAdaptsShortBridgeToStayPreset() {
        var sea = PRESETS.get("bridge.stay.sea"); // 2-span, count=4 -> needs reach >= 12 -> len >= 30
        var shortDesign = design(sea, 0, 0, 22, 0); // reach = 11 - 3 = 8 < 12 -> raw preset fails
        assertThrows(IllegalArgumentException.class, () -> BridgePlanner.prepare(shortDesign));
        var fitted = BridgePathFit.autoFitIfNeeded(shortDesign);
        assertNotEquals(sea, fitted);
        assertTrue(fitted.stay().count() < sea.stay().count());
        var p = plan(shortDesign.edit(shortDesign.name(), shortDesign.alignment(), shortDesign.elevation(), fitted));
        assertTrue(p.count(Role.STAY) > 0);
    }
}
