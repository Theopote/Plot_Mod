package com.plot.plugin.bridge;

import com.plot.core.geometry.shapes.LineShape;
import com.plot.core.geometry.shapes.PolylineShape;
import com.plot.core.model.Shape;
import com.plot.core.state.AppState;
import com.plot.core.tool.BaseTool;
import com.plot.plugin.pick.PathPickSessionSnapshot;
import imgui.ImGui;
import imgui.flag.ImGuiKey;

import java.util.List;

/**
 * New-bridge centerline pick: activate select tool, choose one line/polyline on the canvas,
 * right-click to confirm (Esc cancels). Mirrors {@link com.plot.plugin.road.RoadPathPickSession}
 * without multi-path accumulation.
 */
final class BridgeCenterlinePickSession {
    enum Result { NONE, SUCCESS, NEED_SELECTION, NO_VALID, CANCELLED }

    record Outcome(Result result) {
        static Outcome none() { return new Outcome(Result.NONE); }
        static Outcome of(Result result) { return new Outcome(result); }
    }

    private boolean active;
    private final PathPickSessionSnapshot canvasSnapshot = new PathPickSessionSnapshot();

    boolean isActive() {
        return active;
    }

    void begin(AppState appState) {
        active = true;
        canvasSnapshot.reset();
        if (appState != null) canvasSnapshot.beginSession(appState);
    }

    void cancel(AppState appState) {
        List<Shape> restore = canvasSnapshot.sessionStartSelection();
        active = false;
        canvasSnapshot.reset();
        if (appState != null) appState.setSelectedShapes(restore);
    }

    Outcome tick(AppState appState) {
        if (!active || appState == null) return Outcome.none();

        if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
            cancel(appState);
            return Outcome.of(Result.CANCELLED);
        }

        canvasSnapshot.ensureInitialized(appState);
        canvasSnapshot.capture(appState);

        if (!ImGui.isMouseClicked(1) || ImGui.getIO().getWantCaptureMouse()) return Outcome.none();

        BaseTool tool = appState.getCurrentTool();
        if (tool == null || !"select".equals(tool.getId())) return Outcome.none();

        List<Shape> selected = appState.getSelectedShapes();
        if (selected.isEmpty()) return Outcome.of(Result.NEED_SELECTION);
        if (!isBridgeCenterline(selected)) return Outcome.of(Result.NO_VALID);

        active = false;
        canvasSnapshot.reset();
        return Outcome.of(Result.SUCCESS);
    }

    static boolean isBridgeCenterline(List<Shape> selected) {
        if (selected == null || selected.size() != 1) return false;
        Shape shape = selected.getFirst();
        if (shape instanceof LineShape) return true;
        if (shape instanceof PolylineShape poly) {
            var pts = poly.getPoints();
            return pts != null && pts.size() >= 2 && pts.size() <= BridgePath.MAX_INTERIOR + 2;
        }
        return false;
    }
}
