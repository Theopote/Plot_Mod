package com.plot.plugin.powerline.ui;

import com.plot.plugin.powerline.design.AttachmentBindingMode;
import com.plot.plugin.powerline.design.ConductorAttachment;
import com.plot.plugin.powerline.design.ConductorAttachmentPresets;
import com.plot.plugin.powerline.design.PoleDesign;
import com.plot.plugin.powerline.design.TowerArmAttachmentBinding;
import com.plot.plugin.powerline.design.structure.TowerArm;
import com.plot.plugin.powerline.design.structure.TowerStructureDesign;
import com.plot.plugin.powerline.ui.tower.TowerDesignerUiState;
import com.plot.ui.dialog.DialogLayoutHelper;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImInt;

import java.util.List;
import java.util.Map;

/** 导线挂点编辑器。 */
final class PoleDesignerAttachmentPanel {

    void render(PoleDesign draft, TowerDesignerUiState uiState, Runnable pushDraftSnapshot) {
        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.design.attachments"));
        if (draft.hasTowerStructure()) {
            ImGui.checkbox(
                PlotI18n.tr("plugin.powerline.design.attachment_advanced"),
                uiState.showAttachmentAdvanced);
            renderTowerAttachmentDecks(draft, uiState, pushDraftSnapshot);
            return;
        }
        double defaultHeight = Math.max(1.0, draft.totalHeight() - 1.0);
        if (ImGui.button(PlotI18n.tr("plugin.powerline.design.attachment_preset_single"), 0, 0)) {
            pushDraftSnapshot.run();
            draft.setAttachments(ConductorAttachmentPresets.singleConductor(defaultHeight));
        }
        ImGui.sameLine();
        if (ImGui.button(PlotI18n.tr("plugin.powerline.design.attachment_preset_3phase_h"), 0, 0)) {
            pushDraftSnapshot.run();
            draft.setAttachments(ConductorAttachmentPresets.threePhaseHorizontal(defaultHeight));
        }
        ImGui.sameLine();
        if (ImGui.button(PlotI18n.tr("plugin.powerline.design.attachment_preset_3phase_v"), 0, 0)) {
            pushDraftSnapshot.run();
            draft.setAttachments(ConductorAttachmentPresets.threePhaseVertical(defaultHeight));
        }

        List<String> pendingDeletes = new java.util.ArrayList<>();
        for (int i = 0; i < draft.getAttachments().size(); i++) {
            ConductorAttachment attachment = draft.getAttachments().get(i);
            ImGui.pushID("att_" + attachment.getId() + "_" + i);
            renderAttachmentRow(draft, attachment, null, pushDraftSnapshot, pendingDeletes);
            ImGui.popID();
        }
        applyPendingDeletes(draft, pendingDeletes, pushDraftSnapshot);
        if (ImGui.button(PlotI18n.tr("plugin.powerline.design.add_attachment"), 0, 0)) {
            pushDraftSnapshot.run();
            draft.addAttachment(ConductorAttachmentPresets.createNextLayerModeAttachment(draft));
        }
    }

    private void renderTowerAttachmentDecks(
            PoleDesign draft,
            TowerDesignerUiState uiState,
            Runnable pushDraftSnapshot) {
        Map<String, List<ConductorAttachment>> grouped = TowerArmAttachmentBinding.groupByArm(draft);
        TowerStructureDesign structure = draft.getTowerStructure();
        List<TowerArm> arms = TowerArmAttachmentBinding.sortedArms(structure);
        List<String> pendingDeletes = new java.util.ArrayList<>();
        for (TowerArm arm : arms) {
            List<ConductorAttachment> deck = grouped.getOrDefault(arm.getId(), List.of());
            ImGui.pushID("deck_" + arm.getId());
            if (ImGui.treeNode(PlotI18n.tr(
                "plugin.powerline.design.arm_attachment_deck",
                arm.getId(),
                deck.size()))) {
                for (int i = 0; i < deck.size(); i++) {
                    ConductorAttachment deckAttachment = deck.get(i);
                    ImGui.pushID("att_" + deckAttachment.getId() + "_" + i);
                    renderAttachmentRow(draft, deckAttachment, uiState, pushDraftSnapshot, pendingDeletes);
                    ImGui.popID();
                }
                ImGui.treePop();
            }
            ImGui.popID();
        }
        List<ConductorAttachment> unassigned = grouped.get(null);
        if (unassigned != null && !unassigned.isEmpty()) {
            if (ImGui.treeNode(PlotI18n.tr(
                "plugin.powerline.design.arm_unassigned_attachments",
                unassigned.size()))) {
                for (int i = 0; i < unassigned.size(); i++) {
                    ConductorAttachment freeAttachment = unassigned.get(i);
                    ImGui.pushID("free_" + freeAttachment.getId() + "_" + i);
                    renderAttachmentRow(draft, freeAttachment, uiState, pushDraftSnapshot, pendingDeletes);
                    ImGui.popID();
                }
                ImGui.treePop();
            }
        }
        applyPendingDeletes(draft, pendingDeletes, pushDraftSnapshot);
        if (ImGui.button(PlotI18n.tr("plugin.powerline.design.arm_add_top_wires"), 0, 0)) {
            pushDraftSnapshot.run();
            double lift = Math.max(1.0, structure.maxHeight() - 4.0);
            for (ConductorAttachment wire : ConductorAttachmentPresets.twinTopWires(lift, 2.5)) {
                wire.setId(uniqueAttachmentId(draft, wire.getId()));
                draft.addAttachment(wire);
            }
        }
        ImGui.sameLine();
        if (ImGui.button(PlotI18n.tr("plugin.powerline.design.add_attachment"), 0, 0)) {
            pushDraftSnapshot.run();
            draft.addAttachment(ConductorAttachmentPresets.createNextLayerModeAttachment(draft));
        }
    }

    private static void applyPendingDeletes(
            PoleDesign draft,
            List<String> pendingDeletes,
            Runnable pushDraftSnapshot) {
        if (pendingDeletes.isEmpty()) {
            return;
        }
        pushDraftSnapshot.run();
        for (String id : pendingDeletes) {
            draft.removeAttachment(id);
        }
    }

    private static String uniqueAttachmentId(PoleDesign draft, String baseId) {
        java.util.Set<String> used = new java.util.HashSet<>();
        for (ConductorAttachment existing : draft.getAttachments()) {
            if (existing != null && existing.getId() != null) {
                used.add(existing.getId());
            }
        }
        if (!used.contains(baseId)) {
            return baseId;
        }
        int suffix = 2;
        while (used.contains(baseId + "_" + suffix)) {
            suffix++;
        }
        return baseId + "_" + suffix;
    }

    private void renderAttachmentRow(
            PoleDesign draft,
            ConductorAttachment attachment,
            TowerDesignerUiState uiState,
            Runnable pushDraftSnapshot,
            List<String> pendingDeletes) {
        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.design.attachment_row", attachment.getName()));
        if (!DialogLayoutHelper.beginForm("##attachment_form")) {
            return;
        }
        if (draft.hasTowerStructure()) {
            renderAttachmentArmBindingRow(draft, attachment, pushDraftSnapshot);
        }

        if (uiState != null && !uiState.showAttachmentAdvanced.get()) {
            DialogLayoutHelper.formRowLabel(" ");
            if (ImGui.button(PlotI18n.tr("button.plot.delete") + "##delete", 0, 0)) {
                pendingDeletes.add(attachment.getId());
            }
            DialogLayoutHelper.endForm();
            DialogLayoutHelper.subsectionGap();
            return;
        }

        if (attachment.isBound()) {
            float[] normalized = {(float) attachment.getNormalizedPosition()};
            boolean normalizedChanged = PoleDesignerFormRows.sliderFloat(
                    "plugin.powerline.design.attachment_normalized_position",
                    "##normalized",
                    normalized,
                    -1f,
                    1f,
                    PowerLineUiFormat.SLIDER);
            if (ImGui.isItemActivated()) {
                pushDraftSnapshot.run();
            }
            if (normalizedChanged) {
                attachment.setNormalizedPosition(normalized[0]);
                TowerArmAttachmentBinding.refreshBoundCache(attachment, draft.getTowerStructure());
            }

            int[] anchor = {(int) Math.round(attachment.getVerticalAnchorOffset())};
            boolean anchorChanged = PoleDesignerFormRows.sliderInt(
                    "plugin.powerline.design.attachment_vertical_anchor",
                    "##anchor",
                    anchor,
                    -8,
                    8);
            if (ImGui.isItemActivated()) {
                pushDraftSnapshot.run();
            }
            if (anchorChanged) {
                attachment.setVerticalAnchorOffset(anchor[0]);
                TowerArmAttachmentBinding.refreshBoundCache(attachment, draft.getTowerStructure());
            }

            TowerArmAttachmentBinding.ResolvedLocalOffsets resolved =
                TowerArmAttachmentBinding.resolveLocalOffsets(attachment, draft.getTowerStructure());
            PowerLineUiWidgets.textColored(0xFF9E9E9E, PlotI18n.tr(
                "plugin.powerline.design.attachment_resolved_offsets",
                (int) Math.round(resolved.lateral()),
                (int) Math.round(resolved.vertical())));
        } else {
            int[] lateral = {(int) Math.round(attachment.getLateralOffset())};
            boolean lateralChanged = PoleDesignerFormRows.sliderInt(
                    "plugin.powerline.design.attachment_lateral",
                    "##lateral",
                    lateral,
                    -32,
                    32);
            if (ImGui.isItemActivated()) {
                pushDraftSnapshot.run();
            }
            if (lateralChanged) {
                attachment.setLateralOffset(lateral[0]);
            }

            int[] vertical = {(int) Math.round(attachment.getVerticalOffset())};
            boolean verticalChanged = PoleDesignerFormRows.sliderInt(
                    "plugin.powerline.design.attachment_vertical",
                    "##vertical",
                    vertical,
                    1,
                    128);
            if (ImGui.isItemActivated()) {
                pushDraftSnapshot.run();
            }
            if (verticalChanged) {
                attachment.setVerticalOffset(vertical[0]);
            }
        }

        int[] longitudinal = {(int) Math.round(attachment.getLongitudinalOffset())};
        boolean longitudinalChanged = PoleDesignerFormRows.sliderInt(
                "plugin.powerline.design.attachment_longitudinal",
                "##longitudinal",
                longitudinal,
                -16,
                16);
        if (ImGui.isItemActivated()) {
            pushDraftSnapshot.run();
        }
        if (longitudinalChanged) {
            attachment.setLongitudinalOffset(longitudinal[0]);
        }

        int[] insulatorLength = {attachment.getInsulatorLength()};
        boolean insulatorChanged = PoleDesignerFormRows.sliderInt(
                "plugin.powerline.design.attachment_insulator",
                "##insulator",
                insulatorLength,
                0,
                16);
        if (ImGui.isItemActivated()) {
            pushDraftSnapshot.run();
        }
        if (insulatorChanged) {
            attachment.setInsulatorLength(insulatorLength[0]);
        }

        DialogLayoutHelper.formRowLabel(" ");
        if (ImGui.button(PlotI18n.tr("button.plot.delete") + "##delete", 0, 0)) {
            pendingDeletes.add(attachment.getId());
        }
        DialogLayoutHelper.endForm();
        DialogLayoutHelper.subsectionGap();
    }

    private void renderAttachmentArmBindingRow(
            PoleDesign draft,
            ConductorAttachment attachment,
            Runnable pushDraftSnapshot) {
        List<TowerArm> arms = TowerArmAttachmentBinding.sortedArms(draft.getTowerStructure());
        if (arms.isEmpty()) {
            return;
        }
        int selected = 0;
        String currentArmId = attachment.getArmId();
        for (int i = 0; i < arms.size(); i++) {
            if (arms.get(i).getId().equals(currentArmId)) {
                selected = i + 1;
                break;
            }
        }
        String[] labels = new String[arms.size() + 1];
        labels[0] = PlotI18n.tr("plugin.powerline.design.attachment_arm_none");
        for (int i = 0; i < arms.size(); i++) {
            labels[i + 1] = PlotI18n.tr(
                "plugin.powerline.design.attachment_arm_option",
                i + 1,
                (int) Math.round(arms.get(i).getBaseHeight()));
        }
        DialogLayoutHelper.formRowLabel(PlotI18n.tr("plugin.powerline.design.attachment_arm_bind"));
        ImInt armIndex = new ImInt(selected);
        if (ImGui.combo("##arm_bind", armIndex, labels)) {
            pushDraftSnapshot.run();
            if (armIndex.get() == 0) {
                attachment.setArmId(null);
                attachment.setBindingMode(AttachmentBindingMode.FREE);
            } else {
                TowerArm arm = arms.get(armIndex.get() - 1);
                TowerArmAttachmentBinding.bindToArm(arm, attachment, draft.getTowerStructure());
            }
        }
    }
}
