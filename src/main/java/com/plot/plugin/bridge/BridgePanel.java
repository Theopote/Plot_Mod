package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.ui.PluginTabScrollUi;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.ui.component.BlockIconRenderer;
import com.plot.ui.imgui.GuiOverlayRenderer;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import com.plot.ui.component.UIUtils;
import com.plot.core.context.PluginContext;
import java.util.EnumMap;
import java.util.Locale;
import imgui.type.ImString;
import imgui.type.ImInt;
import imgui.type.ImBoolean;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.function.Supplier;

/** One input buffer per selection. Only explicit commits change the project. */
public final class BridgePanel {
    private final BridgeSession session;
    private Design selected;
    private final BridgeRuntime runtime;
    private boolean disposed;
    private long selectionToken;
    private final EnumMap<Role, ImString> materials = new EnumMap<>(Role.class);
    private final ImString name = new ImString(BridgeProject.NAME_BYTES + 1);
    private final ImString[] coords = fields(4);
    private final ImString[] dimensions = fields(4);
    private Structure structure;
    private final ImInt height = new ImInt(), boxWidth = new ImInt(), wall = new ImInt();
    private final ImInt spacing = new ImInt(), web = new ImInt(), flange = new ImInt();
    private final ImBoolean hollow = new ImBoolean();
    private boolean deleting;
    private boolean dirty;
    private String error;
    private record GeometryInput(Alignment path, double y, Section section) {}
    private GeometryInput checked;
    private String geometryIssue;

    public BridgePanel(BridgeSession session, PluginContext context) {
        runtime = new BridgeRuntime(context, session);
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

    public void invalidatePreview() { runtime.invalidate(); }

    public boolean hasUnsettledWork() {
        BridgeBuild task = runtime.task();
        return task != null && (task.running() || task.orphaned()
            || task.result() != null && !task.result().unconfirmedIndices().isEmpty());
    }

    public void dispose() {
        disposed = true;
        runtime.dispose();
    }

    public void overlay(imgui.ImDrawList draw, com.plot.ui.canvas.CanvasCamera camera) {
        runtime.tick(selected);
        runtime.overlay(draftView(), draw, camera);
    }

    private Design draftView() {
        if (!dirty || selected == null) return selected;
        try {
            return edited();
        } catch (IllegalArgumentException | ArithmeticException incomplete) {
            return null;
        }
    }

    public void cancelDelete() {
        deleting = false;
    }

    private void select(Design d) {
        runtime.reset();
        selectionToken++;
        selected = d;
        deleting = dirty = false;
        error = null;
        if (d == null) return;
        loadSection(d.section(), true);
        name.set(d.name());
        Alignment a = d.alignment();
        coords[0].set(a == null ? "" : Double.toString(a.x1()));
        coords[1].set(a == null ? "" : Double.toString(a.z1()));
        coords[2].set(a == null ? "" : Double.toString(a.x2()));
        coords[3].set(a == null ? "" : Double.toString(a.z2()));
        dimensions[0].set(Double.toString(d.elevation()));
    }

    void choose(Section preset, boolean reset) {
        if (!reset && structure == preset.structure()) return;
        selectionToken++;
        loadSection(preset, reset);
        dirty = true;
        error = null;
    }

    private void loadSection(Section s, boolean reset) {
        structure = s.structure();
        if (reset) materials.clear();
        materials.keySet().retainAll(structure.roles());
        for (Role role : structure.roles()) {
            if (materials.containsKey(role)) continue;
            String value = s.materials().get(role);
            ImString field = new ImString(Math.max(512, value.length() + 1));
            field.set(value);
            materials.put(role, field);
        }
        if (reset) {
            dimensions[1].set(Integer.toString(s.spanCount()));
            dimensions[2].set(Double.toString(s.width()));
            dimensions[3].set(Double.toString(s.thickness()));
        }
        height.set(s.girderHeight());
        if (s.box() != null) {
            boxWidth.set(s.box().width());
            hollow.set(s.box().hollow());
            wall.set(s.box().hollow() ? s.box().wall() : 1);
        }
        if (s.twin() != null) {
            spacing.set(s.twin().spacing());
            web.set(s.twin().web());
            flange.set(s.twin().flange());
        }
    }

    public void render() {
        runtime.tick(selected);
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
            if (dirty) runtime.invalidate();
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
        if (ImGui.button(tr("pick"))) {
            try {
                Alignment picked = runtime.pick();
                coords[0].set(Double.toString(picked.x1()));
                coords[1].set(Double.toString(picked.z1()));
                coords[2].set(Double.toString(picked.x2()));
                coords[3].set(Double.toString(picked.z2()));
                error = null;
                dirty = true;
            } catch (RuntimeException failure) {
                error = BridgeRuntime.diagnostic(failure);
            }
        }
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

    private void integer(String key, ImInt value) {
        ImGui.setNextItemWidth(Math.max(78, ImGui.getContentRegionAvailX() * .46f));
        dirty |= ImGui.inputInt(tr(key), value, 1, 5);
    }

    // Keep legacy decimal values editable without rounding them on selection.
    private void dimension(String key, int index) {
        ImString field = dimensions[index];
        try {
            double v = number(field);
            if (v == (int) v) {
                ImInt input = new ImInt((int) v);
                ImGui.setNextItemWidth(Math.max(78, ImGui.getContentRegionAvailX() * .46f));
                if (ImGui.inputInt(tr(key), input, 1, 5)) {
                    field.set(Integer.toString(input.get()));
                    dirty = true;
                }
                return;
            }
        } catch (NumberFormatException incomplete) {
            // Continue editing the original text.
        }
        dirty |= ImGui.inputText(tr(key), field);
    }

    private void diagnose(Design view) {
        var input = new GeometryInput(view.alignment(), view.elevation(), view.section());
        if (!input.equals(checked)) {
            checked = input;
            geometryIssue = null;
            try {
                BridgePlanner.prepare(view);
            } catch (IllegalArgumentException e) {
                geometryIssue = BridgeRuntime.diagnostic(e);
            }
        }
        if (geometryIssue != null) ImGui.textWrapped(tr(geometryIssue));
    }

    private void design() {
        if (!hasDesign()) return;
        if (ImGui.beginCombo(tr("structure"), tr(structure.name()))) {
            for (String id : java.util.List.of(BridgeProject.SLAB, BridgeProject.BOX, BridgeProject.TWIN)) {
                Section preset = BridgeProject.PRESETS.get(id);
                if (ImGui.selectable(tr(preset.structure().name()), structure == preset.structure())) {
                    choose(preset, false);
                }
            }
            ImGui.endCombo();
        }
        if (ImGui.button(tr("reset_section"))) {
            for (Section preset : BridgeProject.PRESETS.values())
                if (preset.structure() == structure) choose(preset, true);
        }
        ImGui.textWrapped(tr("slab_hint"));
        PluginSectionCard.render("bridge.deck", tr("deck_group"), null,
            PluginSectionCard.SectionTone.LEVEL_1, true, () -> {
                dimension("width", 2);
                dimension("thickness", 3);
                dimension("elevation", 0);
            });
        if (structure != Structure.BEAM_SLAB) {
            PluginSectionCard.render("bridge.girder", tr("MAIN_GIRDER"), null,
                PluginSectionCard.SectionTone.LEVEL_2, true, () -> {
                    integer("girder_height", height);
                    if (structure == Structure.BEAM_BOX) {
                        integer("box_width", boxWidth);
                        dirty |= ImGui.checkbox(tr("hollow"), hollow);
                        if (hollow.get()) integer("wall", wall);
                    } else {
                        integer("spacing", spacing);
                        integer("web", web);
                        integer("flange", flange);
                    }
                });
        }
        Design view = draftView();
        if (view == null) {
            try { edited(); }
            catch (NumberFormatException invalid) { ImGui.textWrapped(tr("number_error")); }
            catch (IllegalArgumentException invalid) { ImGui.textWrapped(tr("invalid_" + invalid.getMessage())); }
            catch (ArithmeticException invalid) { ImGui.textWrapped(tr("invalid_revision")); }
            return;
        }
        Section s = view.section();
        diagnose(view);
        String label = tr("width") + " " + s.width();
        if (s.girderHeight() > 0) label += "   " + tr("girder_height") + " " + s.girderHeight();
        if (s.twin() != null) label += "   " + tr("clear_gap") + " " + (s.twin().spacing() - s.twin().flange());
        if (s.box() != null && s.box().hollow())
            label += "   " + tr("clear_gap") + " " + (s.box().width() - 2 * s.box().wall());
        ImGui.textWrapped(label);
        float available = Math.max(10, ImGui.getContentRegionAvailX() - 8);
        double depth = s.thickness() + s.girderHeight();
        float scale = (float) Math.min(available / s.width(), 108 / depth);
        float x = ImGui.getCursorScreenPosX() + (available - (float) s.width() * scale) / 2 + 4;
        float y = ImGui.getCursorScreenPosY() + 6;
        var draw = ImGui.getWindowDrawList();
        for (var band : BridgePlanner.bands(s, BridgePlanner.cardinal(view.alignment()))) {
            int color = switch (band.role()) {
                case DECK_SURFACE -> 0xffa3b79b;
                case DECK_BODY -> 0xffb5a290;
                case MAIN_GIRDER -> 0xff987653;
            };
            float left = x + (float) band.start() * scale, top = y + (float) band.depth() * scale;
            float right = left + (float) band.width() * scale, bottom = top + (float) band.height() * scale;
            draw.addRectFilled(left, top, right, bottom, color);
            // Draw cell boundaries only when individual blocks are legible.
            if (scale >= 6) {
                for (int i = 1; i < band.width(); i++)
                    draw.addLine(left + i * scale, top, left + i * scale, bottom, 0x50383026, 1);
                for (int i = 1; i < band.height(); i++)
                    draw.addLine(left, top + i * scale, right, top + i * scale, 0x50383026, 1);
            }
        }
        ImGui.dummy(available, (float) depth * scale + 12);
        ImGui.textUnformatted(tr("total_depth") + " " + depth);
        ImGui.textWrapped(tr("rules"));
    }

    private void components() {
        if (!hasDesign()) return;
        for (Role role : structure.roles()) {
            ImGui.pushID(role.name());
            try {
                ImGui.textColored(0xffb9d594, tr(role.name()));
                ImString field = materials.get(role);
                float iconX = ImGui.getCursorScreenPosX(), iconY = ImGui.getCursorScreenPosY();
                ImGui.dummy(20, 20);
                if (ImGui.isItemVisible()) {
                    try {
                        var block = BridgeSite.parse(field.get().strip()).getBlock();
                        var stack = BlockIconRenderer.getItemStackForBlock(block);
                        if (stack != null && !stack.isEmpty()) GuiOverlayRenderer.queueItem(stack, iconX, iconY, 1f);
                    } catch (IllegalArgumentException incomplete) {
                        // Leave the icon blank while editing an incomplete block state.
                    }
                }
                ImGui.sameLine();
                dirty |= ImGui.inputText("##state", field);
                long token = selectionToken;
                if (ImGui.button(tr("picker"))) {
                    UIUtils.openBlockPicker(field.get(), id -> {
                        if (disposed || token != selectionToken || id == null || id.isBlank()) return;
                        field.set(id);
                        dirty = true;
                        runtime.invalidate();
                    });
                }
                ImGui.separator();
            } finally {
                ImGui.popID();
            }
        }
        ImGui.textWrapped(tr("materials_hint"));
    }

    private void length() {
        Design view = draftView();
        if (view == null || view.alignment() == null) {
            ImGui.textWrapped(tr("PATH_REQUIRED"));
            return;
        }
        Alignment a = view.alignment();
        ImGui.textUnformatted(String.format(Locale.ROOT, "%s %.2f   %.1f°", tr("length"), a.length(),
            Math.toDegrees(Math.atan2(a.z2() - a.z1(), a.x2() - a.x1()))));
        ImGui.textUnformatted(String.format(Locale.ROOT, "(%.2f, %.2f) → (%.2f, %.2f)", a.x1(), a.z1(), a.x2(), a.z2()));
    }

    private void generate() {
        if (!hasDesign()) return;
        Section section = selected.section();
        ImGui.textColored(0xffb9d594, tr(section.structure().name()));
        length();
        ImGui.textUnformatted(String.format(Locale.ROOT, "Y %.2f   W %.2f   T %.2f",
            selected.elevation(), section.width(), section.thickness()));
        ImGui.textWrapped(tr("rules"));
        ImGui.separator();
        BridgeBuild task = runtime.task();
        if (task != null && task.running()) {
            var p = task.progress();
            ImGui.textUnformatted(tr(task.operation()));
            if (p != null) counts(p.total(), p.sent(), p.success(), p.unchanged(), p.failed(), p.awaiting());
            if (ImGui.button(tr("stop"))) task.cancel();
            return;
        }
        if (task != null && task.result() != null) {
            var r = task.result();
            if (task.journalFailed()) ImGui.textWrapped(tr("journal_error"));
            ImGui.textWrapped(tr(task.operation()) + " " + tr(r.cancelled() ? "stopped" : "finished"));
            counts(r.total(), r.sent(), r.success(), r.unchanged(), r.failed(), r.unconfirmedIndices().size());
            if (!r.unconfirmedIndices().isEmpty() || task.orphaned()) ImGui.textWrapped(tr("audit"));
            if (!task.operation().equals("construction") && !r.isFullSuccess()) ImGui.textWrapped(tr("retry_history"));
            if (task.operation().equals("construction") && r.success() > 0 && !task.orphaned())
                ImGui.textWrapped(tr("undo_hint"));
        }
        if (dirty) return;
        if (section.spanCount() != 1) {
            ImGui.textWrapped(tr("single"));
            return;
        }
        if (selected.alignment() == null) return;
        if (ImGui.button(tr("preview"))) runtime.refresh(selected);
        if (runtime.issue() != null) ImGui.textWrapped(tr(runtime.issue()));
        if (runtime.count() == 0) return;
        ImGui.sameLine();
        if (ImGui.button(tr("clear"))) {
            runtime.invalidate();
            return;
        }
        ImGui.textUnformatted(tr("count") + " " + runtime.count());
        ImGui.textWrapped(tr("deck_group") + " " + (runtime.count() - runtime.girderCount())
            + "   " + tr("MAIN_GIRDER") + " " + runtime.girderCount());
        if (runtime.confirming()) {
            ImGui.textWrapped(tr("warning"));
            if (ImGui.button(tr("construct"))) runtime.build(selected);
            ImGui.sameLine();
            if (ImGui.button(tr("cancel"))) runtime.confirm(false);
        } else if (ImGui.button(tr("prepare"))) runtime.confirm(true);
    }

    Design edited() {
        boolean blank = java.util.Arrays.stream(coords).allMatch(v -> v.get().isBlank());
        Alignment a = blank ? null : new Alignment(Space.WORLD_XZ,
            number(coords[0]), number(coords[1]), number(coords[2]), number(coords[3]));
        var palette = new EnumMap<Role, String>(Role.class);
        for (Role role : structure.roles()) palette.put(role, materials.get(role).get().strip());
        Box box = structure == Structure.BEAM_BOX
            ? new Box(boxWidth.get(), height.get(), hollow.get(), hollow.get() ? wall.get() : 0) : null;
        Twin twin = structure == Structure.BEAM_TWIN_GIRDER
            ? new Twin(spacing.get(), web.get(), flange.get(), height.get()) : null;
        Section section = new Section(structure, Integer.parseInt(dimensions[1].get().strip()),
            number(dimensions[2]), number(dimensions[3]), palette, box, twin);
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

    private void counts(int total, int sent, int verified, int unchanged, int failed, int waiting) {
        ImGui.textWrapped(PlotI18n.tr("plugin.bridge.counts", total, sent, verified, unchanged, failed, waiting,
            total - sent - unchanged - failed));
    }
}
