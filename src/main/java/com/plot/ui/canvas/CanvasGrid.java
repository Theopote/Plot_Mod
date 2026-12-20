package com.plot.ui.canvas;

import com.plot.ui.grid.GridSettings;
import imgui.ImDrawList;
import imgui.ImGui;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.plot.ui.component.UIComponent;
import com.plot.utils.PlotI18n;
import com.plot.api.model.IDirty;

/**
 * 画布网格
 */
public class CanvasGrid implements UIComponent, AutoCloseable, IDirty {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/CanvasGrid");
    
    private boolean visible = true;
    private GridSettings gridSettings;

    private boolean dirty = false;
    private final CanvasCore core;

    /**
     * 构造函数
     * @param core 画布核心对象
     */
    public CanvasGrid(CanvasCore core) {
        this.core = core;
        this.gridSettings = new GridSettings(); // 使用默认设置
    }
    
    @Override
    public void render() {
        // 基础渲染实现，实际渲染在 render(ImDrawList, CanvasCamera) 中完成
        LOGGER.trace("基础渲染方法被调用");
    }
    
    /**
     * 使用指定的绘图列表和相机渲染网格
     * @param drawList ImGui绘图列表
     * @param camera 画布相机
     */
    public void render(ImDrawList drawList, CanvasCamera camera) {
        if (!visible || drawList == null || camera == null) {
            return;
        }
        
        try {
            // 使用 CanvasRenderer 同步过来的画布屏幕区域（不依赖 ImGui 当前窗口）
            float windowX = core != null ? core.getCanvasScreenX() : 0.0f;
            float windowY = core != null ? core.getCanvasScreenY() : 0.0f;
            float windowWidth = core != null ? core.getCanvasScreenW() : ImGui.getIO().getDisplaySizeX();
            float windowHeight = core != null ? core.getCanvasScreenH() : ImGui.getIO().getDisplaySizeY();
            if (windowWidth <= 0.0f || windowHeight <= 0.0f) {
                return;
            }
            
            int gridColor = gridSettings.getColorWithOpacity();
            float gridSize = gridSettings.getGridSize();
            float thickness = gridSettings.getLineWidth();
            float zoom = camera.getZoom();
            float scaledGridSize = gridSize * zoom;
            
            if (!Float.isFinite(scaledGridSize) || scaledGridSize <= 1e-4f) {
                return;
            }
            // 极小缩放下按 2 倍自动抽稀，保证屏幕网格间距 >= 6px，避免单帧绘制数万条线卡顿
            float effectiveStep = scaledGridSize;
            while (effectiveStep < 6.0f) {
                effectiveStep *= 2.0f;
            }
            
            // 按世界原点 (0, 0) 的屏幕投影锚定网格，确保网格随画布平移并与世界坐标网格吸附严格对齐
            com.plot.api.geometry.Vec2d originScreen = camera.worldToScreen(new com.plot.api.geometry.Vec2d(0.0, 0.0));
            float originX = (float) originScreen.x;
            float originY = (float) originScreen.y;
            float startX = originX + (float) Math.floor((windowX - originX) / effectiveStep) * effectiveStep;
            float startY = originY + (float) Math.floor((windowY - originY) / effectiveStep) * effectiveStep;
            float endX = windowX + windowWidth + effectiveStep;
            float endY = windowY + windowHeight + effectiveStep;
            
            drawList.pushClipRect(windowX, windowY,
                                windowX + windowWidth,
                                windowY + windowHeight);
            try {
                for (float x = startX; x <= endX; x += effectiveStep) {
                    drawList.addLine(x, windowY, x, windowY + windowHeight, gridColor, thickness);
                }
                for (float y = startY; y <= endY; y += effectiveStep) {
                    drawList.addLine(windowX, y, windowX + windowWidth, y, gridColor, thickness);
                }
            } finally {
                drawList.popClipRect();
            }
        } catch (Exception e) {
            LOGGER.error("渲染网格失败", e);
        }
    }
    
    /**
     * 设置网格设置
     * @param settings 网格设置
     */
    public void setGridSettings(GridSettings settings) {
        if (settings != null) {
            LOGGER.debug("更新网格设置: {} -> {}", this.gridSettings, settings);
            this.gridSettings = settings;
            markDirty();
        } else {
            LOGGER.warn("尝试设置空的网格设置，已忽略");
        }
    }
    
    /**
     * 设置网格可见性
     * @param visible 是否可见
     */
    public void setVisible(boolean visible) {
        LOGGER.debug("设置网格可见性: {} -> {}", this.visible, visible);
        if (this.visible != visible) {
            this.visible = visible;
            LOGGER.debug("网格可见性已更改，标记为需要重绘");
            markDirty();
        } else {
            LOGGER.debug("网格可见性未变化，仍为: {}", this.visible);
        }
    }
    
    /**
     * 获取网格可见性
     * @return 是否可见
     */
    public boolean isVisible() {
        return visible;
    }
    
    @Override
    public void init() {
        try {
            LOGGER.debug("初始化CanvasGrid...");
            // 目前无需特殊初始化，因为所有初始化工作都在构造函数中完成了
            LOGGER.debug("CanvasGrid初始化成功");
        } catch (Exception e) {
            LOGGER.error("初始化CanvasGrid失败", e);
            throw new RuntimeException(PlotI18n.error("error.plot.init.canvas_grid_failed"), e);
        }
    }

    @Override
    public void close() throws Exception {
        LOGGER.debug("释放CanvasGrid资源...");
        // 清理资源
    }

    /**
     * 根据条件渲染
     * @param renderGrid 是否渲染网格
     */
    public void render(boolean renderGrid) {
        if (!renderGrid) {
            // 如果指定不渲染网格，直接返回
        }
        // ... 渲染其他内容 ...
    }

    @Override
    public boolean isDirty() {
        return dirty;
    }

    @Override
    public void clearDirty() {
        dirty = false;
    }

    @Override
    public void markDirty() {
        dirty = true;
    }
} 