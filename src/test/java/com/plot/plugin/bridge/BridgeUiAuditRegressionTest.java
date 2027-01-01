package com.plot.plugin.bridge;

import com.google.gson.JsonParser;
import com.plot.plugin.bridge.BridgeProject.*;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import com.plot.api.world.IBlockPlacementService.ExecutionResult;

import static org.junit.jupiter.api.Assertions.*;

final class BridgeUiAuditRegressionTest {
    @Test void statusDistinguishesPartialUnconfirmedAndAlreadyRestoredHistory() {
        var ok = new ExecutionResult(2, 0, 2);
        assertEquals("finished", BridgePanel.resultKey(ok, false, false, false));
        assertEquals("review_result", BridgePanel.resultKey(ok, false, true, false));
        assertEquals("review_result", BridgePanel.resultKey(ok, false, false, true));
        assertEquals("incomplete", BridgePanel.resultKey(new ExecutionResult(1, 1, 2), false, false, false));
        assertEquals("incomplete", BridgePanel.resultKey(new ExecutionResult(1, 0, 2), true, false, false));
        var pending = new ExecutionResult(0, 0, 1, false, List.of(), List.of("minecraft:air"), 0, List.of(0));
        assertEquals("review_result", BridgePanel.resultKey(pending, false, false, false));
        assertEquals("stopped", BridgePanel.resultKey(ExecutionResult.cancelled(0, 0, 1), true, false, false));
        assertEquals("already_restored", BridgePanel.resultKey(new ExecutionResult(0, 0, 0), true, false, false));
    }

    @Test void narrowAndScaledPanelsWrapActionsAndStackSections() {
        assertTrue(BridgePanel.fitsNextAction(108, 83.5f, 8, 8));
        assertFalse(BridgePanel.fitsNextAction(107, 83.5f, 8, 8));
        assertFalse(BridgePanel.fitsNextAction(-1, 30, 4, 4));
        assertFalse(BridgePanel.pairSections(320, 16, 90));
        assertTrue(BridgePanel.pairSections(560, 16, 90));
        assertFalse(BridgePanel.pairSections(560, 24, 135));
        assertFalse(BridgePanel.pairSections(560, 16, 280));
        assertTrue(BridgePanel.pairSections(800, 24, 135));
    }

    @Test
    void orbitPreviewCompilesAllThirtyPresetsWithCenteredBoundsAndCaches() {
        assertEquals(50, BridgeProject.PRESETS.size());
        for (var entry : BridgeProject.PRESETS.entrySet()) {
            Section section = entry.getValue();
            var model = BridgeOrbitPreviewRenderer.compile(section);
            assertTrue(model.valid(), "3D preview should compile for preset: " + entry.getKey());
            assertFalse(model.voxels().isEmpty(), "3D preview should emit surface voxels: " + entry.getKey());
            assertTrue(model.totalBlocks() >= model.voxels().size(), "Surface culling must not exceed total writes");
            assertTrue(model.radius() >= 2f && Float.isFinite(model.radius()), "Valid bounding radius");
            assertSame(model, BridgeOrbitPreviewRenderer.compile(section), "LRU cache should return same instance");
        }
        assertFalse(BridgeOrbitPreviewRenderer.compile(null).valid());
    }

    @Test
    void presetBrowserFilteringAndMatchingWorkAcrossAllFamilies() {
        List<String> all = BridgePresetBrowserPanel.filterPresets(-1, "");
        assertEquals(50, all.size());
        int sumByFamily = 0;
        for (int f = 0; f < 8; f++) {
            List<String> fam = BridgePresetBrowserPanel.filterPresets(f, "");
            assertFalse(fam.isEmpty(), "Family " + f + " should have presets");
            sumByFamily += fam.size();
        }
        assertEquals(50, sumByFamily);

        List<String> archMatches = BridgePresetBrowserPanel.filterPresets(-1, "arch");
        assertTrue(archMatches.contains(BridgeProject.STONE_ARCH));
        assertTrue(BridgePresetBrowserPanel.filterPresets(-1, "zzzz_nonexistent_xyz").isEmpty());

        for (var entry : BridgeProject.PRESETS.entrySet()) {
            assertEquals(entry.getKey(), BridgePresetBrowserPanel.matchPresetId(entry.getValue()));
        }
        assertEquals(BridgeProject.SLAB, BridgePresetBrowserPanel.matchPresetId(null));
    }

    @Test
    void schematicRendererMathAndHeightsAreBounded() {
        assertEquals(BridgeSchematicRenderer.ELEV_COMPACT_H, BridgeSchematicRenderer.elevationCanvasHeight(false));
        assertEquals(BridgeSchematicRenderer.ELEV_EXPANDED_H, BridgeSchematicRenderer.elevationCanvasHeight(true));
        assertTrue(BridgeSchematicRenderer.ELEV_EXPANDED_H > BridgeSchematicRenderer.ELEV_COMPACT_H);

        for (BridgeArch.Shape shape : BridgeArch.Shape.values()) {
            assertEquals(0.0, BridgeSchematicRenderer.archCurveNormalized(shape, 0.0), 1e-6);
            assertEquals(1.0, BridgeSchematicRenderer.archCurveNormalized(shape, 0.5), 1e-6);
            assertEquals(0.0, BridgeSchematicRenderer.archCurveNormalized(shape, 1.0), 1e-6);
        }
    }

    @Test
    void materialRowSwatchHandlesStatesAndBlanks() {
        int bricks = BridgeMaterialRow.swatchAbgr("minecraft:stone_bricks");
        int bricksWithProps = BridgeMaterialRow.swatchAbgr("minecraft:stone_bricks[facing=north]");
        assertEquals(bricks, bricksWithProps);
        assertEquals(0xFF000000, bricks & 0xFF000000);
        assertNotEquals(0, BridgeMaterialRow.swatchAbgr(null));
        assertNotEquals(0, BridgeMaterialRow.swatchAbgr("   "));
    }

    @Test
    void validationUsesFieldOrPlannerMessagesAndNeverDisplaysUnexpectedExceptionText() {
        for (String code : List.of("profile_grade", "profile_station", "path_bend", "path_crossing",
                "span_locked", "span_zone", "span_no_solution", "track_path", "no_ground", "terrain_budget")) {
            assertEquals(code, BridgeRuntime.validationDiagnostic(new IllegalArgumentException(code)));
        }
        assertEquals("number_error", BridgeRuntime.validationDiagnostic(new NumberFormatException("abc")));
        assertEquals("runtime_error", BridgeRuntime.validationDiagnostic(new IllegalArgumentException()));
        assertEquals("runtime_error", BridgeRuntime.validationDiagnostic(new IllegalArgumentException("unexpected %s")));
        assertEquals("budget", BridgeRuntime.diagnostic(new IllegalArgumentException("budget")));
        assertEquals("invalid_budget", BridgeRuntime.validationDiagnostic(new IllegalArgumentException("budget")));
    }

    @Test
    void bridgeLangFilesContainAllAuditKeys() throws Exception {
        var root = Path.of("src/main/resources/assets/plot/lang");
        var en = JsonParser.parseString(Files.readString(root.resolve("en_us.json"))).getAsJsonObject();
        var zh = JsonParser.parseString(Files.readString(root.resolve("zh_cn.json"))).getAsJsonObject();
        var english = en.keySet().stream().filter(k -> k.startsWith("plugin.bridge.")).sorted().toList();
        assertEquals(english, zh.keySet().stream().filter(k -> k.startsWith("plugin.bridge.")).sorted().toList());
        for (String key : english) {
            assertFalse(en.get(key).getAsString().isBlank(), key);
            assertFalse(zh.get(key).getAsString().isBlank(), key);
            if (key.startsWith("plugin.bridge.invalid_")) {
                String code = key.substring("plugin.bridge.invalid_".length());
                assertEquals(key, "plugin.bridge." + BridgeRuntime.validationDiagnostic(new IllegalArgumentException(code)));
            }
        }

        List<String> required = List.of(
            "orbit_sample", "plan_inspector", "plan_solids", "plan_inspector_hint",
            "profile_grade", "profile_station", "path_bend", "path_crossing", "span_locked", "span_zone",
            "span_no_solution", "track_path", "no_ground", "terrain_budget", "runtime_error", "number_error",
            "invalid_wing", "invalid_step", "invalid_light_spacing", "invalid_bounds",
            "verdict_SAFE", "verdict_OVER_DEPTH", "verdict_UNSAFE", "verdict_STRUCTURE_CONFLICT",
            "stay_tower", "tower_H", "tower_A", "tower_SINGLE",
            "summary_spans_unit", "summary_width_prefix",
            "generate_dirty_hint", "apply_and_continue", "review_result", "incomplete", "already_restored",
            "confirm_structure_reset", "confirm_reset_section", "confirm_continue",
            "elev_expand", "elev_compact",
            "view_front", "view_side", "view_spin", "view_reset",
            "preview_3d_unavailable", "current_preset_label",
            "open_preset_browser", "close_preset_browser",
            "preset_browser_title", "preset_search_hint",
            "preset_all", "preset_no_match", "preset_apply",
            "preset_footer_hint", "cancel",
            "profile_hint_v2", "profile_max_grade", "profile_min_clearance",
            "profile_soffit_conflict", "profile_clearance_box", "profile_no_pier",
            "profile_deck", "profile_soffit", "profile_clearance",
            "profile_templates", "profile_straight", "profile_fit_ground",
            "profile_crown", "profile_sample_terrain"
        );
        for (String suffix : required) {
            String key = "plugin.bridge." + suffix;
            assertTrue(en.has(key) && !en.get(key).getAsString().isBlank(), "Missing en_us key: " + key);
            assertTrue(zh.has(key) && !zh.get(key).getAsString().isBlank(), "Missing zh_cn key: " + key);
        }
    }

    @Test
    void clearanceIncludesNarrowPeaksControlPointsAndUnknownGaps() {
        double[] terrain = new double[129];
        java.util.Arrays.fill(terrain, 50);
        terrain[64] = 62;
        var peak = BridgeProfileEditor.analyzeClearance(64, null, 3, 128, terrain);
        assertTrue(peak.hasConflict());
        assertEquals(-1.0, peak.minClearance(), 1e-8);
        var sag = new BridgeProfile(64, List.of(new BridgeProfile.Control(500_000, 64),
            new BridgeProfile.Control(510_000, 52), new BridgeProfile.Control(520_000, 64)));
        var flat = new double[]{50, 50};
        var valley = BridgeProfileEditor.analyzeClearance(64, sag, 3, 128, flat);
        assertTrue(valley.hasConflict());
        assertEquals(-1.0, valley.minClearance(), 1e-8);
        var gap = new double[]{50, Double.NaN, 50};
        assertTrue(Double.isNaN(BridgeProfileEditor.groundAt(gap, 0.5)));
        assertTrue(Double.isNaN(BridgeProfileEditor.groundAt(gap, 0.51)));
        assertFalse(BridgeProfileEditor.analyzeClearance(64, sag, 3, 128, gap).hasConflict());
    }

    @Test
    void profileVisualizationClearanceGradesZonesAndTemplatesWork() {
        // Grade percent, steepness & validation limits
        assertEquals(10.0, BridgeProfileEditor.segmentGradePercent(60, 62, 20.0), 1e-6);
        assertFalse(BridgeProfileEditor.isGradeSteep(60, 62, 20.0));
        assertTrue(BridgeProfileEditor.isGradeSteep(60, 64, 20.0)); // 20% > 15%
        assertFalse(BridgeProfileEditor.isGradeInvalid(60, 65, 10.0));
        assertTrue(BridgeProfileEditor.isGradeInvalid(60, 75, 10.0)); // |dY|=15 > 10

        // Ground interpolation with NaN gaps
        double[] ground = {50.0, Double.NaN, 54.0};
        assertEquals(50.0, BridgeProfileEditor.interpolateGround(ground, 0.0), 1e-6);
        assertEquals(54.0, BridgeProfileEditor.interpolateGround(ground, 1.0), 1e-6);
        assertTrue(Double.isFinite(BridgeProfileEditor.interpolateGround(ground, 0.25)));

        // Clearance analysis: soffit conflict detection
        var profile = new BridgeProfile(64, List.of(new BridgeProfile.Control(500_000, 66)));
        var okStats = BridgeProfileEditor.analyzeClearance(64, profile, 3.0, 40.0, new double[]{50.0, 52.0, 50.0});
        assertFalse(okStats.hasConflict());
        assertFalse(okStats.hasInvalidGrade());
        assertTrue(okStats.minClearance() >= 10.0);
        assertEquals(10.0, okStats.maxGradePct(), 1e-6);

        var clashStats = BridgeProfileEditor.analyzeClearance(64, profile, 3.0, 40.0, new double[]{50.0, 65.0, 50.0});
        assertTrue(clashStats.hasConflict());
        assertTrue(clashStats.minClearance() < 0.0);

        // Fit terrain ends template
        int[] fitted = BridgeProfileEditor.fitTerrainEnds(new double[]{Double.NaN, 58.2, 60.0, 62.7, Double.NaN}, 64, 64);
        assertArrayEquals(new int[]{58, 63}, fitted);

        // 3D clearance zone projection onto bridge station axis
        Section slab = BridgeProject.PRESETS.get(BridgeProject.SLAB);
        var zone = new BridgeSpans.Zone(10, -4, 20, 4, 55, 60);
        var spans = new BridgeSpans(List.of(), List.of(zone));
        Design d = Design.draft("zone_test").edit("zone_test",
            new Alignment(Space.WORLD_XZ, 0, 0, 40, 0), 64, slab, null, spans);
        var projected = BridgeProfileEditor.projectZones(d);
        assertEquals(1, projected.size());
        assertTrue(projected.getFirst().isVolume());
        assertEquals(55, projected.getFirst().y0());
        assertEquals(60, projected.getFirst().y1());
        assertTrue(projected.getFirst().t0() >= 0.20 && projected.getFirst().t0() <= 0.30);
        assertTrue(projected.getFirst().t1() >= 0.45 && projected.getFirst().t1() <= 0.56);
    }

    @Test
    void canvasAnchorExtractionAndMovementPreserveCurveAndGuardInvalid() {
        Alignment curved = new Alignment(
            Space.WORLD_XZ, 0.0, 0.0, 60.0, 0.0,
            new BridgePath.Shape(List.of(new BridgePath.Point(30.0, 12.0)), 14.0));
        var anchors = BridgeCanvasInteractionController.extractAnchors(curved);
        assertEquals(3, anchors.size());
        assertEquals(new BridgePath.Point(0.0, 0.0), anchors.get(0));
        assertEquals(new BridgePath.Point(30.0, 12.0), anchors.get(1));
        assertEquals(new BridgePath.Point(60.0, 0.0), anchors.get(2));

        // Move via anchor (snaps to 0.5 grid and preserves curve radius)
        Alignment movedVia = BridgeCanvasInteractionController.moveAnchor(curved, 1, 30.2, 18.4);
        assertNotNull(movedVia);
        assertNotNull(movedVia.shape());
        assertEquals(14.0, movedVia.shape().radius(), 1e-6);
        assertEquals(30.0, movedVia.shape().via().getFirst().x(), 1e-6);
        assertEquals(18.5, movedVia.shape().via().getFirst().z(), 1e-6);

        // Move end anchor
        Alignment movedEnd = BridgeCanvasInteractionController.moveAnchor(curved, 2, 72.1, 4.6);
        assertNotNull(movedEnd);
        assertEquals(72.0, movedEnd.x2(), 1e-6);
        assertEquals(4.5, movedEnd.z2(), 1e-6);

        // Out-of-bounds or non-finite returns null gracefully
        assertNull(BridgeCanvasInteractionController.moveAnchor(curved, -1, 10.0, 10.0));
        assertNull(BridgeCanvasInteractionController.moveAnchor(curved, 5, 10.0, 10.0));
        assertNull(BridgeCanvasInteractionController.moveAnchor(curved, 0, Double.NaN, 10.0));
    }

    @Test
    void centerlinePickSessionSupportsSingleAndMultiPathCreation() {
        var line1 = new com.plot.core.geometry.shapes.LineShape(
            new com.plot.api.geometry.Vec2d(0, 0), new com.plot.api.geometry.Vec2d(30, 0));
        var poly = new com.plot.core.geometry.shapes.PolylineShape(List.of(
            new com.plot.api.geometry.Vec2d(0, 10),
            new com.plot.api.geometry.Vec2d(20, 20),
            new com.plot.api.geometry.Vec2d(40, 10)), false);
        var circle = new com.plot.core.geometry.shapes.CircleShape(
            new com.plot.api.geometry.Vec2d(5, 5), 10);

        assertTrue(BridgeCenterlinePickSession.isAdoptableShape(line1));
        assertTrue(BridgeCenterlinePickSession.isAdoptableShape(poly));
        assertFalse(BridgeCenterlinePickSession.isAdoptableShape(circle));
        assertTrue(BridgeCenterlinePickSession.isBridgeCenterline(List.of(line1)));
        assertFalse(BridgeCenterlinePickSession.isBridgeCenterline(List.of(line1, poly)));

        var adoptable = BridgeCenterlinePickSession.findAdoptableShapes(List.of(line1, circle, poly));
        assertEquals(2, adoptable.size());

        var session = new BridgeCenterlinePickSession();
        session.begin(null);
        assertTrue(session.isActive());
        assertEquals(BridgeCenterlinePickSession.Result.NEED_SELECTION, session.confirmNow(null).result());

        session.mergeSelectionChange(List.of(), List.of(line1), false);
        session.mergeSelectionChange(List.of(line1), List.of(poly), false);
        assertEquals(2, session.candidateCount(null));

        var outcome = session.confirmNow(null);
        assertEquals(BridgeCenterlinePickSession.Result.SUCCESS, outcome.result());
        assertEquals(2, outcome.paths().size());
        assertFalse(session.isActive());
    }

    @Test
    void presetBrowserPathCompatibilityDetectsCurvedAndObliqueConstraints() {
        Alignment cardinal = new Alignment(Space.WORLD_XZ, 0, 0, 48, 0);
        Alignment oblique = new Alignment(Space.WORLD_XZ, 0, 0, 40, 20);
        Alignment curved = new Alignment(Space.WORLD_XZ, 0, 0, 60, 0,
            new BridgePath.Shape(List.of(new BridgePath.Point(30, 12)), 14));

        // Curve-capable families: beam (non-rail-track), trestle, cover
        assertEquals(BridgePresetBrowserPanel.PathCompatibility.COMPATIBLE,
            BridgePresetBrowserPanel.checkCompatibility(BridgeProject.PRESETS.get(BridgeProject.SLAB), curved));
        assertEquals(BridgePresetBrowserPanel.PathCompatibility.COMPATIBLE,
            BridgePresetBrowserPanel.checkCompatibility(BridgeProject.PRESETS.get("bridge.trestle.wood"), curved));
        assertEquals(BridgePresetBrowserPanel.PathCompatibility.COMPATIBLE,
            BridgePresetBrowserPanel.checkCompatibility(BridgeProject.PRESETS.get("bridge.cover.wood"), curved));

        // Straight-only families: arch, frame, truss, stayed, suspension
        for (String id : List.of(BridgeProject.STONE_ARCH, BridgeProject.STRAIGHT_FRAME,
                BridgeProject.WARREN, "bridge.stay.fan", "bridge.suspension.classic")) {
            Section s = BridgeProject.PRESETS.get(id);
            assertEquals(BridgePresetBrowserPanel.PathCompatibility.COMPATIBLE,
                BridgePresetBrowserPanel.checkCompatibility(s, cardinal), id);
            assertEquals(BridgePresetBrowserPanel.PathCompatibility.COMPATIBLE,
                BridgePresetBrowserPanel.checkCompatibility(s, oblique), id);
            assertEquals(BridgePresetBrowserPanel.PathCompatibility.REQUIRES_STRAIGHT,
                BridgePresetBrowserPanel.checkCompatibility(s, curved), id);
        }

        // Rail-track preset requires cardinal straight
        Section railTrack = BridgeProject.PRESETS.get(BridgeProject.RAIL_TRACK);
        assertEquals(BridgePresetBrowserPanel.PathCompatibility.COMPATIBLE,
            BridgePresetBrowserPanel.checkCompatibility(railTrack, cardinal));
        assertEquals(BridgePresetBrowserPanel.PathCompatibility.REQUIRES_CARDINAL_STRAIGHT,
            BridgePresetBrowserPanel.checkCompatibility(railTrack, oblique));
        assertEquals(BridgePresetBrowserPanel.PathCompatibility.REQUIRES_STRAIGHT,
            BridgePresetBrowserPanel.checkCompatibility(railTrack, curved));
    }
}
