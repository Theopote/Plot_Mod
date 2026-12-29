package com.plot.plugin.bridge;

import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.ImInt;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Real ImGui frames without a game window, renderer backend or world. */
final class BridgeImGuiTest {
    @Test void spinClicksAndFailedCardRenderingPreserveHostButtonColor() {
        var context = ImGui.createContext();
        try {
            var io = ImGui.getIO();
            io.setIniFilename(null);
            io.setDisplaySize(800, 600);
            io.setDeltaTime(1f / 60);
            io.getFonts().getTexDataAsRGBA32(new ImInt(), new ImInt());
            var orbit = new BridgeOrbitPreviewRenderer();
            var inspector = new BridgePlanInspector();
            var plan = BeamSectionTest.plan(BeamSectionTest.design(
                BridgeProject.PRESETS.get(BridgeProject.SLAB), 0, 0, 18, 0));
            for (int frame = 0; frame < 9; frame++) {
                io.setMousePos(36, 36);
                io.setMouseDown(0, frame == 2 || frame == 6);
                ImGui.newFrame();
                ImGui.setNextWindowPos(0, 0);
                ImGui.setNextWindowSize(320, 300);
                ImGui.begin("Bridge");
                ImGui.setCursorPos(30, 30);
                ImGui.pushStyleColor(ImGuiCol.Button, 0xff123456);
                try {
                    int host = ImGui.getColorU32(ImGuiCol.Button);
                    boolean spinning = orbit.spinButton("Spin");
                    assertEquals(frame >= 3 && frame < 7, spinning, "frame " + frame);
                    assertEquals(host, ImGui.getColorU32(ImGuiCol.Button));
                    assertThrows(IllegalStateException.class, () ->
                        BridgeOrbitPreviewRenderer.highlighted(true, () -> { throw new IllegalStateException(); }));
                    inspector.render(plan);
                    assertEquals(host, ImGui.getColorU32(ImGuiCol.Button));
                } finally {
                    ImGui.popStyleColor();
                    ImGui.end();
                    ImGui.render();
                }
            }
        } finally {
            ImGui.destroyContext(context);
        }
    }
}
