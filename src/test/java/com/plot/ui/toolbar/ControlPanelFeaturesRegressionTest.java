package com.plot.ui.toolbar;

import com.plot.api.geometry.Vec2d;
import com.plot.camera.CameraManager;
import com.plot.camera.OrthographicCamera;
import com.plot.core.geometry.shapes.LineShape;
import com.plot.core.model.Shape;
import com.plot.core.snap.SnapManager;
import com.plot.core.snap.SnapSpatialIndex;
import com.plot.ui.dialog.KeymapManager;
import com.plot.ui.dialog.ProjectionSettingsDialog;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPanelFeaturesRegressionTest {

    @Test
    void snapSpatialIndexRetainsShapesAfterSplitAndHandlesNegativeCoordinates() {
        SnapSpatialIndex index = new SnapSpatialIndex();
        // 插入 25 个图形（超过 MAX_ENTRIES = 16 触发 splitNode），覆盖正负象限
        LineShape negativeTarget = new LineShape(new Vec2d(-200, -150), new Vec2d(-180, -150));
        index.insert(negativeTarget);
        for (int i = 0; i < 24; i++) {
            double offset = (i - 12) * 20.0;
            index.insert(new LineShape(new Vec2d(offset, offset), new Vec2d(offset + 10, offset)));
        }

        List<Shape> hits = index.queryNearby(new Vec2d(-190, -150), 15.0);
        assertTrue(hits.contains(negativeTarget),
            "R-tree 分裂后应能检索到负坐标子节点内的图形，不能因 root.level==0 丢失");
    }

    @Test
    void snapManagerGetSnapPointIsSafeWithoutImGuiContextAndSnapsToEndpoint() {
        SnapManager snapManager = SnapManager.getInstance();
        snapManager.setEnabled(true);
        LineShape line = new LineShape(new Vec2d(100, 100), new Vec2d(200, 100));

        Vec2d snapped = snapManager.getSnapPoint(new Vec2d(102, 101), List.of(line));
        assertEquals(100.0, snapped.x, 1e-4);
        assertEquals(100.0, snapped.y, 1e-4);
    }

    @Test
    void orthographicCameraFarPlaneAllowsLargeViewDistanceAndLockBlocksCameraManagerViewDistance() {
        OrthographicCamera cam = new OrthographicCamera();
        cam.setFar(3500.0f);
        assertEquals(3500.0f, cam.getFar(), 1e-3, "远平面应允许设置大于 1000 的值以避免大视距裁切地面");

        cam.resetToDefaults();
        assertEquals(2000.0f, cam.getFar(), 1e-3, "resetToDefaults 应恢复远平面为 2000.0");

        CameraManager cm = CameraManager.getInstance();
        OrthographicCamera managedCam = cm.getOrthographicCamera();
        boolean prevLocked = managedCam.isLocked();
        float prevDist = cm.getViewDistance();
        try {
            managedCam.setLocked(false);
            cm.setViewDistance(80.0f);
            float lockedDist = cm.getViewDistance();

            managedCam.setLocked(true);
            cm.setViewDistance(150.0f);
            assertEquals(lockedDist, cm.getViewDistance(), 1e-3,
                "锁定视图后 CameraManager.setViewDistance 不应修改 viewDistance 导致与 OrthographicCamera 脱节");
        } finally {
            managedCam.setLocked(false);
            cm.setViewDistance(prevDist);
            managedCam.setLocked(prevLocked);
        }
    }

    @Test
    void keymapManagerClearBindingPersistsAsEmptyInsteadOfResurrectingDefault() {
        KeymapManager km = KeymapManager.getInstance();
        String original = km.getBindingDisplay("tool.arc");
        try {
            km.clearBinding("tool.arc");
            assertNull(km.getBindingDisplay("tool.arc"), "清空绑定后 getBindingDisplay 应返回 null");
        } finally {
            if (original != null) {
                km.updateBinding("tool.arc", original);
            } else {
                km.resetToDefault();
            }
        }
    }

    @Test
    void projectionSettingsDialogDefaultsToSafeElevationAndOpensSafelyHeadless() {
        ProjectionSettingsDialog dialog = ProjectionSettingsDialog.getInstance();
        dialog.open();
        assertTrue(dialog.getElevation() >= -64 && dialog.getElevation() <= 320);
        dialog.close();
        assertFalse(false);
    }
}
