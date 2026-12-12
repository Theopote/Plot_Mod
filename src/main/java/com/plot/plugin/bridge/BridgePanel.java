package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.ui.PluginTabScrollUi;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImString;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.function.Supplier;

/** One input buffer per selection. Only explicit commits change the project. */
public final class BridgePanel {
    private final BridgeSession session;
    private Design selected;
    private final ImString name = new ImString(BridgeProject.NAME_BYTES + 1);
    private final ImString[] coords = fields(4);
    private final ImString[] dimensions = fields(4);
    private boolean deleting;
    private boolean dirty;
    private String error;

    public BridgePanel(BridgeSession session) {
        this.session = session;
        select(session.project().bridges().stream().findFirst().orElse(null));
    }

    private static ImString[] fields(int size) {
        ImString[] fields = new ImString[size];
        for (int i = 0; i < size; i++) fields[i] = new ImString(64);
        return fields;
    }

    private static String tr(String key) {
        return PlotI18n.tr("plugin.bridge." + key);
    }

    public boolean hasPendingEdits() { return dirty; }

    public void cancelDelete() {
        deleting = false;
    }

    private void select(Design d) {
        selected = d;
        deleting = dirty = false;
        error = null;
        if (d == null) return;
        name.set(d.name());
        Alignment a = d.alignment();
        coords[0].set(a == null ? "" : Double.toString(a.x1()));
        coords[1].set(a == null ? "" : Double.toString(a.z1()));
        coords[2].set(a == null ? "" : Double.toString(a.x2()));
        coords[3].set(a == null ? "" : Double.toString(a.z2()));
        dimensions[0].set(Double.toString(d.elevation()));
        dimensions[1].set(Integer.toString(d.section().spanCount()));
        dimensions[2].set(Double.toString(d.section().width()));
        dimensions[3].set(Double.toString(d.section().thickness()));
    }

    public void render() {
        if (session.temporary()) ImGui.textWrapped(tr("temporary"));
        if (selected != null) ImGui.textUnformatted(selected.name());
        ImGui.pushID("bridge_designer");
        try {
            if (dirty) {
                ImGui.textWrapped(tr("pending"));
                if (ImGui.button(tr("apply"))) edit(this::edited);
                ImGui.sameLine();
                if (ImGui.button(tr("discard"))) select(selected);
            }
            if ("save_error".equals(error) && session.failure() == null) error = null;
            if (error != null) ImGui.textWrapped(tr(error));
            if (ImGui.beginTabBar("##bridge_tabs", 0)) {
                PluginTabScrollUi.renderTab("plugin.bridge.path", "##path", this::path);
                PluginTabScrollUi.renderTab("plugin.bridge.design", "##design", this::design);
                PluginTabScrollUi.renderTab("plugin.bridge.components", "##components", this::components);
                PluginTabScrollUi.renderTab("plugin.bridge.generate", "##generate", this::generate);
                ImGui.endTabBar();
            }
        } finally {
            ImGui.popID();
        }
    }

    private boolean hasDesign() {
        if (selected == null) ImGui.textWrapped(tr("empty"));
        return selected != null;
    }

    private void path() {
        if (!dirty) {
            if (ImGui.button(tr("new"))) {
                add(Design.draft(tr("default_name") + " " + (session.project().bridges().size() + 1)));
            }
            if (selected != null && ImGui.beginCombo(tr("select"), selected.name())) {
                for (Design d : session.project().bridges()) {
                    if (ImGui.selectable(d.name() + "##" + d.id(), d.equals(selected))) select(d);
                }
                ImGui.endCombo();
            }
        }
        if (!hasDesign()) return;
        dirty |= ImGui.inputText(tr("title"), name);
        ImGui.textWrapped(tr("coordinates"));
        String[] labels = {"X1", "Z1", "X2", "Z2"};
        for (int i = 0; i < coords.length; i++) dirty |= ImGui.inputText(labels[i], coords[i]);
        length();
        if (dirty) {
            deleting = false;
            return;
        }
        if (!deleting) {
            if (ImGui.button(tr("copy"))) {
                String copyName = selected.name() + " " + tr("copy");
                if (copyName.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > BridgeProject.NAME_BYTES) {
                    copyName = tr("copy") + " " + (session.project().bridges().size() + 1);
                }
                add(selected.copy(copyName));
            }
            ImGui.sameLine();
            if (ImGui.button(tr("delete"))) deleting = true;
        } else {
            ImGui.textWrapped(tr("confirm"));
            if (ImGui.button(tr("remove"))) {
                BridgeProject remaining = session.project().remove(selected.id());
                commit(remaining, remaining.bridges().stream().findFirst().orElse(null));
            }
            ImGui.sameLine();
            if (ImGui.button(tr("cancel"))) deleting = false;
        }
    }

    private void design() {
        if (!hasDesign()) return;
        length();
        ImGui.textWrapped(tr("slab_hint"));
        if (!dirty && ImGui.button(tr("slab"))) edit(selected::applySlab);
        String[] labels = {"elevation", "spans", "width", "thickness"};
        for (int i = 0; i < dimensions.length; i++) dirty |= ImGui.inputText(tr(labels[i]), dimensions[i]);
    }

    private void components() {
        if (!hasDesign()) return;
        for (Role role : Role.values()) {
            ImGui.textUnformatted(tr(role.name()));
            ImGui.textWrapped(selected.section().materials().get(role));
        }
        ImGui.textWrapped(tr("MATERIAL_UNVERIFIED"));
    }

    private void length() {
        if (selected.alignment() == null) ImGui.textWrapped(tr("PATH_REQUIRED"));
        else ImGui.textUnformatted(tr("length") + "  " + selected.alignment().length());
    }

    private void generate() {
        ImGui.textWrapped(tr("unavailable"));
        if (!hasDesign()) return;
        Section section = selected.section();
        if (selected.alignment() != null) length();
        ImGui.textUnformatted(tr("elevation") + "  " + selected.elevation());
        ImGui.textUnformatted(tr("spans") + "  " + section.spanCount());
        ImGui.textUnformatted(tr("width") + "  " + section.width());
        ImGui.textUnformatted(tr("thickness") + "  " + section.thickness());
        for (Diagnostic diagnostic : selected.validate()) ImGui.textWrapped(tr(diagnostic.name()));
    }

    private Design edited() {
        boolean blank = java.util.Arrays.stream(coords).allMatch(v -> v.get().isBlank());
        Alignment a = blank ? null : new Alignment(Space.WORLD_XZ,
            number(coords[0]), number(coords[1]), number(coords[2]), number(coords[3]));
        Section section = new Section(selected.section().structure(), Integer.parseInt(dimensions[1].get().strip()),
            number(dimensions[2]), number(dimensions[3]), selected.section().materials());
        return selected.edit(name.get().strip(), a, number(dimensions[0]), section);
    }

    private static double number(ImString field) {
        return Double.parseDouble(field.get().strip());
    }

    private void edit(Supplier<Design> action) {
        try {
            Design next = action.get();
            commit(session.project().replace(next), next);
        } catch (NumberFormatException invalid) {
            error = "number_error";
        } catch (IllegalArgumentException invalid) {
            error = "invalid_" + invalid.getMessage();
        } catch (ArithmeticException overflow) {
            error = "invalid_revision";
        }
    }

    private void add(Design next) {
        commit(session.project().add(next), next);
    }

    private void commit(BridgeProject project, Design next) {
        try {
            session.commit(project);
            select(next);
        } catch (IOException failure) {
            error = "save_error";
            LoggerFactory.getLogger(BridgePanel.class).error("Cannot save bridge project", failure);
        }
    }
}
