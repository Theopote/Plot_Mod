package com.plot.plugin.bridge;

import com.plot.ui.component.UIUtils;
import imgui.ImGui;
import java.io.IOException;
import java.util.*;

/** Side projections baked from the catalog fixtures. Never used by the planner. */
final class BridgePresetViews {
    private BridgePresetViews() {}

    private static final Map<String, String[]> VIEWS = load();

    private static Map<String, String[]> load() {
        var result = new HashMap<String, String[]>();
        try (var stream = BridgePresetViews.class.getResourceAsStream("/assets/plot/bridge/presets.properties")) {
            if (stream == null) return Map.of();
            var source = new Properties();
            source.load(stream);
            for (String id : source.stringPropertyNames())
                result.put(id, source.getProperty(id).split("/"));
        } catch (IOException | IllegalArgumentException ignored) {
            return Map.of();
        }
        return Map.copyOf(result);
    }

    static String projection(String id) {
        return String.join("/", VIEWS.getOrDefault(id, new String[0]));
    }

    static boolean card(String id, String title, float width) {
        ImGui.beginGroup();
        float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
        float height = 66;
        boolean clicked = ImGui.button("##preview_" + id, width, height);
        var rows = VIEWS.get(id);
        if (rows != null) {
            var draw = ImGui.getWindowDrawList();
            draw.pushClipRect(x + 2, y + 2, x + width - 2, y + height - 2, true);
            float scale = Math.min((width - 8) / rows[0].length(), (height - 8) / rows.length);
            float ox = x + (width - rows[0].length() * scale) / 2;
            float oy = y + (height - rows.length * scale) / 2;
            for (int r = 0; r < rows.length; r++) {
                String row = rows[r];
                for (int i = 0, j; i < row.length(); i = j) {
                    char type = row.charAt(i);
                    j = i + 1;
                    while (j < row.length() && row.charAt(j) == type) j++;
                    if (type != '0') draw.addRectFilled(ox + i * scale, oy + r * scale,
                        ox + j * scale, oy + (r + 1) * scale, type == '2' ? 0xff7cd9ff : 0xffe6ceac);
                }
            }
            draw.popClipRect();
        }
        clicked |= ImGui.button(title + "##style_" + id, width, 0);
        ImGui.endGroup();
        if (ImGui.isItemHovered()) UIUtils.setTooltip(title);
        return clicked;
    }
}
