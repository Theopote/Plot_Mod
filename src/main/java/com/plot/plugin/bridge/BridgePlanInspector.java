package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Role;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import java.util.EnumMap;
import java.util.List;

/** Read-only view of the published plan. No terrain queries or alternate planning. */
final class BridgePlanInspector {
    private final BridgeOrbitPreviewRenderer orbit = new BridgeOrbitPreviewRenderer();
    private final EnumMap<Role, Integer> counts = new EnumMap<>(Role.class);
    private BridgePlacementPlan plan;
    private Role filter;
    private BridgeOrbitPreviewRenderer.CompiledModel model;

    void expireUnless(BridgePlacementPlan current) {
        if (plan == null || plan == current) return;
        plan = null;
        filter = null;
        model = null;
        counts.clear();
        orbit.resetView();
    }

    BridgeOrbitPreviewRenderer.CompiledModel select(BridgePlacementPlan current, Role role) {
        expireUnless(current);
        if (current == null) return BridgeOrbitPreviewRenderer.CompiledModel.EMPTY;
        if (plan == null) {
            plan = current;
            for (var w : plan.writes()) {
                var part = plan.roles().get(w);
                if (part != null && part != Role.APPROACH_CUT) counts.merge(part, 1, Integer::sum);
            }
        }
        if (model != null && role == filter) return model;
        filter = role;
        model = BridgeOrbitPreviewRenderer.fromWrites(localWrites(plan, role));
        return model;
    }

    static List<BridgePlacementPlan.Write> localWrites(BridgePlacementPlan plan, Role filter) {
        // Subtract integer coordinates before conversion to float near the world border.
        if (plan.writes().isEmpty()) return List.of();
        var origin = plan.writes().getFirst();
        return plan.writes().stream().filter(w -> {
            Role part = plan.roles().get(w);
            return part != Role.APPROACH_CUT && (filter == null || part == filter);
        }).map(w -> new BridgePlacementPlan.Write(w.x() - origin.x(), w.y() - origin.y(),
            w.z() - origin.z(), w.state())).toList();
    }

    private static String label(Role role) {
        return PlotI18n.tr("plugin.bridge." + (role == null ? "plan_solids" : role.name()));
    }

    void render(BridgePlacementPlan current) {
        if (current == null) return;
        expireUnless(current);
        select(current, filter);
        ImGui.setNextItemWidth(ImGui.getContentRegionAvailX());
        if (ImGui.beginCombo("##plan_part", label(filter))) {
            try {
                if (ImGui.selectable(label(null), filter == null)) select(current, null);
                for (var part : counts.keySet()) {
                    if (ImGui.selectable(label(part) + " (" + counts.get(part) + ")##" + part.name(), part == filter))
                        select(current, part);
                }
            } finally {
                ImGui.endCombo();
            }
        }
        ImGui.textWrapped(PlotI18n.tr("plugin.bridge.plan_inspector_hint", model.totalBlocks(), model.voxels().size()));
        orbit.renderModel("published_plan", model, ImGui.getContentRegionAvailX(), 210f);
    }
}
