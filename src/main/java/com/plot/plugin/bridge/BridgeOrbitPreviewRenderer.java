package com.plot.plugin.bridge;

import com.plot.core.material.BlockColorRegistry;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;

import java.util.*;

/**
 * 桥梁设计插件的交互式纯 ImDrawList 3D 轨道体素预览器。
 * <p>
 * 复用真实的 {@link BridgePlanner#plan} 在虚拟平坦地面上生成精确体素并做表面剔除，
 * 支持左键拖拽旋转、滚轮缩放、快捷视角（3D / 正视 / 侧视 / 自动转 / 重置）与居中包围盒取景。
 */
final class BridgeOrbitPreviewRenderer {
    private static final int MAX_CACHE = 48;
    private static final int MAX_RENDER_VOXELS = 2400;
    private static final UUID PREVIEW_JOB = new UUID(0x4252494447453344L, 0x5052455649455700L);
    private static final int DECK_Y = 64;
    private static final int GROUND_Y = 50;

    record Voxel(float x, float y, float z, int topAbgr, int leftAbgr, int rightAbgr) {}

    record CompiledModel(List<Voxel> voxels, float cx, float cy, float cz, float radius,
                         int totalBlocks, boolean valid) {
        static final CompiledModel EMPTY = new CompiledModel(List.of(), 0, 0, 0, 1f, 0, false);
    }

    private record CacheKey(Section section, int length) {}

    private static final Map<CacheKey, CompiledModel> MODEL_CACHE = Collections.synchronizedMap(
        new LinkedHashMap<>(MAX_CACHE + 1, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<CacheKey, CompiledModel> eldest) {
                return size() > MAX_CACHE;
            }
        });

    private float yawDeg = -34f;
    private float pitchDeg = 22f;
    private float zoom = 1.0f;
    private boolean autoSpin = false;
    private long lastFrameNs = System.nanoTime();

    private static String tr(String key) {
        return PlotI18n.tr("plugin.bridge." + key);
    }

    void resetView() {
        yawDeg = -34f;
        pitchDeg = 22f;
        zoom = 1.0f;
        autoSpin = false;
    }

    float yawDeg() { return yawDeg; }
    float pitchDeg() { return pitchDeg; }
    float zoom() { return zoom; }

    static int previewLengthFor(Section section) {
        if (section == null) return 36;
        return section.stay() == null ? 36 : 72;
    }

    static CompiledModel compile(Section section) {
        return compile(section, previewLengthFor(section));
    }

    static CompiledModel compile(Section section, int length) {
        if (section == null) return CompiledModel.EMPTY;
        int clampedLen = Math.clamp(length, 12, 72);
        CacheKey key = new CacheKey(section, clampedLen);
        CompiledModel cached = MODEL_CACHE.get(key);
        if (cached != null) return cached;

        CompiledModel built = buildModel(section, clampedLen);
        MODEL_CACHE.put(key, built);
        return built;
    }

    private static CompiledModel buildModel(Section section, int length) {
        try {
            // 预览使用无引道的干净副本，避免引道在无真实地形下失败
            Section clean = section.approach() != null && section.approach().enabled()
                ? new Section(section.structure(), section.spanCount(), section.width(), section.thickness(),
                    section.materials(), section.box(), section.twin(), section.support(),
                    section.abutment(), null, section.crossSection(), section.arch(), section.frame(),
                    section.truss(), section.stay(), section.trestle(), section.cover(), section.decor())
                : section;
            int half = length / 2;
            Design sample = Design.draft("preview3d")
                .edit("preview3d", new Alignment(Space.WORLD_XZ, -half, 0, half, 0), DECK_Y, clean);
            var planKey = new BridgePlacementPlan.Key("preview", sample.id(), sample.revision(),
                "preview", "preview", "preview", "preview", "preview", "preview", "preview", "preview");
            BridgePlacementPlan plan = BridgePlanner.plan(sample, planKey, PREVIEW_JOB, new PreviewLandSite());
            return fromWrites(plan.writes());
        } catch (RuntimeException ignored) {
            return CompiledModel.EMPTY;
        }
    }

    static CompiledModel fromWrites(List<BridgePlacementPlan.Write> writes) {
        if (writes == null || writes.isEmpty()) return CompiledModel.EMPTY;
        record Pos(int x, int y, int z) {}
        Set<Pos> occupied = new HashSet<>(writes.size() * 2);
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (var w : writes) {
            occupied.add(new Pos(w.x(), w.y(), w.z()));
            if (w.x() < minX) minX = w.x();
            if (w.x() > maxX) maxX = w.x();
            if (w.y() < minY) minY = w.y();
            if (w.y() > maxY) maxY = w.y();
            if (w.z() < minZ) minZ = w.z();
            if (w.z() > maxZ) maxZ = w.z();
        }
        List<BridgePlacementPlan.Write> surface = new ArrayList<>(writes.size());
        for (var w : writes) {
            int x = w.x(), y = w.y(), z = w.z();
            boolean enclosed = occupied.contains(new Pos(x + 1, y, z))
                && occupied.contains(new Pos(x - 1, y, z))
                && occupied.contains(new Pos(x, y + 1, z))
                && occupied.contains(new Pos(x, y - 1, z))
                && occupied.contains(new Pos(x, y, z + 1))
                && occupied.contains(new Pos(x, y, z - 1));
            if (!enclosed) surface.add(w);
        }
        int step = surface.size() > MAX_RENDER_VOXELS
            ? Math.max(1, (int) Math.ceil((double) surface.size() / MAX_RENDER_VOXELS))
            : 1;
        List<Voxel> voxels = new ArrayList<>(Math.min(surface.size(), MAX_RENDER_VOXELS));
        for (int i = 0; i < surface.size(); i += step) {
            var w = surface.get(i);
            int argb = colorForState(w.state());
            voxels.add(new Voxel(w.x(), w.y(), w.z(),
                shadeAbgr(argb, 1.0f),
                shadeAbgr(argb, 0.80f),
                shadeAbgr(argb, 0.64f)));
        }
        float cx = (minX + maxX) * 0.5f;
        float cy = (minY + maxY) * 0.5f;
        float cz = (minZ + maxZ) * 0.5f;
        float dx = maxX - minX + 1f;
        float dy = maxY - minY + 1f;
        float dz = maxZ - minZ + 1f;
        float radius = Math.max(2f, (float) Math.sqrt(dx * dx + dy * dy + dz * dz) * 0.5f);
        return new CompiledModel(List.copyOf(voxels), cx, cy, cz, radius, writes.size(), true);
    }

    private static int colorForState(String state) {
        if (state == null || state.isBlank()) return 0xFF909090;
        int bracket = state.indexOf('[');
        String id = bracket >= 0 ? state.substring(0, bracket).strip() : state.strip();
        return BlockColorRegistry.colorFor(id);
    }

    private static int shadeAbgr(int argb, float factor) {
        int r = Math.clamp(Math.round(((argb >> 16) & 0xFF) * factor), 0, 255);
        int g = Math.clamp(Math.round(((argb >> 8) & 0xFF) * factor), 0, 255);
        int b = Math.clamp(Math.round((argb & 0xFF) * factor), 0, 255);
        return (0xFF << 24) | (b << 16) | (g << 8) | r;
    }

    static boolean highlighted(boolean active, java.util.function.BooleanSupplier draw) {
        if (!active) return draw.getAsBoolean();
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
        try {
            return draw.getAsBoolean();
        } finally {
            ImGui.popStyleColor();
        }
    }

    boolean spinButton(String label) {
        if (highlighted(autoSpin, () -> ImGui.smallButton(label))) autoSpin = !autoSpin;
        return autoSpin;
    }

    private static String nextView(String key) {
        String label = tr(key);
        float remaining = ImGui.getCursorScreenPosX() + ImGui.getContentRegionAvailX() - ImGui.getItemRectMaxX();
        if (remaining >= 4 + ImGui.calcTextSize(label).x + 2 * ImGui.getStyle().getFramePaddingX())
            ImGui.sameLine(0, 4);
        return label;
    }

    void render(String id, Section section, float width, float height) {
        BridgeUi.wrap(tr("orbit_sample"));
        renderModel(id, compile(section), width, height);
    }

    void renderModel(String id, CompiledModel model, float width, float height) {
        ImGui.pushID(id);
        try {
            // 快捷视角栏
            if (ImGui.smallButton("3D")) { yawDeg = -34f; pitchDeg = 22f; autoSpin = false; }
            if (ImGui.smallButton(nextView("view_front"))) { yawDeg = 0f; pitchDeg = 6f; autoSpin = false; }
            if (ImGui.smallButton(nextView("view_side"))) { yawDeg = -90f; pitchDeg = 8f; autoSpin = false; }
            spinButton(nextView("view_spin"));
            if (ImGui.smallButton(nextView("view_reset"))) { resetView(); }

            long now = System.nanoTime();
            float dt = Math.min(0.1f, (now - lastFrameNs) / 1_000_000_000f);
            lastFrameNs = now;
            if (autoSpin) {
                yawDeg = (yawDeg + dt * 28f) % 360f;
            }

            float boxW = Math.max(80f, width);
            float boxH = Math.max(80f, height);
            float x0 = ImGui.getCursorScreenPosX();
            float y0 = ImGui.getCursorScreenPosY();
            ImGui.invisibleButton("##orbit_canvas", boxW, boxH);
            boolean hovered = ImGui.isItemHovered();
            boolean active = ImGui.isItemActive();
            if (active && ImGui.isMouseDragging(0)) {
                autoSpin = false;
                yawDeg += ImGui.getIO().getMouseDeltaX() * 0.65f;
                pitchDeg = Math.clamp(pitchDeg + ImGui.getIO().getMouseDeltaY() * 0.55f, -75f, 80f);
            }
            if (hovered) {
                float wheel = ImGui.getIO().getMouseWheel();
                if (Math.abs(wheel) > 1e-4f) {
                    zoom = Math.clamp(zoom * (wheel > 0 ? 1.12f : 0.89f), 0.45f, 2.8f);
                    // 消费滚轮，避免右侧扩展面板跟随上下滚动（同建筑/电力轨道预览）
                    ImGui.getIO().setMouseWheel(0f);
                }
                if (ImGui.isMouseDoubleClicked(0)) {
                    resetView();
                }
            }

            ImDrawList draw = ImGui.getWindowDrawList();
            draw.pushClipRect(x0, y0, x0 + boxW, y0 + boxH, true);
            try {
                drawModel(draw, model, x0, y0, boxW, boxH);
            } finally {
                draw.popClipRect();
            }
        } finally {
            ImGui.popID();
        }
    }

    private void drawModel(ImDrawList draw, CompiledModel model, float x0, float y0, float boxW, float boxH) {
        draw.addRectFilled(x0, y0, x0 + boxW, y0 + boxH, PluginUiColors.PANEL_BG_DARK, 4f);
        draw.addRect(x0, y0, x0 + boxW, y0 + boxH, PluginUiColors.PANEL_BORDER, 4f);

        if (!model.valid() || model.voxels().isEmpty()) {
            String msg = tr("preview_3d_unavailable");
            float tw = ImGui.calcTextSize(msg).x;
            draw.addText(x0 + (boxW - tw) * 0.5f, y0 + boxH * 0.5f - 7f, PluginUiColors.HINT_GRAY, msg);
            return;
        }

        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        float cosY = (float) Math.cos(yaw), sinY = (float) Math.sin(yaw);
        float cosP = (float) Math.cos(pitch), sinP = (float) Math.sin(pitch);

        float fitScale = Math.min(boxW, boxH) * 0.44f / Math.max(1f, model.radius()) * zoom;
        float centerX = x0 + boxW * 0.5f;
        float centerY = y0 + boxH * 0.5f;

        // Project & depth-sort voxels
        int count = model.voxels().size();
        float[] sx = new float[count];
        float[] sy = new float[count];
        float[] depth = new float[count];
        Integer[] order = new Integer[count];
        for (int i = 0; i < count; i++) {
            Voxel v = model.voxels().get(i);
            float dx = v.x() - model.cx();
            float dy = v.y() - model.cy();
            float dz = v.z() - model.cz();
            float rx = dx * cosY - dz * sinY;
            float rz = dx * sinY + dz * cosY;
            float ry = dy * cosP - rz * sinP;
            float rd = dy * sinP + rz * cosP;
            sx[i] = centerX + rx * fitScale;
            sy[i] = centerY - ry * fitScale;
            depth[i] = rd;
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingDouble(i -> depth[i]));

        // Cube basis vectors in screen space
        float ux = cosY * fitScale * 0.52f;
        float uy = sinY * sinP * fitScale * 0.52f;
        float vx = -sinY * fitScale * 0.52f;
        float vy = cosY * sinP * fitScale * 0.52f;
        float wy = -cosP * fitScale * 0.52f;

        boolean drawTop = cosP >= -0.05f;
        float halfFace = Math.max(1.2f, fitScale * 0.55f);

        for (int idx : order) {
            float px = sx[idx];
            float py = sy[idx];
            if (px < x0 - halfFace * 2 || px > x0 + boxW + halfFace * 2
                || py < y0 - halfFace * 2 || py > y0 + boxH + halfFace * 2) continue;
            Voxel v = model.voxels().get(idx);
            if (fitScale < 2.2f) {
                draw.addRectFilled(px - halfFace, py - halfFace, px + halfFace, py + halfFace, v.topAbgr());
            } else {
                // Top face
                if (drawTop) {
                    draw.addQuadFilled(
                        px - ux - vx, py - uy - vy + wy,
                        px + ux - vx, py + uy - vy + wy,
                        px + ux + vx, py + uy + vy + wy,
                        px - ux + vx, py - uy + vy + wy,
                        v.topAbgr());
                }
                // Two visible vertical faces based on camera orientation
                float sxSign = sinY >= 0 ? 1f : -1f;
                float szSign = cosY >= 0 ? 1f : -1f;
                // X-facing side
                draw.addQuadFilled(
                    px + ux * sxSign - vx, py + uy * sxSign - vy + wy,
                    px + ux * sxSign + vx, py + uy * sxSign + vy + wy,
                    px + ux * sxSign + vx, py + uy * sxSign + vy - wy,
                    px + ux * sxSign - vx, py + uy * sxSign - vy - wy,
                    v.leftAbgr());
                // Z-facing side
                draw.addQuadFilled(
                    px - ux + vx * szSign, py - uy + vy * szSign + wy,
                    px + ux + vx * szSign, py + uy + vy * szSign + wy,
                    px + ux + vx * szSign, py + uy + vy * szSign - wy,
                    px - ux + vx * szSign, py - uy + vy * szSign - wy,
                    v.rightAbgr());
            }
        }

        String hud = String.format(Locale.ROOT, "%.2f° %d%%", ((yawDeg % 360f) + 360f) % 360f, Math.round(zoom * 100f));
        draw.addText(x0 + 6f, y0 + boxH - 16f, PluginUiColors.LEGEND, hud);
    }

    /** 无世界依赖的虚拟平坦陆地，用于 3D 预览离线体素生成。 */
    private static final class PreviewLandSite implements BridgeSupports.Land {
        @Override
        public BridgeSupports.Sample probe(BridgeSupports.Cell c, int y) {
            return y <= GROUND_Y
                ? BridgeSupports.Sample.of(BridgeSupports.Kind.SUPPORT_GROUND, "minecraft:stone")
                : BridgeSupports.Sample.air();
        }

        @Override
        public int columnTopY(BridgeSupports.Cell c, int fallback) {
            return GROUND_Y;
        }

        @Override
        public String verifyMaterial(String state) {
            return state == null || state.isBlank() ? "minecraft:stone" : state;
        }

        @Override
        public void checkColumn(int x, int z, int bottom, int top) {
            if (bottom < -64 || top > 320 || top <= bottom) {
                throw new IllegalArgumentException("bounds");
            }
        }
    }
}
