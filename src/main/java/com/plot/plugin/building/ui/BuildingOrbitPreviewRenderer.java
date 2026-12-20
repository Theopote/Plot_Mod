package com.plot.plugin.building.ui;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.PlacementReadiness;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.block.BlockSpec;
import com.plot.core.command.BlockRecord;
import com.plot.core.material.BlockColorRegistry;
import com.plot.plugin.building.BuildingGenerator;
import com.plot.plugin.building.generation.BuildingCanvasScale;
import com.plot.plugin.building.generation.BuildingGenerationResult;
import com.plot.plugin.building.model.BuildingFootprint;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 建筑交互式 3D 轨道体素预览渲染器（纯 ImDrawList 正交 3D 投影，零 FBO 开销）。
 * <p>
 * 支持左键拖拽旋转（Yaw 360° + Pitch，移出边框不卡停）、滚轮缩放、双击复位、
 * 顶部快捷视角条（3D / 正视 / 侧视 / 自动转 / 重置）、地面网格，
 * 并通过等比降采样与 6 邻内部体素剔除保证大建筑 60 FPS 流畅旋转。
 */
public final class BuildingOrbitPreviewRenderer {
    public static final float DEFAULT_YAW = 34f;
    public static final float DEFAULT_PITCH = 22f;
    public static final float DEFAULT_ZOOM = 1.0f;
    public static final float MIN_PITCH = -12f;
    public static final float MAX_PITCH = 62f;
    public static final float MIN_ZOOM = 0.55f;
    public static final float MAX_ZOOM = 3.0f;

    private static final double MAX_PREVIEW_FOOTPRINT_SPAN = 22.0;
    private static final int MAX_PREVIEW_FLOORS = 12;
    private static final float DRAG_DEG_PER_PIXEL = 0.45f;
    private static final float ZOOM_WHEEL_STEP = 0.14f;
    private static final float AUTO_ROTATE_DEG_PER_SEC = 20f;
    private static final int BEVEL_PART_LIMIT = 1100;
    private static final float FACE_SHADE_SIDE = 0.70f;
    private static final float FACE_SHADE_FRONT = 0.88f;
    private static final float FACE_SHADE_TOP = 1.06f;
    private static final float FACE_SHADE_BOTTOM = 0.56f;
    private static final int SHADE_RGB_FLOOR = 24;

    private float yawDeg = DEFAULT_YAW;
    private float pitchDeg = DEFAULT_PITCH;
    private float zoom = DEFAULT_ZOOM;
    private boolean autoRotate = false;

    private String cachedKey;
    private PreviewBounds cachedBounds;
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

    public void renderToolbar() {
        float avail = ImGui.getContentRegionAvailX();
        boolean compact = avail < 250f;
        renderViewBtn(PlotI18n.tr("plugin.building.orbit.view_3d"), "b_orbit_3d", Math.abs(pitchDeg) > 1f, this::setIsometricView);
        ImGui.sameLine(0f, 4f);
        renderViewBtn(PlotI18n.tr("plugin.building.orbit.view_front"), "b_orbit_front",
            Math.abs(yawDeg) < 1f && Math.abs(pitchDeg) < 1f, this::setFrontView);
        ImGui.sameLine(0f, 4f);
        renderViewBtn(PlotI18n.tr("plugin.building.orbit.view_side"), "b_orbit_side",
            Math.abs(Math.abs(yawDeg) - 90f) < 1f && Math.abs(pitchDeg) < 1f, this::setSideView);
        if (!compact) {
            ImGui.sameLine(0f, 4f);
        }
        renderViewBtn(PlotI18n.tr("plugin.building.orbit.auto_rotate"), "b_orbit_auto", autoRotate, () -> autoRotate = !autoRotate);
        ImGui.sameLine(0f, 4f);
        if (ImGui.smallButton(PlotI18n.tr("plugin.building.orbit.reset") + "##b_orbit_reset")) {
            resetView();
        }
    }

    private static void renderViewBtn(String label, String id, boolean active, Runnable onClick) {
        if (active) {
            ImGui.pushStyleColor(ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
        }
        if (ImGui.smallButton(label + "##" + id)) {
            onClick.run();
        }
        if (active) {
            ImGui.popStyleColor();
        }
    }

    public void render(BuildingFootprint building, String cacheKey, float height) {
        float width = Math.max(150f, ImGui.getContentRegionAvailX());
        float safeHeight = Math.max(150f, height);
        float left = ImGui.getCursorScreenPosX();
        float top = ImGui.getCursorScreenPosY();
        float right = left + width;
        float bottom = top + safeHeight;

        ImGui.invisibleButton("##building_orbit_viewport", width, safeHeight);
        handleOrbitControls();

        if (autoRotate && !(ImGui.isItemActive() && ImGui.isMouseDragging(0))) {
            float dt = Math.clamp(ImGui.getIO().getDeltaTime(), 0f, 0.1f);
            yawDeg = normalizeYaw(yawDeg + AUTO_ROTATE_DEG_PER_SEC * dt);
        }

        ImDrawList draw = ImGui.getWindowDrawList();
        draw.addRectFilled(left, top, right, bottom, PluginUiColors.PANEL_BG_DARK, 4f);
        draw.addRect(left, top, right, bottom, PluginUiColors.PANEL_BORDER, 4f, 0, 1f);

        ensureCached(building, cacheKey);
        if (cachedBounds == null || parts.isEmpty()) {
            return;
        }

        renderPartsIntoRect(draw, left, top, width, safeHeight, yawDeg, pitchDeg, zoom, true);
    }

    /** 静态迷你卡片预览（用于预设浏览器卡片缩略图）。 */
    public static void renderStaticThumbnail(
            BuildingFootprint sample,
            String cacheKey,
            ImDrawList draw,
            float x0,
            float y0,
            float x1,
            float y1) {
        BuildingOrbitPreviewRenderer r = THUMBNAIL_CACHE.computeIfAbsent(cacheKey, k -> new BuildingOrbitPreviewRenderer());
        r.ensureCached(sample, cacheKey);
        if (r.cachedBounds == null || r.parts.isEmpty()) {
            return;
        }
        r.renderPartsIntoRect(draw, x0, y0, x1 - x0, y1 - y0, DEFAULT_YAW, DEFAULT_PITCH, 1.0f, false);
    }

    private static final java.util.Map<String, BuildingOrbitPreviewRenderer> THUMBNAIL_CACHE =
        new java.util.concurrent.ConcurrentHashMap<>();

    private void renderPartsIntoRect(
            ImDrawList draw,
            float left,
            float top,
            float width,
            float height,
            float yaw,
            float pitch,
            float zoomFactor,
            boolean showGridAndHud) {
        float radY = (float) Math.toRadians(yaw);
        float radP = (float) Math.toRadians(pitch);
        float sinY = (float) Math.sin(radY);
        float cosY = (float) Math.cos(radY);
        float sinP = (float) Math.sin(radP);
        float cosP = (float) Math.cos(radP);
        float vx = sinY * cosP;
        float vy = sinP;
        float vz = cosY * cosP;

        if (yaw != sortedYaw || pitch != sortedPitch) {
            parts.sort(Comparator.comparingDouble((Part p) ->
                    ((p.x0 + p.x1) * 0.5f) * vx
                        + ((p.y0 + p.y1) * 0.5f) * vy
                        + ((p.z0 + p.z1) * 0.5f) * vz)
                .thenComparingDouble(p -> p.y0)
                .thenComparingDouble(p -> p.x0)
                .thenComparingDouble(p -> p.z0));
            sortedYaw = yaw;
            sortedPitch = pitch;
        }

        float minU = Float.POSITIVE_INFINITY, maxU = Float.NEGATIVE_INFINITY;
        float minV = Float.POSITIVE_INFINITY, maxV = Float.NEGATIVE_INFINITY;
        for (float[] c : boundsCorners(cachedBounds)) {
            float u = projectU(c[0], c[2], sinY, cosY);
            float v = projectV(c[0], c[1], c[2], sinY, cosY, sinP, cosP);
            minU = Math.min(minU, u);
            maxU = Math.max(maxU, u);
            minV = Math.min(minV, v);
            maxV = Math.max(maxV, v);
        }
        float pad = showGridAndHud ? 12f : 5f;
        float scale = zoomFactor * Math.min(
            (width - pad * 2f) / Math.max(2f, maxU - minU),
            (height - pad * 2f) / Math.max(2f, maxV - minV));
        if (scale <= 0f) {
            return;
        }
        float ox = left + width * 0.5f - (minU + maxU) * 0.5f * scale;
        float oy = top + height * 0.5f - (minV + maxV) * 0.5f * scale;
        OrbitView view = new OrbitView(sinY, cosY, sinP, cosP, vx, vy, vz, scale, ox, oy);

        draw.pushClipRect(left + 1f, top + 1f, left + width - 1f, top + height - 1f, true);
        if (showGridAndHud) {
            drawGroundGrid(draw, view, cachedBounds);
        }
        boolean bevel = parts.size() <= BEVEL_PART_LIMIT && scale >= 2.2f;
        for (Part p : parts) {
            drawPart(draw, view, p, bevel);
        }
        draw.popClipRect();

        if (showGridAndHud) {
            String badge = String.format(Locale.ROOT, "%.0f°  %.0f%%", yaw, zoomFactor * 100f);
            draw.addText(left + 8f, top + height - ImGui.getFontSize() - 6f, 0x99CCCCCC, badge);
        }
    }

    private void handleOrbitControls() {
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("plugin.building.orbit.hint"));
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
        if (ImGui.isItemActive() && ImGui.isMouseDragging(0)) {
            autoRotate = false;
            yawDeg = normalizeYaw(yawDeg - ImGui.getIO().getMouseDeltaX() * DRAG_DEG_PER_PIXEL);
            pitchDeg = Math.clamp(
                pitchDeg + ImGui.getIO().getMouseDeltaY() * DRAG_DEG_PER_PIXEL,
                MIN_PITCH,
                MAX_PITCH);
        }
    }

    private void ensureCached(BuildingFootprint building, String key) {
        String effectiveKey = key != null ? key : (building != null ? building.getId() : "");
        if (effectiveKey.equals(cachedKey) && cachedBounds != null) {
            return;
        }
        cachedKey = effectiveKey;
        parts.clear();
        cachedBounds = null;
        sortedYaw = Float.NaN;
        sortedPitch = Float.NaN;
        if (building == null || building.getOuterPoints().size() < 3) {
            return;
        }
        Map<BlockPos, BlockRecord> blocks = voxelizeForPreview(building);
        if (blocks.isEmpty()) {
            return;
        }
        List<Part> culled = buildCulledParts(blocks);
        if (culled.isEmpty()) {
            return;
        }
        parts.addAll(culled);
        cachedBounds = computeBoundsFromParts(culled);
    }

    /** 在平坦合成地形上将建筑轻量化体素化，大轮廓等比缩放以保证毫秒级响应。 */
    public static Map<BlockPos, BlockRecord> voxelizeForPreview(BuildingFootprint source) {
        if (source == null || source.getOuterPoints().size() < 3) {
            return Map.of();
        }
        BuildingFootprint previewCopy = buildScaledPreviewCopy(source);
        BuildingGenerationResult result = new BuildingGenerationResult();
        var context = com.plot.plugin.building.generation.resolve.BuildingGenerationContextFactory.forTesting(
            previewCopy,
            SnapshotCoordinateService.uniformScale(1.0),
            NOOP_PROJECTION,
            result);
        com.plot.plugin.building.generation.BuildingGenerationPipeline.createDefault().generate(context);
        return result.placementRecords;
    }

    private static BuildingFootprint buildScaledPreviewCopy(BuildingFootprint source) {
        List<Vec2d> pts = source.getOuterPoints();
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (Vec2d p : pts) {
            minX = Math.min(minX, p.x);
            maxX = Math.max(maxX, p.x);
            minY = Math.min(minY, p.y);
            maxY = Math.max(maxY, p.y);
        }
        double span = Math.max(1.0, Math.max(maxX - minX, maxY - minY));
        double scale = span > MAX_PREVIEW_FOOTPRINT_SPAN ? (MAX_PREVIEW_FOOTPRINT_SPAN / span) : 1.0;
        double cx = (minX + maxX) * 0.5;
        double cy = (minY + maxY) * 0.5;
        List<Vec2d> scaledPts = new ArrayList<>(pts.size());
        for (Vec2d p : pts) {
            scaledPts.add(new Vec2d((p.x - cx) * scale, (p.y - cy) * scale));
        }
        BuildingFootprint copy = new BuildingFootprint(scaledPts, false);
        int clampedFloors = Math.min(source.getFloors(), MAX_PREVIEW_FLOORS);
        copy.setFloors(clampedFloors);
        copy.setFloorHeight(source.getFloorHeight());
        copy.setWallThickness(source.getWallThickness());
        copy.setRoofType(source.getRoofType());
        copy.setRoofPitchRatio(source.getRoofPitchRatio());
        copy.setRoofEaves(source.getRoofEaves());
        copy.setParapetEnabled(source.isParapetEnabled());
        copy.setParapetHeight(source.getParapetHeight());
        copy.setParapetMaterial(source.getParapetMaterial());
        copy.setWallMaterial(source.getWallMaterial());
        copy.setFloorMaterial(source.getFloorMaterial());
        copy.setRoofMaterial(source.getRoofMaterial());
        copy.setWindowMaterial(source.getWindowMaterial());
        copy.setBalconySlabMaterial(source.getBalconySlabMaterial());
        copy.setFoundationFillMaterial(source.getFoundationFillMaterial());
        copy.setWindowsEnabled(source.isWindowsEnabled());
        copy.setWindowWidth(source.getWindowWidth());
        copy.setWindowPierWidth(source.getWindowPierWidth());
        copy.setWindowHeight(source.getWindowHeight());
        copy.setWindowSillHeight(source.getWindowSillHeight());
        copy.setWindowBalconyDepth(source.getWindowBalconyDepth());
        copy.setManualBaseElevation(0);

        if (!source.getFloorPlates().isEmpty() && clampedFloors >= 2) {
            BuildingCanvasScale unitScale = BuildingCanvasScale.capture(
                SnapshotCoordinateService.uniformScale(1.0), scaledPts);
            BuildingFloorPlateUi.SimpleTowerState state = BuildingFloorPlateUi.readState(source, unitScale);
            if (state.enabled() && BuildingFloorPlateUi.canSetback(unitScale, scaledPts)) {
                int start = Math.max(1, Math.min(state.towerStartFloor(), clampedFloors - 1));
                double inset = Math.max(1.0, state.insetDistance() * scale);
                BuildingFloorPlateUi.applySimpleTower(copy, start, inset, unitScale);
            }
        }
        copy.clampWindowToFloorHeight();
        return copy;
    }

    public static List<Part> buildCulledParts(Map<BlockPos, BlockRecord> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return List.of();
        }
        Set<Long> solid = new HashSet<>(blocks.size() * 2);
        for (Map.Entry<BlockPos, BlockRecord> entry : blocks.entrySet()) {
            String blockId = entry.getValue().newBlockId;
            if (!isAir(blockId) && isFullSolid(blockId)) {
                BlockPos p = entry.getKey();
                solid.add(packPos(p.getX(), p.getY(), p.getZ()));
            }
        }
        List<Part> out = new ArrayList<>(blocks.size());
        for (Map.Entry<BlockPos, BlockRecord> entry : blocks.entrySet()) {
            String blockId = entry.getValue().newBlockId;
            if (isAir(blockId)) {
                continue;
            }
            BlockPos p = entry.getKey();
            if (isFullSolid(blockId) && isInterior(p.getX(), p.getY(), p.getZ(), solid)) {
                continue;
            }
            out.add(createPart(p, blockId));
        }
        return out;
    }

    private static boolean isAir(String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return true;
        }
        String base = BlockSpec.parse(blockId).blockId();
        return "minecraft:air".equals(base) || "minecraft:cave_air".equals(base);
    }

    private static boolean isFullSolid(String rawBlockId) {
        String base = BlockSpec.parse(rawBlockId).blockId();
        if (base == null) {
            return true;
        }
        return !base.endsWith("_pane")
            && !base.endsWith("_bars")
            && !base.endsWith("_slab")
            && !base.endsWith("_stairs")
            && !base.endsWith("_fence")
            && !base.endsWith("_glass");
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

    private static Part createPart(BlockPos p, String rawBlockId) {
        BlockSpec spec = BlockSpec.parse(rawBlockId);
        String base = spec.blockId();
        int color = BlockColorRegistry.colorFor(base);
        float x = p.getX();
        float y = p.getY();
        float z = p.getZ();
        if (base != null && base.endsWith("_slab") && !"double".equals(spec.property("type"))) {
            boolean top = "top".equals(spec.property("type"));
            return new Part(x, y + (top ? 0.5f : 0f), z, x + 1f, y + (top ? 1f : 0.5f), z + 1f, color);
        }
        if (base != null && (base.endsWith("_pane") || base.endsWith("_bars"))) {
            return new Part(x + 0.15f, y, z + 0.15f, x + 0.85f, y + 1f, z + 0.85f, color);
        }
        return new Part(x, y, z, x + 1f, y + 1f, z + 1f, color);
    }

    static PreviewBounds computeBoundsFromParts(List<Part> parts) {
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (Part p : parts) {
            minX = Math.min(minX, p.x0);
            maxX = Math.max(maxX, p.x1);
            minY = Math.min(minY, p.y0);
            maxY = Math.max(maxY, p.y1);
            minZ = Math.min(minZ, p.z0);
            maxZ = Math.max(maxZ, p.z1);
        }
        return new PreviewBounds(minX, maxX, minY, maxY, minZ, maxZ);
    }

    private static void drawGroundGrid(ImDrawList draw, OrbitView view, PreviewBounds b) {
        float y = b.minY;
        int halfSpan = Math.max(6, (int) Math.ceil(Math.max(b.maxX - b.minX, b.maxZ - b.minZ) * 0.5f) + 3);
        int step = halfSpan > 12 ? 4 : 2;
        float cx = (b.minX + b.maxX) * 0.5f;
        float cz = (b.minZ + b.maxZ) * 0.5f;
        int minG = -((halfSpan / step) * step);
        int maxG = -minG;
        for (int g = minG; g <= maxG; g += step) {
            int col = g == 0 ? 0x5077AAEE : 0x2AFFFFFF;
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

    private static void drawPart(ImDrawList draw, OrbitView v, Part p, boolean bevel) {
        float fx = v.vx >= 0f ? p.x1 : p.x0;
        float fy = v.vy >= 0f ? p.y1 : p.y0;
        float fz = v.vz >= 0f ? p.z1 : p.z0;
        drawFace(draw, v, p.color, FACE_SHADE_SIDE, bevel,
            fx, p.y0, p.z0, fx, p.y0, p.z1, fx, p.y1, p.z1, fx, p.y1, p.z0);
        drawFace(draw, v, p.color, FACE_SHADE_FRONT, bevel,
            p.x0, p.y0, fz, p.x1, p.y0, fz, p.x1, p.y1, fz, p.x0, p.y1, fz);
        drawFace(draw, v, p.color, v.vy >= 0f ? FACE_SHADE_TOP : FACE_SHADE_BOTTOM, bevel,
            p.x0, fy, p.z0, p.x1, fy, p.z0, p.x1, fy, p.z1, p.x0, fy, p.z1);
    }

    private static void drawFace(
            ImDrawList draw, OrbitView v, int argb, float shadeMul, boolean bevel,
            float x0, float y0, float z0, float x1, float y1, float z1,
            float x2, float y2, float z2, float x3, float y3, float z3) {
        float sx0 = v.sx(x0, z0), sy0 = v.sy(x0, y0, z0);
        float sx1 = v.sx(x1, z1), sy1 = v.sy(x1, y1, z1);
        float sx2 = v.sx(x2, z2), sy2 = v.sy(x2, y2, z2);
        float sx3 = v.sx(x3, z3), sy3 = v.sy(x3, y3, z3);
        draw.addQuadFilled(sx0, sy0, sx1, sy1, sx2, sy2, sx3, sy3, shade(argb, shadeMul));
        if (bevel) {
            draw.addQuad(sx0, sy0, sx1, sy1, sx2, sy2, sx3, sy3, shade(argb, shadeMul * 0.78f), 0.75f);
        }
    }

    private static float[][] boundsCorners(PreviewBounds b) {
        float x0 = b.minX - 0.3f, x1 = b.maxX + 0.3f;
        float y0 = b.minY, y1 = b.maxY + 0.2f;
        float z0 = b.minZ - 0.3f, z1 = b.maxZ + 0.3f;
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

    private static final IBlockProjectionService NOOP_PROJECTION = new IBlockProjectionService() {
        @Override
        public String getBlockIdAt(BlockPos pos) {
            return "minecraft:air";
        }

        @Override
        public boolean setBlockAt(BlockPos pos, String blockId) {
            return true;
        }

        @Override
        public PlacementReadiness checkWorldModificationReadiness() {
            return PlacementReadiness.ok();
        }
    };

    public record Part(float x0, float y0, float z0, float x1, float y1, float z1, int color) {
    }

    public record PreviewBounds(float minX, float maxX, float minY, float maxY, float minZ, float maxZ) {
    }

    private record OrbitView(
            float sinY, float cosY, float sinP, float cosP,
            float vx, float vy, float vz, float scale, float ox, float oy) {
        float sx(float x, float z) {
            return ox + scale * projectU(x, z, sinY, cosY);
        }

        float sy(float x, float y, float z) {
            return oy + scale * projectV(x, y, z, sinY, cosY, sinP, cosP);
        }
    }
}
