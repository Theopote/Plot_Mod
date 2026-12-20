package com.plot.plugin.powerline.ui;

import com.plot.core.block.BlockSpec;
import com.plot.plugin.powerline.design.AttachmentRole;
import com.plot.plugin.powerline.design.ConductorAttachment;
import com.plot.plugin.powerline.design.PoleDesign;
import com.plot.plugin.powerline.preview.BlockPreviewColors;
import com.plot.plugin.powerline.preview.PoleVoxelPreviewModel;
import com.plot.plugin.powerline.preview.PoleVoxelizer;
import com.plot.plugin.powerline.preview.PreviewVoxel;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCol;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 杆塔交互式 3D 轨道预览渲染器（纯 ImDrawList 正交 3D 投影，零 FBO 开销）。
 * <p>
 * 支持左键拖拽旋转（Yaw + Pitch）、滚轮缩放、双击复位、自动缓慢旋转、
 * 地面参考网格、3D 导线挂点与出线示意，以及大塔内部体素剔除优化。
 */
public final class PowerLineOrbitPreviewRenderer {
    public static final float DEFAULT_YAW = 32f;
    public static final float DEFAULT_PITCH = 18f;
    public static final float DEFAULT_ZOOM = 1.0f;
    public static final float MIN_PITCH = -20f;
    public static final float MAX_PITCH = 60f;
    public static final float MIN_ZOOM = 0.55f;
    public static final float MAX_ZOOM = 3.2f;

    private static final float DRAG_DEG_PER_PIXEL = 0.45f;
    private static final float ZOOM_WHEEL_STEP = 0.14f;
    private static final float AUTO_ROTATE_DEG_PER_SEC = 22f;
    private static final int BEVEL_PART_LIMIT = 900;
    private static final float FACE_SHADE_SIDE = 0.70f;
    private static final float FACE_SHADE_FRONT = 0.88f;
    private static final float FACE_SHADE_TOP = 1.06f;
    private static final float FACE_SHADE_BOTTOM = 0.56f;
    private static final int SHADE_RGB_FLOOR = 28;

    private float yawDeg = DEFAULT_YAW;
    private float pitchDeg = DEFAULT_PITCH;
    private float zoom = DEFAULT_ZOOM;
    private boolean autoRotate = false;

    private String cachedKey;
    private PoleVoxelPreviewModel cachedModel;
    private final List<Part> parts = new ArrayList<>();
    private float sortedYaw = Float.NaN;
    private float sortedPitch = Float.NaN;

    public float yawDeg() {
        return yawDeg;
    }

    public float pitchDeg() {
        return pitchDeg;
    }

    public float zoom() {
        return zoom;
    }

    public boolean isAutoRotate() {
        return autoRotate;
    }

    public void resetView() {
        yawDeg = DEFAULT_YAW;
        pitchDeg = DEFAULT_PITCH;
        zoom = DEFAULT_ZOOM;
    }

    public void setFrontView() {
        yawDeg = 0f;
        pitchDeg = 0f;
        autoRotate = false;
    }

    public void setSideView() {
        yawDeg = 90f;
        pitchDeg = 0f;
        autoRotate = false;
    }

    public void setIsometricView() {
        yawDeg = DEFAULT_YAW;
        pitchDeg = DEFAULT_PITCH;
    }

    /** 渲染顶部快捷视角工具栏（3D / 正视 / 侧视 / 自动转 / 重置），窄列自动换行。 */
    public void renderToolbar() {
        float avail = ImGui.getContentRegionAvailX();
        boolean compact = avail < 260f;
        renderViewButton(
            PlotI18n.tr("plugin.powerline.orbit.view_3d"),
            "orbit_3d",
            Math.abs(pitchDeg) > 1f,
            this::setIsometricView);
        ImGui.sameLine(0f, 4f);
        renderViewButton(
            PlotI18n.tr("plugin.powerline.orbit.view_front"),
            "orbit_front",
            Math.abs(yawDeg) < 1f && Math.abs(pitchDeg) < 1f,
            this::setFrontView);
        ImGui.sameLine(0f, 4f);
        renderViewButton(
            PlotI18n.tr("plugin.powerline.orbit.view_side"),
            "orbit_side",
            Math.abs(Math.abs(yawDeg) - 90f) < 1f && Math.abs(pitchDeg) < 1f,
            this::setSideView);
        if (!compact) {
            ImGui.sameLine(0f, 4f);
        }
        renderViewButton(
            PlotI18n.tr("plugin.powerline.orbit.auto_rotate"),
            "orbit_auto",
            autoRotate,
            () -> autoRotate = !autoRotate);
        ImGui.sameLine(0f, 4f);
        if (ImGui.smallButton(PlotI18n.tr("plugin.powerline.orbit.reset") + "##orbit_reset")) {
            resetView();
        }
    }

    private static void renderViewButton(String label, String idSuffix, boolean active, Runnable action) {
        if (active) {
            ImGui.pushStyleColor(ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
        }
        if (ImGui.smallButton(label + "##" + idSuffix)) {
            action.run();
        }
        if (active) {
            ImGui.popStyleColor();
        }
    }

    /** 渲染可交互 3D 预览区域。 */
    public void render(PoleDesign design, String cacheKey, float height) {
        float width = Math.max(160f, ImGui.getContentRegionAvailX());
        float safeHeight = Math.max(160f, height);
        float left = ImGui.getCursorScreenPosX();
        float top = ImGui.getCursorScreenPosY();
        float right = left + width;
        float bottom = top + safeHeight;

        ImGui.invisibleButton("##powerline_orbit_viewport", width, safeHeight);
        handleOrbitControls();

        if (autoRotate && !(ImGui.isItemActive() && ImGui.isMouseDragging(0))) {
            float dt = Math.clamp(ImGui.getIO().getDeltaTime(), 0f, 0.1f);
            yawDeg = normalizeYaw(yawDeg + AUTO_ROTATE_DEG_PER_SEC * dt);
        }

        ImDrawList draw = ImGui.getWindowDrawList();
        draw.addRectFilled(left, top, right, bottom, PluginUiColors.PANEL_BG_DARK, 4f);
        draw.addRect(left, top, right, bottom, PluginUiColors.PANEL_BORDER, 4f, 0, 1f);

        ensureCached(design, cacheKey);
        if (cachedModel == null || parts.isEmpty()) {
            return;
        }

        float radY = (float) Math.toRadians(yawDeg);
        float radP = (float) Math.toRadians(pitchDeg);
        float sinY = (float) Math.sin(radY);
        float cosY = (float) Math.cos(radY);
        float sinP = (float) Math.sin(radP);
        float cosP = (float) Math.cos(radP);

        // 视线方向向量（指向相机）
        float vx = sinY * cosP;
        float vy = sinP;
        float vz = cosY * cosP;

        if (yawDeg != sortedYaw || pitchDeg != sortedPitch) {
            parts.sort(Comparator.comparingDouble((Part p) ->
                    ((p.x0 + p.x1) * 0.5f) * vx
                        + ((p.y0 + p.y1) * 0.5f) * vy
                        + ((p.z0 + p.z1) * 0.5f) * vz)
                .thenComparingDouble(p -> p.y0)
                .thenComparingDouble(p -> p.x0)
                .thenComparingDouble(p -> p.z0));
            sortedYaw = yawDeg;
            sortedPitch = pitchDeg;
        }

        // 计算投影包围盒（含少量挂点外延）
        float minU = Float.POSITIVE_INFINITY;
        float maxU = Float.NEGATIVE_INFINITY;
        float minV = Float.POSITIVE_INFINITY;
        float maxV = Float.NEGATIVE_INFINITY;
        float[][] corners = modelCorners(cachedModel);
        for (float[] c : corners) {
            float u = projectU(c[0], c[2], sinY, cosY);
            float v = projectV(c[0], c[1], c[2], sinY, cosY, sinP, cosP);
            minU = Math.min(minU, u);
            maxU = Math.max(maxU, u);
            minV = Math.min(minV, v);
            maxV = Math.max(maxV, v);
        }
        float spanU = Math.max(2.0f, maxU - minU);
        float spanV = Math.max(2.0f, maxV - minV);
        float pad = 14f;
        float scale = zoom * Math.min((width - pad * 2f) / spanU, (safeHeight - pad * 2f) / spanV);
        if (scale <= 0f) {
            return;
        }
        float ox = left + width * 0.5f - (minU + maxU) * 0.5f * scale;
        float oy = top + safeHeight * 0.5f - (minV + maxV) * 0.5f * scale;
        OrbitView view = new OrbitView(sinY, cosY, sinP, cosP, vx, vy, vz, scale, ox, oy);

        draw.pushClipRect(left + 1f, top + 1f, right - 1f, bottom - 1f, true);
        drawGroundGrid(draw, view, cachedModel);
        boolean drawBevel = parts.size() <= BEVEL_PART_LIMIT && scale >= 2.2f;
        for (Part p : parts) {
            drawPart(draw, view, p, drawBevel);
        }
        drawAttachmentsOverlay(draw, view, design, cachedModel);
        draw.popClipRect();

        // 右下角轻量提示
        String angleBadge = String.format(java.util.Locale.ROOT, "%.0f°  %.0f%%", yawDeg, zoom * 100f);
        draw.addText(left + 8f, bottom - ImGui.getFontSize() - 6f, 0x99CCCCCC, angleBadge);
    }

    private void handleOrbitControls() {
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("plugin.powerline.orbit.hint"));
            if (ImGui.isMouseDoubleClicked(0)) {
                resetView();
                return;
            }
            float wheel = ImGui.getIO().getMouseWheel();
            if (wheel != 0f) {
                zoom = Math.clamp(zoom + wheel * ZOOM_WHEEL_STEP, MIN_ZOOM, MAX_ZOOM);
                ImGui.getIO().setMouseWheel(0f);
            }
        }
        // 拖拽旋转不要求鼠标停留在预览框内，移出窄预览列仍可丝滑旋转
        if (ImGui.isItemActive() && ImGui.isMouseDragging(0)) {
            autoRotate = false;
            yawDeg = normalizeYaw(yawDeg - ImGui.getIO().getMouseDeltaX() * DRAG_DEG_PER_PIXEL);
            pitchDeg = Math.clamp(
                pitchDeg + ImGui.getIO().getMouseDeltaY() * DRAG_DEG_PER_PIXEL,
                MIN_PITCH,
                MAX_PITCH);
        }
    }

    private void ensureCached(PoleDesign design, String key) {
        String effectiveKey = key != null ? key : (design != null ? design.getId() : "");
        if (effectiveKey.equals(cachedKey) && cachedModel != null) {
            return;
        }
        cachedKey = effectiveKey;
        parts.clear();
        sortedYaw = Float.NaN;
        sortedPitch = Float.NaN;
        if (design == null) {
            cachedModel = null;
            return;
        }
        cachedModel = PoleVoxelizer.voxelize(design, effectiveKey);
        parts.addAll(buildCulledParts(cachedModel));
    }

    /** 构造可见体素表，剔除被 6 邻实心方块完全包裹的内部体素以保证大塔 60 FPS。 */
    static List<Part> buildCulledParts(PoleVoxelPreviewModel model) {
        if (model == null || model.isEmpty()) {
            return List.of();
        }
        List<PreviewVoxel> voxels = model.voxels();
        Set<Long> solidOccupied = new HashSet<>(voxels.size() * 2);
        for (PreviewVoxel v : voxels) {
            if (isFullSolidCube(v.blockId())) {
                solidOccupied.add(packPos(v.x(), v.y(), v.z()));
            }
        }
        List<Part> out = new ArrayList<>(voxels.size());
        for (PreviewVoxel v : voxels) {
            if (isFullSolidCube(v.blockId()) && isInterior(v.x(), v.y(), v.z(), solidOccupied)) {
                continue;
            }
            out.add(createPart(v));
        }
        return out;
    }

    private static boolean isInterior(int x, int y, int z, Set<Long> solid) {
        return solid.contains(packPos(x + 1, y, z))
            && solid.contains(packPos(x - 1, y, z))
            && solid.contains(packPos(x, y + 1, z))
            && solid.contains(packPos(x, y - 1, z))
            && solid.contains(packPos(x, y, z + 1))
            && solid.contains(packPos(x, y, z - 1));
    }

    private static long packPos(int x, int y, int z) {
        return (((long) (x + 2048)) << 26) | (((long) (y + 2048)) << 13) | (z + 2048L);
    }

    private static boolean isFullSolidCube(String rawBlockId) {
        String id = BlockPreviewColors.baseBlockId(rawBlockId);
        if (id == null) {
            return true;
        }
        return !id.endsWith("_fence")
            && !id.endsWith("_wall")
            && !id.endsWith("_slab")
            && !id.endsWith("iron_bars")
            && !id.endsWith("chain")
            && !id.endsWith("lightning_rod")
            && !id.endsWith("trapdoor")
            && !id.endsWith("lantern")
            && !id.endsWith("vine")
            && !id.endsWith("cobweb");
    }

    private static Part createPart(PreviewVoxel v) {
        String id = BlockPreviewColors.baseBlockId(v.blockId());
        int color = BlockPreviewColors.colorFor(v.blockId());
        float x = v.x();
        float y = v.y();
        float z = v.z();
        if (id != null && (id.endsWith("chain") || id.endsWith("lightning_rod"))) {
            return new Part(x + 0.36f, y, z + 0.36f, x + 0.64f, y + 1f, z + 0.64f, color);
        }
        if (id != null && (id.endsWith("_fence") || id.endsWith("iron_bars"))) {
            return new Part(x + 0.30f, y, z + 0.30f, x + 0.70f, y + 1f, z + 0.70f, color);
        }
        if (id != null && id.endsWith("_slab")) {
            BlockSpec spec = BlockSpec.parse(v.blockId());
            boolean top = "top".equals(spec.property("type"));
            return new Part(x, y + (top ? 0.5f : 0f), z, x + 1f, y + (top ? 1f : 0.5f), z + 1f, color);
        }
        if (id != null && id.endsWith("trapdoor")) {
            return new Part(x, y, z, x + 1f, y + 0.22f, z + 1f, color);
        }
        return new Part(x, y, z, x + 1f, y + 1f, z + 1f, color);
    }

    private static void drawGroundGrid(ImDrawList draw, OrbitView view, PoleVoxelPreviewModel model) {
        float y = model.minY();
        int halfSpan = Math.max(4, Math.max(model.widthX(), model.widthZ()) / 2 + 2);
        int step = halfSpan > 16 ? 4 : (halfSpan > 8 ? 2 : 1);
        float cx = (model.minX() + model.maxX() + 1) * 0.5f;
        float cz = (model.minZ() + model.maxZ() + 1) * 0.5f;
        int minG = -((halfSpan / step) * step);
        int maxG = -minG;
        int gridColor = 0x30FFFFFF;
        int axisColor = 0x5577AAEE;
        for (int g = minG; g <= maxG; g += step) {
            int col = g == 0 ? axisColor : gridColor;
            draw.addLine(
                view.sx(cx + g, cz + minG), view.sy(cx + g, y, cz + minG),
                view.sx(cx + g, cz + maxG), view.sy(cx + g, y, cz + maxG),
                col, 1.0f);
            draw.addLine(
                view.sx(cx + minG, cz + g), view.sy(cx + minG, y, cz + g),
                view.sx(cx + maxG, cz + g), view.sy(cx + maxG, y, cz + g),
                col, 1.0f);
        }
    }

    private static void drawAttachmentsOverlay(
            ImDrawList draw,
            OrbitView view,
            PoleDesign design,
            PoleVoxelPreviewModel model) {
        if (design == null || !design.hasEnabledAttachments()) {
            return;
        }
        float stubLen = Math.max(2.0f, Math.min(8.0f, model.heightY() * 0.14f));
        var structure = design.hasTowerStructure() ? design.getTowerStructure() : null;
        for (ConductorAttachment att : design.getAttachments()) {
            if (att == null || !att.isEnabled()) {
                continue;
            }
            var local = com.plot.plugin.powerline.design.TowerArmAttachmentBinding.resolveLocalOffsets(att, structure);
            float ax = 0.5f + (float) local.lateral();
            float ay = (float) local.vertical();
            float az = 0.5f + (float) local.longitudinal();
            boolean topWire = att.getRole() == AttachmentRole.TOP_WIRE;
            int wireCol = topWire ? 0xCC60D8FF : 0xCCFFD54F;
            int dotCol = topWire ? 0xFF80E8FF : 0xFFFFB74D;

            float sx0 = view.sx(ax, az - stubLen);
            float sy0 = view.sy(ax, ay - stubLen * 0.15f, az - stubLen);
            float sxm = view.sx(ax, az);
            float sym = view.sy(ax, ay, az);
            float sx1 = view.sx(ax, az + stubLen);
            float sy1 = view.sy(ax, ay - stubLen * 0.15f, az + stubLen);
            draw.addLine(sx0, sy0, sxm, sym, wireCol, 1.4f);
            draw.addLine(sxm, sym, sx1, sy1, wireCol, 1.4f);
            draw.addCircleFilled(sxm, sym, Math.clamp(view.scale * 0.25f, 2.2f, 4.2f), dotCol);
        }
    }

    private static void drawPart(ImDrawList draw, OrbitView v, Part p, boolean bevel) {
        float fx = v.vx >= 0f ? p.x1 : p.x0;
        float fy = v.vy >= 0f ? p.y1 : p.y0;
        float fz = v.vz >= 0f ? p.z1 : p.z0;
        // X 侧面
        drawFace(draw, v, p.color, FACE_SHADE_SIDE, bevel,
            fx, p.y0, p.z0, fx, p.y0, p.z1, fx, p.y1, p.z1, fx, p.y1, p.z0);
        // Z 正/背面
        drawFace(draw, v, p.color, FACE_SHADE_FRONT, bevel,
            p.x0, p.y0, fz, p.x1, p.y0, fz, p.x1, p.y1, fz, p.x0, p.y1, fz);
        // Y 顶/底面
        float yShade = v.vy >= 0f ? FACE_SHADE_TOP : FACE_SHADE_BOTTOM;
        drawFace(draw, v, p.color, yShade, bevel,
            p.x0, fy, p.z0, p.x1, fy, p.z0, p.x1, fy, p.z1, p.x0, fy, p.z1);
    }

    private static void drawFace(
            ImDrawList draw,
            OrbitView v,
            int argb,
            float shadeMul,
            boolean bevel,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3) {
        float sx0 = v.sx(x0, z0);
        float sy0 = v.sy(x0, y0, z0);
        float sx1 = v.sx(x1, z1);
        float sy1 = v.sy(x1, y1, z1);
        float sx2 = v.sx(x2, z2);
        float sy2 = v.sy(x2, y2, z2);
        float sx3 = v.sx(x3, z3);
        float sy3 = v.sy(x3, y3, z3);
        draw.addQuadFilled(sx0, sy0, sx1, sy1, sx2, sy2, sx3, sy3, shade(argb, shadeMul));
        if (bevel) {
            int outline = shade(argb, shadeMul * 0.78f);
            draw.addQuad(sx0, sy0, sx1, sy1, sx2, sy2, sx3, sy3, outline, 0.85f);
        }
    }

    private static float[][] modelCorners(PoleVoxelPreviewModel m) {
        float x0 = m.minX() - 1f;
        float x1 = m.maxX() + 2f;
        float y0 = m.minY();
        float y1 = m.maxY() + 1.5f;
        float z0 = m.minZ() - 1f;
        float z1 = m.maxZ() + 2f;
        return new float[][] {
            {x0, y0, z0}, {x1, y0, z0}, {x0, y1, z0}, {x1, y1, z0},
            {x0, y0, z1}, {x1, y0, z1}, {x0, y1, z1}, {x1, y1, z1}
        };
    }

    static float normalizeYaw(float yaw) {
        float wrapped = yaw % 360f;
        if (wrapped > 180f) {
            wrapped -= 360f;
        } else if (wrapped < -180f) {
            wrapped += 360f;
        }
        return wrapped;
    }

    private static float projectU(float x, float z, float sinY, float cosY) {
        return x * cosY - z * sinY;
    }

    private static float projectV(float x, float y, float z, float sinY, float cosY, float sinP, float cosP) {
        float rz = x * sinY + z * cosY;
        return rz * sinP - y * cosP;
    }

    private static int shade(int argb, float mul) {
        int a = (argb >>> 24) & 255;
        int r = Math.clamp(Math.round(((argb >> 16) & 255) * mul), SHADE_RGB_FLOOR, 255);
        int g = Math.clamp(Math.round(((argb >> 8) & 255) * mul), SHADE_RGB_FLOOR, 255);
        int b = Math.clamp(Math.round((argb & 255) * mul), SHADE_RGB_FLOOR, 255);
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    record Part(float x0, float y0, float z0, float x1, float y1, float z1, int color) {
    }

    private record OrbitView(
            float sinY, float cosY,
            float sinP, float cosP,
            float vx, float vy, float vz,
            float scale, float ox, float oy) {
        float sx(float x, float z) {
            return ox + scale * projectU(x, z, sinY, cosY);
        }

        float sy(float x, float y, float z) {
            return oy + scale * projectV(x, y, z, sinY, cosY, sinP, cosP);
        }
    }
}
