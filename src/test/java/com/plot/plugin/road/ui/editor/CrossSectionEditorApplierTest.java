package com.plot.plugin.road.ui.editor;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.manager.RoadNetworkManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrossSectionEditorApplierTest {

    private RoadNetworkManager manager;
    private RoadNetwork live;
    private RoadSystemConfig config;
    private String roadId;

    @BeforeEach
    void setUp() {
        manager = new RoadNetworkManager(new RoadSystemConfig("test"), new RoadProjectStatus());
        live = manager.getNetwork();
        config = manager.getConfig();
        Road road = live.createRoad("main");
        roadId = road.getId();
        road.setWidth(10);
        RoadNode a = live.createNode(new Vec2d(0, 0));
        RoadNode b = live.createNode(new Vec2d(10, 0));
        live.createEdge(a.getId(), b.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), roadId);
    }

    @Test
    void hasChangesDetectsCrossSectionEdits() {
        RoadNetwork openSnapshot = live.snapshot();
        RoadNetwork working = openSnapshot.snapshot();
        assertFalse(CrossSectionEditorApplier.hasChanges(openSnapshot, working, roadId, config));

        working.getRoad(roadId).setWidth(14);
        assertTrue(CrossSectionEditorApplier.hasChanges(openSnapshot, working, roadId, config));
    }

    @Test
    void applyToLiveCopiesCrossSectionFields() {
        RoadNetwork openSnapshot = live.snapshot();
        RoadNetwork working = openSnapshot.snapshot();
        working.getRoad(roadId).setLaneCount(3);
        working.getRoad(roadId).setWidth(16);

        CrossSectionEditorApplier.applyToLive(live, working, roadId, config);

        assertEquals(16, live.getRoad(roadId).getWidth());
        assertEquals(3, live.getRoad(roadId).getLaneCount());
    }

    @Test
    void applyToLiveClearsStaleSingleStationZeroVariableOverride() {
        Road road = live.getRoad(roadId);
        var overrideSection = road.getCrossSection().copy();
        overrideSection.getCarriageway().setLaneCount(3);
        overrideSection.getCarriageway().syncLaneCount(3);
        var vcs = new com.plot.plugin.road.model.section.RoadVariableCrossSections();
        vcs.addStation(new com.plot.plugin.road.model.section.StationCrossSection(0.0, overrideSection));
        road.setVariableCrossSections(vcs);

        RoadNetwork working = live.snapshot();
        working.getRoad(roadId).setLaneCount(2);

        CrossSectionEditorApplier.applyToLive(live, working, roadId, config);

        assertEquals(2, live.getRoad(roadId).getLaneCount());
        assertTrue(live.getRoad(roadId).getVariableCrossSections() == null
            || live.getRoad(roadId).getVariableCrossSections().isEmpty());
        assertEquals(2, com.plot.plugin.road.model.section.VariableCrossSectionResolver
            .resolve(live, live.getRoad(roadId), 5.0, config).laneCount);
    }

    @Test
    void materialMixCopyIsolationPreventsDraftAndSnapshotAliasing() {
        Road road = live.getRoad(roadId);
        var originalMix = new com.plot.core.material.MaterialMix("minecraft:stone", null, 0f);
        road.setMaterial(originalMix);

        // 1) Snapshot / RoadCrossSection.copy() must not alias MaterialMix
        RoadNetwork snap = live.snapshot();
        snap.getRoad(roadId).getMaterial().setPrimaryMaterial("minecraft:oak_planks");
        assertEquals("minecraft:stone", road.getMaterial().getPrimaryMaterial(),
            "mutating snapshot MaterialMix must not mutate live road");

        // 2) CrossSectionDraft must not alias live road MaterialMix before apply
        var draft = com.plot.plugin.road.model.section.CrossSectionDraft.fromRoad(road, config);
        draft.material().setPrimaryMaterial("minecraft:cobblestone");
        assertEquals("minecraft:stone", road.getMaterial().getPrimaryMaterial(),
            "mutating unapplied draft MaterialMix must not mutate live road");
    }
}
