package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.alignment.RoadJunctionCenterlineResolver;
import com.plot.plugin.road.model.JunctionMarkingSetting;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.solid.RoadSolidLayer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadJunctionMarkingGeneratorTest {

    @Test
    void generatesStopLinesCrosswalksWithoutPlazaDividersAtTJunction() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        config.setRoadWidth(6);
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode south = network.createNode(new Vec2d(0, -10));

        Road road = network.createRoad();
        road.setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);

        List<RoadEdge> edges = new ArrayList<>();
        edges.add(network.createEdge(
            junction.getId(), north.getId(),
            List.of(new Vec2d(0, 0), new Vec2d(0, 10)), road.getId()));
        edges.add(network.createEdge(
            junction.getId(), east.getId(),
            List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId()));
        edges.add(network.createEdge(
            south.getId(), junction.getId(),
            List.of(new Vec2d(0, -10), new Vec2d(0, 0)), road.getId()));

        List<Vec2d> polygon = RoadJunctionGeometry.buildJunctionFillPolygon(
            junction.getId(),
            edges,
            edge -> RoadModelUtils.getEffectiveWidth(network, edge, config) / 2.0,
            RoadJunctionGeometry.DEFAULT_JUNCTION_RADIUS,
            2.0,
            RoadJunctionCenterlineResolver.forNetwork(network));

        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateStopLines(blocks, junction, network, edges, 64);
        markingGenerator.generateMarkings(blocks, junction, network, edges, polygon, 64);

        assertFalse(blocks.getSolids().isEmpty(), "stop lines should be generated");
        assertTrue(blocks.getSolids().count(RoadSolidLayer.MARKING) >= 8,
            "stop lines, crosswalk stripes and turn arrows should add marking blocks");
    }

    @Test
    void turnArrowsAppearAtThreeWayJunctionWithoutManualMarkingSetup() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode south = network.createNode(new Vec2d(0, -10));

        // 故意不开启中线/分道线：箭头仍应自动出现
        Road road = network.createRoad();

        List<RoadEdge> edges = List.of(
            network.createEdge(
                junction.getId(), north.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(0, 10)), road.getId()),
            network.createEdge(
                junction.getId(), east.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId()),
            network.createEdge(
                south.getId(), junction.getId(),
                List.of(new Vec2d(0, -10), new Vec2d(0, 0)), road.getId())
        );

        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateMarkings(
            blocks, junction, network, edges, List.of(), 64);

        assertTrue(blocks.getSolids().count(RoadSolidLayer.MARKING) >= 12,
            "topology-based turn arrows should appear without manual lane-marking setup");
    }

    @Test
    void tJunctionSouthApproachResolvesLeftAndStraightTurns() {
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode south = network.createNode(new Vec2d(0, -10));

        RoadEdge northEdge = network.createEdge(
            junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 10)));
        RoadEdge eastEdge = network.createEdge(
            junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)));
        RoadEdge southEdge = network.createEdge(
            south.getId(), junction.getId(), List.of(new Vec2d(0, -10), new Vec2d(0, 0)));

        var southApproach = new RoadJunctionMarkingGenerator.ApproachGeometry(
            southEdge,
            RoadJunctionGeometry.computeApproachDirection(
                southEdge.getCenterlinePoints(), southEdge, junction.getId()).normalize());
        var all = List.of(
            new RoadJunctionMarkingGenerator.ApproachGeometry(
                northEdge,
                RoadJunctionGeometry.computeApproachDirection(
                    northEdge.getCenterlinePoints(), northEdge, junction.getId()).normalize()),
            new RoadJunctionMarkingGenerator.ApproachGeometry(
                eastEdge,
                RoadJunctionGeometry.computeApproachDirection(
                    eastEdge.getCenterlinePoints(), eastEdge, junction.getId()).normalize()),
            southApproach
        );

        var turns = RoadJunctionMarkingGenerator.resolveTurnOptions(southApproach, all);
        // 从南向北驶入：可直行向北、右转向东（坐标系 y 向上时左转会朝西，此处无西出口）
        assertTrue(turns.straight(), "south approach should allow straight north");
        assertTrue(turns.right() || turns.left(), "south approach should allow turn onto east arm");
    }

    @Test
    void junctionMarkingOverridesDisableCrosswalksAndArrows() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setCrosswalks(JunctionMarkingSetting.OFF);
        junction.setTurnArrows(JunctionMarkingSetting.OFF);
        junction.setStopLines(JunctionMarkingSetting.OFF);

        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode south = network.createNode(new Vec2d(0, -10));

        Road road = network.createRoad();
        road.setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        road.setIncludeSidewalk(true);

        List<RoadEdge> edges = List.of(
            network.createEdge(
                junction.getId(), north.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(0, 10)), road.getId()),
            network.createEdge(
                junction.getId(), east.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId()),
            network.createEdge(
                south.getId(), junction.getId(),
                List.of(new Vec2d(0, -10), new Vec2d(0, 0)), road.getId())
        );

        JunctionBlocks fullBlocks = new JunctionBlocks();
        markingGenerator.generateStopLines(fullBlocks, junction, network, edges, 64);
        markingGenerator.generateMarkings(fullBlocks, junction, network, edges, List.of(), 64);

        junction.setCrosswalks(JunctionMarkingSetting.ON);
        junction.setTurnArrows(JunctionMarkingSetting.ON);
        junction.setStopLines(JunctionMarkingSetting.ON);

        JunctionBlocks enabledBlocks = new JunctionBlocks();
        markingGenerator.generateStopLines(enabledBlocks, junction, network, edges, 64);
        markingGenerator.generateMarkings(enabledBlocks, junction, network, edges, List.of(), 64);

        assertTrue(enabledBlocks.getSolids().count(RoadSolidLayer.MARKING)
                > fullBlocks.getSolids().count(RoadSolidLayer.MARKING),
            "forcing markings on should add more blocks than when stop lines, crosswalks and arrows are off");
    }

    @Test
    void railwayApproachesContinueRailsWithoutHighwayMarkings() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode south = network.createNode(new Vec2d(0, -10));

        Road road = network.createRoad();
        road.applyStyle(com.plot.plugin.road.style.RoadStyleCatalog.railway());

        List<RoadEdge> edges = new ArrayList<>();
        edges.add(network.createEdge(
            junction.getId(), north.getId(),
            List.of(new Vec2d(0, 0), new Vec2d(0, 10)), road.getId()));
        edges.add(network.createEdge(
            junction.getId(), east.getId(),
            List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId()));
        edges.add(network.createEdge(
            south.getId(), junction.getId(),
            List.of(new Vec2d(0, -10), new Vec2d(0, 0)), road.getId()));

        List<Vec2d> polygon = RoadJunctionGeometry.buildJunctionFillPolygon(
            junction.getId(),
            edges,
            edge -> RoadModelUtils.getEffectiveWidth(network, edge, config) / 2.0,
            RoadJunctionGeometry.DEFAULT_JUNCTION_RADIUS,
            2.0,
            RoadJunctionCenterlineResolver.forNetwork(network));

        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateStopLines(blocks, junction, network, edges, 64);
        markingGenerator.generateMarkings(blocks, junction, network, edges, polygon, 64);

        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:rail".equals(p.materialId())),
            "railway approaches should continue rails into the junction plaza");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:oak_planks".equals(p.materialId())),
            "railway approaches should place sleepers under continued rails");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .filter(p -> "minecraft:rail".equals(p.materialId()))
                .allMatch(p -> p.elevation() == 65),
            "rails should sit one block above plaza surface");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:detector_rail".equals(p.materialId())
                    && p.elevation() == 65),
            "three+ railway approaches should place a detector-rail turnout mark");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:powered_rail".equals(p.materialId())
                    && p.elevation() == 65),
            "three+ railway approaches should place powered rail on the through route");

        // 岔心须为普通铁轨（直股连通），探测轨不得占住汇合点
        var frog = blocks.getSolids().primitives().stream()
            .filter(p -> p.elevation() == 65
                && Math.round(p.planPoint().x) == 0
                && Math.round(p.planPoint().y) == 0)
            .findFirst();
        assertTrue(frog.isPresent(), "frog cell should have a rail solid");
        assertEquals("minecraft:rail", frog.get().materialId(), "frog must stay normal rail for branch merge; got " + frog.get().materialId());
        assertTrue(
            blocks.getSolids().primitives().stream()
                .filter(p -> "minecraft:detector_rail".equals(p.materialId()))
                .noneMatch(p -> Math.round(p.planPoint().x) == 0
                    && Math.round(p.planPoint().y) == 0),
            "detector mark must be offset from frog");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:rail".equals(p.materialId())
                    && p.materialPriority() == RoadRailwayTurnout.PRIORITY_THROUGH_CONNECT),
            "through path should place high-priority connecting rails");
    }

    @Test
    void continuedMarkingsOffStillContinuesRailwayRails() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setContinuedMarkings(com.plot.plugin.road.model.JunctionMarkingSetting.OFF);
        junction.setStopLines(com.plot.plugin.road.model.JunctionMarkingSetting.OFF);
        junction.setCrosswalks(com.plot.plugin.road.model.JunctionMarkingSetting.OFF);
        junction.setTurnArrows(com.plot.plugin.road.model.JunctionMarkingSetting.OFF);

        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode south = network.createNode(new Vec2d(0, -10));

        Road road = network.createRoad();
        road.applyStyle(com.plot.plugin.road.style.RoadStyleCatalog.railway());

        List<RoadEdge> edges = List.of(
            network.createEdge(
                junction.getId(), north.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(0, 10)), road.getId()),
            network.createEdge(
                junction.getId(), east.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId()),
            network.createEdge(
                south.getId(), junction.getId(),
                List.of(new Vec2d(0, -10), new Vec2d(0, 0)), road.getId()));

        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateMarkings(blocks, junction, network, edges, List.of(), 64);

        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:rail".equals(p.materialId()) && p.elevation() == 65),
            "closing continuedMarkings must not stop railway approach rails");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:oak_planks".equals(p.materialId())),
            "railway sleepers should still generate when highway markings are off");
    }

    @Test
    void passableRailwayModeOmitsDecorMarkersButKeepsThroughRails() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setRailwayJunctionMode(com.plot.plugin.road.model.RailwayJunctionMode.PASSABLE);
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode south = network.createNode(new Vec2d(0, -10));

        Road road = network.createRoad();
        road.applyStyle(com.plot.plugin.road.style.RoadStyleCatalog.railway());

        List<RoadEdge> edges = List.of(
            network.createEdge(
                junction.getId(), north.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(0, 10)), road.getId()),
            network.createEdge(
                junction.getId(), east.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId()),
            network.createEdge(
                south.getId(), junction.getId(),
                List.of(new Vec2d(0, -10), new Vec2d(0, 0)), road.getId()));

        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateMarkings(blocks, junction, network, edges, List.of(), 64);

        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:rail".equals(p.materialId())
                    && p.materialPriority() == RoadRailwayTurnout.PRIORITY_THROUGH_CONNECT),
            "passable mode still places through-connect rails");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .noneMatch(p -> "minecraft:powered_rail".equals(p.materialId())),
            "passable mode must not place powered decor");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .noneMatch(p -> "minecraft:detector_rail".equals(p.materialId())),
            "passable mode must not place detector marks");
    }

    @Test
    void elevatedRailwayContinuationPlacesRailsAtDeckHeight() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 12));
        RoadNode south = network.createNode(new Vec2d(0, -12));

        Road elevated = network.createRoad();
        elevated.applyStyle(com.plot.plugin.road.style.RoadStyleCatalog.railway());

        List<RoadEdge> elevatedEdges = List.of(
            network.createEdge(
                junction.getId(), north.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(0, 12)), elevated.getId()),
            network.createEdge(
                south.getId(), junction.getId(),
                List.of(new Vec2d(0, -12), new Vec2d(0, 0)), elevated.getId()));

        int deckY = 70;
        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateElevatedRailwayContinuation(
            blocks, junction, network, elevatedEdges, deckY);

        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:rail".equals(p.materialId()) && p.elevation() == deckY + 1),
            "elevated through rails must sit one block above deck");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:oak_planks".equals(p.materialId()) && p.elevation() == deckY),
            "elevated sleepers must sit on deck");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:rail".equals(p.materialId())
                    && p.materialPriority() == RoadRailwayTurnout.PRIORITY_THROUGH_CONNECT
                    && Math.round(p.planPoint().x) == 0
                    && Math.round(p.planPoint().y) == 0),
            "through connect rail should cover the grade-separated node cell at deck+1");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .filter(p -> p.materialId() != null && p.materialId().contains("rail"))
                .noneMatch(p -> p.elevation() < deckY),
            "elevated continuation must not drop rails to underpass elevation");
    }

    @Test
    void railwayFanWithoutOpposingArmsSkipsTurnoutDecor() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        // 扇形三臂：无对向直股
        RoadNode a = network.createNode(new Vec2d(10, 0));
        RoadNode b = network.createNode(new Vec2d(8, 6));
        RoadNode c = network.createNode(new Vec2d(4, 9));

        Road road = network.createRoad();
        road.applyStyle(com.plot.plugin.road.style.RoadStyleCatalog.railway());

        List<RoadEdge> edges = List.of(
            network.createEdge(
                junction.getId(), a.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId()),
            network.createEdge(
                junction.getId(), b.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(8, 6)), road.getId()),
            network.createEdge(
                junction.getId(), c.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(4, 9)), road.getId()));

        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateMarkings(blocks, junction, network, edges, List.of(), 64);

        assertTrue(
            blocks.getSolids().primitives().stream()
                .anyMatch(p -> "minecraft:rail".equals(p.materialId())),
            "continued approach rails still generate");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .noneMatch(p -> "minecraft:powered_rail".equals(p.materialId())),
            "no forced through powered rail without opposing pair");
        assertTrue(
            blocks.getSolids().primitives().stream()
                .noneMatch(p -> "minecraft:detector_rail".equals(p.materialId())),
            "no detector turnout mark without opposing pair");
    }

    /** VCSC01: marking orbit must follow node hard-surface width (14), not Edge start (6). */
    @Test
    void stopLineOrbitUsesNodeWidthOnWideningApproach() {
        RoadSystemConfig config = new RoadSystemConfig("vcs-marking-radius");
        config.setRoadWidth(6);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setDefaultCornerRadius(0.0f);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(0.0);
        junction.setStopLines(JunctionMarkingSetting.ON);
        RoadNode west = network.createNode(new Vec2d(-40, 0));
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));

        Road main = network.createRoad("main");
        main.setWidth(6);
        main.setDesignEntryNodeId(west.getId());
        var wide = new com.plot.plugin.road.model.section.RoadCrossSection();
        wide.getCarriageway().setWidth(14);
        main.setVariableCrossSections(new com.plot.plugin.road.model.section.RoadVariableCrossSections(
            List.of(com.plot.plugin.road.model.section.StationCrossSection.at(30, wide)),
            com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode.STEP));

        Road cross = network.createRoad("cross");
        cross.setWidth(8);

        List<RoadEdge> edges = List.of(
            network.createEdge(west.getId(), junction.getId(),
                List.of(west.getPosition(), junction.getPosition()), main.getId()),
            network.createEdge(junction.getId(), east.getId(),
                List.of(junction.getPosition(), east.getPosition()), main.getId()),
            network.createEdge(junction.getId(), north.getId(),
                List.of(junction.getPosition(), north.getPosition()), cross.getId()));

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);
        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateStopLines(blocks, junction, network, edges, 64);

        double maxWest = blocks.getSolids().primitives().stream()
            .filter(p -> p.layer() == RoadSolidLayer.MARKING && p.planPoint().x < -1e-6)
            .mapToDouble(p -> Math.abs(p.planPoint().x))
            .max()
            .orElse(0.0);
        // Node half-extent for 14-wide ≈ 7.5; edge-start 6-wide ≈ 3.5. Orbit inset still well above 5.
        assertTrue(maxWest > 5.0,
            "stop line on widening arm must sit on node-width orbit, got maxWest=" + maxWest);
    }

    /** MK03: even-width stop line uses signed laterals (−2…+3 for width 6), not ±ceil(half). */
    @Test
    void stopLineStaysInsideEvenCarriagewayLaterals() {
        RoadSystemConfig config = new RoadSystemConfig("mk03-stopline");
        config.setRoadWidth(6);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setDefaultCornerRadius(0.0f);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setCornerRadius(0.0);
        junction.setStopLines(JunctionMarkingSetting.ON);
        RoadNode west = network.createNode(new Vec2d(-40, 0));
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));

        Road main = network.createRoad("main");
        main.setWidth(6);
        Road cross = network.createRoad("cross");
        cross.setWidth(6);

        List<RoadEdge> edges = List.of(
            network.createEdge(west.getId(), junction.getId(),
                List.of(west.getPosition(), junction.getPosition()), main.getId()),
            network.createEdge(junction.getId(), east.getId(),
                List.of(junction.getPosition(), east.getPosition()), main.getId()),
            network.createEdge(junction.getId(), north.getId(),
                List.of(junction.getPosition(), north.getPosition()), cross.getId()));

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);
        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateStopLines(blocks, junction, network, edges, 64);

        int roadMin = RoadDimensionUtils.minLateralOffset(6);
        int roadMax = RoadDimensionUtils.maxLateralOffset(6);
        assertEquals(-2, roadMin);
        assertEquals(3, roadMax);

        // West arm only: stop sits near −X orbit with laterals along Y (exclude north/east arms).
        var westStops = blocks.getSolids().primitives().stream()
            .filter(p -> p.layer() == RoadSolidLayer.MARKING
                && p.planPoint().x < -1.0
                && Math.abs(p.planPoint().y) <= roadMax + 0.6)
            .toList();
        assertFalse(westStops.isEmpty(), "west approach must receive a stop line");
        double minY = westStops.stream().mapToDouble(p -> p.planPoint().y).min().orElse(0);
        double maxY = westStops.stream().mapToDouble(p -> p.planPoint().y).max().orElse(0);
        assertTrue(minY >= roadMin - 0.51,
            "stop line must not enter negative shoulder (minY=" + minY + ")");
        assertTrue(maxY <= roadMax + 0.51,
            "stop line must not enter positive shoulder (maxY=" + maxY + ")");
        assertTrue(maxY - minY >= (roadMax - roadMin) - 0.1,
            "stop line must span full carriageway laterals");
    }

    /** MK04: zebra stripes are spaced so adjacent along-samples leave a visible gap. */
    @Test
    void crosswalkStripesLeaveVisibleAlongGaps() {
        RoadSystemConfig config = new RoadSystemConfig("mk04-crosswalk");
        config.setRoadWidth(8);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(true);
        config.setSidewalkWidth(2);
        config.setDefaultCornerRadius(0.0f);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setCornerRadius(0.0);
        junction.setStopLines(JunctionMarkingSetting.OFF);
        junction.setTurnArrows(JunctionMarkingSetting.OFF);
        junction.setCrosswalks(JunctionMarkingSetting.ON);
        RoadNode west = network.createNode(new Vec2d(-40, 0));
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));

        Road main = network.createRoad("main");
        main.setWidth(8);
        main.setIncludeSidewalk(true);
        main.setSidewalkWidth(2);
        Road cross = network.createRoad("cross");
        cross.setWidth(8);
        cross.setIncludeSidewalk(true);
        cross.setSidewalkWidth(2);

        List<RoadEdge> edges = List.of(
            network.createEdge(west.getId(), junction.getId(),
                List.of(west.getPosition(), junction.getPosition()), main.getId()),
            network.createEdge(junction.getId(), east.getId(),
                List.of(junction.getPosition(), east.getPosition()), main.getId()),
            network.createEdge(junction.getId(), north.getId(),
                List.of(junction.getPosition(), north.getPosition()), cross.getId()));

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);
        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateMarkings(blocks, junction, network, edges, null, 64);

        // North approach only: outward +Y, near centerline (|x| small) so other arms' laterals stay out.
        var northYs = blocks.getSolids().primitives().stream()
            .filter(p -> p.layer() == RoadSolidLayer.MARKING
                && p.planPoint().y > 1.0
                && Math.abs(p.planPoint().x) < 0.75)
            .map(p -> (int) Math.round(p.planPoint().y))
            .distinct()
            .sorted()
            .toList();
        assertTrue(northYs.size() >= 2, "crosswalk needs multiple stripe rows, got " + northYs);
        for (int i = 1; i < northYs.size(); i++) {
            int gap = northYs.get(i) - northYs.get(i - 1);
            assertTrue(gap >= 2,
                "adjacent zebra rows must leave ≥1 empty block (gap=" + gap
                    + " between " + northYs.get(i - 1) + " and " + northYs.get(i) + ")");
        }
    }

    /** MK02 helper: densify inserts mid-samples between sparse polyline vertices. */
    @Test
    void densifyPolylineInsertsSamplesAlongLongSegments() {
        List<Vec2d> sparse = List.of(new Vec2d(0, 0), new Vec2d(0, 10));
        List<Vec2d> dense = RoadJunctionMarkingGenerator.densifyPolyline(sparse, 1.0);
        assertTrue(dense.size() >= 11, "10-unit segment at step 1 needs ≥11 samples, got " + dense.size());
        assertEquals(0.0, dense.getFirst().y, 1e-9);
        assertEquals(10.0, dense.getLast().y, 1e-9);
    }

    /** MKA04: even-width stop lines at both ends share pavement laterals (−2…+3 for width 6). */
    @Test
    void stopLineLateralsMatchAtBothEndsOfEvenWidthRoad() {
        RoadSystemConfig config = new RoadSystemConfig("mka04-both-ends");
        config.setRoadWidth(6);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setDefaultCornerRadius(0.0f);

        RoadNetwork network = new RoadNetwork();
        RoadNode westJ = network.createNode(new Vec2d(0, 0));
        westJ.setCornerRadius(0.0);
        westJ.setStopLines(JunctionMarkingSetting.ON);
        RoadNode eastJ = network.createNode(new Vec2d(80, 0));
        eastJ.setCornerRadius(0.0);
        eastJ.setStopLines(JunctionMarkingSetting.ON);
        RoadNode westArm = network.createNode(new Vec2d(-40, 0));
        RoadNode eastArm = network.createNode(new Vec2d(120, 0));
        RoadNode northW = network.createNode(new Vec2d(0, 40));
        RoadNode northE = network.createNode(new Vec2d(80, 40));

        Road main = network.createRoad("main");
        main.setWidth(6);
        Road spur = network.createRoad("spur");
        spur.setWidth(6);

        List<RoadEdge> westEdges = List.of(
            network.createEdge(westArm.getId(), westJ.getId(),
                List.of(westArm.getPosition(), westJ.getPosition()), main.getId()),
            network.createEdge(westJ.getId(), eastJ.getId(),
                List.of(westJ.getPosition(), eastJ.getPosition()), main.getId()),
            network.createEdge(westJ.getId(), northW.getId(),
                List.of(westJ.getPosition(), northW.getPosition()), spur.getId()));
        List<RoadEdge> eastEdges = List.of(
            network.getEdge(westEdges.get(1).getId()),
            network.createEdge(eastJ.getId(), eastArm.getId(),
                List.of(eastJ.getPosition(), eastArm.getPosition()), main.getId()),
            network.createEdge(eastJ.getId(), northE.getId(),
                List.of(eastJ.getPosition(), northE.getPosition()), spur.getId()));

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        JunctionBlocks westBlocks = new JunctionBlocks();
        markingGenerator.generateStopLines(westBlocks, westJ, network, westEdges, 64);
        JunctionBlocks eastBlocks = new JunctionBlocks();
        markingGenerator.generateStopLines(eastBlocks, eastJ, network, eastEdges, 64);

        int roadMin = RoadDimensionUtils.minLateralOffset(6);
        int roadMax = RoadDimensionUtils.maxLateralOffset(6);
        java.util.TreeSet<Integer> expected = new java.util.TreeSet<>();
        for (int lat = roadMin; lat <= roadMax; lat++) {
            expected.add(lat);
        }
        var westLaterals = mainArmStopLaterals(westBlocks, 1.0, 20.0, roadMax);
        var eastLaterals = mainArmStopLaterals(eastBlocks, 60.0, 79.0, roadMax);
        assertEquals(expected, westLaterals, "west stop laterals must be pavement-signed range");
        assertEquals(expected, eastLaterals, "east stop laterals must match west (same design chain)");
    }

    private static com.plot.plugin.road.solid.RoadGenerationResult approachPavementResult(
            String edgeId, int dirX, int dirZ, int roadMin, int roadMax) {
        var result = new com.plot.plugin.road.solid.RoadGenerationResult(0);
        result.edgeId = edgeId;
        int latLo = Math.min(roadMin, -roadMax) - 1;
        int latHi = Math.max(roadMax, -roadMin) + 1;
        for (int along = 2; along <= 14; along++) {
            for (int lat = latLo; lat <= latHi; lat++) {
                int x = dirX != 0 ? dirX * along : lat;
                int z = dirZ != 0 ? dirZ * along : lat;
                var pos = new net.minecraft.util.math.BlockPos(x, 64, z);
                result.recordExpectedRoadSurface(new com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface(
                    pos, "minecraft:stone", RoadSolidLayer.ROAD, edgeId));
                boolean centerMark = lat == 0;
                result.placementLayers.put(pos, centerMark ? RoadSolidLayer.MARKING : RoadSolidLayer.ROAD);
                // MKD03: real placement evidence required — design expectation alone is not enough.
                result.recordPlacementOverride(
                    pos,
                    "minecraft:air",
                    centerMark ? "minecraft:white_concrete" : "minecraft:stone");
                if (centerMark) {
                    result.recordSurfaceOverlayAuthorization(
                        new com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization(
                            pos, RoadSolidLayer.MARKING, "minecraft:white_concrete", edgeId, RoadSolidLayer.ROAD, edgeId));
                }
            }
        }
        return result;
    }

    private static java.util.TreeSet<Integer> stopLateralsOnApproach(
            JunctionBlocks blocks,
            RoadGenerator generator,
            int dirX,
            int dirZ) {
        java.util.List<net.minecraft.util.math.BlockPos> alongCandidates = new java.util.ArrayList<>();
        for (var primitive : blocks.getSolids().primitives()) {
            if (primitive.layer() != RoadSolidLayer.MARKING) {
                continue;
            }
            var pos = generator.toBlockPos(primitive.planPoint(), primitive.elevation());
            if (dirX != 0) {
                if (Integer.signum(pos.getX()) != Integer.signum(dirX)) {
                    continue;
                }
                if (Math.abs(pos.getX()) < 2 || Math.abs(pos.getX()) > 14) {
                    continue;
                }
                if (Math.abs(pos.getZ()) > 4) {
                    continue; // carriageway laterals only
                }
                alongCandidates.add(pos);
            } else {
                if (Integer.signum(pos.getZ()) != Integer.signum(dirZ)) {
                    continue;
                }
                if (Math.abs(pos.getZ()) < 2 || Math.abs(pos.getZ()) > 14) {
                    continue;
                }
                if (Math.abs(pos.getX()) > 4) {
                    continue;
                }
                alongCandidates.add(pos);
            }
        }
        assertFalse(alongCandidates.isEmpty(), "no stop markings on approach");
        // Pick the dominant along-station (stop stripe), then collect laterals there.
        java.util.Map<Integer, Long> alongCounts = alongCandidates.stream().collect(
            java.util.stream.Collectors.groupingBy(
                p -> dirX != 0 ? p.getX() : p.getZ(),
                java.util.stream.Collectors.counting()));
        int stopAlong = alongCounts.entrySet().stream()
            .max(java.util.Map.Entry.comparingByValue())
            .orElseThrow()
            .getKey();
        java.util.TreeSet<Integer> laterals = new java.util.TreeSet<>();
        for (var pos : alongCandidates) {
            int along = dirX != 0 ? pos.getX() : pos.getZ();
            if (along != stopAlong) {
                continue;
            }
            laterals.add(dirX != 0 ? pos.getZ() : pos.getX());
        }
        return laterals;
    }

    /** East-west stop line only: constant-X stripe, laterals along Y (exclude N/S approach stops). */
    private static java.util.TreeSet<Integer> mainArmStopLaterals(
            JunctionBlocks blocks, double minX, double maxX, int roadMax) {
        var candidates = blocks.getSolids().primitives().stream()
            .filter(p -> p.layer() == RoadSolidLayer.MARKING
                && p.planPoint().x > minX && p.planPoint().x < maxX
                && Math.abs(p.planPoint().y) <= roadMax + 0.6)
            .toList();
        assertFalse(candidates.isEmpty(), "main-arm stop markings missing in x=(" + minX + "," + maxX + ")");
        double stopX = candidates.stream().mapToDouble(p -> p.planPoint().x).average().orElse(0);
        return candidates.stream()
            .filter(p -> Math.abs(p.planPoint().x - stopX) < 0.75)
            .map(p -> (int) Math.round(p.planPoint().y))
            .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
    }

    /** MKC01: production strict mode with empty pavement evidence yields zero markings. */
    @Test
    void productionStrictEmptySurfaceIndexYieldsNoMarkings() {
        RoadSystemConfig config = new RoadSystemConfig("mkc01-empty-surface");
        config.setRoadWidth(6);
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 20));
        RoadNode east = network.createNode(new Vec2d(20, 0));
        RoadNode south = network.createNode(new Vec2d(0, -20));
        Road road = network.createRoad();
        road.setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        List<RoadEdge> edges = List.of(
            network.createEdge(junction.getId(), north.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(0, 20)), road.getId()),
            network.createEdge(junction.getId(), east.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(20, 0)), road.getId()),
            network.createEdge(south.getId(), junction.getId(),
                List.of(new Vec2d(0, -20), new Vec2d(0, 0)), road.getId()));

        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateJunctionMarkings(
            blocks, junction, network, edges, List.of(), 64, java.util.Map.of());
        assertEquals(0, blocks.getSolids().count(RoadSolidLayer.MARKING),
            "empty pavement evidence must not allow production markings");
    }

    /** MKD03/05: ROAD under MARKING stays valid when placementRecords exist; full laterals per approach. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "authorized", "minecraft:white_concrete", "minecraft:torch", "minecraft:water", "minecraft:rail"
    })
    void stopLineRequiresAuthorizedLoadBearingCenterMarking(String centerMaterial) {
        RoadSystemConfig config = new RoadSystemConfig("mkd03-marking-overlay");
        config.setRoadWidth(6);
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setStopLines(JunctionMarkingSetting.ON);
        junction.setTurnArrows(JunctionMarkingSetting.OFF);
        junction.setCrosswalks(JunctionMarkingSetting.OFF);
        junction.setContinuedMarkings(JunctionMarkingSetting.OFF);
        RoadNode north = network.createNode(new Vec2d(0, 30));
        RoadNode east = network.createNode(new Vec2d(30, 0));
        RoadNode south = network.createNode(new Vec2d(0, -30));
        Road road = network.createRoad();
        road.setWidth(6);
        List<RoadEdge> edges = List.of(
            network.createEdge(junction.getId(), north.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(0, 30)), road.getId()),
            network.createEdge(junction.getId(), east.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(30, 0)), road.getId()),
            network.createEdge(south.getId(), junction.getId(),
                List.of(new Vec2d(0, -30), new Vec2d(0, 0)), road.getId()));

        java.util.Map<String, com.plot.plugin.road.solid.RoadGenerationResult> edgeResults =
            new java.util.LinkedHashMap<>();
        int roadMin = RoadDimensionUtils.minLateralOffset(6);
        int roadMax = RoadDimensionUtils.maxLateralOffset(6);
        java.util.TreeSet<Integer> expected = new java.util.TreeSet<>();
        for (int lat = roadMin; lat <= roadMax; lat++) {
            expected.add(lat);
        }
        edgeResults.put(edges.get(0).getId(), approachPavementResult(edges.get(0).getId(), 0, 1, roadMin, roadMax));
        edgeResults.put(edges.get(1).getId(), approachPavementResult(edges.get(1).getId(), 1, 0, roadMin, roadMax));
        edgeResults.put(edges.get(2).getId(), approachPavementResult(edges.get(2).getId(), 0, -1, roadMin, roadMax));

        boolean authorized = centerMaterial.equals("authorized");
        if (!authorized) {
            for (var result : edgeResults.values()) {
                result.placementLayers.forEach((pos, layer) -> {
                    if (layer == RoadSolidLayer.MARKING) {
                        result.revokeSurfaceOverlayAuthorization(pos);
                        result.recordPlacementOverride(pos, "minecraft:air", centerMaterial);
                    }
                });
            }
        }

        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateJunctionMarkings(
            blocks, junction, network, edges, List.of(), 64, edgeResults);
        for (int[] dir : new int[][] {{0, 1}, {1, 0}, {0, -1}}) {
            var laterals = stopLateralsOnApproach(blocks, generator, dir[0], dir[1]);
            assertEquals(
                expected.size() - (authorized ? 0 : 1),
                laterals.size(),
                "approach (" + dir[0] + "," + dir[1] + ") stop must cover full carriageway width");
            assertEquals(authorized, laterals.contains(0),
                "only a valid center overlay may host the stop line");
        }
    }

    /** MKD03: design ExpectedRoadSurface without placementRecords cannot host markings. */
    @Test
    void designExpectationAloneDoesNotAllowProductionMarkings() {
        RoadSystemConfig config = new RoadSystemConfig("mkd03-design-only");
        config.setRoadWidth(6);
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setStopLines(JunctionMarkingSetting.ON);
        junction.setTurnArrows(JunctionMarkingSetting.OFF);
        junction.setCrosswalks(JunctionMarkingSetting.OFF);
        junction.setContinuedMarkings(JunctionMarkingSetting.OFF);
        RoadNode north = network.createNode(new Vec2d(0, 30));
        RoadNode east = network.createNode(new Vec2d(30, 0));
        RoadNode south = network.createNode(new Vec2d(0, -30));
        Road road = network.createRoad();
        road.setWidth(6);
        List<RoadEdge> edges = List.of(
            network.createEdge(junction.getId(), north.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(0, 30)), road.getId()),
            network.createEdge(junction.getId(), east.getId(),
                List.of(new Vec2d(0, 0), new Vec2d(30, 0)), road.getId()),
            network.createEdge(south.getId(), junction.getId(),
                List.of(new Vec2d(0, -30), new Vec2d(0, 0)), road.getId()));

        int roadMin = RoadDimensionUtils.minLateralOffset(6);
        int roadMax = RoadDimensionUtils.maxLateralOffset(6);
        java.util.Map<String, com.plot.plugin.road.solid.RoadGenerationResult> edgeResults =
            new java.util.LinkedHashMap<>();
        for (int i = 0; i < edges.size(); i++) {
            int dirX = i == 1 ? 1 : 0;
            int dirZ = i == 0 ? 1 : (i == 2 ? -1 : 0);
            var result = new com.plot.plugin.road.solid.RoadGenerationResult(0);
            result.edgeId = edges.get(i).getId();
            for (int along = 2; along <= 14; along++) {
                for (int lat = roadMin; lat <= roadMax; lat++) {
                    int x = dirX != 0 ? dirX * along : lat;
                    int z = dirZ != 0 ? dirZ * along : lat;
                    var pos = new net.minecraft.util.math.BlockPos(x, 64, z);
                    result.recordExpectedRoadSurface(
                        new com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface(
                            pos, "minecraft:stone", RoadSolidLayer.ROAD, edges.get(i).getId()));
                    // Intentionally no placementRecords / placementLayers.
                }
            }
            edgeResults.put(edges.get(i).getId(), result);
        }

        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateJunctionMarkings(
            blocks, junction, network, edges, List.of(), 64, edgeResults);
        assertEquals(0, blocks.getSolids().count(RoadSolidLayer.MARKING),
            "design expectation without construction records must not host markings");
    }

    /** MKC06: approach list permutation must not change reserved marking voxels. */
    @Test
    void approachOrderDoesNotChangeMarkingVoxelSet() {
        RoadSystemConfig config = new RoadSystemConfig("mkc06-order");
        config.setRoadWidth(8);
        config.setIncludeSidewalk(true);
        config.setSidewalkWidth(2);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 24));
        RoadNode east = network.createNode(new Vec2d(24, 0));
        RoadNode south = network.createNode(new Vec2d(0, -24));
        Road road = network.createRoad();
        road.setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);

        RoadEdge eN = network.createEdge(junction.getId(), north.getId(),
            List.of(new Vec2d(0, 0), new Vec2d(0, 24)), road.getId());
        RoadEdge eE = network.createEdge(junction.getId(), east.getId(),
            List.of(new Vec2d(0, 0), new Vec2d(24, 0)), road.getId());
        RoadEdge eS = network.createEdge(south.getId(), junction.getId(),
            List.of(new Vec2d(0, -24), new Vec2d(0, 0)), road.getId());

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);

        JunctionBlocks a = new JunctionBlocks();
        markingGenerator.generateMarkings(a, junction, network, List.of(eN, eE, eS), null, 64);
        JunctionBlocks b = new JunctionBlocks();
        markingGenerator.generateMarkings(b, junction, network, List.of(eS, eE, eN), null, 64);

        var setA = a.getSolids().primitives().stream()
            .filter(p -> p.layer() == RoadSolidLayer.MARKING)
            .map(p -> generator.toBlockPos(p.planPoint(), p.elevation()))
            .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
        var setB = b.getSolids().primitives().stream()
            .filter(p -> p.layer() == RoadSolidLayer.MARKING)
            .map(p -> generator.toBlockPos(p.planPoint(), p.elevation()))
            .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
        assertEquals(setA, setB, "marking voxels must be stable under approach permutation");
    }

    /** MKB08: explicit crosswalk ON generates without sidewalks. */
    @Test
    void explicitCrosswalkOnWithoutSidewalkStillGenerates() {
        RoadSystemConfig config = new RoadSystemConfig("mkb08-crosswalk-on");
        config.setRoadWidth(8);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setDefaultCornerRadius(0.0f);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setCornerRadius(0.0);
        junction.setStopLines(JunctionMarkingSetting.OFF);
        junction.setTurnArrows(JunctionMarkingSetting.OFF);
        junction.setCrosswalks(JunctionMarkingSetting.ON);
        RoadNode west = network.createNode(new Vec2d(-40, 0));
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));

        Road main = network.createRoad("main");
        main.setWidth(8);
        main.setIncludeSidewalk(false);
        Road cross = network.createRoad("cross");
        cross.setWidth(8);
        cross.setIncludeSidewalk(false);

        List<RoadEdge> edges = List.of(
            network.createEdge(west.getId(), junction.getId(),
                List.of(west.getPosition(), junction.getPosition()), main.getId()),
            network.createEdge(junction.getId(), east.getId(),
                List.of(junction.getPosition(), east.getPosition()), main.getId()),
            network.createEdge(junction.getId(), north.getId(),
                List.of(junction.getPosition(), north.getPosition()), cross.getId()));

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionMarkingGenerator markingGenerator = new RoadJunctionMarkingGenerator(generator);
        JunctionBlocks blocks = new JunctionBlocks();
        markingGenerator.generateMarkings(blocks, junction, network, edges, null, 64);
        assertTrue(blocks.getSolids().count(RoadSolidLayer.MARKING) > 0,
            "explicit crosswalk ON must generate without sidewalks");
    }
}
