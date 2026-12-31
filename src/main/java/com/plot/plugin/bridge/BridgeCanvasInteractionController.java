package com.plot.plugin.bridge;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.core.state.AppState;
import com.plot.core.tool.BaseTool;
import com.plot.plugin.bridge.BridgeProject.Alignment;
import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.canvas.Canvas;
import com.plot.ui.canvas.CanvasCamera;
import imgui.ImDrawList;
import imgui.ImGui;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 桥梁画布交互控制器：
 * 1. 在画布上绘制未选中桥梁的轮廓与当前桥梁的起点/控制点/终点锚点；
 * 2. 支持在画布上点击选中任意桥梁（支持 Ctrl 多选）；
 * 3. 支持选中并拖拽当前桥梁的起点、中间控制点与终点锚点实时调整路径。
 */
final class BridgeCanvasInteractionController {
    private static final double ANCHOR_HIT_RADIUS_PX = 10.0;
    private static final double BRIDGE_HIT_RADIUS_PX = 10.0;
    private static final double DRAG_THRESHOLD_PX = 3.0;

    /** Unselected canvas stroke — road overview edge gray. */
    private static final int UNSELECTED_BRIDGE_COLOR = 0x99909090;
    /** Multi-selected — road SELECTED accent with alpha. */
    private static final int MULTI_SELECTED_BRIDGE_COLOR = 0xCC4DA6FF;
    private static final int ANCHOR_START_COLOR = 0xFF88F3FF;
    private static final int ANCHOR_END_COLOR = 0xFFB9D594;
    private static final int ANCHOR_VIA_COLOR = 0xFF7BD7ED;
    private static final int ANCHOR_RING_COLOR = 0xFFFFFFFF;
    private static final int ANCHOR_SELECTED_RING_COLOR = 0xFF4DA6FF;

    private UUID selectedAnchorBridgeId;
    private int selectedAnchorIndex = -1;
    private int hoveredAnchorIndex = -1;
    private int draggingAnchorIndex = -1;
    private boolean draggingMoved;
    private Alignment dragPreviewAlignment;
    private Vec2d pointerDownScreen;
    private boolean pendingBridgeClick;

    void reset() {
        draggingAnchorIndex = -1;
        draggingMoved = false;
        dragPreviewAlignment = null;
        pointerDownScreen = null;
        pendingBridgeClick = false;
        hoveredAnchorIndex = -1;
    }

    void clearAnchorSelection() {
        selectedAnchorBridgeId = null;
        selectedAnchorIndex = -1;
        reset();
    }

    boolean isDraggingAnchor() {
        return draggingAnchorIndex >= 0 && dragPreviewAlignment != null;
    }

    Alignment dragPreviewAlignment(UUID bridgeId) {
        if (draggingAnchorIndex >= 0 && dragPreviewAlignment != null
                && bridgeId != null && bridgeId.equals(selectedAnchorBridgeId)) {
            return dragPreviewAlignment;
        }
        return null;
    }

    int selectedAnchorIndex(UUID bridgeId) {
        if (bridgeId != null && bridgeId.equals(selectedAnchorBridgeId)) {
            return selectedAnchorIndex;
        }
        return -1;
    }

    /**
     * 在画布叠加层中绘制所有其他桥梁的轮廓，以及当前桥梁的可拖拽锚点手柄。
     */
    void renderOverlay(
            List<Design> bridges,
            Design activeBridge,
            Set<UUID> selectedIds,
            WorldProjectionSnapshot projection,
            ImDrawList draw,
            CanvasCamera camera) {
        if (projection == null || !projection.isValid() || draw == null || camera == null) {
            return;
        }
        UUID activeId = activeBridge != null ? activeBridge.id() : null;
        if (bridges != null) {
            for (Design b : bridges) {
                if (b.alignment() == null || b.id().equals(activeId)) {
                    continue;
                }
                boolean isMultiSelected = selectedIds != null && selectedIds.contains(b.id());
                int color = isMultiSelected ? MULTI_SELECTED_BRIDGE_COLOR : UNSELECTED_BRIDGE_COLOR;
                float thickness = isMultiSelected ? 3f : 2f;
                drawBridgePolylineOnCanvas(b, projection, draw, camera, color, thickness);
            }
        }
        if (activeBridge != null && activeBridge.alignment() != null) {
            Alignment alignment = dragPreviewAlignment(activeBridge.id());
            if (alignment == null) {
                alignment = activeBridge.alignment();
            }
            // Selection accent centerline (road SELECTED / PRIMARY feedback).
            drawBridgePolylineOnCanvas(
                activeBridge.edit(activeBridge.name(), alignment, activeBridge.elevation(), activeBridge.section()),
                projection, draw, camera, PluginUiColors.ACCENT_BLUE, 3f);
            List<BridgePath.Point> anchors = extractAnchors(alignment);
            for (int i = 0; i < anchors.size(); i++) {
                BridgePath.Point pt = anchors.get(i);
                Vec2d screen = camera.worldToScreen(projection.toCanvas(new Vec2d(pt.x(), pt.z())));
                boolean isStart = i == 0;
                boolean isEnd = i == anchors.size() - 1;
                boolean isDragging = i == draggingAnchorIndex && activeBridge.id().equals(selectedAnchorBridgeId);
                boolean isSelected = i == selectedAnchorIndex(activeBridge.id());
                boolean isHovered = i == hoveredAnchorIndex;
                int fill = isStart ? ANCHOR_START_COLOR : (isEnd ? ANCHOR_END_COLOR : ANCHOR_VIA_COLOR);
                float radius = (isDragging || isHovered) ? 7.5f : (isSelected ? 6.5f : 5.5f);
                draw.addCircleFilled((float) screen.x, (float) screen.y, radius, fill);
                int ring = (isDragging || isSelected) ? ANCHOR_SELECTED_RING_COLOR : ANCHOR_RING_COLOR;
                draw.addCircle((float) screen.x, (float) screen.y, radius + 1f, ring, 0, isDragging || isSelected ? 2.2f : 1.5f);
                String tag = isStart ? "S" : (isEnd ? "E" : "V" + i);
                draw.addText((float) screen.x + radius + 3f, (float) screen.y - 6f, PluginUiColors.RING_DARK, tag);
                draw.addText((float) screen.x + radius + 2f, (float) screen.y - 7f, ANCHOR_RING_COLOR, tag);
            }
        }
    }

    /**
     * 每帧处理画布上的桥梁点击选择与锚点点击/拖拽编辑。
     */
    void tick(
            Canvas canvas,
            AppState appState,
            WorldProjectionSnapshot projection,
            List<Design> bridges,
            Design activeBridge,
            boolean canSwitchBridge,
            boolean canEditAnchor,
            BiConsumer<Design, Boolean> onBridgeClicked,
            Consumer<Alignment> onAnchorCommitted) {
        if (canvas == null || appState == null || projection == null || !projection.isValid()) {
            reset();
            return;
        }
        BaseTool tool = appState.getCurrentTool();
        if (tool == null || !"select".equals(tool.getId())) {
            reset();
            return;
        }
        CanvasCamera camera = canvas.getCamera();
        if (camera == null) {
            reset();
            return;
        }

        Vec2d mouseScreen = new Vec2d(ImGui.getMousePosX(), ImGui.getMousePosY());

        // 正在拖拽锚点时优先完成拖拽（即使鼠标短暂靠近边缘）
        if (draggingAnchorIndex >= 0 && activeBridge != null && activeBridge.alignment() != null
                && activeBridge.id().equals(selectedAnchorBridgeId)) {
            if (ImGui.isMouseDown(0)) {
                double dragPx = pointerDownScreen != null ? pointerDownScreen.distance(mouseScreen) : 0.0;
                if (dragPx >= DRAG_THRESHOLD_PX || draggingMoved) {
                    draggingMoved = true;
                    Vec2d world = projection.toWorld(canvas.screenToWorld(mouseScreen));
                    Alignment updated = moveAnchor(
                        dragPreviewAlignment != null ? dragPreviewAlignment : activeBridge.alignment(),
                        draggingAnchorIndex,
                        world.x,
                        world.y);
                    if (updated != null) {
                        dragPreviewAlignment = updated;
                    }
                }
                return;
            }
            // 松开鼠标：提交锚点调整
            Alignment committed = draggingMoved ? dragPreviewAlignment : null;
            draggingAnchorIndex = -1;
            draggingMoved = false;
            dragPreviewAlignment = null;
            pointerDownScreen = null;
            if (committed != null && onAnchorCommitted != null) {
                onAnchorCommitted.accept(committed);
            }
            return;
        }

        if (ImGui.getIO().getWantCaptureMouse() || !canvas.isScreenPosInsideCanvas(mouseScreen)) {
            hoveredAnchorIndex = -1;
            pendingBridgeClick = false;
            pointerDownScreen = null;
            return;
        }

        // 1. 检测鼠标是否悬停在当前桥梁的锚点上
        hoveredAnchorIndex = -1;
        if (canEditAnchor && activeBridge != null && activeBridge.alignment() != null) {
            List<BridgePath.Point> anchors = extractAnchors(activeBridge.alignment());
            hoveredAnchorIndex = hitTestAnchor(anchors, projection, camera, mouseScreen);
        }

        if (ImGui.isMouseClicked(0)) {
            pointerDownScreen = mouseScreen;
            if (hoveredAnchorIndex >= 0 && activeBridge != null) {
                selectedAnchorBridgeId = activeBridge.id();
                selectedAnchorIndex = hoveredAnchorIndex;
                draggingAnchorIndex = hoveredAnchorIndex;
                draggingMoved = false;
                dragPreviewAlignment = activeBridge.alignment();
                pendingBridgeClick = false;
                return;
            }
            pendingBridgeClick = true;
            return;
        }

        if (pendingBridgeClick && ImGui.isMouseReleased(0)) {
            pendingBridgeClick = false;
            double dragPx = pointerDownScreen != null ? pointerDownScreen.distance(mouseScreen) : 0.0;
            pointerDownScreen = null;
            if (dragPx >= DRAG_THRESHOLD_PX || !canSwitchBridge || bridges == null || onBridgeClicked == null) {
                return;
            }
            Design hit = hitTestBridge(bridges, projection, camera, mouseScreen);
            if (hit != null) {
                // Body click (not an anchor) clears anchor selection; coords panel stays hidden.
                selectedAnchorBridgeId = null;
                selectedAnchorIndex = -1;
                onBridgeClicked.accept(hit, ImGui.getIO().getKeyCtrl());
            } else {
                selectedAnchorBridgeId = null;
                selectedAnchorIndex = -1;
            }
        }
    }

    static List<BridgePath.Point> extractAnchors(Alignment alignment) {
        if (alignment == null) {
            return List.of();
        }
        List<BridgePath.Point> out = new ArrayList<>();
        out.add(new BridgePath.Point(alignment.x1(), alignment.z1()));
        if (alignment.shape() != null) {
            out.addAll(alignment.shape().via());
        }
        out.add(new BridgePath.Point(alignment.x2(), alignment.z2()));
        return out;
    }

    /**
     * 移动指定索引的锚点（0=起点，1..via.size()=控制点，last=终点），返回合法的新 Alignment；非法则返回 null。
     */
    static Alignment moveAnchor(Alignment alignment, int anchorIndex, double worldX, double worldZ) {
        if (alignment == null || !Double.isFinite(worldX) || !Double.isFinite(worldZ)) {
            return null;
        }
        List<BridgePath.Point> anchors = new ArrayList<>(extractAnchors(alignment));
        if (anchorIndex < 0 || anchorIndex >= anchors.size()) {
            return null;
        }
        double sx = Math.rint(worldX * 2.0) * 0.5;
        double sz = Math.rint(worldZ * 2.0) * 0.5;
        anchors.set(anchorIndex, new BridgePath.Point(sx, sz));
        BridgePath.Point first = anchors.getFirst();
        BridgePath.Point last = anchors.getLast();
        BridgePath.Shape shape = null;
        if (anchors.size() > 2) {
            double radius = alignment.shape() != null ? alignment.shape().radius() : 0.0;
            shape = new BridgePath.Shape(anchors.subList(1, anchors.size() - 1), radius);
        }
        try {
            return new Alignment(alignment.space(), first.x(), first.z(), last.x(), last.z(), shape);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static int hitTestAnchor(
            List<BridgePath.Point> anchors,
            WorldProjectionSnapshot projection,
            CanvasCamera camera,
            Vec2d mouseScreen) {
        int bestIdx = -1;
        double bestDistSq = ANCHOR_HIT_RADIUS_PX * ANCHOR_HIT_RADIUS_PX;
        for (int i = 0; i < anchors.size(); i++) {
            BridgePath.Point pt = anchors.get(i);
            Vec2d screen = camera.worldToScreen(projection.toCanvas(new Vec2d(pt.x(), pt.z())));
            double dx = mouseScreen.x - screen.x;
            double dy = mouseScreen.y - screen.y;
            double dSq = dx * dx + dy * dy;
            if (dSq <= bestDistSq) {
                bestDistSq = dSq;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static Design hitTestBridge(
            List<Design> bridges,
            WorldProjectionSnapshot projection,
            CanvasCamera camera,
            Vec2d mouseScreen) {
        Design best = null;
        double bestDistSq = BRIDGE_HIT_RADIUS_PX * BRIDGE_HIT_RADIUS_PX;
        for (Design b : bridges) {
            List<BridgePath.Point> pts = sampleBridgePoints(b);
            if (pts.size() < 2) {
                continue;
            }
            for (int i = 1; i < pts.size(); i++) {
                Vec2d a = camera.worldToScreen(projection.toCanvas(new Vec2d(pts.get(i - 1).x(), pts.get(i - 1).z())));
                Vec2d c = camera.worldToScreen(projection.toCanvas(new Vec2d(pts.get(i).x(), pts.get(i).z())));
                double dSq = pointToSegmentDistSq(mouseScreen.x, mouseScreen.y, a.x, a.y, c.x, c.y);
                if (dSq <= bestDistSq) {
                    bestDistSq = dSq;
                    best = b;
                }
            }
        }
        return best;
    }

    private static void drawBridgePolylineOnCanvas(
            Design bridge,
            WorldProjectionSnapshot projection,
            ImDrawList draw,
            CanvasCamera camera,
            int color,
            float thickness) {
        List<BridgePath.Point> pts = sampleBridgePoints(bridge);
        if (pts.size() < 2) {
            return;
        }
        Vec2d prev = null;
        for (BridgePath.Point pt : pts) {
            Vec2d screen = camera.worldToScreen(projection.toCanvas(new Vec2d(pt.x(), pt.z())));
            if (prev != null) {
                draw.addLine((float) prev.x, (float) prev.y, (float) screen.x, (float) screen.y, color, thickness);
            }
            prev = screen;
        }
    }

    private static List<BridgePath.Point> sampleBridgePoints(Design bridge) {
        if (bridge == null || bridge.alignment() == null) {
            return List.of();
        }
        Alignment a = bridge.alignment();
        try {
            List<BridgePath.Frame> frames = BridgePath.resolve(a, bridge.section().width()).frames();
            if (frames.size() >= 2) {
                List<BridgePath.Point> out = new ArrayList<>(frames.size());
                for (BridgePath.Frame f : frames) {
                    out.add(f.point());
                }
                return out;
            }
        } catch (IllegalArgumentException ignored) {
            // Fall back to raw control points.
        }
        return extractAnchors(a);
    }

    private static double pointToSegmentDistSq(
            double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax;
        double dy = by - ay;
        double lenSq = dx * dx + dy * dy;
        double t = lenSq > 1e-6 ? Math.clamp(((px - ax) * dx + (py - ay) * dy) / lenSq, 0.0, 1.0) : 0.0;
        double projX = ax + t * dx;
        double projY = ay + t * dy;
        return (px - projX) * (px - projX) + (py - projY) * (py - projY);
    }
}
