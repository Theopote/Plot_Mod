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
    void migratesMissingSchemaVersionAndLegacySourceRoadIdWithWarnings() throws Exception {
        String legacy = """
            {
              "nodes": [
                {"id": "n1", "position": {"x": 0.0, "y": 0.0}},
                {"id": "n2", "position": {"x": 20.0, "y": 0.0}}
              ],
              "edges": [
                {
                  "id": "e1",
                  "startNodeId": "n1",
                  "endNodeId": "n2",
                  "sourceRoadId": "r1",
                  "centerlinePoints": [{"x": 0.0, "y": 0.0}, {"x": 20.0, "y": 0.0}]
                }
              ],
              "roads": [
                {"id": "r1", "name": "legacy-road", "segmentIds": ["e1"]}
              ]
            }
            """;
        RoadNetwork migrated = RoadNetworkPersistence.deserialize(legacy);
        assertEquals("r1", migrated.getEdge("e1").getRoadId());
        assertTrue(migrated.getLoadMigrationWarnings().stream().anyMatch(w -> w.contains("schema=0")));
        assertTrue(migrated.getLoadMigrationWarnings().stream().anyMatch(w -> w.contains("sourceRoadId")));
        assertTrue(RoadNetworkPersistence.serialize(migrated)
            .contains("\"schemaVersion\": " + RoadNetwork.CURRENT_SCHEMA_VERSION));

        String future = """
            {
              "schemaVersion": 99,
              "nodes": [],
              "edges": [],
              "roads": []
            }
            """;
        org.junit.jupiter.api.Assertions.assertThrows(
            com.plot.plugin.road.model.RoadNetworkFormatException.class,
            () -> RoadNetworkPersistence.deserialize(future));
    }

    @Test
    void onlyCurrentMatchingGeometrySignatureIsTrusted() throws Exception {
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

        // 2) Unversioned signatures must never be auto-confirmed on load, and MUST emit a migration warning (R2-05)
        String legacyPreV2Json = v2Json
            .replaceAll("\"editedGeometrySignature\":\\s*-?\\d+", "\"editedGeometrySignature\": 123456789")
            .replaceAll(",?\\s*\"editedGeometrySignatureVersion\":\\s*2", "");
        RoadNetwork unsignedNetwork = RoadNetworkPersistence.deserialize(legacyPreV2Json);
        Road unsignedRoad = unsignedNetwork.getRoad(road.getId());
        org.junit.jupiter.api.Assertions.assertFalse(com.plot.plugin.road.vertical.ResolvedProfileAuthority.hasValidEditedProfile(
            unsignedNetwork, unsignedRoad));
        assertTrue(unsignedNetwork.getLoadMigrationWarnings().stream().anyMatch(w -> w.contains("旧版纵断面签名")));
        assertTrue(unsignedRoad.getVerticalAlignment() != null && unsignedRoad.getVerticalAlignment().pviCount() == 2);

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
