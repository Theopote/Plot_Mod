package com.plot.plugin.road.manager;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.centerline.CenterlineEditResult;
import com.plot.plugin.road.centerline.CenterlineEditStatus;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadNetworkMutationTransactionTest {

    private RoadNetworkManager manager;
    private RoadProjectStatus status;
    private final AtomicInteger changeNotifications = new AtomicInteger();

    @BeforeEach
    void setUp() {
        status = new RoadProjectStatus();
        manager = new RoadNetworkManager(new RoadSystemConfig("test"), status);
        manager.setOnNetworkChanged(kind -> changeNotifications.incrementAndGet());
    }

    @Test
    void pushHistoryIncrementsRevisionOnce() {
        long before = manager.getNetworkRevision();
        manager.pushHistory();
        assertEquals(before + 1, manager.getNetworkRevision());
        assertEquals(1, changeNotifications.get());
    }

    @Test
    void mutateNetworkIncrementsRevisionOnce() {
        RoadNetwork network = manager.getNetwork();
        Road road = network.createRoad("main");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(10, 0));
        network.createEdge(a.getId(), b.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        long before = manager.getNetworkRevision();
        manager.mutateNetwork(() -> network.getRoad(road.getId()).setName("renamed"));
        assertEquals(before + 1, manager.getNetworkRevision());
        assertEquals("renamed", network.getRoad(road.getId()).getName());
        assertEquals(1, changeNotifications.get());
    }

    @Test
    void splitUndoSnapshotAndCommitIncrementsRevisionOnce() {
        long before = manager.getNetworkRevision();
        manager.pushUndoSnapshot();
        assertEquals(before, manager.getNetworkRevision());
        manager.commitNetworkChange();
        assertEquals(before + 1, manager.getNetworkRevision());
        assertEquals(1, changeNotifications.get());
    }

    @Test
    void failedCenterlineEditPreservesRedoStack() {
        RoadNetwork network = manager.getNetwork();
        Road road = network.createRoad("main");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(10, 0));
        network.createEdge(a.getId(), b.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        manager.mutateNetwork(() -> network.getRoad(road.getId()).setName("first"));
        manager.undo();
        assertTrue(manager.canRedo());

        CenterlineEditResult result = manager.insertPiAtLocalDistance("missing-edge", 1.0);
        assertFalse(result.isSuccess());
        assertTrue(manager.canRedo(), "rejected edit must not clear redo");
    }

    @Test
    void failedCenterlineEditDoesNotCreateUndoFrame() {
        long before = manager.getNetworkRevision();
        CenterlineEditResult result = manager.insertPiAtLocalDistance("missing-edge", 1.0);
        assertFalse(result.isSuccess());
        assertEquals(CenterlineEditStatus.EDGE_NOT_FOUND, result.status());
        assertEquals(before, manager.getNetworkRevision());
        assertEquals(0, changeNotifications.get());
        assertFalse(manager.canUndo());
    }

    @Test
    void failedMaterializeDoesNotCreateUndoFrame() {
        RoadNetwork network = manager.getNetwork();
        Road road = network.createRoad("main");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(10, 0));
        network.createEdge(a.getId(), b.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        long before = manager.getNetworkRevision();
        CenterlineEditResult result = manager.materializeHorizontalAlignment(road);
        assertFalse(result.isSuccess());
        assertEquals(before, manager.getNetworkRevision());
        assertEquals(0, changeNotifications.get());
        assertFalse(manager.canUndo());
    }

    @Test
    void syncSegmentOrderNoOpDoesNotCreateUndoFrame() {
        RoadNetwork network = manager.getNetwork();
        Road road = network.createRoad("main");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(10, 0));
        network.createEdge(a.getId(), b.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        long before = manager.getNetworkRevision();
        assertFalse(manager.syncRoadSegmentOrder(road));
        assertEquals(before, manager.getNetworkRevision());
        assertEquals(0, changeNotifications.get());
        assertFalse(manager.canUndo());
    }

    @Test
    void smoothGradeNoOpDoesNotCreateUndoFrame() {
        RoadNetwork network = manager.getNetwork();
        Road road = network.createRoad("main");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(10, 0));
        network.createEdge(a.getId(), b.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        long before = manager.getNetworkRevision();
        assertFalse(manager.smoothRoadGrade(road));
        assertEquals(before, manager.getNetworkRevision());
        assertEquals(0, changeNotifications.get());
        assertFalse(manager.canUndo());
    }

    @Test
    void uniformElevationYDragCommitsSingleUndoFrame() {
        manager.setNetworkElevationMode(
            com.plot.plugin.road.model.NetworkElevationMode.UNIFORM_FLAT);
        changeNotifications.set(0);
        long before = manager.getNetworkRevision();
        assertEquals(64, manager.getNetwork().getUniformElevationY());

        manager.updateUniformElevationYDuringDrag(70);
        manager.updateUniformElevationYDuringDrag(72);
        manager.updateUniformElevationYDuringDrag(75);
        assertTrue(manager.hasUniformElevationYDrag());
        assertTrue(manager.hasPendingNetworkEdit());
        assertEquals(before, manager.getNetworkRevision());
        assertEquals(0, changeNotifications.get());
        assertEquals(75, manager.getNetwork().getUniformElevationY());

        manager.commitUniformElevationYDrag();
        assertFalse(manager.hasUniformElevationYDrag());
        assertFalse(manager.hasPendingNetworkEdit());
        assertEquals(before + 1, manager.getNetworkRevision());
        assertEquals(1, changeNotifications.get());
        assertTrue(manager.canUndo());

        manager.undo();
        assertEquals(64, manager.getNetwork().getUniformElevationY());
    }

    @Test
    void uniformElevationYDragRejectsWhenForeignPendingEditOwnsTransaction() {
        manager.setNetworkElevationMode(
            com.plot.plugin.road.model.NetworkElevationMode.UNIFORM_FLAT);
        manager.beginNetworkEdit();
        Road road = manager.getNetwork().createRoad("foreign");
        road.setName("draft");

        assertFalse(manager.updateUniformElevationYDuringDrag(75));
        assertFalse(manager.hasUniformElevationYDrag());
        assertTrue(manager.hasPendingNetworkEdit());
        assertEquals(64, manager.getNetwork().getUniformElevationY());

        long beforeCommit = manager.getNetworkRevision();
        manager.commitUniformElevationYDrag();
        assertEquals(beforeCommit, manager.getNetworkRevision());
        assertTrue(manager.hasPendingNetworkEdit());

        manager.finishNetworkEdit();
        assertFalse(manager.hasPendingNetworkEdit());
        assertEquals(64, manager.getNetwork().getUniformElevationY());
        assertEquals("draft", manager.getNetwork().getRoad("foreign").getName());

        assertTrue(manager.updateUniformElevationYDuringDrag(75));
        assertTrue(manager.hasUniformElevationYDrag());
        manager.commitUniformElevationYDrag();
        assertEquals(75, manager.getNetwork().getUniformElevationY());
    }

    @Test
    void modeSwitchDuringUniformElevationDragDiscardsPendingY() {
        manager.setNetworkElevationMode(
            com.plot.plugin.road.model.NetworkElevationMode.UNIFORM_FLAT);
        manager.updateUniformElevationYDuringDrag(75);
        assertTrue(manager.hasUniformElevationYDrag());
        assertEquals(75, manager.getNetwork().getUniformElevationY());

        manager.setNetworkElevationMode(
            com.plot.plugin.road.model.NetworkElevationMode.PER_ROAD);
        assertFalse(manager.hasUniformElevationYDrag());
        assertFalse(manager.hasPendingNetworkEdit());
        assertEquals(64, manager.getNetwork().getUniformElevationY());
        assertEquals(
            com.plot.plugin.road.model.NetworkElevationMode.PER_ROAD,
            manager.getNetwork().getElevationMode());
    }

    @Test
    void setNetworkDuringUniformElevationDragAbandonsStagedTransaction() {
        manager.setNetworkElevationMode(
            com.plot.plugin.road.model.NetworkElevationMode.UNIFORM_FLAT);
        manager.updateUniformElevationYDuringDrag(75);
        assertTrue(manager.hasUniformElevationYDrag());

        RoadNetwork replacement = new RoadNetwork();
        replacement.setElevationMode(
            com.plot.plugin.road.model.NetworkElevationMode.UNIFORM_FLAT);
        replacement.setUniformElevationY(80);
        manager.setNetwork(replacement);

        assertFalse(manager.hasUniformElevationYDrag());
        assertFalse(manager.hasPendingNetworkEdit());
        assertEquals(80, manager.getNetwork().getUniformElevationY());
        assertSame(replacement, manager.getNetwork());
    }

    @Test
    void uniformFlatModeAndYRoundTripThroughUndoAndJson() throws Exception {
        manager.setNetworkElevationMode(
            com.plot.plugin.road.model.NetworkElevationMode.UNIFORM_FLAT);
        manager.setUniformElevationY(72);
        assertEquals(
            com.plot.plugin.road.model.NetworkElevationMode.UNIFORM_FLAT,
            manager.getNetwork().getElevationMode());
        assertEquals(72, manager.getNetwork().getUniformElevationY());

        String json = manager.getNetwork().toJson();
        RoadNetwork restored = RoadNetwork.fromJson(json);
        assertEquals(
            com.plot.plugin.road.model.NetworkElevationMode.UNIFORM_FLAT,
            restored.getElevationMode());
        assertEquals(72, restored.getUniformElevationY());

        manager.undo();
        assertEquals(64, manager.getNetwork().getUniformElevationY());
        manager.undo();
        assertEquals(
            com.plot.plugin.road.model.NetworkElevationMode.PER_ROAD,
            manager.getNetwork().getElevationMode());
        manager.redo();
        assertEquals(
            com.plot.plugin.road.model.NetworkElevationMode.UNIFORM_FLAT,
            manager.getNetwork().getElevationMode());
        manager.redo();
        assertEquals(72, manager.getNetwork().getUniformElevationY());
    }

    @Test
    void reconcileIntersectionsIncrementsRevisionOnlyWhenRegistryChanges() {
        RoadNetwork network = manager.getNetwork();
        Road roadA = network.createRoad("road-a");
        Road roadB = network.createRoad("road-b");
        RoadNode a1 = network.createNode(new Vec2d(0, 5));
        RoadNode a2 = network.createNode(new Vec2d(10, 5));
        RoadNode b1 = network.createNode(new Vec2d(5, 0));
        RoadNode b2 = network.createNode(new Vec2d(5, 10));
        network.createEdge(
            a1.getId(), a2.getId(), List.of(new Vec2d(0, 5), new Vec2d(10, 5)), roadA.getId());
        network.createEdge(
            b1.getId(), b2.getId(), List.of(new Vec2d(5, 0), new Vec2d(5, 10)), roadB.getId());

        long before = manager.getNetworkRevision();
        manager.reconcileIntersections();
        assertEquals(before + 1, manager.getNetworkRevision());
        assertEquals(1, changeNotifications.get());
        assertEquals(1, network.getCrossings().size());

        long afterFirst = manager.getNetworkRevision();
        manager.reconcileIntersections();
        assertEquals(afterFirst, manager.getNetworkRevision());
        assertEquals(1, changeNotifications.get());
        assertTrue(manager.canUndo());
    }

    @Test
    void nestedEditAndUndoCannotReplacePendingSnapshot() {
        manager.beginNetworkEdit();
        manager.getNetwork().createRoad("draft");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
            () -> manager.mutateNetwork(() -> {}));
        manager.undo();
        assertTrue(manager.hasPendingNetworkEdit());
        assertTrue(manager.getNetwork().getRoad("draft") != null);
        manager.cancelPendingNetworkEdit();
        assertTrue(manager.getNetwork().getRoad("draft") == null);
    }

    @Test
    void nestedUserActionsRejectWithWarningAndPreservePendingEdit() {
        RoadNetwork network = manager.getNetwork();
        Road road = network.createRoad("main");
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(10, 0));
        var edge = network.createEdge(
            a.getId(), b.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), road.getId());

        manager.beginNetworkEdit();
        road.setName("editing-in-progress");

        manager.undo();
        assertTrue(status.get().contains("已拒绝嵌套操作"));
        assertTrue(manager.hasPendingNetworkEdit());

        manager.redo();
        assertTrue(status.get().contains("已拒绝嵌套操作"));
        assertTrue(manager.hasPendingNetworkEdit());

        manager.pushHistory();
        assertTrue(status.get().contains("已拒绝嵌套操作"));
        assertTrue(manager.hasPendingNetworkEdit());

        CenterlineEditResult split = manager.splitEdgeAtLocalDistance(edge.getId(), 5.0);
        assertFalse(split.isSuccess());
        assertEquals(CenterlineEditStatus.EDIT_IN_PROGRESS, split.status());
        assertTrue(manager.hasPendingNetworkEdit());

        CenterlineEditResult merge = manager.mergeSegmentsAtNode(b.getId());
        assertFalse(merge.isSuccess());
        assertEquals(CenterlineEditStatus.EDIT_IN_PROGRESS, merge.status());
        assertTrue(manager.hasPendingNetworkEdit());

        // Pending edit remains intact and can still be committed cleanly.
        manager.finishNetworkEdit();
        assertFalse(manager.hasPendingNetworkEdit());
        assertEquals("editing-in-progress", manager.getNetwork().getRoad(road.getId()).getName());
    }

    @Test
    void commitWithoutStagedEditPreservesRedoStack() {
        RoadNetwork network = manager.getNetwork();
        Road road = network.createRoad("main");
        manager.mutateNetwork(() -> network.getRoad(road.getId()).setName("v1"));
        manager.undo();
        assertTrue(manager.canRedo());

        // Committing when no staged snapshot exists must not wipe redo stack (M-18).
        manager.commitNetworkChange();
        assertTrue(manager.canRedo(), "commit without staged snapshot must preserve redo stack");
    }
}
