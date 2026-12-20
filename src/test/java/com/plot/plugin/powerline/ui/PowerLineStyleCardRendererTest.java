package com.plot.plugin.powerline.ui;

import com.plot.plugin.powerline.design.PoleDesignCatalog;
import com.plot.plugin.powerline.design.family.TowerFamily;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import com.plot.plugin.powerline.style.PowerLineStylePreset;
import com.plot.plugin.powerline.style.PowerLineStylePresetCatalog;
import com.plot.plugin.powerline.style.StyleCategory;
import com.plot.api.geometry.Vec2d;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class PowerLineStyleCardRendererTest {

    @Test
    void catalogContainsThirtyFourStylePresets() {
        assertEquals(34, PowerLineStylePresetCatalog.defaultPresets().size());
        assertEquals(4, PowerLineStylePresetCatalog.galleryCategories().size());
        assertEquals(15, PowerLineStylePresetCatalog.utilityPresets().size());
        assertEquals(11, PowerLineStylePresetCatalog.transmissionPresets().size());
        assertEquals(5, PowerLineStylePresetCatalog.industrialPresets().size());
        assertEquals(3, PowerLineStylePresetCatalog.fantasyPresets().size());
        assertEquals(
            15,
            PowerLineStylePresetCatalog.presetsByCategory(StyleCategory.UTILITY).size());
        assertEquals(
            11,
            PowerLineStylePresetCatalog.presetsByCategory(StyleCategory.TRANSMISSION).size());
        assertEquals(
            5,
            PowerLineStylePresetCatalog.presetsByCategory(StyleCategory.INDUSTRIAL).size());
        assertEquals(
            3,
            PowerLineStylePresetCatalog.presetsByCategory(StyleCategory.FANTASY).size());
    }

    @Test
    void transmissionPresetsFollowVisualProgressionOrder() {
        var ids = PowerLineStylePresetCatalog.transmissionPresets().stream()
            .map(PowerLineStylePreset::getId)
            .toList();
        assertEquals(PowerLineStylePreset.COMPACT_LATTICE_ID, ids.get(0));
        assertEquals(PowerLineStylePreset.CLASSIC_LATTICE_ID, ids.get(1));
        assertEquals(PowerLineStylePreset.TRIPLE_ARM_TOWER_ID, ids.get(2));
        assertEquals(PowerLineStylePreset.CUP_TOWER_STYLE_ID, ids.get(3));
        assertEquals(PowerLineStylePreset.HEAVY_LATTICE_ID, ids.get(4));
    }

    @Test
    void industrialPresetsFollowVisualProgressionOrder() {
        var ids = PowerLineStylePresetCatalog.industrialPresets().stream()
            .map(PowerLineStylePreset::getId)
            .toList();
        assertEquals(PowerLineStylePreset.INDUSTRIAL_PORTAL_ID, ids.get(0));
        assertEquals(PowerLineStylePreset.HEAVY_DOUBLE_CIRCUIT_ID, ids.get(1));
        assertEquals(PowerLineStylePreset.MEGA_LATTICE_ID, ids.get(2));
        assertEquals(PowerLineStylePreset.MONSTER_PYLON_ID, ids.get(3));
    }

    @Test
    void applyClassicWoodSetsPoleDesignAndPackId() {
        PowerLineFootprint line = new PowerLineFootprint(List.of(new Vec2d(0, 0), new Vec2d(40, 0)));
        PowerLineStylePreset pack = PowerLineStylePresetCatalog.classicWood();
        pack.apply(line);
        assertEquals(PowerLineStylePreset.RUSTIC_WOOD_ID, line.getStylePresetId());
        assertEquals(PoleDesignCatalog.SIMPLE_WOOD_POLE_ID, line.getPoleDesignId());
        assertNull(line.getTowerFamilyId());
    }

    @Test
    void applyDoubleWoodSetsDesign() {
        PowerLineFootprint line = new PowerLineFootprint(List.of(new Vec2d(0, 0), new Vec2d(40, 0)));
        PowerLineStylePresetCatalog.doubleWood().apply(line);
        assertEquals(PoleDesignCatalog.DOUBLE_WOOD_POLE_ID, line.getPoleDesignId());
    }

    @Test
    void applyHeavyLatticeSetsTowerFamily() {
        PowerLineFootprint line = new PowerLineFootprint(List.of(new Vec2d(0, 0), new Vec2d(40, 0)));
        PowerLineStylePresetCatalog.heavyLattice().apply(line);
        assertEquals(TowerFamily.HEAVY_TRANSMISSION_ID, line.getTowerFamilyId());
        assertNull(line.getPoleDesignId());
    }

    @Test
    void applyClassicLatticeSetsTowerFamily() {
        PowerLineFootprint line = new PowerLineFootprint(List.of(new Vec2d(0, 0), new Vec2d(40, 0)));
        PowerLineStylePresetCatalog.classicLattice().apply(line);
        assertEquals(TowerFamily.STANDARD_LATTICE_3_PHASE_ID, line.getTowerFamilyId());
        assertNull(line.getPoleDesignId());
    }

    @Test
    void applyJapaneseStreetSetsDesign() {
        PowerLineFootprint line = new PowerLineFootprint(List.of(new Vec2d(0, 0), new Vec2d(40, 0)));
        PowerLineStylePresetCatalog.japaneseStreet().apply(line);
        assertEquals(PoleDesignCatalog.JAPANESE_STREET_POLE_ID, line.getPoleDesignId());
    }

    @Test
    void descriptionKeyFollowsLabelConvention() {
        PowerLineStylePreset pack = PowerLineStylePresetCatalog.steampunkBrass();
        assertEquals(pack.getLabelKey() + ".desc", pack.getDescriptionKey());
        assertEquals("plugin.powerline.style.pack.steampunk_brass.desc", pack.getDescriptionKey());
    }

    @Test
    void applyWastelandWindSetsDesign() {
        PowerLineFootprint line = new PowerLineFootprint(List.of(new Vec2d(0, 0), new Vec2d(40, 0)));
        PowerLineStylePresetCatalog.wastelandWind().apply(line);
        assertEquals(PoleDesignCatalog.WASTELAND_WIND_TURBINE_ID, line.getPoleDesignId());
    }

    @Test
    void presetBrowserFilterAndSharedBaseResolutionWork() {
        var all = PowerLinePresetBrowserPanel.filterPresets(PowerLinePresetBrowserPanel.FilterTab.ALL, "");
        assertEquals(34, all.size());

        var byId = PowerLinePresetBrowserPanel.filterPresets(PowerLinePresetBrowserPanel.FilterTab.TRANSMISSION, "cathead");
        assertEquals(1, byId.size());
        assertEquals(PowerLineStylePreset.CATHEAD_TOWER_ID, byId.get(0).getId());

        PowerLineFootprint line1 = new PowerLineFootprint(List.of(new Vec2d(0, 0), new Vec2d(40, 0)));
        PowerLineFootprint line2 = new PowerLineFootprint(List.of(new Vec2d(0, 20), new Vec2d(40, 20)));
        PowerLineStylePresetCatalog.catheadTower().apply(line1);
        PowerLineStylePresetCatalog.catheadTower().apply(line2);
        assertEquals(
            PowerLineStylePreset.CATHEAD_TOWER_ID,
            PowerLinePresetBrowserPanel.resolveSharedBasePresetId(List.of(line1, line2)));

        PowerLineStylePresetCatalog.ganziTower().apply(line2);
        assertNull(PowerLinePresetBrowserPanel.resolveSharedBasePresetId(List.of(line1, line2)));
    }

    @Test
    void orbitPreviewRendererCullsInteriorVoxelsAndSwitchesViews() {
        PowerLineOrbitPreviewRenderer renderer = new PowerLineOrbitPreviewRenderer();
        assertEquals(PowerLineOrbitPreviewRenderer.DEFAULT_YAW, renderer.yawDeg(), 1e-4f);
        assertEquals(PowerLineOrbitPreviewRenderer.DEFAULT_PITCH, renderer.pitchDeg(), 1e-4f);

        renderer.setFrontView();
        assertEquals(0f, renderer.yawDeg(), 1e-4f);
        assertEquals(0f, renderer.pitchDeg(), 1e-4f);

        renderer.setSideView();
        assertEquals(90f, renderer.yawDeg(), 1e-4f);
        assertEquals(0f, renderer.pitchDeg(), 1e-4f);

        renderer.resetView();
        assertEquals(PowerLineOrbitPreviewRenderer.DEFAULT_YAW, renderer.yawDeg(), 1e-4f);
        assertEquals(PowerLineOrbitPreviewRenderer.DEFAULT_ZOOM, renderer.zoom(), 1e-4f);

        // 3x3x3 实心立方体应剔除中心 1 个被完全包裹的内部体素（27 -> 26）
        java.util.List<com.plot.plugin.powerline.preview.PreviewVoxel> cube = new java.util.ArrayList<>();
        for (int x = 0; x < 3; x++) {
            for (int y = 0; y < 3; y++) {
                for (int z = 0; z < 3; z++) {
                    cube.add(new com.plot.plugin.powerline.preview.PreviewVoxel(x, y, z, "minecraft:iron_block"));
                }
            }
        }
        var model = new com.plot.plugin.powerline.preview.PoleVoxelPreviewModel(cube);
        assertEquals(26, PowerLineOrbitPreviewRenderer.buildCulledParts(model).size());
    }
}
