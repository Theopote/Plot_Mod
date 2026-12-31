package com.plot.plugin.bridge;

import com.plot.core.geometry.shapes.LineShape;
import com.plot.core.geometry.shapes.PolylineShape;
import com.plot.core.model.Shape;
import com.plot.core.state.AppState;
import com.plot.core.tool.BaseTool;
import com.plot.plugin.pick.PathPickSelectionMerge;
import com.plot.plugin.pick.PathPickSessionSnapshot;
import imgui.ImGui;
import imgui.flag.ImGuiKey;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 桥梁路径拾取会话（对齐道路/电力线路插件的拾取交互）：
 * 激活选择工具后在画布点选/框选一条或多条直线/折线，右键画布或点击确认即可自动新建桥梁，Esc 取消。
 */
final class BridgeCenterlinePickSession {
    enum Result { NONE, SUCCESS, NEED_SELECTION, NO_VALID, CANCELLED }

    record Outcome(Result result, List<Shape> paths) {
        static Outcome none() { return new Outcome(Result.NONE, List.of()); }
        static Outcome of(Result result) { return new Outcome(result, List.of()); }
        static Outcome success(List<Shape> paths) { return new Outcome(Result.SUCCESS, List.copyOf(paths)); }
    }

    private boolean active;
    private final Map<String, Shape> accumulatedPaths = new LinkedHashMap<>();
    private final PathPickSessionSnapshot canvasSnapshot = new PathPickSessionSnapshot();

    boolean isActive() {
        return active;
    }

    int candidateCount(AppState appState) {
        if (!accumulatedPaths.isEmpty()) {
            return accumulatedPaths.size();
        }
        return appState == null ? 0 : findAdoptableShapes(appState.getSelectedShapes()).size();
    }

    void begin(AppState appState) {
        active = true;
        accumulatedPaths.clear();
        canvasSnapshot.reset();
        if (appState != null) {
            canvasSnapshot.beginSession(appState);
            for (Shape shape : findAdoptableShapes(appState.getSelectedShapes())) {
                if (shape.getId() != null) {
                    accumulatedPaths.put(shape.getId(), shape);
                }
            }
        }
    }

    void cancel(AppState appState) {
        List<Shape> restore = canvasSnapshot.sessionStartSelection();
        active = false;
        accumulatedPaths.clear();
        canvasSnapshot.reset();
        if (appState != null) appState.setSelectedShapes(restore);
    }

    Outcome confirmNow(AppState appState) {
        if (!active) return Outcome.none();
        List<Shape> paths = new ArrayList<>(accumulatedPaths.values());
        if (paths.isEmpty() && appState != null) {
            List<Shape> selected = appState.getSelectedShapes();
            if (selected == null || selected.isEmpty()) return Outcome.of(Result.NEED_SELECTION);
            paths = findAdoptableShapes(selected);
            if (paths.isEmpty()) return Outcome.of(Result.NO_VALID);
        }
        if (paths.isEmpty()) return Outcome.of(Result.NEED_SELECTION);
        active = false;
        accumulatedPaths.clear();
        canvasSnapshot.reset();
        if (appState != null) appState.setSelectedShapes(paths);
        return Outcome.success(paths);
    }

    Outcome tick(AppState appState) {
        if (!active || appState == null) return Outcome.none();

        if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
            cancel(appState);
            return Outcome.of(Result.CANCELLED);
        }

        canvasSnapshot.ensureInitialized(appState);

        BaseTool tool = appState.getCurrentTool();
        if (tool != null && "select".equals(tool.getId())
                && ImGui.isMouseReleased(0)
                && !ImGui.getIO().getWantCaptureMouse()) {
            mergeSelectionChange(
                canvasSnapshot.previousSelection(),
                appState.getSelectedShapes(),
                ImGui.getIO().getKeyCtrl());
        }

        canvasSnapshot.capture(appState);

        if (!ImGui.isMouseClicked(1) || ImGui.getIO().getWantCaptureMouse()) return Outcome.none();
        if (tool == null || !"select".equals(tool.getId())) return Outcome.none();

        return confirmNow(appState);
    }

    void mergeSelectionChange(List<Shape> previousCanvas, List<Shape> currentCanvas, boolean ctrlToggle) {
        PathPickSelectionMerge.merge(
            accumulatedPaths,
            previousCanvas,
            currentCanvas,
            ctrlToggle,
            BridgeCenterlinePickSession::findAdoptableShapes);
    }

    static List<Shape> findAdoptableShapes(List<Shape> selected) {
        if (selected == null || selected.isEmpty()) return List.of();
        List<Shape> out = new ArrayList<>();
        for (Shape shape : selected) {
            if (isAdoptableShape(shape)) {
                out.add(shape);
            }
        }
        return out;
    }

    static boolean isAdoptableShape(Shape shape) {
        if (shape instanceof LineShape) return true;
        if (shape instanceof PolylineShape poly) {
            var pts = poly.getPoints();
            return pts != null && pts.size() >= 2 && pts.size() <= BridgePath.MAX_INTERIOR + 2;
        }
        return false;
    }

    static boolean isBridgeCenterline(List<Shape> selected) {
        return selected != null && selected.size() == 1 && isAdoptableShape(selected.getFirst());
    }
}
