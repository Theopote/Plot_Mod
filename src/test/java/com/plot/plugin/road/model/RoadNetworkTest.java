package com.plot.plugin.road.model;

import com.plot.api.geometry.Vec2d;
import com.plot.core.material.MaterialMix;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.manager.RoadNetworkManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.RoadMaterialUtils;
import com.plot.plugin.road.RoadNetworkBuilder;
import com.plot.plugin.road.style.RoadStyle;
import com.plot.plugin.road.style.RoadStyleCatalog;
import com.plot.core.geometry.shapes.LineShape;
import com.plot.core.geometry.shapes.PolylineShape;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadNetworkTest {

    @TempDir
    Path tempDir;

    @Test
    void updateEdgeEndpointsSyncsNodeAdjacencyAndDropsOrphans() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("main");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(10, 0));
        RoadNode c = network.createNode(new Vec2d(20, 0));
        RoadNode d = network.createNode(new Vec2d(30, 0));
        RoadEdge edge = network.createEdge(
            a.getId(), b.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        assertTrue(network.updateEdgeEndpoints(edge.getId(), c.getId(), d.getId()));
        edge.setCenterlinePoints(List.of(new Vec2d(20, 0), new Vec2d(30, 0)));
        assertEquals(c.getId(), edge.getStartNodeId());
        assertEquals(d.getId(), edge.getEndNodeId());
        assertTrue(c.getConnectedEdgeIds().contains(edge.getId()));
        assertTrue(d.getConnectedEdgeIds().contains(edge.getId()));
        assertNull(network.getNode(a.getId()));
        assertNull(network.getNode(b.getId()));
        assertTrue(network.validateInvariants().isValid(), network.validateInvariants().violations().toString());
    }

    @Test
    void updateEdgeEndpointsSwapKeepsBothNodesConnected() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("main");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(10, 0));
        RoadEdge edge = network.createEdge(
            a.getId(), b.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        assertTrue(network.updateEdgeEndpoints(edge.getId(), b.getId(), a.getId()));
        assertEquals(b.getId(), edge.getStartNodeId());
        assertEquals(a.getId(), edge.getEndNodeId());
        assertTrue(a.getConnectedEdgeIds().contains(edge.getId()));
        assertTrue(b.getConnectedEdgeIds().contains(edge.getId()));
        assertEquals(2, network.getNodes().size());
    }

    @Test
    void assignEdgeToRoadUnlinksFromPreviousRoad() {
        RoadNetwork network = new RoadNetwork();
        Road roadA = network.createRoad("road-a");
        Road roadB = network.createRoad("road-b");
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(10, 0));
        RoadEdge edge = network.createEdge(start.getId(), end.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)), roadA.getId());

        assertTrue(roadA.getSegmentIds().contains(edge.getId()));
        assertEquals(roadA.getId(), edge.getRoadId());

        assertTrue(network.assignEdgeToRoad(edge.getId(), roadB.getId()));

        assertFalse(roadA.getSegmentIds().contains(edge.getId()));
        assertTrue(roadB.getSegmentIds().contains(edge.getId()));
        assertEquals(roadB.getId(), edge.getRoadId());
        assertTrue(network.validateInvariants().isValid());
    }

    @Test
    void assignEdgeToRoadReassignsRoadMembership() {
        RoadNetwork network = new RoadNetwork();
        Road roadA = network.createRoad("road-a");
        Road roadB = network.createRoad("road-b");
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(10, 0));
        RoadEdge edge = network.createEdge(start.getId(), end.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)), roadA.getId());

        network.assignEdgeToRoad(edge.getId(), roadB.getId());

        assertFalse(roadA.getSegmentIds().contains(edge.getId()));
        assertTrue(roadB.getSegmentIds().contains(edge.getId()));
        assertEquals(roadB.getId(), edge.getRoadId());
    }

    @Test
    void assignEdgeToRoadSyncsSegmentOrderOnLinearRoad() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("road-a");
        RoadNode n1 = network.createNode(new Vec2d(0, 0));
        RoadNode n2 = network.createNode(new Vec2d(10, 0));
        RoadNode n3 = network.createNode(new Vec2d(20, 0));
        RoadNode n4 = network.createNode(new Vec2d(30, 0));
        RoadEdge edge1 = network.createEdge(
            n1.getId(), n2.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());
        RoadEdge edge2 = network.createEdge(
            n2.getId(), n3.getId(), List.of(new Vec2d(10, 0), new Vec2d(20, 0)), road.getId());
        road.reorderSegments(List.of(edge2.getId(), edge1.getId()));

        RoadEdge edge3 = network.createEdge(
            n3.getId(), n4.getId(), List.of(new Vec2d(20, 0), new Vec2d(30, 0)), null);
        network.assignEdgeToRoad(edge3.getId(), road.getId());

        assertEquals(
            List.of(edge1.getId(), edge2.getId(), edge3.getId()),
            road.getOrderedSegmentIds());
        assertTrue(RoadTopologyInvariantValidator.validateRoad(network, road).isEmpty());
    }

    @Test
    void removeRoadUsesEdgeRoadIdNotStaleSegmentIds() {
        RoadNetwork network = new RoadNetwork();
        Road roadA = network.createRoad("road-a");
        Road roadB = network.createRoad("road-b");
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(10, 0));
        RoadEdge edge = network.createEdge(start.getId(), end.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)), roadB.getId());

        roadA.addSegment(edge.getId());

        network.removeRoad(roadA.getId());

        assertNotNull(network.getEdge(edge.getId()));
        assertEquals(roadB.getId(), edge.getRoadId());
        assertTrue(roadB.getSegmentIds().contains(edge.getId()));
        assertTrue(network.validateInvariants().isValid());
    }

    @Test
    void assignEdgeToRoadRejectsMissingRoad() {
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(10, 0));
        RoadEdge edge = network.createEdge(start.getId(), end.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)));

        assertFalse(network.assignEdgeToRoad(edge.getId(), "missing-road"));
        assertNull(edge.getRoadId());
    }

    @Test
    void reconcileRoadSegmentLinksRemovesStaleSegments() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("road-a");
        road.addSegment("missing-edge");
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(10, 0));
        RoadEdge edge = network.createEdge(start.getId(), end.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        network.reconcileRoadSegmentLinks();

        assertEquals(1, road.getSegmentIds().size());
        assertTrue(road.getSegmentIds().contains(edge.getId()));
    }

    @Test
    void jsonLoadReconcilesRoadSegmentLinks() {
        String json = """
            {
              "schemaVersion": 4,
              "nodes": [
                {"id":"n1","position":{"x":0,"y":0},"connectedEdgeIds":[]},
                {"id":"n2","position":{"x":10,"y":0},"connectedEdgeIds":[]}
              ],
              "edges": [
                {
                  "id":"e1",
                  "startNodeId":"n1",
                  "endNodeId":"n2",
                  "centerlinePoints":[{"x":0,"y":0},{"x":10,"y":0}],
                  "roadId":"road-a"
                }
              ],
              "roads": [
                {
                  "id":"road-a",
                  "name":"A",
                  "crossSection": {"carriageway": {"width": 5}},
                  "segmentIds":["e1","stale-edge"]
                }
              ]
            }
            """;

        RoadNetwork restored = RoadNetwork.parseSnapshot(json);
        Road road = restored.getRoad("road-a");

        assertNotNull(road);
        assertEquals(1, road.getSegmentIds().size());
        assertTrue(road.getSegmentIds().contains("e1"));
    }

    @Test
    void loadFromReportsMalformedJsonAsIOException() throws IOException {
        Path file = tempDir.resolve("broken.json");
        Files.writeString(file, "{not valid json");

        RoadNetworkFormatException error =
            assertThrows(RoadNetworkFormatException.class, () -> RoadNetwork.loadFrom(file));
        assertEquals(RoadNetworkFormatException.Reason.INVALID_JSON, error.getReason());
    }

    @Test
    void loadFromRejectsNullCollections() throws IOException {
        Path file = tempDir.resolve("null-collections.json");
        Files.writeString(file, "{\"nodes\":[],\"edges\":null,\"roads\":null}");

        assertThrows(RoadNetworkFormatException.class, () -> RoadNetwork.loadFrom(file));
    }

    @Test
    void loadFromEmptyFileThrowsCorrupted() throws IOException {
        Path file = tempDir.resolve("empty.json");
        Files.writeString(file, "");

        assertThrows(CorruptedRoadNetworkException.class, () -> RoadNetwork.loadFrom(file));
    }

    @Test
    void loadFromWhitespaceFileThrowsCorrupted() throws IOException {
        Path file = tempDir.resolve("whitespace.json");
        Files.writeString(file, "  \n\t");

        assertThrows(CorruptedRoadNetworkException.class, () -> RoadNetwork.loadFrom(file));
    }

    @Test
    void fromJsonBlankInputThrowsCorrupted() {
        assertThrows(CorruptedRoadNetworkException.class, () -> RoadNetwork.fromJson(null));
        assertThrows(CorruptedRoadNetworkException.class, () -> RoadNetwork.fromJson(""));
        assertThrows(CorruptedRoadNetworkException.class, () -> RoadNetwork.fromJson("   "));
    }

    @Test
    void loadFromValidEmptyDocumentReturnsEmptyNetwork() throws IOException {
        Path file = tempDir.resolve("empty-document.json");
        Files.writeString(file, """
            {
              "schemaVersion": 4,
              "nodes": [],
              "edges": [],
              "roads": []
            }
            """);

        RoadNetwork network = RoadNetwork.loadFrom(file);

        assertTrue(network.getNodes().isEmpty());
        assertTrue(network.getEdges().isEmpty());
        assertTrue(network.getRoads().isEmpty());
    }

    @Test
    void toJsonIncludesCoreCollections() {
        RoadNetwork network = new RoadNetwork();
        String json = network.toJson();
        assertTrue(json.contains("\"nodes\""));
        assertTrue(json.contains("\"edges\""));
        assertTrue(json.contains("\"roads\""));
    }

    @Test
    void loadFromMissingFileReturnsEmptyNetwork() throws IOException {
        RoadNetwork network = RoadNetwork.loadFrom(tempDir.resolve("missing.json"));
        assertTrue(network.getNodes().isEmpty());
        assertTrue(network.getEdges().isEmpty());
        assertTrue(network.getRoads().isEmpty());
    }

    @Test
    void adoptSinglePolylineCreatesTwoNodesAndOneEdge() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkBuilder builder = new RoadNetworkBuilder();
        RoadSystemConfig config = new RoadSystemConfig("road_system");

        PolylineShape shape = new PolylineShape(List.of(
            new Vec2d(0, 0),
            new Vec2d(10, 0),
            new Vec2d(20, 0)
        ), false);

        RoadNetworkBuilder.AdoptResult result = builder.adoptShape(network, shape, config);

        assertEquals(2, network.getNodes().size());
        assertEquals(1, network.getEdges().size());
        assertEquals(1, network.getRoads().size());
        assertEquals(1, result.edges().size());
        assertEquals(0, result.junctionCount());
    }

    @Test
    void adoptCrossingRoadReturnsSingleEdgePerShape() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkBuilder builder = new RoadNetworkBuilder();
        RoadSystemConfig config = new RoadSystemConfig("road_system");

        PolylineShape a = new PolylineShape(List.of(new Vec2d(0, 5), new Vec2d(10, 5)), false);
        PolylineShape b = new PolylineShape(List.of(new Vec2d(5, 0), new Vec2d(5, 10)), false);

        builder.adoptShape(network, a, config);
        RoadNetworkBuilder.AdoptResult result = builder.adoptShape(network, b, config);

        assertEquals(2, network.getEdges().size());
        assertEquals(2, network.getRoads().size());
        assertEquals(1, result.edges().size());
        assertEquals(0, result.junctionCount());
        assertNotNull(result.edges().getFirst());
        assertFalse(result.edges().stream().anyMatch(edge -> network.getEdge(edge.getId()) == null));
    }

    @Test
    void intersectionSplitIsIdempotent() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkBuilder builder = new RoadNetworkBuilder();
        RoadSystemConfig config = new RoadSystemConfig("road_system");

        PolylineShape a = new PolylineShape(List.of(new Vec2d(0, 5), new Vec2d(10, 5)), false);
        PolylineShape b = new PolylineShape(List.of(new Vec2d(5, 0), new Vec2d(5, 10)), false);

        builder.adoptShape(network, a, config);
        builder.adoptShape(network, b, config);

        com.plot.plugin.road.crossing.RoadCrossingReconciler.reconcileCrossings(network);
        RoadNetwork firstMaterialized =
            com.plot.plugin.road.crossing.RoadCrossingMaterializer.materializeForSnapshot(network);
        int edgesAfterFirstSplit = firstMaterialized.getEdges().size();
        int nodesAfterFirstSplit = firstMaterialized.getNodes().size();

        com.plot.plugin.road.crossing.RoadCrossingReconciler.reconcileCrossings(network);
        RoadNetwork secondMaterialized =
            com.plot.plugin.road.crossing.RoadCrossingMaterializer.materializeForSnapshot(network);
        int edgesAfterSecondSplit = secondMaterialized.getEdges().size();
        int nodesAfterSecondSplit = secondMaterialized.getNodes().size();

        assertEquals(4, edgesAfterFirstSplit);
        assertEquals(5, nodesAfterFirstSplit);
        assertEquals(edgesAfterFirstSplit, edgesAfterSecondSplit);
        assertEquals(nodesAfterFirstSplit, nodesAfterSecondSplit);
    }

    @Test
    void jsonRoundTripPreservesJunctionMarkingSettings() {
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setStopLines(JunctionMarkingSetting.OFF);
        junction.setContinuedMarkings(JunctionMarkingSetting.ON);
        junction.setCrosswalks(JunctionMarkingSetting.ON);
        junction.setTurnArrows(JunctionMarkingSetting.OFF);
        junction.setRailwayJunctionMode(com.plot.plugin.road.model.RailwayJunctionMode.PASSABLE);

        RoadNetwork restored = network.snapshot();
        RoadNode restoredNode = restored.getNode(junction.getId());

        assertEquals(JunctionMarkingSetting.OFF, restoredNode.getStopLines());
        assertEquals(JunctionMarkingSetting.ON, restoredNode.getContinuedMarkings());
        assertEquals(JunctionMarkingSetting.ON, restoredNode.getCrosswalks());
        assertEquals(JunctionMarkingSetting.OFF, restoredNode.getTurnArrows());
        assertEquals(
            com.plot.plugin.road.model.RailwayJunctionMode.PASSABLE,
            restoredNode.getRailwayJunctionMode());

        RoadNetwork fromJson = RoadNetwork.parseSnapshot(network.toJson());
        assertEquals(
            com.plot.plugin.road.model.RailwayJunctionMode.PASSABLE,
            fromJson.getNode(junction.getId()).getRailwayJunctionMode());
    }

    @Test
    void jsonRoundTripPreservesRoadProperties() {
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(10, 0));
        Road road = network.createRoad();
        road.setWidth(7);
        road.setMaxSlope(5.0f);
        road.setName("Main Street");
        RoadEdge edge = network.createEdge(start.getId(), end.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)
        ), road.getId());

        RoadNetwork restored = network.snapshot();
        Road restoredRoad = restored.getRoad(road.getId());
        RoadEdge restoredEdge = restored.getEdge(edge.getId());

        assertEquals(2, restored.getNodes().size());
        assertEquals(1, restored.getEdges().size());
        assertEquals(1, restored.getRoads().size());
        assertNotNull(restoredRoad);
        assertEquals(7, restoredRoad.getWidth());
        assertEquals(5.0f, restoredRoad.getMaxSlope());
        assertEquals("Main Street", restoredRoad.getName());
        assertEquals(road.getId(), restoredEdge.getRoadId());
    }

    @Test
    void jsonRoundTripPreservesRoadId() {
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(10, 0));
        Road road = network.createRoad("adopt-group-123");
        RoadEdge edge = network.createEdge(start.getId(), end.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)
        ), road.getId());

        RoadNetwork restored = network.snapshot();
        RoadEdge restoredEdge = restored.getEdges().values().iterator().next();

        assertEquals("adopt-group-123", restoredEdge.getRoadId());
        assertNotNull(restored.getRoad("adopt-group-123"));
    }

    @Test
    void adoptShapeAssignsRoad() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkBuilder builder = new RoadNetworkBuilder();
        RoadSystemConfig config = new RoadSystemConfig("road_system");

        PolylineShape shape = new PolylineShape(List.of(
            new Vec2d(0, 0),
            new Vec2d(10, 0)
        ), false);

        builder.adoptShape(network, shape, config);
        RoadEdge edge = network.getEdges().values().iterator().next();

        assertNotNull(edge.getRoadId());
        assertFalse(edge.getRoadId().isBlank());
        assertNotNull(network.getRoad(edge.getRoadId()));
    }

    @Test
    void sameRoadIdSkipsIntersectionSplit() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkBuilder builder = new RoadNetworkBuilder();
        Road sharedRoad = network.createRoad("same-adopt-group");

        RoadNode a1 = network.createNode(new Vec2d(0, 0));
        RoadNode a2 = network.createNode(new Vec2d(20, 0));
        RoadNode b1 = network.createNode(new Vec2d(10, -10));
        RoadNode b2 = network.createNode(new Vec2d(10, 10));

        network.createEdge(a1.getId(), a2.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(20, 0)
        ), sharedRoad.getId());
        network.createEdge(b1.getId(), b2.getId(), List.of(
            new Vec2d(10, -10), new Vec2d(10, 10)
        ), sharedRoad.getId());

        com.plot.plugin.road.crossing.RoadCrossingReconciler.reconcileCrossings(network);

        assertEquals(0, network.getCrossings().size());
    }

    @Test
    void differentRoadIdsStillSplitAtIntersection() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkBuilder builder = new RoadNetworkBuilder();

        RoadNode a1 = network.createNode(new Vec2d(0, 5));
        RoadNode a2 = network.createNode(new Vec2d(10, 5));
        RoadNode b1 = network.createNode(new Vec2d(5, 0));
        RoadNode b2 = network.createNode(new Vec2d(5, 10));

        network.createEdge(a1.getId(), a2.getId(), List.of(
            new Vec2d(0, 5), new Vec2d(10, 5)
        ), network.createRoad("road-a").getId());
        network.createEdge(b1.getId(), b2.getId(), List.of(
            new Vec2d(5, 0), new Vec2d(5, 10)
        ), network.createRoad("road-b").getId());

        com.plot.plugin.road.crossing.RoadCrossingReconciler.reconcileCrossings(network);
        RoadNetwork materialized =
            com.plot.plugin.road.crossing.RoadCrossingMaterializer.materializeForSnapshot(network);

        assertEquals(4, materialized.getEdges().size());
        assertEquals(5, materialized.getNodes().size());
    }

    @Test
    void jsonRoundTripPreservesSourceRoadId() {
        RoadNetwork network = new RoadNetwork();
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        RoadNetworkBuilder builder = new RoadNetworkBuilder();

        builder.adoptShape(network, new PolylineShape(
            List.of(new Vec2d(0, 5), new Vec2d(10, 5)), false), config);
        builder.adoptShape(network, new PolylineShape(
            List.of(new Vec2d(5, 0), new Vec2d(5, 10)), false), config);

        RoadNetwork restored = network.snapshot();
        List<String> adoptGroups = restored.getEdges().values().stream()
            .map(RoadEdge::getSourceRoadId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();

        assertEquals(2, adoptGroups.size());
        for (RoadEdge edge : restored.getEdges().values()) {
            assertNotNull(edge.getSourceRoadId());
        }
    }

    @Test
    void presetBuildsCrossSectionWithLaneCount() {
        RoadStyle style = RoadStyleCatalog.cityMain();
        RoadCrossSection section = RoadCrossSection.fromStyle(style);

        assertEquals(style.width, section.getCarriageway().getWidth());
        assertEquals(style.hasSidewalk, section.getSidewalk().getEnabled());
        assertEquals(style.includeShoulder, section.getShoulder().getEnabled());
    }

    @Test
    void roadApplyPresetUpdatesCrossSection() {
        Road road = new Road();
        RoadStyle style = RoadStyleCatalog.cityMain();

        road.applyStyle(style);

        assertEquals(style.width, road.getWidth());
        assertEquals(style.includeShoulder, road.getIncludeShoulder());
        assertEquals("city_main", road.getStyleId());
    }

    @Test
    void jsonRoundTripPreservesTopologyMode() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("ring-road");
        road.setTopologyMode(RoadTopologyMode.LOOP);
        road.setName("Ring Road");
        RoadNode n1 = network.createNode(new Vec2d(0, 0));
        RoadNode n2 = network.createNode(new Vec2d(10, 0));
        network.createEdge(n1.getId(), n2.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        String json = network.toJson();
        assertTrue(json.contains("\"topologyMode\": \"LOOP\""));

        RoadNetwork restored = RoadNetwork.parseSnapshot(json);
        Road restoredRoad = restored.getRoad("ring-road");

        assertNotNull(restoredRoad);
        assertEquals(RoadTopologyMode.LOOP, restoredRoad.getTopologyMode());
        assertEquals("Ring Road", restoredRoad.getName());
    }

    @Test
    void jsonRoundTripDefaultsMissingTopologyModeToLinear() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("main");
        RoadNode n1 = network.createNode(new Vec2d(0, 0));
        RoadNode n2 = network.createNode(new Vec2d(10, 0));
        network.createEdge(n1.getId(), n2.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        RoadNetwork restored = RoadNetwork.parseSnapshot(network.toJson());
        assertEquals(RoadTopologyMode.LINEAR, restored.getRoad("main").getTopologyMode());
        assertFalse(network.toJson().contains("topologyMode"));
    }

    @Test
    void jsonRoundTripPreservesStyleId() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad();
        road.applyStyle(RoadStyleCatalog.mountain());

        String json = network.toJson();
        RoadNetwork restored = RoadNetwork.parseSnapshot(json);
        Road restoredRoad = restored.getRoad(road.getId());

        assertNotNull(restoredRoad);
        assertEquals("mountain", restoredRoad.getStyleId());
        assertTrue(restoredRoad.getIncludeShoulder());
    }

    @Test
    void jsonRoundTripPreservesCenterLineStyle() {
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(10, 0));
        Road road = network.createRoad();
        road.setCenterLineStyle(com.plot.plugin.road.model.section.CenterLineStyle.DOUBLE_SOLID);
        road.setMarkingMaterial(com.plot.plugin.road.RoadMaterialUtils.DEFAULT_ROAD_BLOCK);
        road.setWidth(9);
        road.getCrossSection().getCarriageway().setLaneCount(2);
        road.getCrossSection().getCarriageway().setLaneWidthAt(0, 4);
        road.getCrossSection().getCarriageway().setLaneWidthAt(1, 5);
        network.createEdge(start.getId(), end.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)
        ), road.getId());

        RoadNetwork restored = network.snapshot();
        Road restoredRoad = restored.getRoad(road.getId());

        assertNotNull(restoredRoad);
        assertEquals(com.plot.plugin.road.model.section.CenterLineStyle.DOUBLE_SOLID,
            restoredRoad.getCenterLineStyle());
        assertEquals(com.plot.plugin.road.RoadMaterialUtils.DEFAULT_ROAD_BLOCK,
            restoredRoad.getMarkingMaterial());
        assertEquals(List.of(4, 5),
            restoredRoad.getCrossSection().getCarriageway().resolveLaneWidths(9));
    }

    @Test
    void jsonRoundTripPreservesCrossSection() {
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(10, 0));
        Road road = network.createRoad();
        road.setWidth(7);
        road.setIncludeShoulder(true);
        road.setShoulderWidth(2);
        road.setStreetlightSpacing(12);
        road.getCrossSection().getCarriageway().setLaneCount(2);
        network.createEdge(start.getId(), end.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)
        ), road.getId());

        RoadNetwork restored = network.snapshot();
        Road restoredRoad = restored.getRoad(road.getId());

        assertNotNull(restoredRoad);
        assertEquals(7, restoredRoad.getWidth());
        assertEquals(2, restoredRoad.getCrossSection().getCarriageway().getLaneCount());
        assertEquals(true, restoredRoad.getIncludeShoulder());
        assertEquals(2, restoredRoad.getShoulderWidth());
        assertEquals(12, restoredRoad.getStreetlightSpacing());
    }

    @Test
    void jsonRoundTripPreservesCornerRadius() {
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setCornerRadius(3.5);
        junction.addEdge("e1");
        junction.addEdge("e2");
        junction.addEdge("e3");

        RoadNetwork restored = network.snapshot();
        RoadNode restoredNode = restored.getNode(junction.getId());

        assertEquals(3.5, restoredNode.getCornerRadius());
    }

    @Test
    void jsonRoundTripPreservesPlazaRadius() {
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setPlazaRadius(7.0);
        junction.addEdge("e1");
        junction.addEdge("e2");
        junction.addEdge("e3");

        RoadNetwork restored = network.snapshot();
        RoadNode restoredNode = restored.getNode(junction.getId());

        assertEquals(7.0, restoredNode.getPlazaRadius());
        assertEquals(7.0, restoredNode.getEffectivePlazaRadius(3.0), 1e-9);
    }

    @Test
    void classifyJunctionTypes() {
        RoadNetworkBuilder builder = new RoadNetworkBuilder();
        RoadNetwork network = new RoadNetwork();
        RoadNode t = network.createNode(new Vec2d(0, 0));
        t.addEdge("e1");
        t.addEdge("e2");
        t.addEdge("e3");

        assertEquals(RoadNetworkBuilder.JunctionType.T_JUNCTION, builder.classify(t));

        t.addEdge("e4");
        assertEquals(RoadNetworkBuilder.JunctionType.CROSSROAD, builder.classify(t));
    }

    @Test
    void deepCopyPreservesStackCrossingTransientNodeFields() {
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setStackCrossingId("stack-1");
        junction.setStackGradeSeparated(true);
        junction.setStackCrossingClearance(4.5);
        junction.addStackLowerEdgeId("e-lower");
        junction.addStackUpperEdgeId("e-upper");

        RoadNetwork copy = network.deepCopy();
        RoadNode restored = copy.getNode(junction.getId());
        assertNotNull(restored);
        assertEquals("stack-1", restored.getStackCrossingId());
        assertTrue(restored.isStackGradeSeparated());
        assertEquals(4.5, restored.getStackCrossingClearance());
        assertTrue(restored.getStackLowerEdgeIds().contains("e-lower"));
        assertTrue(restored.getStackUpperEdgeIds().contains("e-upper"));

        junction.setStackCrossingId("mutated");
        assertEquals("stack-1", restored.getStackCrossingId());
    }

    @Test
    void gradeSeparationFieldsRoundTripThroughJson() {
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(5, 5));
        Road roadA = network.createRoad("road-a");
        Road roadB = network.createRoad("road-b");
        RoadNode north = network.createNode(new Vec2d(5, 15));
        RoadNode south = network.createNode(new Vec2d(5, -5));
        RoadNode east = network.createNode(new Vec2d(15, 5));
        RoadNode west = network.createNode(new Vec2d(-5, 5));
        network.createEdge(junction.getId(), north.getId(), List.of(new Vec2d(5, 5), new Vec2d(5, 15)), roadA.getId());
        network.createEdge(junction.getId(), south.getId(), List.of(new Vec2d(5, 5), new Vec2d(5, -5)), roadA.getId());
        network.createEdge(junction.getId(), east.getId(), List.of(new Vec2d(5, 5), new Vec2d(15, 5)), roadB.getId());
        network.createEdge(junction.getId(), west.getId(), List.of(new Vec2d(5, 5), new Vec2d(-5, 5)), roadB.getId());
        network.setNodeGradeSeparation(junction.getId(), true, roadB.getId(), 5.0);

        RoadNetwork restored = network.snapshot();
        RoadNode restoredNode = restored.getNode(junction.getId());

        assertNotNull(restoredNode);
        assertTrue(restoredNode.isGradeSeparated());
        assertEquals(roadB.getId(), restoredNode.getElevatedRoadId());
        assertEquals(5.0, restoredNode.getCrossingClearance());
    }

    @Test
    void oneShapeOneRoad_noMergeOnAdopt() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkBuilder builder = new RoadNetworkBuilder();
        RoadSystemConfig config = new RoadSystemConfig("road_system");

        List<LineShape> segments = List.of(
            new LineShape(new Vec2d(0, 0), new Vec2d(10, 0)),
            new LineShape(new Vec2d(10, 0), new Vec2d(20, 0)),
            new LineShape(new Vec2d(20, 0), new Vec2d(30, 0))
        );

        List<List<Vec2d>> groups = RoadGeometryUtils.groupConnectedPathsForAdoption(
            new ArrayList<>(segments));
        assertEquals(3, groups.size());

        for (List<Vec2d> points : groups) {
            builder.adoptShape(network, new PolylineShape(points, false), config);
        }

        assertEquals(3, network.getRoads().size());
        assertEquals(3, network.getEdges().size());
    }

    @Test
    void removeRoadDeletesAllSegmentsAndIsolatedNodes() {
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode mid = network.createNode(new Vec2d(10, 0));
        RoadNode end = network.createNode(new Vec2d(20, 0));
        Road road = network.createRoad("road-to-remove");
        network.createEdge(start.getId(), mid.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)
        ), road.getId());
        network.createEdge(mid.getId(), end.getId(), List.of(
            new Vec2d(10, 0), new Vec2d(20, 0)
        ), road.getId());

        network.removeRoad(road.getId());

        assertTrue(network.getRoads().isEmpty());
        assertTrue(network.getEdges().isEmpty());
        assertTrue(network.getNodes().isEmpty());
    }

    @Test
    void selectRoadSelectsAllSegments() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkManager manager = new RoadNetworkManager(
            new RoadSystemConfig("road_system"), new RoadProjectStatus());
        Road road = network.createRoad("road-a");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(10, 0));
        RoadNode c = network.createNode(new Vec2d(20, 0));
        RoadEdge first = network.createEdge(a.getId(), b.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)
        ), road.getId());
        RoadEdge second = network.createEdge(b.getId(), c.getId(), List.of(
            new Vec2d(10, 0), new Vec2d(20, 0)
        ), road.getId());
        manager.setNetwork(network);

        manager.handleEdgeSelect(first.getId(), false);

        assertTrue(manager.getSelectedEdgeIds().contains(first.getId()));
        assertTrue(manager.getSelectedEdgeIds().contains(second.getId()));
        assertEquals(2, manager.getSelectedEdgeIds().size());
    }

    @Test
    void nodeAndEdgeSelectionAreMutuallyExclusive() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkManager manager = new RoadNetworkManager(
            new RoadSystemConfig("road_system"), new RoadProjectStatus());
        Road road = network.createRoad("road-a");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(10, 0));
        RoadEdge edge = network.createEdge(a.getId(), b.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(10, 0)
        ), road.getId());
        manager.setNetwork(network);

        manager.handleNodeSelect(a.getId());
        assertEquals(a.getId(), manager.getSelectedNodeId());
        assertTrue(manager.getSelectedEdgeIds().isEmpty());

        manager.handleEdgeSelect(edge.getId(), false);
        assertTrue(manager.getSelectedNodeId().isBlank());
        assertTrue(manager.getSelectedEdgeIds().contains(edge.getId()));

        manager.handleNodeSelect(b.getId());
        assertEquals(b.getId(), manager.getSelectedNodeId());
        assertTrue(manager.getSelectedEdgeIds().isEmpty());
    }

    @Test
    void getSelectedNodeReturnsAnySelectedNode() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkManager manager = new RoadNetworkManager(
            new RoadSystemConfig("road_system"), new RoadProjectStatus());
        RoadNode endpoint = network.createNode(new Vec2d(0, 0));
        manager.setNetwork(network);

        assertNull(manager.getSelectedNode());

        manager.handleNodeSelect(endpoint.getId());
        assertNotNull(manager.getSelectedNode());
        assertEquals(endpoint.getId(), manager.getSelectedNode().getId());
        assertNull(manager.getSelectedJunctionNode());
    }

    @Test
    void getSelectedJunctionNodeRequiresDegreeAtLeastThree() {
        RoadNetwork network = new RoadNetwork();
        RoadNetworkManager manager = new RoadNetworkManager(
            new RoadSystemConfig("road_system"), new RoadProjectStatus());
        Road roadA = network.createRoad("road-a");
        Road roadB = network.createRoad("road-b");
        RoadNode center = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode south = network.createNode(new Vec2d(0, -10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        network.createEdge(center.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 10)), roadA.getId());
        network.createEdge(center.getId(), south.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, -10)), roadA.getId());
        network.createEdge(center.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), roadB.getId());
        manager.setNetwork(network);

        manager.handleNodeSelect(center.getId());
        assertNotNull(manager.getSelectedNode());
        assertNotNull(manager.getSelectedJunctionNode());
    }

    @Test
    void setNodeGradeSeparationRejectsUnknownRoadId() {
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        Road roadA = network.createRoad("road-a");
        Road roadB = network.createRoad("road-b");
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode south = network.createNode(new Vec2d(0, -10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode west = network.createNode(new Vec2d(-10, 0));
        network.createEdge(junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 10)), roadA.getId());
        network.createEdge(junction.getId(), south.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, -10)), roadA.getId());
        network.createEdge(junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), roadB.getId());
        network.createEdge(junction.getId(), west.getId(), List.of(new Vec2d(0, 0), new Vec2d(-10, 0)), roadB.getId());

        assertFalse(network.setNodeGradeSeparation(junction.getId(), true, "missing-road", 3.0));
        assertFalse(junction.isGradeSeparated());
        assertNull(junction.getElevatedRoadId());
    }

    @Test
    void stringCarriagewayMaterialLoadsAsMaterialMix() {
        String json = """
            {
              "schemaVersion": 4,
              "roads": [{
                "id": "road-1",
                "name": "Road 1",
                "crossSection": {
                  "carriageway": {
                    "width": 5,
                    "material": "minecraft:coarse_dirt"
                  }
                },
                "segmentIds": []
              }],
              "nodes": [],
              "edges": []
            }
            """;

        RoadNetwork network = RoadNetwork.parseSnapshot(json);
        Road road = network.getRoads().values().iterator().next();
        MaterialMix material = road.getMaterial();

        assertNotNull(material);
        assertEquals("minecraft:coarse_dirt", material.getPrimaryMaterial());
        assertFalse(material.hasAccent());
    }

    @Test
    void loadRebuildsTopologyFromEdgeEndpoints() {
        // 节点 connectedEdgeIds 故意缺失，应从边 start/end 重建
        String json = """
            {
              "schemaVersion": 4,
              "nodes": [
                {"id": "n1", "position": {"x": 0, "y": 0}, "connectedEdgeIds": []},
                {"id": "n2", "position": {"x": 10, "y": 0}, "connectedEdgeIds": []}
              ],
              "edges": [
                {
                  "id": "e1",
                  "startNodeId": "n1",
                  "endNodeId": "n2",
                  "centerlinePoints": [{"x": 0, "y": 0}, {"x": 10, "y": 0}],
                  "roadId": "road-1"
                }
              ],
              "roads": [
                {
                  "id": "road-1",
                  "name": "R1",
                  "segmentIds": ["e1"],
                  "crossSection": {
                    "carriageway": {"width": 7, "laneCount": 2}
                  }
                }
              ]
            }
            """;
        RoadNetwork network = RoadNetwork.parseSnapshot(json);
        assertEquals(1, network.getNode("n1").getDegree());
        assertEquals(1, network.getNode("n2").getDegree());
        assertTrue(network.getNode("n1").getConnectedEdgeIds().contains("e1"));
        assertTrue(network.getNode("n2").getConnectedEdgeIds().contains("e1"));
    }

    @Test
    void fromJsonRejectsRoadMissingCrossSection() {
        String json = """
            {
              "schemaVersion": 4,
              "nodes": [
                {"id": "n1", "position": {"x": 0, "y": 0}},
                {"id": "n2", "position": {"x": 10, "y": 0}}
              ],
              "edges": [
                {
                  "id": "e1",
                  "startNodeId": "n1",
                  "endNodeId": "n2",
                  "centerlinePoints": [{"x": 0, "y": 0}, {"x": 10, "y": 0}],
                  "roadId": "road-1"
                }
              ],
              "roads": [
                {"id": "road-1", "name": "R1", "segmentIds": ["e1"]}
              ]
            }
            """;
        assertThrows(RoadNetworkFormatException.class, () -> RoadNetwork.fromJson(json));
    }

    @Test
    void clearGradeSeparationCleansElevatedFields() {
        RoadNetwork network = new RoadNetwork();
        RoadNode node = network.createNode(new Vec2d(5, 5));
        node.setGradeSeparated(true);
        node.setElevatedRoadId("road-a");
        node.setCrossingClearance(4.0);
        assertTrue(network.setNodeGradeSeparation(node.getId(), false, null, null));
        assertFalse(node.isGradeSeparated());
        assertNull(node.getElevatedRoadId());
        assertNull(node.getCrossingClearance());
    }

    @Test
    void splitRoadBeforeSegmentMovesTailToNewRoad() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("road-a");
        road.setWidth(7);
        RoadNode n1 = network.createNode(new Vec2d(0, 0));
        RoadNode n2 = network.createNode(new Vec2d(10, 0));
        RoadNode n3 = network.createNode(new Vec2d(20, 0));
        RoadNode n4 = network.createNode(new Vec2d(30, 0));
        RoadEdge edge1 = network.createEdge(n1.getId(), n2.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());
        RoadEdge edge2 = network.createEdge(n2.getId(), n3.getId(), List.of(new Vec2d(10, 0), new Vec2d(20, 0)), road.getId());
        RoadEdge edge3 = network.createEdge(n3.getId(), n4.getId(), List.of(new Vec2d(20, 0), new Vec2d(30, 0)), road.getId());

        List<String> order = RoadSegmentOrdering.orderedSegmentIds(network, road);
        assertEquals(3, order.size());
        String splitSegmentId = order.get(1);

        String newRoadId = network.splitRoadBeforeSegment(road.getId(), splitSegmentId);

        assertNotNull(newRoadId);
        assertEquals(
            order.subList(0, 1),
            RoadSegmentOrdering.orderedSegmentIds(network, network.getRoad(road.getId())));
        assertEquals(
            order.subList(1, order.size()),
            RoadSegmentOrdering.orderedSegmentIds(network, network.getRoad(newRoadId)));
        assertEquals(
            order.subList(1, order.size()),
            network.getRoad(newRoadId).getOrderedSegmentIds());
        assertEquals(7, network.getRoad(newRoadId).getWidth());
        assertTrue(network.validateInvariants().isValid());
    }

    @Test
    void splitRoadBeforeSegmentRejectsFirstSegment() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("road-a");
        RoadNode n1 = network.createNode(new Vec2d(0, 0));
        RoadNode n2 = network.createNode(new Vec2d(10, 0));
        RoadNode n3 = network.createNode(new Vec2d(20, 0));
        RoadEdge edge1 = network.createEdge(n1.getId(), n2.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());
        network.createEdge(n2.getId(), n3.getId(), List.of(new Vec2d(10, 0), new Vec2d(20, 0)), road.getId());

        List<String> order = RoadSegmentOrdering.orderedSegmentIds(network, road);
        assertNull(network.splitRoadBeforeSegment(road.getId(), order.getFirst()));
    }
}
