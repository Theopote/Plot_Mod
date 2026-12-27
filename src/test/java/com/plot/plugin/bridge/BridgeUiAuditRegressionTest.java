package com.plot.plugin.bridge;

import com.google.gson.JsonParser;
import com.plot.plugin.bridge.BridgeProject.*;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class BridgeUiAuditRegressionTest {

    @Test
    void orbitPreviewCompilesAllThirtyPresetsWithCenteredBoundsAndCaches() {
        assertEquals(30, BridgeProject.PRESETS.size());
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
        assertEquals(30, all.size());
        int sumByFamily = 0;
        for (int f = 0; f < 8; f++) {
            List<String> fam = BridgePresetBrowserPanel.filterPresets(f, "");
            assertFalse(fam.isEmpty(), "Family " + f + " should have presets");
            sumByFamily += fam.size();
        }
        assertEquals(30, sumByFamily);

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
    void bridgeLangFilesContainAllAuditKeys() throws Exception {
        var root = Path.of("src/main/resources/assets/plot/lang");
        var en = JsonParser.parseString(Files.readString(root.resolve("en_us.json"))).getAsJsonObject();
        var zh = JsonParser.parseString(Files.readString(root.resolve("zh_cn.json"))).getAsJsonObject();

        List<String> required = List.of(
            "invalid_wing", "invalid_step", "invalid_light_spacing", "invalid_bounds",
            "verdict_SAFE", "verdict_OVER_DEPTH", "verdict_UNSAFE", "verdict_STRUCTURE_CONFLICT",
            "stay_tower", "tower_H", "tower_A", "tower_SINGLE",
            "summary_spans_unit", "summary_width_prefix",
            "generate_dirty_hint", "apply_and_continue",
            "confirm_structure_reset", "confirm_reset_section", "confirm_continue",
            "elev_expand", "elev_compact",
            "view_front", "view_side", "view_spin", "view_reset",
            "preview_3d_unavailable", "current_preset_label",
            "open_preset_browser", "close_preset_browser",
            "preset_browser_title", "preset_search_hint", "preset_auto_close",
            "preset_all", "preset_no_match", "preset_apply_now",
            "preset_footer_hint", "preset_done"
        );
        for (String suffix : required) {
            String key = "plugin.bridge." + suffix;
            assertTrue(en.has(key) && !en.get(key).getAsString().isBlank(), "Missing en_us key: " + key);
            assertTrue(zh.has(key) && !zh.get(key).getAsString().isBlank(), "Missing zh_cn key: " + key);
        }
    }
}
