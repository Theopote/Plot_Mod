package com.plot.plugin.powerline.ui.tower;

import com.plot.core.material.MaterialMix;
import com.plot.plugin.powerline.design.PoleDesign;
import com.plot.plugin.powerline.design.structure.BracingPattern;
import com.plot.plugin.powerline.design.structure.TowerArm;
import com.plot.plugin.powerline.design.structure.TowerArmShape;
import com.plot.plugin.powerline.design.structure.TowerBay;
import com.plot.plugin.powerline.design.structure.TowerStructureDesign;
import com.plot.plugin.powerline.ui.PowerLineUiWidgets;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.component.UIUtils;
import com.plot.ui.dialog.DialogLayoutHelper;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiCol;

import java.util.List;

/**
 * 杆塔设计器「外观、斜撑与横担」快捷面板：
 * <ul>
 *     <li>5 套一键 Minecraft 建筑配色（塔腿 / 斜撑 / 横担三层材质分离）</li>
 *     <li>斜撑倾角（稀疏 ~55° / 45° 黄金角 / 致密 ~33°）与整塔斜撑形态一键切换</li>
 *     <li>整塔横担造型（轻盈平梁 / 斜拉悬臂 / 镂空桁架）一键切换</li>
 *     <li>塔腿、斜撑、横担独立材质选择器</li>
 * </ul>
 */
public final class TowerAppearanceQuickPanel {
    public record TowerPalette(
            String id,
            String labelKey,
            String legBlock,
            String braceBlock,
            String armBlock) {
    }

    public static final List<TowerPalette> PALETTES = List.of(
        new TowerPalette(
            "galvanized",
            "plugin.powerline.design.palette.galvanized",
            "minecraft:iron_block",
            "minecraft:iron_bars",
            "minecraft:smooth_stone_slab"),
        new TowerPalette(
            "modern_white",
            "plugin.powerline.design.palette.modern_white",
            "minecraft:light_gray_concrete",
            "minecraft:iron_bars",
            "minecraft:iron_trapdoor"),
        new TowerPalette(
            "deepslate",
            "plugin.powerline.design.palette.deepslate",
            "minecraft:deepslate_bricks",
            "minecraft:iron_bars",
            "minecraft:polished_deepslate_slab"),
        new TowerPalette(
            "aviation",
            "plugin.powerline.design.palette.aviation",
            "minecraft:red_concrete",
            "minecraft:white_concrete",
            "minecraft:red_concrete"),
        new TowerPalette(
            "brass",
            "plugin.powerline.design.palette.brass",
            "minecraft:copper_block",
            "minecraft:iron_bars",
            "minecraft:cut_copper_slab")
    );

    public void render(TowerDesignerContext context) {
        PoleDesign draft = context.draft();
        if (draft == null || !draft.hasTowerStructure()) {
            return;
        }
        TowerStructureDesign structure = draft.getTowerStructure();
        ImGui.separator();
        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.design.appearance_section"));

        renderPaletteButtons(context, structure);
        ImGui.spacing();
        if (DialogLayoutHelper.beginForm("##tower_appearance_quick_form")) {
            renderBracingAngleRow(context, structure);
            renderBracingPatternRow(context, structure);
            if (!structure.getArms().isEmpty()) {
                renderArmShapeRow(context, structure);
            }
            renderPartMaterials(context, structure);
            DialogLayoutHelper.endForm();
        }
    }

    private void renderPaletteButtons(TowerDesignerContext context, TowerStructureDesign structure) {
        PowerLineUiWidgets.textColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.powerline.design.palette_label"));
        for (int i = 0; i < PALETTES.size(); i++) {
            TowerPalette palette = PALETTES.get(i);
            if (i > 0 && i != 3) {
                ImGui.sameLine(0f, 4f);
            }
            if (ImGui.smallButton(PlotI18n.tr(palette.labelKey()) + "##pal_" + palette.id())) {
                context.pushDraftSnapshot().run();
                applyPalette(structure, palette);
                context.session().captureStructureAppearanceChange(context.draft());
            }
        }
    }

    private void renderBracingAngleRow(TowerDesignerContext context, TowerStructureDesign structure) {
        DialogLayoutHelper.formRowLabel(PlotI18n.tr("plugin.powerline.design.bracing_angle_label"));
        double current = structure.getBracingAspectRatio();
        renderToggleBtn(
            PlotI18n.tr("plugin.powerline.design.bracing_angle_sparse"),
            "bracing_angle_sparse",
            current >= 1.2,
            () -> {
                context.pushDraftSnapshot().run();
                applyBracingAspectRatio(structure, 1.35);
                context.session().captureStructureAppearanceChange(context.draft());
            });
        ImGui.sameLine(0f, 4f);
        renderToggleBtn(
            PlotI18n.tr("plugin.powerline.design.bracing_angle_45"),
            "bracing_angle_45",
            current > 0.8 && current < 1.2,
            () -> {
                context.pushDraftSnapshot().run();
                applyBracingAspectRatio(structure, 1.0);
                context.session().captureStructureAppearanceChange(context.draft());
            });
        ImGui.sameLine(0f, 4f);
        renderToggleBtn(
            PlotI18n.tr("plugin.powerline.design.bracing_angle_dense"),
            "bracing_angle_dense",
            current <= 0.8,
            () -> {
                context.pushDraftSnapshot().run();
                applyBracingAspectRatio(structure, 0.65);
                context.session().captureStructureAppearanceChange(context.draft());
            });
    }

    private void renderBracingPatternRow(TowerDesignerContext context, TowerStructureDesign structure) {
        DialogLayoutHelper.formRowLabel(PlotI18n.tr("plugin.powerline.design.bracing_pattern_all"));
        BracingPattern shared = resolveSharedBracingPattern(structure);
        BracingPattern[] choices = {
            BracingPattern.X,
            BracingPattern.V,
            BracingPattern.K,
            BracingPattern.SINGLE_DIAGONAL,
            BracingPattern.NONE
        };
        for (int i = 0; i < choices.length; i++) {
            BracingPattern pattern = choices[i];
            if (i > 0) {
                ImGui.sameLine(0f, 4f);
            }
            renderToggleBtn(
                bracingShortLabel(pattern),
                "bracing_pat_" + pattern.name(),
                shared == pattern,
                () -> {
                    context.pushDraftSnapshot().run();
                    applyBracingPattern(structure, pattern);
                    context.session().captureStructureAppearanceChange(context.draft());
                });
        }
    }

    private void renderArmShapeRow(TowerDesignerContext context, TowerStructureDesign structure) {
        DialogLayoutHelper.formRowLabel(PlotI18n.tr("plugin.powerline.design.arm_shape_all"));
        TowerArmShape shared = resolveSharedArmShape(structure);
        TowerArmShape[] choices = {
            TowerArmShape.FLAT,
            TowerArmShape.TAPERED,
            TowerArmShape.TRUSS
        };
        for (int i = 0; i < choices.length; i++) {
            TowerArmShape shape = choices[i];
            if (i > 0) {
                ImGui.sameLine(0f, 4f);
            }
            renderToggleBtn(
                armShapeLabel(shape),
                "arm_shape_" + shape.name(),
                shared == shape,
                () -> {
                    context.pushDraftSnapshot().run();
                    applyArmShape(structure, shape);
                    context.session().captureStructureAppearanceChange(context.draft());
                });
        }
    }

    private void renderPartMaterials(TowerDesignerContext context, TowerStructureDesign structure) {
        DialogLayoutHelper.formRowLabel(PlotI18n.tr("plugin.powerline.design.part_leg_material"));
        UIUtils.renderMaterialMixPickerControl(
            "tower_leg_mat",
            structure.getPrimaryMaterial(),
            MaterialMix.single(TowerStructureDesign.DEFAULT_LEG_MATERIAL),
            mat -> {
                structure.setPrimaryMaterial(mat);
                context.session().captureStructureAppearanceChange(context.draft());
            },
            context.pushDraftSnapshot());

        DialogLayoutHelper.formRowLabel(PlotI18n.tr("plugin.powerline.design.part_brace_material"));
        UIUtils.renderMaterialMixPickerControl(
            "tower_brace_mat",
            structure.getBraceMaterial(),
            MaterialMix.single(TowerStructureDesign.DEFAULT_BRACE_MATERIAL),
            mat -> {
                structure.setBraceMaterial(mat);
                for (TowerArm arm : structure.getArms()) {
                    if (arm != null) {
                        arm.setBraceMaterial(mat);
                    }
                }
                context.session().captureStructureAppearanceChange(context.draft());
            },
            context.pushDraftSnapshot());

        if (!structure.getArms().isEmpty()) {
            MaterialMix currentArmMat = structure.getArms().get(0).getMaterial();
            DialogLayoutHelper.formRowLabel(PlotI18n.tr("plugin.powerline.design.part_arm_material"));
            UIUtils.renderMaterialMixPickerControl(
                "tower_arm_mat",
                currentArmMat,
                MaterialMix.single("minecraft:smooth_stone_slab"),
                mat -> {
                    applyArmMaterial(structure, mat);
                    context.session().captureStructureAppearanceChange(context.draft());
                },
                context.pushDraftSnapshot());
        }
    }

    private static void renderToggleBtn(String label, String idSuffix, boolean active, Runnable action) {
        if (active) {
            ImGui.pushStyleColor(ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
        }
        if (ImGui.smallButton(label + "##app_" + idSuffix)) {
            action.run();
        }
        if (active) {
            ImGui.popStyleColor();
        }
    }

    public static void applyPalette(TowerStructureDesign structure, TowerPalette palette) {
        if (structure == null || palette == null) {
            return;
        }
        MaterialMix leg = MaterialMix.single(palette.legBlock());
        MaterialMix brace = MaterialMix.single(palette.braceBlock());
        MaterialMix armMat = MaterialMix.single(palette.armBlock());
        structure.setPrimaryMaterial(leg);
        structure.setBraceMaterial(brace);
        for (TowerArm arm : structure.getArms()) {
            if (arm != null) {
                arm.setMaterial(armMat);
                arm.setBraceMaterial(brace);
            }
        }
    }

    public static void applyBracingAspectRatio(TowerStructureDesign structure, double aspectRatio) {
        if (structure != null) {
            structure.setBracingAspectRatio(aspectRatio);
        }
    }

    public static void applyBracingPattern(TowerStructureDesign structure, BracingPattern pattern) {
        if (structure == null || pattern == null) {
            return;
        }
        for (TowerBay bay : structure.getBays()) {
            if (bay != null) {
                bay.setFrontBackBracing(pattern);
                bay.setSideBracing(pattern);
            }
        }
    }

    public static void applyArmShape(TowerStructureDesign structure, TowerArmShape shape) {
        if (structure == null || shape == null) {
            return;
        }
        for (TowerArm arm : structure.getArms()) {
            if (arm != null) {
                arm.setShape(shape);
                arm.setBracing(shape == TowerArmShape.FLAT ? BracingPattern.NONE : BracingPattern.X);
            }
        }
    }

    public static void applyArmMaterial(TowerStructureDesign structure, MaterialMix material) {
        if (structure == null || material == null) {
            return;
        }
        for (TowerArm arm : structure.getArms()) {
            if (arm != null) {
                arm.setMaterial(material);
            }
        }
    }

    private static BracingPattern resolveSharedBracingPattern(TowerStructureDesign structure) {
        BracingPattern first = null;
        for (TowerBay bay : structure.getBays()) {
            if (bay == null) {
                continue;
            }
            if (first == null) {
                first = bay.getFrontBackBracing();
            } else if (bay.getFrontBackBracing() != first) {
                return null;
            }
        }
        return first;
    }

    private static TowerArmShape resolveSharedArmShape(TowerStructureDesign structure) {
        TowerArmShape first = null;
        for (TowerArm arm : structure.getArms()) {
            if (arm == null) {
                continue;
            }
            if (first == null) {
                first = arm.getShape();
            } else if (arm.getShape() != first) {
                return null;
            }
        }
        return first;
    }

    private static String bracingShortLabel(BracingPattern pattern) {
        return switch (pattern) {
            case X -> "X";
            case V -> "V";
            case K -> "K";
            case SINGLE_DIAGONAL -> PlotI18n.tr("plugin.powerline.design.bracing_single");
            case NONE -> PlotI18n.tr("plugin.powerline.design.bracing_none");
        };
    }

    private static String armShapeLabel(TowerArmShape shape) {
        return switch (shape) {
            case FLAT -> PlotI18n.tr("plugin.powerline.design.arm_shape_flat");
            case TAPERED -> PlotI18n.tr("plugin.powerline.design.arm_shape_tapered");
            case TRUSS -> PlotI18n.tr("plugin.powerline.design.arm_shape_truss");
            default -> shape.name();
        };
    }
}
