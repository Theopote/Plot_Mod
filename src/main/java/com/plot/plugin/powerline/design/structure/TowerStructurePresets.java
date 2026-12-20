package com.plot.plugin.powerline.design.structure;

import com.plot.core.material.MaterialMix;
import com.plot.plugin.powerline.design.ConductorAttachmentPresets;

import java.util.ArrayList;
import java.util.List;

/** 内置塔体结构预设（Visual Language v2：剪影优先、独立宽深、分层横担）。 */
public final class TowerStructurePresets {
    public static final String STATION_S0 = "s0";
    public static final String STATION_S1 = "s1";
    public static final String STATION_S2 = "s2";
    public static final String STATION_S3 = "s3";

    private static final MaterialMix LATTICE_LEG = MaterialMix.single("minecraft:iron_block");
    private static final MaterialMix LATTICE_BRACE = MaterialMix.single("minecraft:iron_bars");
    private static final MaterialMix ARM_MATERIAL = MaterialMix.single("minecraft:smooth_stone_slab");

    /** 参考底宽（用于族预设缩放；含稳定感加宽）。 */
    public static final double CLASSIC_BASE_HALF_WIDTH = 7.3;
    public static final double SMALL_BASE_HALF_WIDTH = 4.5;

    /** 高大格构塔塔脚加宽系数（平面）。 */
    private static final double STABILITY_WIDTH_STANDARD = 1.12;
    /** 高大格构塔塔脚加厚系数（纵深 / 横担厚度）。 */
    private static final double STABILITY_DEPTH_STANDARD = 1.15;
    private static final double STABILITY_WIDTH_LARGE = 1.15;
    private static final double STABILITY_DEPTH_LARGE = 1.18;
    private static final double STABILITY_WIDTH_GIANT = 1.18;
    private static final double STABILITY_DEPTH_GIANT = 1.20;
    private static final double STABILITY_WIDTH_HEAVY = 1.10;
    private static final double STABILITY_DEPTH_HEAVY = 1.12;

    private TowerStructurePresets() {
    }

    // -------------------------------------------------------------------------
    // Legacy / compact presets
    // -------------------------------------------------------------------------

    /** 四腿收缩格构塔（紧凑，H=24）：保留兼容 taperedTower 风格。 */
    public static TowerStructureDesign taperedLatticeTower() {
        return smallLatticeTower();
    }

    /** 小型格构塔：66–132 kV 视觉，H≈24。 */
    public static TowerStructureDesign smallLatticeTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.TAPERED_LATTICE,
            LATTICE_LEG,
            LATTICE_BRACE);
        // 底宽:深 ≈ 1 : 0.67，紧凑子输电剪影
        addStations(structure,
            new double[] {0, 8, 16, 24},
            new double[] {4.5, 3.8, 2.5, 1.5},
            new double[] {3.0, 2.5, 1.7, 1.0});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.SINGLE_DIAGONAL,
            BracingPattern.V);
        addTrussArm(structure, "arm_main", 20, 8.0, TowerArmShape.TRUSS, 3, 1.3);
        addPeak(structure, 24);
        return finalizePreset(structure);
    }

    /** 经典双层横担输电塔：插件标志性塔型，H≈36。 */
    public static TowerStructureDesign classicDoubleArmTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.DOUBLE_ARM,
            LATTICE_LEG,
            LATTICE_BRACE);
        // Base / legs (~50%), waist, head — 第一节就收成梯形，避免下半段看起来像直筒
        addStations(structure,
            new double[] {0, 10, 18, 26, 32, 36},
            new double[] {6.5, 5.6, 4.8, 3.7, 2.6, 1.8},
            new double[] {4.2, 3.6, 3.1, 2.4, 1.7, 1.2});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.SINGLE_DIAGONAL,
            BracingPattern.SINGLE_DIAGONAL, BracingPattern.K,
            BracingPattern.V);
        // 下层横担更宽，上层略短 — 标准输电塔剪影
        addTrussArm(structure, "arm_lower", 26, 12.0, TowerArmShape.TAPERED, 4, 1.8);
        addTrussArm(structure, "arm_upper", 32, 10.0, TowerArmShape.TRUSS, 3, 1.5);
        addPeak(structure, 36);
        applyStabilityFootprint(structure, STABILITY_WIDTH_STANDARD, STABILITY_DEPTH_STANDARD);
        return finalizePreset(structure);
    }

    /** 三层双回路塔：H≈50。 */
    public static TowerStructureDesign tripleArmTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.TRIPLE_ARM,
            LATTICE_LEG,
            LATTICE_BRACE);
        addStations(structure,
            new double[] {0, 12, 22, 32, 42, 50},
            new double[] {9.6, 7.6, 6.0, 4.5, 3.0, 2.0},
            new double[] {6.3, 5.0, 4.0, 3.0, 2.0, 1.3});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.SINGLE_DIAGONAL,
            BracingPattern.SINGLE_DIAGONAL, BracingPattern.K,
            BracingPattern.V);
        addTrussArm(structure, "arm_lower", 36, 11.0, TowerArmShape.TAPERED, 4, 2.0);
        addTrussArm(structure, "arm_middle", 42, 14.5, TowerArmShape.TRUSS, 4, 2.2);
        addTrussArm(structure, "arm_upper", 48, 10.5, TowerArmShape.TRUSS, 3, 1.8);
        addPeak(structure, 50);
        applyStabilityFootprint(structure, STABILITY_WIDTH_LARGE, STABILITY_DEPTH_LARGE);
        return finalizePreset(structure);
    }

    /** 重型双回路输电塔：H=42，高于经典格构塔（H=36），双层宽横担。 */
    public static TowerStructureDesign heavyTransmissionTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.DOUBLE_ARM,
            LATTICE_LEG,
            LATTICE_BRACE);
        addStations(structure,
            new double[] {0, 11, 21, 30, 38, 42},
            new double[] {6.36, 5.5, 4.4, 3.3, 2.4, 1.8},
            new double[] {4.2, 3.6, 2.9, 2.2, 1.6, 1.2});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.SINGLE_DIAGONAL,
            BracingPattern.K, BracingPattern.V,
            BracingPattern.V);
        addTrussArm(structure, "arm_lower", 30, 13.0, TowerArmShape.TAPERED, 4, 2.0);
        addTrussArm(structure, "arm_upper", 38, 11.0, TowerArmShape.TRUSS, 3, 1.8);
        addPeak(structure, 42);
        applyStabilityFootprint(structure, STABILITY_WIDTH_HEAVY, STABILITY_DEPTH_HEAVY);
        return finalizePreset(structure);
    }

    /** 酒杯型宽顶塔：H≈40，鼓形来自横担与塔头 station，不靠塔身假鼓包。 */
    public static TowerStructureDesign cupTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.CUP,
            LATTICE_LEG,
            LATTICE_BRACE);
        addStations(structure,
            new double[] {0, 10, 18, 26, 32, 40},
            new double[] {5.0, 4.5, 3.2, 2.2, 7.5, 2.2},
            new double[] {3.3, 3.0, 2.2, 1.5, 5.0, 1.6});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.SINGLE_DIAGONAL,
            BracingPattern.K, BracingPattern.V,
            BracingPattern.NONE);
        addTrussArm(structure, "arm_cup", 32, 16.0, TowerArmShape.UPSWEEP, 3, 2.8);
        addPeak(structure, 40);
        applyStabilityFootprint(structure, STABILITY_WIDTH_STANDARD, STABILITY_DEPTH_STANDARD);
        return finalizePreset(structure);
    }

    /** 工业门架塔：宽柱 + 多层横梁。 */
    public static TowerStructureDesign industrialPortalTower() {
        return portalTower();
    }

    /** 工业门架塔（别名）：宽柱 + 多层横梁，中部横担最宽。 */
    public static TowerStructureDesign portalTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.PORTAL,
            LATTICE_LEG,
            LATTICE_BRACE);
        // 门型：底部双柱保持宽度，顶部收窄
        addStations(structure,
            new double[] {0, 12, 24, 34, 42},
            new double[] {10.5, 10.5, 9.5, 6.5, 3.5},
            new double[] {4.5, 4.5, 4.0, 2.8, 1.6});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.SINGLE_DIAGONAL,
            BracingPattern.K, BracingPattern.V);
        addTrussArm(structure, "arm_lower", 16, 13.0, TowerArmShape.FLAT, 2, 2.0);
        addTrussArm(structure, "arm_middle", 26, 16.0, TowerArmShape.TRUSS, 3, 2.4);
        addTrussArm(structure, "arm_upper", 36, 13.0, TowerArmShape.TRUSS, 3, 2.0);
        addPeak(structure, 42);
        applyStabilityFootprint(structure, 1.0, STABILITY_DEPTH_STANDARD);
        return finalizePreset(structure);
    }

    /** 超大型工业格构塔：H≈60，三层横担，明显腰收。 */
    public static TowerStructureDesign megaLatticeTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.GIANT,
            LATTICE_LEG,
            LATTICE_BRACE);
        addStations(structure,
            new double[] {0, 14, 26, 38, 50, 60},
            new double[] {11.2, 8.8, 6.8, 4.2, 2.8, 1.8},
            new double[] {7.5, 5.9, 4.6, 2.9, 1.9, 1.2});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.SINGLE_DIAGONAL,
            BracingPattern.SINGLE_DIAGONAL, BracingPattern.K,
            BracingPattern.V);
        addTrussArm(structure, "arm_lower", 38, 11.0, TowerArmShape.TAPERED, 4, 2.0);
        addTrussArm(structure, "arm_middle", 47, 15.0, TowerArmShape.TRUSS, 4, 2.5);
        addTrussArm(structure, "arm_upper", 56, 11.0, TowerArmShape.TRUSS, 3, 2.0);
        addPeak(structure, 60);
        applyStabilityFootprint(structure, STABILITY_WIDTH_LARGE, STABILITY_DEPTH_LARGE);
        return finalizePreset(structure);
    }

    /** 重型双回路鼓形塔：独立剪影，H≈58。 */
    public static TowerStructureDesign doubleCircuitDrumTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.TRIPLE_ARM,
            LATTICE_LEG,
            LATTICE_BRACE);
        // 塔身轻收腰，鼓形剪影主要靠三层横担
        addStations(structure,
            new double[] {0, 12, 22, 32, 42, 52, 58},
            new double[] {10.4, 8.0, 5.8, 3.8, 3.2, 2.8, 2.0},
            new double[] {6.8, 5.2, 3.8, 2.4, 2.1, 1.8, 1.3});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.SINGLE_DIAGONAL,
            BracingPattern.K, BracingPattern.K,
            BracingPattern.V, BracingPattern.V);
        addTrussArm(structure, "arm_lower", 36, 11.0, TowerArmShape.TAPERED, 4, 2.0);
        addTrussArm(structure, "arm_middle", 44, 14.0, TowerArmShape.TRUSS, 4, 2.2);
        addTrussArm(structure, "arm_upper", 52, 11.0, TowerArmShape.TRUSS, 3, 2.0);
        addPeak(structure, 58);
        applyStabilityFootprint(structure, STABILITY_WIDTH_LARGE, STABILITY_DEPTH_LARGE);
        return finalizePreset(structure);
    }

    /** 怪物级 / UHV 巨型输电塔：H≈80，水平表现力优先。 */
    public static TowerStructureDesign monsterPylonTower() {
        return uhvGiantTower();
    }

    /** UHV 巨型输电塔：地标级，三组超宽主横担（非四层脚手架）。 */
    public static TowerStructureDesign uhvGiantTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.GIANT,
            LATTICE_LEG,
            LATTICE_BRACE);
        addStations(structure,
            new double[] {0, 14, 28, 42, 56, 70, 80},
            new double[] {17.5, 14.0, 11.0, 8.2, 5.4, 3.2, 2.0},
            new double[] {11.4, 9.1, 7.2, 5.5, 3.6, 2.1, 1.3});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.SINGLE_DIAGONAL,
            BracingPattern.SINGLE_DIAGONAL, BracingPattern.K,
            BracingPattern.V, BracingPattern.V);
        addTrussArm(structure, "arm_lower", 56, 20.0, TowerArmShape.TAPERED, 5, 2.8);
        addTrussArm(structure, "arm_main", 66, 26.0, TowerArmShape.TRUSS, 5, 3.2);
        addTrussArm(structure, "arm_upper", 74, 22.0, TowerArmShape.TRUSS, 4, 2.8);
        addPeak(structure, 80);
        applyStabilityFootprint(structure, STABILITY_WIDTH_GIANT, STABILITY_DEPTH_GIANT);
        return finalizePreset(structure);
    }

    /** 带塔体 + 三相挂点的完整杆塔设计（兼容旧 API）。 */
    public static com.plot.plugin.powerline.design.PoleDesign taperedLatticePoleDesign(String id, String name) {
        com.plot.plugin.powerline.design.PoleDesign design =
            new com.plot.plugin.powerline.design.PoleDesign(id, name);
        design.setTowerStructure(smallLatticeTower());
        design.setAttachments(ConductorAttachmentPresets.threePhaseHorizontal(18.0, -6, 0, 6));
        return design;
    }

    /** 为已有 station 列表自动创建默认 bay。 */
    public static List<TowerBay> defaultBaysForStations(List<TowerStation> stations) {
        List<TowerStation> sorted = new ArrayList<>(stations);
        sorted.sort(java.util.Comparator.comparingDouble(TowerStation::getHeight));
        List<TowerBay> bays = new ArrayList<>();
        for (int i = 1; i < sorted.size(); i++) {
            bays.add(defaultBayBetween(sorted.get(i - 1).getId(), sorted.get(i).getId()));
        }
        return bays;
    }

    public static TowerBay defaultBayBetween(String lowerStationId, String upperStationId) {
        return bayWithBracing(lowerStationId, upperStationId);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static TowerStructureDesign finalizePreset(TowerStructureDesign structure) {
        return structure;
    }

    private static TowerStructureDesign latticeShell(
            TowerSilhouette silhouette,
            MaterialMix legMaterial,
            MaterialMix braceMaterial) {
        TowerStructureDesign structure = new TowerStructureDesign();
        structure.setSilhouette(silhouette);
        structure.setPrimaryMaterial(legMaterial);
        structure.setBraceMaterial(braceMaterial);
        return structure;
    }

    private static void addStations(
            TowerStructureDesign structure,
            double[] heights,
            double[] halfWidths,
            double[] halfDepths) {
        if (heights.length != halfWidths.length || heights.length != halfDepths.length) {
            throw new IllegalArgumentException("station arrays must have equal length");
        }
        List<TowerStation> stations = new ArrayList<>(heights.length);
        for (int i = 0; i < heights.length; i++) {
            stations.add(new TowerStation("s" + i, heights[i], halfWidths[i], halfDepths[i]));
        }
        structure.setStations(stations);
    }

    private static void addVariedBays(
            TowerStructureDesign structure,
            BracingPattern... legBracing) {
        List<TowerStation> stations = structure.sortedStations();
        structure.getBays().clear();
        for (int i = 1; i < stations.size(); i++) {
            BracingPattern pattern = i - 1 < legBracing.length
                ? legBracing[i - 1]
                : BracingPattern.X;
            TowerBay bay = new TowerBay(stations.get(i - 1).getId(), stations.get(i).getId());
            // 四边使用相同斜撑，保持前后/左右对称
            bay.setFrontBackBracing(pattern);
            bay.setSideBracing(pattern);
            boolean hasUpperRing = i < stations.size() - 1;
            bay.setHorizontalRing(hasUpperRing);
            // 塔内保持空心：仅四面外立面斜撑，不穿过塔身内部
            bay.setPlanDiagonalBracing(false);
            structure.addBay(bay);
        }
    }

    private static void addTrussArm(
            TowerStructureDesign structure,
            String id,
            double height,
            double reach,
            TowerArmShape shape,
            int verticalDrop,
            double longitudinalHalfWidth) {
        addTrussArmWithMaterial(structure, id, height, reach, shape, verticalDrop, longitudinalHalfWidth, ARM_MATERIAL);
    }

    /** 真·H 型双杆门型水泥杆（10–110kV 视觉，H=16）。 */
    public static TowerStructureDesign hFrameConcretePole() {
        MaterialMix concrete = MaterialMix.single("minecraft:polished_andesite");
        MaterialMix steelBrace = MaterialMix.single("minecraft:iron_bars");
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.PORTAL,
            concrete,
            steelBrace);
        addStations(structure,
            new double[] {0, 6, 12, 16},
            new double[] {3.0, 3.0, 3.0, 3.0},
            new double[] {0.6, 0.6, 0.6, 0.6});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.X, BracingPattern.V);
        TowerArm beam = new TowerArm("arm_beam", 14, 5.0);
        beam.setSide(TowerArmSide.BOTH);
        beam.setShape(TowerArmShape.FLAT);
        beam.setVerticalDrop(1);
        beam.setLongitudinalHalfWidth(0.6);
        beam.setMaterial(MaterialMix.single("minecraft:smooth_stone_slab"));
        structure.addArm(beam);
        return finalizePreset(structure);
    }

    /** 城市钢管杆 / 单管塔（110–220kV 城市走廊，H=30，占地极小）。 */
    public static TowerStructureDesign urbanMonopoleTower() {
        MaterialMix poleSteel = MaterialMix.single("minecraft:light_gray_concrete");
        MaterialMix trimSteel = MaterialMix.single("minecraft:iron_bars");
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.TAPERED_LATTICE,
            poleSteel,
            trimSteel);
        addStations(structure,
            new double[] {0, 10, 20, 30},
            new double[] {1.5, 1.2, 0.9, 0.6},
            new double[] {1.5, 1.2, 0.9, 0.6});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.X, BracingPattern.X);
        addTrussArm(structure, "arm_lower", 19, 5.0, TowerArmShape.TAPERED, 2, 0.8);
        addTrussArm(structure, "arm_middle", 23, 6.0, TowerArmShape.TAPERED, 2, 0.8);
        addTrussArm(structure, "arm_upper", 27, 5.0, TowerArmShape.TAPERED, 2, 0.8);
        addPeak(structure, 30);
        return finalizePreset(structure);
    }

    /** 猫头塔（ZM 型，110–220kV 经典单回路三角排列，H=38）。 */
    public static TowerStructureDesign catheadTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.CUP,
            LATTICE_LEG,
            LATTICE_BRACE);
        addStations(structure,
            new double[] {0, 11, 22, 29, 34, 38},
            new double[] {5.0, 3.6, 2.0, 4.5, 3.4, 2.8},
            new double[] {3.5, 2.5, 1.5, 2.0, 1.6, 1.2});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.K,
            BracingPattern.X, BracingPattern.V,
            BracingPattern.V);
        addTrussArm(structure, "arm_cathead", 28, 11.0, TowerArmShape.TAPERED, 3, 1.6);
        addPeak(structure, 38);
        return finalizePreset(structure);
    }

    /** 干字塔（ZG 型，220–500kV 经典单回路水平排列，H=40）。 */
    public static TowerStructureDesign ganziTower() {
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.DOUBLE_ARM,
            LATTICE_LEG,
            LATTICE_BRACE);
        addStations(structure,
            new double[] {0, 12, 24, 33, 40},
            new double[] {5.5, 3.8, 2.1, 1.8, 1.5},
            new double[] {3.7, 2.6, 1.5, 1.2, 1.0});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.K,
            BracingPattern.X, BracingPattern.V);
        addTrussArm(structure, "arm_main", 31, 14.0, TowerArmShape.TRUSS, 3, 1.6);
        addTrussArm(structure, "arm_ground", 38, 7.0, TowerArmShape.TAPERED, 2, 1.2);
        return finalizePreset(structure);
    }

    /** 红白大跨越塔（跨江/跨峡谷航空警示高塔，H=68，修长比例 1:3.1）。 */
    public static TowerStructureDesign riverCrossingTower() {
        MaterialMix warningRed = MaterialMix.single("minecraft:red_concrete");
        MaterialMix warningWhite = MaterialMix.single("minecraft:white_concrete");
        TowerStructureDesign structure = latticeShell(
            TowerSilhouette.TRIPLE_ARM,
            warningRed,
            warningWhite);
        addStations(structure,
            new double[] {0, 16, 32, 46, 58, 68},
            new double[] {11.0, 8.2, 5.8, 4.0, 2.8, 2.0},
            new double[] {7.5, 5.6, 4.0, 2.8, 2.0, 1.5});
        addVariedBays(structure,
            BracingPattern.X, BracingPattern.K,
            BracingPattern.X, BracingPattern.K,
            BracingPattern.V);
        addTrussArmWithMaterial(structure, "arm_lower", 44, 13.0, TowerArmShape.TAPERED, 4, 2.0, warningRed);
        addTrussArmWithMaterial(structure, "arm_middle", 53, 17.0, TowerArmShape.TRUSS, 4, 2.2, warningWhite);
        addTrussArmWithMaterial(structure, "arm_upper", 62, 13.0, TowerArmShape.TAPERED, 3, 1.8, warningRed);
        TowerDecoration beacon = new TowerDecoration("aviation_beacon", TowerDecorationKind.ANTENNA, 68);
        beacon.setSize(3);
        beacon.setMaterial(MaterialMix.single("minecraft:redstone_block"));
        structure.addDecoration(beacon);
        return finalizePreset(structure);
    }

    private static void addTrussArmWithMaterial(
            TowerStructureDesign structure,
            String id,
            double height,
            double reach,
            TowerArmShape shape,
            int verticalDrop,
            double longitudinalHalfWidth,
            MaterialMix material) {
        TowerArm arm = new TowerArm(id, height, reach);
        arm.setSide(TowerArmSide.BOTH);
        arm.setShape(shape);
        arm.setVerticalDrop(verticalDrop);
        arm.setLongitudinalHalfWidth(longitudinalHalfWidth);
        if (shape == TowerArmShape.TRUSS || shape == TowerArmShape.TAPERED) {
            arm.setBracing(BracingPattern.X);
        }
        arm.setMaterial(material != null ? material : ARM_MATERIAL);
        structure.addArm(arm);
    }

    private static void addPeak(TowerStructureDesign structure, double height) {
        TowerDecoration peak = new TowerDecoration("peak", TowerDecorationKind.ANTENNA, height);
        peak.setSize(2);
        peak.setMaterial(MaterialMix.single("minecraft:iron_bars"));
        structure.addDecoration(peak);
    }

    private static TowerBay bayWithBracing(String lowerId, String upperId) {
        TowerBay bay = new TowerBay(lowerId, upperId);
        bay.setFrontBackBracing(BracingPattern.X);
        bay.setSideBracing(BracingPattern.X);
        bay.setHorizontalRing(true);
        bay.setPlanDiagonalBracing(false);
        return bay;
    }

    /**
     * 加宽塔脚与横担纵深，让高大格构塔落地更稳。
     * 紧凑塔 / 单柱杆不调用。
     */
    private static void applyStabilityFootprint(
            TowerStructureDesign structure,
            double widthScale,
            double depthScale) {
        if (structure == null || (widthScale == 1.0 && depthScale == 1.0)) {
            return;
        }
        for (TowerStation station : structure.getStations()) {
            if (station != null) {
                station.setHalfWidth(station.getHalfWidth() * widthScale);
                station.setHalfDepth(station.getHalfDepth() * depthScale);
            }
        }
        for (TowerArm arm : structure.getArms()) {
            if (arm != null) {
                arm.setLongitudinalHalfWidth(arm.getLongitudinalHalfWidth() * depthScale);
            }
        }
    }
}
