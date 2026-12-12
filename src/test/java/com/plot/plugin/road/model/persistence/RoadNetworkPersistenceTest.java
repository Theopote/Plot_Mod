package com.plot.plugin.road.model.persistence;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadNetworkPersistenceTest {

    @TempDir
    Path tempDir;

    @Test
    void facadeRoundTripMatchesDirectJson() throws Exception {
        RoadNetwork network = sampleNetwork();
        String viaFacade = RoadNetworkPersistence.serialize(network);
        String direct = network.toJson();
        assertEquals(direct, viaFacade);

        RoadNetwork restored = RoadNetworkPersistence.deserialize(viaFacade);
        assertEquals(network.getEdges().size(), restored.getEdges().size());
        assertTrue(restored.validateInvariants().isValid());
    }

    @Test
    void facadeSnapshotIsolatedFromLiveNetwork() {
        RoadNetwork network = sampleNetwork();
        RoadNetwork snapshot = RoadNetworkPersistence.snapshot(network);

        network.getRoads().values().iterator().next().setName("mutated");
        assertNotEquals(
            network.getRoads().values().iterator().next().getName(),
            snapshot.getRoads().values().iterator().next().getName());
    }

    @Test
    void facadeSaveLoadPreservesContent() throws Exception {
        RoadNetwork network = sampleNetwork();
        Path file = tempDir.resolve("network.json");

        RoadNetworkPersistence.save(network, file);
        RoadNetwork loaded = RoadNetworkPersistence.load(file);

        assertEquals(network.getEdges().size(), loaded.getEdges().size());
        assertEquals(network.getNodes().size(), loaded.getNodes().size());
        assertTrue(loaded.validateInvariants().isValid());
    }

    @Test
    void serializeIncludesSchemaVersion() {
        RoadNetwork network = sampleNetwork();
        String json = RoadNetworkPersistence.serialize(network);
        assertTrue(json.contains("\"schemaVersion\": " + RoadNetwork.CURRENT_SCHEMA_VERSION));
    }

    @Test
    void legacyJsonWithoutSchemaVersionLoads() throws Exception {
        String legacy = """
            {
              "nodes": [],
              "edges": [],
              "roads": []
            }
            """;
        RoadNetwork loaded = RoadNetworkPersistence.deserialize(legacy);
        assertTrue(loaded.getEdges().isEmpty());
        assertTrue(loaded.validateInvariants().isValid());
    }

    @Test
    void legacyPreV2EditedGeometrySignatureHealsOnLoadWhileTamperedV2StaysInvalid() throws Exception {
        RoadNetwork network = sampleNetwork();
        Road road = network.getRoads().values().iterator().next();
        road.setVerticalMode(com.plot.plugin.road.vertical.RoadVerticalMode.FIT_TERRAIN);
        road.setProfileSource(com.plot.plugin.road.vertical.ProfileSource.EDITED);
        road.setVerticalAlignment(new com.plot.plugin.road.vertical.RoadVerticalAlignment(List.of(
            com.plot.plugin.road.vertical.PointOfVerticalIntersection.of(0.0, 64.0),
            com.plot.plugin.road.vertical.PointOfVerticalIntersection.of(20.0, 68.0))));
        com.plot.plugin.road.vertical.ResolvedProfileAuthority.markEditedProfileConfirmed(network, road);

        // 1) Round-trip v2 JSON preserves valid EDITED authority deterministically
        String v2Json = RoadNetworkPersistence.serialize(network);
        RoadNetwork restoredV2 = RoadNetworkPersistence.deserialize(v2Json);
        Road restoredV2Road = restoredV2.getRoad(road.getId());
        assertTrue(com.plot.plugin.road.vertical.ResolvedProfileAuthority.hasValidEditedProfile(
            restoredV2, restoredV2Road));

        // 2) Pre-v2 JSON (no editedGeometrySignatureVersion, old JVM Enum.hashCode() offset) heals on load
        String legacyPreV2Json = v2Json
            .replaceAll("\"editedGeometrySignature\":\\s*-?\\d+", "\"editedGeometrySignature\": 123456789")
            .replaceAll(",?\\s*\"editedGeometrySignatureVersion\":\\s*2", "");
        RoadNetwork healedLegacy = RoadNetworkPersistence.deserialize(legacyPreV2Json);
        Road healedRoad = healedLegacy.getRoad(road.getId());
        assertTrue(com.plot.plugin.road.vertical.ResolvedProfileAuthority.hasValidEditedProfile(
            healedLegacy, healedRoad));

        // 3) Post-v2 JSON with mismatched signature must NOT silently heal
        String tamperedV2Json = v2Json
            .replaceAll("\"editedGeometrySignature\":\\s*-?\\d+", "\"editedGeometrySignature\": 999001");
        RoadNetwork tampered = RoadNetworkPersistence.deserialize(tamperedV2Json);
        Road tamperedRoad = tampered.getRoad(road.getId());
        org.junit.jupiter.api.Assertions.assertFalse(
            com.plot.plugin.road.vertical.ResolvedProfileAuthority.hasValidEditedProfile(tampered, tamperedRoad));
    }

    private static RoadNetwork sampleNetwork() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("persist");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(20, 0));
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        return network;
    }
}
