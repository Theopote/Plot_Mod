package com.plot.plugin.powerline.design;

import com.plot.core.material.MaterialMix;
import com.plot.plugin.powerline.design.parametric.TowerGeneratorConfig;
import com.plot.plugin.powerline.design.parametric.TowerParametricDesignFactory;
import com.plot.plugin.powerline.design.parametric.TowerParameterSet;
import com.plot.plugin.powerline.design.structure.TowerStructurePresets;
import com.plot.plugin.powerline.style.PowerLineStylePreset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内置杆塔预设目录。
 */
public final class PoleDesignCatalog {
    public static final String SIMPLE_WOOD_POLE_ID = "preset/simple_wood_pole";
    public static final String DOUBLE_WOOD_POLE_ID = "preset/double_wood_pole";
    public static final String LATTICE_STEEL_TOWER_ID = "preset/lattice_steel_tower";
    public static final String HEAVY_LATTICE_TOWER_ID = "preset/heavy_lattice_tower";
    public static final String MODERN_STEEL_POLE_ID = "preset/modern_steel_pole";

    public static final String TAPERED_LATTICE_TOWER_ID = "preset/tapered_lattice_tower";
    public static final String URBAN_CONCRETE_POLE_ID = "preset/urban_concrete_pole";
    public static final String FANTASY_COPPER_POLE_ID = "preset/fantasy_copper_pole";
    public static final String JAPANESE_STREET_POLE_ID = "preset/japanese_street_pole";
    public static final String WASTELAND_WIND_TURBINE_ID = "preset/wasteland_wind_turbine";
    public static final String OLD_EUROPEAN_POLE_ID = "preset/old_european_pole";
    public static final String STEAMPUNK_BRASS_TOWER_ID = "preset/steampunk_brass_tower";
    public static final String MODERN_HV_GLASS_TOWER_ID = "preset/modern_hv_glass_tower";
    public static final String SUBURBAN_LAMP_POLE_ID = "preset/suburban_lamp_pole";
    public static final String MODERN_UTILITY_POLE_ID = "preset/modern_utility_pole";
    public static final String ABANDONED_POLE_ID = "preset/abandoned_pole";
    public static final String RUSTIC_WOOD_POLE_ID = "preset/rustic_wood_pole";
    public static final String MINECRAFT_BRACED_WOOD_POLE_ID = "preset/minecraft_braced_wood_pole";
    public static final String MINECRAFT_DOUBLE_DECK_BRACED_POLE_ID = "preset/minecraft_double_deck_braced_pole";
    public static final String MINECRAFT_UTILITY_EQUIPMENT_POLE_ID = "preset/minecraft_utility_equipment_pole";
    public static final String DELTA_CONCRETE_POLE_ID = "preset/delta_concrete_pole";
    public static final String H_FRAME_CONCRETE_POLE_ID = "preset/h_frame_concrete_pole";
    public static final String URBAN_MONOPOLE_TOWER_ID = "preset/urban_monopole_tower";
    public static final String CATHEAD_TOWER_ID = "preset/cathead_tower";
    public static final String GANZI_TOWER_ID = "preset/ganzi_tower";
    public static final String RIVER_CROSSING_TOWER_ID = "preset/river_crossing_tower";

    private PoleDesignCatalog() {
    }

    public static List<PoleDesign> defaultDesigns() {
        List<PoleDesign> designs = new ArrayList<>();
        designs.add(simpleWoodPole());
        designs.add(doubleWoodPole());
        designs.add(latticeSteelTower());
        designs.add(heavyLatticeTower());
        designs.add(modernSteelPole());
        designs.add(taperedLatticeTower());
        designs.add(urbanConcretePole());
        designs.add(fantasyCopperPole());
        designs.add(japaneseStreetPole());
        designs.add(wastelandWindTurbine());
        designs.add(oldEuropeanPole());
        designs.add(steampunkBrassTower());
        designs.add(modernHvGlassTower());
        designs.add(suburbanLampPole());
        designs.add(modernUtilityPole());
        designs.add(abandonedPole());
        designs.add(rusticWoodPole());
        designs.add(minecraftBracedWoodPole());
        designs.add(minecraftDoubleDeckBracedPole());
        designs.add(minecraftUtilityEquipmentPole());
        designs.add(deltaConcretePole());
        designs.add(hFrameConcretePole());
        designs.add(urbanMonopoleTower());
        designs.add(catheadTower());
        designs.add(ganziTower());
        designs.add(riverCrossingTower());
        return designs;
    }

    public static Map<String, PoleDesign> indexById() {
        Map<String, PoleDesign> indexed = new LinkedHashMap<>();
        for (PoleDesign design : defaultDesigns()) {
            indexed.put(design.getId(), design);
        }
        return indexed;
    }

    public static PoleDesign findBuiltin(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        return indexById().get(id);
    }

    public static PoleDesign simpleWoodPole() {
        PoleDesign design = new PoleDesign(SIMPLE_WOOD_POLE_ID, "Simple Wood Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            8,
            MaterialMix.single("minecraft:oak_fence")));
        PoleLayer crossarm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:oak_slab"));
        crossarm.setCrossarmLength(5);
        layers.add(crossarm);
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.SINGLE);
        return design;
    }

    /** 按风格预设为杆塔设计配置导线挂点。 */
    static void wireConductorLayout(PoleDesign design, PowerLineStylePreset.ConductorLayout layout) {
        if (design == null || layout == null || design.hasEnabledAttachments()) {
            return;
        }
        double offset = Math.max(1.0, design.totalHeight() - 1.0);
        switch (layout) {
            case THREE_PHASE_HORIZONTAL -> design.setAttachments(
                ConductorAttachmentPresets.threePhaseHorizontal(offset, -2.0, 0.0, 2.0));
            case THREE_PHASE_VERTICAL -> design.setAttachments(
                ConductorAttachmentPresets.threePhaseVertical(offset));
            default -> design.setAttachments(ConductorAttachmentPresets.singleConductor(offset));
        }
    }

    /** 双横担木杆：经典 H 型配电杆。 */
    public static PoleDesign doubleWoodPole() {
        PoleDesign design = new PoleDesign(DOUBLE_WOOD_POLE_ID, "Double Wood Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            5,
            MaterialMix.single("minecraft:oak_fence")));
        PoleLayer lowerArm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:oak_slab"));
        lowerArm.setCrossarmLength(4);
        layers.add(lowerArm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            4,
            MaterialMix.single("minecraft:oak_fence")));
        PoleLayer upperArm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:oak_slab"));
        upperArm.setCrossarmLength(5);
        layers.add(upperArm);
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.THREE_PHASE_HORIZONTAL);
        return design;
    }

    public static PoleDesign latticeSteelTower() {
        PoleDesign design = new PoleDesign(LATTICE_STEEL_TOWER_ID, "Lattice Steel Tower");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            4,
            MaterialMix.single("minecraft:iron_bars")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            4,
            MaterialMix.single("minecraft:iron_block")));
        PoleLayer lowerArm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:iron_bars"));
        lowerArm.setCrossarmLength(7);
        layers.add(lowerArm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            3,
            MaterialMix.single("minecraft:iron_bars")));
        PoleLayer upperArm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:iron_bars"));
        upperArm.setCrossarmLength(5);
        layers.add(upperArm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.CAP,
            1,
            MaterialMix.single("minecraft:lantern")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.THREE_PHASE_HORIZONTAL);
        return design;
    }

    /** 重型格构塔：更高、更宽横担，适合醒目输电走廊。 */
    public static PoleDesign heavyLatticeTower() {
        PoleDesign design = new PoleDesign(HEAVY_LATTICE_TOWER_ID, "Heavy Lattice Tower");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            5,
            MaterialMix.single("minecraft:iron_block")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            4,
            MaterialMix.single("minecraft:iron_bars")));
        PoleLayer lowerArm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:iron_bars"));
        lowerArm.setCrossarmLength(9);
        layers.add(lowerArm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            4,
            MaterialMix.single("minecraft:iron_block")));
        PoleLayer upperArm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:iron_bars"));
        upperArm.setCrossarmLength(7);
        layers.add(upperArm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            3,
            MaterialMix.single("minecraft:iron_bars")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.CAP,
            1,
            MaterialMix.single("minecraft:iron_block")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.THREE_PHASE_HORIZONTAL);
        return design;
    }

    public static PoleDesign taperedLatticeTower() {
        return TowerStructurePresets.taperedLatticePoleDesign(
            TAPERED_LATTICE_TOWER_ID,
            "Tapered Lattice Tower");
    }

    public static PoleDesign modernSteelPole() {
        PoleDesign design = new PoleDesign(MODERN_STEEL_POLE_ID, "Modern Steel Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            7,
            MaterialMix.single("minecraft:iron_bars")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            2,
            MaterialMix.single("minecraft:iron_block")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.CAP,
            1,
            MaterialMix.single("minecraft:glowstone")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.SINGLE);
        return design;
    }

    public static PoleDesign urbanConcretePole() {
        PoleDesign design = new PoleDesign(URBAN_CONCRETE_POLE_ID, "Urban Concrete Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            9,
            MaterialMix.single("minecraft:stone_bricks")));
        PoleLayer crossarm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:smooth_stone_slab"));
        crossarm.setCrossarmLength(5);
        layers.add(crossarm);
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.SINGLE);
        return design;
    }

    public static PoleDesign fantasyCopperPole() {
        PoleDesign design = new PoleDesign(FANTASY_COPPER_POLE_ID, "Fantasy Copper Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            9,
            MaterialMix.single("minecraft:copper_block")));
        PoleLayer crossarm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:lightning_rod"));
        crossarm.setCrossarmLength(6);
        layers.add(crossarm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.CAP,
            1,
            MaterialMix.single("minecraft:amethyst_cluster")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.SINGLE);
        return design;
    }

    /** 日式街区电杆：深色木杆 + 双层横担 + 灯笼。 */
    public static PoleDesign japaneseStreetPole() {
        PoleDesign design = new PoleDesign(JAPANESE_STREET_POLE_ID, "Japanese Street Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            6,
            MaterialMix.single("minecraft:dark_oak_fence")));
        PoleLayer lowerArm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:dark_oak_slab"));
        lowerArm.setCrossarmLength(4);
        layers.add(lowerArm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            3,
            MaterialMix.single("minecraft:dark_oak_fence")));
        PoleLayer upperArm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:dark_oak_slab"));
        upperArm.setCrossarmLength(5);
        layers.add(upperArm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.CAP,
            1,
            MaterialMix.single("minecraft:lantern")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.THREE_PHASE_HORIZONTAL);
        return design;
    }

    /** 废土风电塔：锈蚀塔身 + 轮毂；四向桨叶由 {@link com.plot.plugin.powerline.placement.PoleIdentityFeaturePlacer} 实体化。 */
    public static PoleDesign wastelandWindTurbine() {
        PoleDesign design = new PoleDesign(WASTELAND_WIND_TURBINE_ID, "Wasteland Wind Turbine");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            12,
            MaterialMix.single("minecraft:weathered_copper")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            4,
            MaterialMix.single("minecraft:oxidized_copper")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.CAP,
            1,
            MaterialMix.single("minecraft:iron_trapdoor")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.SINGLE);
        return design;
    }

    /** 老式欧洲电线杆：浅色木杆 + 宽横担 + 瓷瓶装饰帽。 */
    public static PoleDesign oldEuropeanPole() {
        PoleDesign design = new PoleDesign(OLD_EUROPEAN_POLE_ID, "Old European Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            9,
            MaterialMix.single("minecraft:birch_fence")));
        PoleLayer crossarm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:birch_slab"));
        crossarm.setCrossarmLength(6);
        layers.add(crossarm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.CAP,
            1,
            MaterialMix.single("minecraft:quartz_block")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.SINGLE);
        return design;
    }

    /** 蒸汽朋克铜塔：参数化四腿铜构 + 黄铜横担 + 齿轮顶饰（与画廊预览同路径）。 */
    public static PoleDesign steampunkBrassTower() {
        return catalogParametricTower(
            STEAMPUNK_BRASS_TOWER_ID,
            "Steampunk Brass Tower",
            TowerGeneratorConfig.parametricSteampunk(TowerParameterSet.steampunkDefaults()),
            () -> TowerParametricDesignFactory.compileSteampunk(TowerParameterSet.steampunkDefaults()));
    }

    /** 现代高压塔：参数化钢构塔身 + 玻璃横担（与画廊预览同路径）。 */
    public static PoleDesign modernHvGlassTower() {
        return catalogParametricTower(
            MODERN_HV_GLASS_TOWER_ID,
            "Modern HV Glass Tower",
            TowerGeneratorConfig.parametricModernHvGlass(TowerParameterSet.modernHvGlassDefaults()),
            () -> TowerParametricDesignFactory.compileModernHvGlass(TowerParameterSet.modernHvGlassDefaults()));
    }

    private static PoleDesign catalogParametricTower(
            String catalogId,
            String displayName,
            TowerGeneratorConfig config,
            java.util.function.Supplier<PoleDesign> compiler) {
        PoleDesign compiled = compiler.get();
        PoleDesign design = new PoleDesign(catalogId, displayName);
        design.setTowerStructure(compiled.getTowerStructure().copy());
        design.setAttachments(compiled.getAttachments());
        design.setGeneratorConfig(config.copy());
        return design;
    }

    /** 郊区路灯线：铸铁杆 + 横担；末端灯头由 {@link com.plot.plugin.powerline.placement.PoleIdentityFeaturePlacer} 实体化。 */
    public static PoleDesign suburbanLampPole() {
        PoleDesign design = new PoleDesign(SUBURBAN_LAMP_POLE_ID, "Suburban Lamp Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            9,
            MaterialMix.single("minecraft:iron_bars")));
        PoleLayer arm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:iron_bars"));
        arm.setCrossarmLength(5);
        layers.add(arm);
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.SINGLE);
        return design;
    }

    /** 现代配电杆：钢杆 + 短横担；侧挂变压器箱由 {@link com.plot.plugin.powerline.placement.PoleIdentityFeaturePlacer} 实体化。 */
    public static PoleDesign modernUtilityPole() {
        PoleDesign design = new PoleDesign(MODERN_UTILITY_POLE_ID, "Modern Utility Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            8,
            MaterialMix.single("minecraft:iron_bars")));
        PoleLayer crossarm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:iron_bars"));
        crossarm.setCrossarmLength(4);
        layers.add(crossarm);
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.THREE_PHASE_HORIZONTAL);
        return design;
    }

    /** 废弃电杆：风化木杆 + 歪斜短横担。 */
    public static PoleDesign abandonedPole() {
        PoleDesign design = new PoleDesign(ABANDONED_POLE_ID, "Abandoned Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            7,
            MaterialMix.single("minecraft:mossy_cobblestone")));
        PoleLayer crossarm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:spruce_slab"));
        crossarm.setCrossarmLength(3);
        layers.add(crossarm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.CAP,
            1,
            MaterialMix.single("minecraft:cobweb")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.SINGLE);
        return design;
    }

    /** 粗朴木杆：云杉 + 苔石横担，林间野趣。 */
    public static PoleDesign rusticWoodPole() {
        PoleDesign design = new PoleDesign(RUSTIC_WOOD_POLE_ID, "Rustic Wood Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            8,
            MaterialMix.single("minecraft:spruce_fence")));
        PoleLayer crossarm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            MaterialMix.single("minecraft:mossy_cobblestone_slab"));
        crossarm.setCrossarmLength(5);
        layers.add(crossarm);
        layers.add(new PoleLayer(
            PoleLayer.Shape.CAP,
            1,
            MaterialMix.single("minecraft:vine")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.SINGLE);
        return design;
    }

    /** Minecraft 风木杆：宽横担 + V 型斜撑。 */
    public static PoleDesign minecraftBracedWoodPole() {
        PoleDesign design = new PoleDesign(MINECRAFT_BRACED_WOOD_POLE_ID, "Minecraft Braced Wood Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            9,
            MaterialMix.single("minecraft:stripped_spruce_log")));
        layers.add(bracedCrossarm(
            7,
            MaterialMix.single("minecraft:spruce_slab"),
            CrossarmSupport.V_BRACE,
            3,
            MaterialMix.single("minecraft:spruce_fence")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.THREE_PHASE_HORIZONTAL);
        return design;
    }

    /** Minecraft 风双层配电杆：上下两层横担各自带斜撑。 */
    public static PoleDesign minecraftDoubleDeckBracedPole() {
        PoleDesign design = new PoleDesign(MINECRAFT_DOUBLE_DECK_BRACED_POLE_ID, "Minecraft Double-Deck Braced Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            5,
            MaterialMix.single("minecraft:stripped_spruce_log")));
        layers.add(bracedCrossarm(
            5,
            MaterialMix.single("minecraft:spruce_slab"),
            CrossarmSupport.V_BRACE,
            2,
            MaterialMix.single("minecraft:spruce_fence")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            4,
            MaterialMix.single("minecraft:stripped_spruce_log")));
        layers.add(bracedCrossarm(
            7,
            MaterialMix.single("minecraft:spruce_planks"),
            CrossarmSupport.V_BRACE,
            3,
            MaterialMix.single("minecraft:dark_oak_fence")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.THREE_PHASE_HORIZONTAL);
        return design;
    }

    /**
     * Minecraft 风设备杆：混合材质主杆 + 双层横担 + 侧挂设备。
     * 设备体素由 {@link com.plot.plugin.powerline.placement.PoleIdentityFeaturePlacer} 放置。
     */
    public static PoleDesign minecraftUtilityEquipmentPole() {
        PoleDesign design = new PoleDesign(MINECRAFT_UTILITY_EQUIPMENT_POLE_ID, "Minecraft Utility Equipment Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            2,
            MaterialMix.single("minecraft:cobblestone")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            4,
            MaterialMix.single("minecraft:stripped_oak_log")));
        layers.add(bracedCrossarm(
            5,
            MaterialMix.single("minecraft:oak_slab"),
            CrossarmSupport.V_BRACE,
            2,
            MaterialMix.single("minecraft:spruce_fence")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            3,
            MaterialMix.single("minecraft:stripped_oak_log")));
        layers.add(bracedCrossarm(
            7,
            MaterialMix.single("minecraft:spruce_slab"),
            CrossarmSupport.V_BRACE,
            3,
            MaterialMix.single("minecraft:dark_oak_fence")));
        layers.add(new PoleLayer(
            PoleLayer.Shape.CAP,
            1,
            MaterialMix.single("minecraft:iron_trapdoor")));
        design.setLayers(layers);
        wireConductorLayout(design, PowerLineStylePreset.ConductorLayout.THREE_PHASE_HORIZONTAL);
        return design;
    }

    /** 10kV 三角排列水泥电杆：顶部针式绝缘子 + 下横担两相。 */
    public static PoleDesign deltaConcretePole() {
        PoleDesign design = new PoleDesign(DELTA_CONCRETE_POLE_ID, "Delta Concrete Pole");
        List<PoleLayer> layers = new ArrayList<>();
        layers.add(new PoleLayer(PoleLayer.Shape.COLUMN, 2, MaterialMix.single("minecraft:stone_bricks")));
        layers.add(new PoleLayer(PoleLayer.Shape.COLUMN, 7, MaterialMix.single("minecraft:polished_andesite")));
        PoleLayer crossarm = new PoleLayer(PoleLayer.Shape.CROSSARM, 1, MaterialMix.single("minecraft:smooth_stone_slab"));
        crossarm.setCrossarmLength(5);
        layers.add(crossarm);
        layers.add(new PoleLayer(PoleLayer.Shape.COLUMN, 1, MaterialMix.single("minecraft:polished_andesite")));
        layers.add(new PoleLayer(PoleLayer.Shape.CAP, 1, MaterialMix.single("minecraft:lightning_rod")));
        design.setLayers(layers);
        List<ConductorAttachment> attachments = new ArrayList<>();
        attachments.add(makeAttachment("phase_a", "A", AttachmentRole.PHASE_A, -2.0, 9.0));
        attachments.add(makeAttachment("phase_b", "B", AttachmentRole.PHASE_B, 0.0, 11.0));
        attachments.add(makeAttachment("phase_c", "C", AttachmentRole.PHASE_C, 2.0, 9.0));
        design.setAttachments(attachments);
        return design;
    }

    /** 真·H 型双杆门型水泥杆（双柱 + 横梁 + 剪刀撑）。 */
    public static PoleDesign hFrameConcretePole() {
        PoleDesign design = new PoleDesign(H_FRAME_CONCRETE_POLE_ID, "H-Frame Concrete Pole");
        design.setTowerStructure(TowerStructurePresets.hFrameConcretePole());
        List<ConductorAttachment> attachments = new ArrayList<>();
        attachments.add(makeAttachment("phase_a", "A", AttachmentRole.PHASE_A, -4.0, 14.0));
        attachments.add(makeAttachment("phase_b", "B", AttachmentRole.PHASE_B, 0.0, 14.0));
        attachments.add(makeAttachment("phase_c", "C", AttachmentRole.PHASE_C, 4.0, 14.0));
        attachments.add(makeAttachment("top_wire_l", "TL", AttachmentRole.TOP_WIRE, -3.0, 16.0));
        attachments.add(makeAttachment("top_wire_r", "TR", AttachmentRole.TOP_WIRE, 3.0, 16.0));
        design.setAttachments(attachments);
        return design;
    }

    /** 城市钢管杆 / 单管塔（110–220kV 双回 6 相 + 单顶线）。 */
    public static PoleDesign urbanMonopoleTower() {
        PoleDesign design = new PoleDesign(URBAN_MONOPOLE_TOWER_ID, "Urban Monopole Tower");
        design.setTowerStructure(TowerStructurePresets.urbanMonopoleTower());
        List<ConductorAttachment> attachments = new ArrayList<>();
        attachments.add(makeAttachment("c1_a", "A1", AttachmentRole.PHASE_A, -4.5, 27.0));
        attachments.add(makeAttachment("c1_b", "B1", AttachmentRole.PHASE_B, -5.5, 23.0));
        attachments.add(makeAttachment("c1_c", "C1", AttachmentRole.PHASE_C, -4.5, 19.0));
        attachments.add(makeAttachment("c2_a", "A2", AttachmentRole.PHASE_A, 4.5, 27.0));
        attachments.add(makeAttachment("c2_b", "B2", AttachmentRole.PHASE_B, 5.5, 23.0));
        attachments.add(makeAttachment("c2_c", "C2", AttachmentRole.PHASE_C, 4.5, 19.0));
        attachments.add(makeAttachment("top_wire_c", "T", AttachmentRole.TOP_WIRE, 0.0, 30.0));
        design.setAttachments(attachments);
        return design;
    }

    /** 猫头塔（ZM 型，单回路三角排列 3 相 + 双避雷线）。 */
    public static PoleDesign catheadTower() {
        PoleDesign design = new PoleDesign(CATHEAD_TOWER_ID, "Cathead Tower (ZM)");
        design.setTowerStructure(TowerStructurePresets.catheadTower());
        List<ConductorAttachment> attachments = new ArrayList<>();
        attachments.add(makeAttachment("phase_a", "A", AttachmentRole.PHASE_A, -9.0, 28.0));
        attachments.add(makeAttachment("phase_b", "B", AttachmentRole.PHASE_B, 0.0, 31.0));
        attachments.add(makeAttachment("phase_c", "C", AttachmentRole.PHASE_C, 9.0, 28.0));
        attachments.add(makeAttachment("top_wire_l", "TL", AttachmentRole.TOP_WIRE, -2.8, 38.0));
        attachments.add(makeAttachment("top_wire_r", "TR", AttachmentRole.TOP_WIRE, 2.8, 38.0));
        design.setAttachments(attachments);
        return design;
    }

    /** 干字塔（ZG 型，单回路水平排列 3 相 + 双避雷线）。 */
    public static PoleDesign ganziTower() {
        PoleDesign design = new PoleDesign(GANZI_TOWER_ID, "Ganzi Tower (ZG)");
        design.setTowerStructure(TowerStructurePresets.ganziTower());
        List<ConductorAttachment> attachments = new ArrayList<>();
        attachments.add(makeAttachment("phase_a", "A", AttachmentRole.PHASE_A, -12.0, 31.0));
        attachments.add(makeAttachment("phase_b", "B", AttachmentRole.PHASE_B, 0.0, 31.0));
        attachments.add(makeAttachment("phase_c", "C", AttachmentRole.PHASE_C, 12.0, 31.0));
        attachments.add(makeAttachment("top_wire_l", "TL", AttachmentRole.TOP_WIRE, -6.0, 38.0));
        attachments.add(makeAttachment("top_wire_r", "TR", AttachmentRole.TOP_WIRE, 6.0, 38.0));
        design.setAttachments(attachments);
        return design;
    }

    /** 红白大跨越塔（跨江/跨峡谷三层双回 6 相 + 双避雷线）。 */
    public static PoleDesign riverCrossingTower() {
        PoleDesign design = new PoleDesign(RIVER_CROSSING_TOWER_ID, "River Crossing Tower");
        design.setTowerStructure(TowerStructurePresets.riverCrossingTower());
        List<ConductorAttachment> attachments = new ArrayList<>();
        attachments.add(makeAttachment("c1_a", "A1", AttachmentRole.PHASE_A, -11.5, 62.0));
        attachments.add(makeAttachment("c1_b", "B1", AttachmentRole.PHASE_B, -15.0, 53.0));
        attachments.add(makeAttachment("c1_c", "C1", AttachmentRole.PHASE_C, -11.5, 44.0));
        attachments.add(makeAttachment("c2_a", "A2", AttachmentRole.PHASE_A, 11.5, 62.0));
        attachments.add(makeAttachment("c2_b", "B2", AttachmentRole.PHASE_B, 15.0, 53.0));
        attachments.add(makeAttachment("c2_c", "C2", AttachmentRole.PHASE_C, 11.5, 44.0));
        attachments.add(makeAttachment("top_wire_l", "TL", AttachmentRole.TOP_WIRE, -2.5, 68.0));
        attachments.add(makeAttachment("top_wire_r", "TR", AttachmentRole.TOP_WIRE, 2.5, 68.0));
        design.setAttachments(attachments);
        return design;
    }

    private static ConductorAttachment makeAttachment(
            String id,
            String name,
            AttachmentRole role,
            double lateralOffset,
            double verticalOffset) {
        ConductorAttachment attachment = new ConductorAttachment(id, name);
        attachment.setRole(role);
        attachment.setLateralOffset(lateralOffset);
        attachment.setVerticalOffset(verticalOffset);
        return attachment;
    }

    private static PoleLayer bracedCrossarm(
            int length,
            MaterialMix chordMaterial,
            CrossarmSupport support,
            int supportDepth,
            MaterialMix braceMaterial) {
        PoleLayer crossarm = new PoleLayer(
            PoleLayer.Shape.CROSSARM,
            1,
            chordMaterial);
        crossarm.setCrossarmLength(length);
        crossarm.setCrossarmSupport(support);
        crossarm.setCrossarmSupportDepth(supportDepth);
        crossarm.setCrossarmBraceMaterial(braceMaterial);
        return crossarm;
    }

    public static boolean isBuiltinId(String id) {
        return id != null && id.startsWith("preset/");
    }

}
