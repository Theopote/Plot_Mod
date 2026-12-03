package com.plot.plugin.road.benchmark;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.model.facility.RoadFacilityKind;
import com.plot.plugin.road.model.facility.RoadFacilitySide;
import com.plot.plugin.road.model.facility.RoadStationFacilities;
import com.plot.plugin.road.model.facility.StationFacilityRun;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.RoadsideEdgeMode;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.terrain.RoadTerrainStyle;
import com.plot.plugin.road.tunnel.TunnelLightMount;
import com.plot.plugin.road.tunnel.TunnelLightingMode;
import com.plot.plugin.road.tunnel.TunnelStyle;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Phase 2.6.1 / PFA02 性能基准场景矩阵：
 * 保留 N01–N05 与 J01–J05，并扩展 G（城市网格）、C（复杂曲线与可变断面）、
 * M（混合地形：坡/谷桥/短长隧道/立交圆角）与 F（设施压力对照）。
 */
public final class RoadBenchmarkScenarioCatalog {

    public record ScenarioSpec(
            String id,
            String family,
            String description,
            Supplier<RoadNetwork> networkSupplier,
            TerrainSampler terrain,
            RoadSystemConfig config,
            int warmupRuns,
            int measuredRuns,
            boolean heavyScale) {

        public RoadBenchmarkResult run() {
            return RoadBenchmarkHarness.runScenario(
                id,
                family,
                description,
                networkSupplier,
                terrain,
                config,
                warmupRuns,
                measuredRuns);
        }
    }

    private RoadBenchmarkScenarioCatalog() {
    }

    public static List<ScenarioSpec> gridScenarios() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        TerrainSampler flat = new FlatTerrainSampler(64);
        return List.of(
            new ScenarioSpec("G01", "G", "urban-grid-5x5",
                () -> RoadNetworkBenchmarkFactory.gridNetwork(5, 5), flat, cfg, 1, 3, false),
            new ScenarioSpec("G02", "G", "urban-grid-10x10",
                () -> RoadNetworkBenchmarkFactory.gridNetwork(10, 10), flat, cfg, 1, 1, false),
            new ScenarioSpec("G03", "G", "urban-grid-20x20",
                () -> RoadNetworkBenchmarkFactory.gridNetwork(20, 20), flat, cfg, 1, 1, true));
    }

    public static List<ScenarioSpec> curveScenarios() {
        TerrainSampler flat = new FlatTerrainSampler(64);
        return List.of(
            new ScenarioSpec("C01", "C", "multi-segment-s-curve",
                RoadBenchmarkScenarioCatalog::multiSegmentSCurve, flat, RoadBenchmarkHarness.benchmarkConfig(), 1, 5, false),
            new ScenarioSpec("C02", "C", "closed-loop-ring",
                RoadBenchmarkScenarioCatalog::closedLoopNetwork, flat, RoadBenchmarkHarness.benchmarkConfig(), 1, 5, false),
            new ScenarioSpec("C03", "C", "self-approaching-u-turn",
                RoadBenchmarkScenarioCatalog::selfApproachingUTurn, flat, RoadBenchmarkHarness.benchmarkConfig(), 1, 5, false),
            new ScenarioSpec("C04_STEP", "C", "variable-cross-section-step",
                () -> variableCrossSection(VariableCrossSectionTransitionMode.STEP), flat, RoadBenchmarkHarness.benchmarkConfig(), 1, 5, false),
            new ScenarioSpec("C04_SMOOTH", "C", "variable-cross-section-smooth",
                () -> variableCrossSection(VariableCrossSectionTransitionMode.SMOOTH), flat, RoadBenchmarkHarness.benchmarkConfig(), 1, 5, false));
    }

    public static List<ScenarioSpec> mixedTerrainScenarios() {
        return List.of(
            new ScenarioSpec("M01", "M", "slope-valley-bridge",
                RoadBenchmarkScenarioCatalog::valleyBridgeNetwork,
                valleyTerrain(64, 48, 30, 90),
                bridgeConfig(), 1, 3, false),
            new ScenarioSpec("M02", "M", "short-tunnel-40m",
                () -> straightTunnelNetwork("short-tunnel", 60, 64),
                mountainTerrain(64, 88, 12, 48),
                tunnelConfig(false), 1, 3, false),
            new ScenarioSpec("M03", "M", "long-tunnel-160m",
                () -> straightTunnelNetwork("long-tunnel", 180, 64),
                mountainTerrain(64, 92, 12, 168),
                tunnelConfig(true), 1, 3, false),
            new ScenarioSpec("M04", "M", "grade-separation-and-fillets",
                RoadBenchmarkScenarioCatalog::gradeSeparationWithFillets,
                new FlatTerrainSampler(64),
                bridgeConfig(), 1, 3, false));
    }

    public static List<ScenarioSpec> facilityScenarios() {
        TerrainSampler flat = new FlatTerrainSampler(64);
        TerrainSampler sideSlope = sideSlopeTerrain(64, 6);
        return List.of(
            new ScenarioSpec("F00", "F", "facility-baseline-120m",
                () -> facilityBaseRoad("f00-base", false, false, false, false, false),
                flat, facilityBaseConfig(), 1, 3, false),
            new ScenarioSpec("F01_BASE", "F", "facility-sidewalk-no-lamps",
                () -> facilityBaseRoad("f01-base", false, false, false, true, false),
                flat, facilityBaseConfig(), 1, 3, false),
            new ScenarioSpec("F01", "F", "facility-streetlights",
                () -> facilityBaseRoad("f01-lamps", false, false, false, true, true),
                flat, facilityBaseConfig(), 1, 3, false),
            new ScenarioSpec("F02", "F", "facility-railway-sleepers",
                () -> facilityBaseRoad("f02-rail", true, false, false, false, false),
                flat, facilityRailwayConfig(), 1, 3, false),
            new ScenarioSpec("F03_BASE", "F", "facility-tunnel-no-lights",
                () -> straightTunnelNetwork("f03-base", 100, 64),
                mountainTerrain(64, 90, 12, 88),
                tunnelConfig(false), 1, 3, false),
            new ScenarioSpec("F03", "F", "facility-tunnel-with-lights",
                () -> straightTunnelNetwork("f03-lights", 100, 64),
                mountainTerrain(64, 90, 12, 88),
                tunnelConfig(true), 1, 3, false),
            new ScenarioSpec("F04", "F", "facility-guardrails",
                () -> facilityBaseRoad("f04-guardrail", false, true, false, false, false),
                flat, facilityBaseConfig(), 1, 3, false),
            new ScenarioSpec("F05_BASE", "F", "facility-sideslope-no-retaining-wall",
                () -> facilityBaseRoad("f05-base", false, false, false, false, false),
                sideSlope, facilityBaseConfig(), 1, 3, false),
            new ScenarioSpec("F05", "F", "facility-retaining-walls",
                () -> facilityBaseRoad("f05-retaining", false, false, true, false, false),
                sideSlope, facilityRetainingWallConfig(), 1, 3, false));
    }

    public static ScenarioSpec findById(String id) {
        for (ScenarioSpec spec : allExtendedScenarios(true)) {
            if (spec.id().equals(id)) {
                return spec;
            }
        }
        throw new IllegalArgumentException("Unknown benchmark scenario: " + id);
    }

    public static List<ScenarioSpec> allExtendedScenarios(boolean includeHeavy) {
        List<ScenarioSpec> list = new ArrayList<>();
        for (ScenarioSpec spec : gridScenarios()) {
            if (includeHeavy || !spec.heavyScale()) {
                list.add(spec);
            }
        }
        list.addAll(curveScenarios());
        list.addAll(mixedTerrainScenarios());
        list.addAll(facilityScenarios());
        return List.copyOf(list);
    }

    // -------------------------------------------------------------------------
    // Builders: C family
    // -------------------------------------------------------------------------

    static RoadNetwork multiSegmentSCurve() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("c01-s-curve");
        List<Vec2d> pts = new ArrayList<>();
        int segments = 48;
        for (int i = 0; i <= segments; i++) {
            double x = i * 2.5;
            double y = Math.sin(i * Math.PI / 12.0) * 18.0;
            pts.add(new Vec2d(x, y));
        }
        RoadNode start = network.createNode(pts.getFirst());
        RoadNode end = network.createNode(pts.getLast());
        network.createEdge(start.getId(), end.getId(), pts, road.getId());
        return network;
    }

    static RoadNetwork closedLoopNetwork() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("c02-loop");
        road.setTopologyMode(RoadTopologyMode.LOOP);
        int sides = 16;
        double radius = 24.0;
        List<RoadNode> nodes = new ArrayList<>(sides);
        for (int i = 0; i < sides; i++) {
            double angle = 2.0 * Math.PI * i / sides;
            nodes.add(network.createNode(new Vec2d(Math.cos(angle) * radius, Math.sin(angle) * radius)));
        }
        for (int i = 0; i < sides; i++) {
            RoadNode a = nodes.get(i);
            RoadNode b = nodes.get((i + 1) % sides);
            network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        }
        return network;
    }

    static RoadNetwork selfApproachingUTurn() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("c03-u-turn");
        List<Vec2d> pts = new ArrayList<>();
        // Outbound leg along z=0 from x=0..60
        for (int i = 0; i <= 20; i++) {
            pts.add(new Vec2d(i * 3.0, 0.0));
        }
        // Semi-circle turn centered at (60, 7) radius 7
        for (int i = 1; i <= 12; i++) {
            double angle = -Math.PI / 2.0 + Math.PI * i / 12.0;
            pts.add(new Vec2d(60.0 + Math.cos(angle) * 7.0, 7.0 + Math.sin(angle) * 7.0));
        }
        // Return leg along z=14 from x=60..0
        for (int i = 1; i <= 20; i++) {
            pts.add(new Vec2d(60.0 - i * 3.0, 14.0));
        }
        RoadNode start = network.createNode(pts.getFirst());
        RoadNode end = network.createNode(pts.getLast());
        network.createEdge(start.getId(), end.getId(), pts, road.getId());
        return network;
    }

    static RoadNetwork variableCrossSection(VariableCrossSectionTransitionMode mode) {
        RoadNetwork network = multiSegmentSCurve();
        Road road = network.getRoads().values().iterator().next();

        RoadSystemConfig narrowCfg = RoadBenchmarkHarness.benchmarkConfig();
        narrowCfg.setRoadWidth(5);
        narrowCfg.setIncludeSidewalk(false);
        narrowCfg.setIncludeShoulder(false);
        RoadCrossSection narrow = RoadCrossSection.fromConfig(narrowCfg);

        RoadSystemConfig wideCfg = RoadBenchmarkHarness.benchmarkConfig();
        wideCfg.setRoadWidth(9);
        wideCfg.setIncludeSidewalk(true);
        wideCfg.setSidewalkWidth(2);
        wideCfg.setIncludeShoulder(true);
        wideCfg.setShoulderWidth(1);
        RoadCrossSection wide = RoadCrossSection.fromConfig(wideCfg);

        RoadSystemConfig railCfg = RoadBenchmarkHarness.benchmarkConfig();
        railCfg.setRoadWidth(7);
        railCfg.setCenterLineStyle(CenterLineStyle.RAIL);
        RoadCrossSection railSection = RoadCrossSection.fromConfig(railCfg);

        RoadVariableCrossSections vcs = new RoadVariableCrossSections(
            List.of(
                new StationCrossSection(0.0, narrow),
                new StationCrossSection(35.0, wide),
                new StationCrossSection(75.0, railSection),
                new StationCrossSection(120.0, narrow)),
            mode);
        road.setVariableCrossSections(vcs);
        return network;
    }

    // -------------------------------------------------------------------------
    // Builders: M family
    // -------------------------------------------------------------------------

    static RoadNetwork valleyBridgeNetwork() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("m01-bridge");
        road.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(120, 0));
        a.setManualElevation(64.0, ManualElevationOrigin.USER);
        b.setManualElevation(68.0, ManualElevationOrigin.USER);
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        return network;
    }

    static RoadNetwork straightTunnelNetwork(String name, double length, int roadY) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad(name);
        road.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(length, 0));
        a.setManualElevation((double) roadY, ManualElevationOrigin.USER);
        b.setManualElevation((double) roadY, ManualElevationOrigin.USER);
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        return network;
    }

    static RoadNetwork gradeSeparationWithFillets() {
        RoadNetwork network = new RoadNetwork();
        // Lower road with a T-junction (fillets)
        Road lowerMain = network.createRoad("m04-lower-main");
        Road lowerArm = network.createRoad("m04-lower-arm");
        RoadNode w = network.createNode(new Vec2d(-50, 0));
        RoadNode j = network.createNode(new Vec2d(0, 0));
        RoadNode e = network.createNode(new Vec2d(50, 0));
        RoadNode n = network.createNode(new Vec2d(0, 40));
        w.setManualElevation(64.0, ManualElevationOrigin.USER);
        j.setManualElevation(64.0, ManualElevationOrigin.USER);
        e.setManualElevation(64.0, ManualElevationOrigin.USER);
        n.setManualElevation(64.0, ManualElevationOrigin.USER);
        j.setCornerRadius(6.0);
        network.createEdge(w.getId(), j.getId(), List.of(w.getPosition(), j.getPosition()), lowerMain.getId());
        network.createEdge(j.getId(), e.getId(), List.of(j.getPosition(), e.getPosition()), lowerMain.getId());
        network.createEdge(j.getId(), n.getId(), List.of(j.getPosition(), n.getPosition()), lowerArm.getId());

        // Upper overpass crossing at x=24, y=72 (8 blocks above lower road)
        Road upper = network.createRoad("m04-upper-overpass");
        upper.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        RoadNode s2 = network.createNode(new Vec2d(24, -40));
        RoadNode n2 = network.createNode(new Vec2d(24, 40));
        s2.setManualElevation(72.0, ManualElevationOrigin.USER);
        n2.setManualElevation(72.0, ManualElevationOrigin.USER);
        network.createEdge(s2.getId(), n2.getId(), List.of(s2.getPosition(), n2.getPosition()), upper.getId());
        return network;
    }

    // -------------------------------------------------------------------------
    // Builders: F family
    // -------------------------------------------------------------------------

    static RoadNetwork facilityBaseRoad(
            String name,
            boolean rail,
            boolean guardrail,
            boolean retainingWall,
            boolean sidewalk,
            boolean lamps) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad(name);
        List<Vec2d> pts = new ArrayList<>();
        for (int i = 0; i <= 30; i++) {
            double x = i * 4.0;
            double z = Math.sin(i * Math.PI / 15.0) * 8.0;
            pts.add(new Vec2d(x, z));
        }
        RoadNode a = network.createNode(pts.getFirst());
        RoadNode b = network.createNode(pts.getLast());
        network.createEdge(a.getId(), b.getId(), pts, road.getId());
        if (sidewalk) {
            road.setIncludeSidewalk(true);
            road.setSidewalkWidth(3);
        }
        if (lamps) {
            var style = com.plot.plugin.road.lamp.RoadLampPresets.ALL.getFirst().style();
            var placement = new com.plot.plugin.road.lamp.RoadLampPlacement(
                style, com.plot.plugin.road.lamp.RoadLampPlacement.Sides.BOTH, 12, 0, 2, true, false);
            road.getCrossSection().getStreetFurniture().setRoadLampPlacement(placement);
        }
        if (rail) {
            road.setCenterLineStyle(CenterLineStyle.RAIL);
        }
        if (guardrail) {
            RoadStationFacilities facilities = new RoadStationFacilities(List.of(
                new StationFacilityRun(0.0, 140.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.BOTH, null, null)));
            road.setStationFacilities(facilities);
        }
        if (retainingWall) {
            road.setRoadsideEdgeMode(RoadsideEdgeMode.RETAINING_WALL);
        }
        return network;
    }

    // -------------------------------------------------------------------------
    // Configs & Terrains
    // -------------------------------------------------------------------------

    static RoadSystemConfig bridgeConfig() {
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        config.setGenerateBridgePillars(true);
        config.setIncludeBridgeGuardrail(true);
        return config;
    }

    static RoadSystemConfig tunnelConfig(boolean withLights) {
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        TunnelStyle style = config.getTunnelStyle().copy();
        if (withLights) {
            style.setLightMount(TunnelLightMount.EMBEDDED);
            style.setLightingMode(TunnelLightingMode.CEILING_BAND);
            style.setLightSpacing(6);
            style.setLightMaterial("minecraft:sea_lantern");
        } else {
            style.setLightingMode(TunnelLightingMode.NONE);
        }
        config.setTunnelStyle(style);
        return config;
    }

    static RoadSystemConfig facilityBaseConfig() {
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        config.setRoadWidth(7);
        config.setStreetlightSpacing(0);
        config.setCenterLineStyle(CenterLineStyle.NONE);
        return config;
    }

    static RoadSystemConfig facilityStreetlightConfig() {
        RoadSystemConfig config = facilityBaseConfig();
        config.setStreetlightSpacing(10);
        return config;
    }

    static RoadSystemConfig facilityRailwayConfig() {
        RoadSystemConfig config = facilityBaseConfig();
        config.setCenterLineStyle(CenterLineStyle.RAIL);
        return config;
    }

    static RoadSystemConfig facilityRetainingWallConfig() {
        RoadSystemConfig config = facilityBaseConfig();
        config.setRoadsideEdgeMode(RoadsideEdgeMode.RETAINING_WALL);
        return config;
    }

    static TerrainSampler valleyTerrain(int bankY, int valleyY, int valleyStartX, int valleyEndX) {
        return heightTerrain((x, z) -> (x >= valleyStartX && x <= valleyEndX) ? valleyY : bankY);
    }

    static TerrainSampler mountainTerrain(int baseY, int peakY, int hillStartX, int hillEndX) {
        return heightTerrain((x, z) -> (x >= hillStartX && x <= hillEndX) ? peakY : baseY);
    }

    static TerrainSampler sideSlopeTerrain(int baseY, int delta) {
        return heightTerrain((x, z) -> z >= 0 ? baseY + delta : baseY - delta);
    }

    private static TerrainSampler heightTerrain(java.util.function.IntBinaryOperator surfaceYFn) {
        return new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                int x = (int) Math.floor(planPoint.x);
                int z = (int) Math.floor(planPoint.y);
                return surfaceYFn.applyAsInt(x, z);
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return y <= surfaceYFn.applyAsInt(worldX, worldZ);
            }
        };
    }
}
