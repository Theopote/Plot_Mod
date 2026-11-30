package com.plot.plugin.ui;

import com.plot.ui.theme.ThemeManager;
import com.plot.ui.theme.UITheme;
import imgui.ImDrawList;
import imgui.ImGui;

/** 主题感知的插件预设卡片外壳与交互。 */
public final class PluginSelectableCard {
    private PluginSelectableCard() {
    }

    public static Colors current() {
        try {
            return forTheme(ThemeManager.getInstance().getCurrentTheme());
        } catch (Throwable ignored) {
            return forTheme(UITheme.DARK_THEME);
        }
    }

    public static Colors forTheme(UITheme.ThemeColors theme) {
        UITheme.ThemeColors colors = theme != null ? theme : UITheme.DARK_THEME;
        return new Colors(
            colors.controlBackground,
            colors.buttonHovered,
            colors.buttonActive,
            colors.buttonSelected,
            colors.buttonSelectedHovered,
            colors.buttonSelectedActive,
            colors.background,
            colors.border,
            colors.buttonActiveBorder,
            colors.accent,
            colors.text,
            colors.selectedText,
            colors.mutedText);
    }

    public static Frame begin(
            String id,
            float width,
            float height,
            float rounding,
            boolean selected) {
        ImGui.invisibleButton(id, width, height);
        Colors colors = current();
        Frame frame = new Frame(
            ImGui.getItemRectMinX(),
            ImGui.getItemRectMinY(),
            ImGui.getItemRectMaxX(),
            ImGui.getItemRectMaxY(),
            colors,
            selected,
            ImGui.isItemHovered(),
            ImGui.isItemActive(),
            ImGui.isItemClicked(0));
        frame.drawShell(rounding);
        return frame;
    }

    public static void drawCenteredLabel(
            ImDrawList drawList,
            String text,
            float x,
            float y,
            float width,
            int color,
            float horizontalPadding) {
        if (text == null || text.isBlank()) {
            return;
        }
        float maxWidth = Math.max(0f, width - horizontalPadding * 2f);
        String clipped = clipText(text, maxWidth);
        if (clipped.isEmpty()) {
            return;
        }
        float textWidth = ImGui.calcTextSize(clipped).x;
        drawList.addText(x + (width - textWidth) * 0.5f, y, color, clipped);
    }

    private static String clipText(String text, float maxWidth) {
        if (ImGui.calcTextSize(text).x <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        if (ImGui.calcTextSize(ellipsis).x > maxWidth) {
            return "";
        }
        for (int end = text.length(); end > 0; end--) {
            String candidate = text.substring(0, end) + ellipsis;
            if (ImGui.calcTextSize(candidate).x <= maxWidth) {
                return candidate;
            }
        }
        return ellipsis;
    }

    public record Colors(
            int surface,
            int surfaceHovered,
            int surfaceActive,
            int selected,
            int selectedHovered,
            int selectedActive,
            int previewBackground,
            int border,
            int borderHovered,
            int selectedBorder,
            int text,
            int selectedText,
            int mutedText) {
    }

    public static final class Frame {
        private final float x0;
        private final float y0;
        private final float x1;
        private final float y1;
        private final Colors colors;
        private final boolean selected;
        private final boolean hovered;
        private final boolean active;
        private final boolean clicked;

        private Frame(
                float x0,
                float y0,
                float x1,
                float y1,
                Colors colors,
                boolean selected,
                boolean hovered,
                boolean active,
                boolean clicked) {
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
            this.colors = colors;
            this.selected = selected;
            this.hovered = hovered;
            this.active = active;
            this.clicked = clicked;
        }

        private void drawShell(float rounding) {
            ImDrawList drawList = ImGui.getWindowDrawList();
            int background = selected
                ? (active ? colors.selectedActive() : hovered ? colors.selectedHovered() : colors.selected())
                : (active ? colors.surfaceActive() : hovered ? colors.surfaceHovered() : colors.surface());
            int border = selected
                ? colors.selectedBorder()
                : hovered ? colors.borderHovered() : colors.border();
            float thickness = selected || hovered ? 2f : 1f;
            drawList.addRectFilled(x0, y0, x1, y1, background, rounding);
            drawList.addRect(x0, y0, x1, y1, border, rounding, 0, thickness);
        }

        public float x0() {
            return x0;
        }

        public float y0() {
            return y0;
        }

        public float x1() {
            return x1;
        }

        public float y1() {
            return y1;
        }

        public Colors colors() {
            return colors;
        }

        public boolean hovered() {
            return hovered;
        }

        public boolean clicked() {
            return clicked;
        }

        public int labelColor() {
            return selected ? colors.selectedText() : colors.text();
        }

        public int secondaryTextColor() {
            return selected ? colors.selectedText() : colors.mutedText();
        }
    }
}
