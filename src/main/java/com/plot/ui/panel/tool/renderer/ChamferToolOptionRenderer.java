package com.plot.ui.panel.tool.renderer;


import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import com.plot.ui.theme.ThemeManager;
import com.plot.ui.theme.UITheme;
import com.plot.ui.tools.impl.modify.ChamferTool;
import com.plot.utils.ImGuiUtils;
import imgui.ImGui;
import imgui.type.ImFloat;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 倒角工具选项渲染器
 * 
 * <p>提供倒角工具的配置选项，包括：</p>
 * <ul>
 *   <li>倒角距离设置</li>
 *   <li>使用说明和快捷键提示</li>
 * </ul>
 * 
 * @author Plot Team
 * @version 2.1 - 使用ChamferTool常量，确保配置一致性
 */
public class ChamferToolOptionRenderer extends AbstractToolOptionRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChamferToolOptionRenderer.class);
    
    // 优化：使用ChamferTool的常量，确保配置键一致性
    private static final String CONFIG_KEY_DISTANCE = ChamferTool.CONFIG_KEY_DISTANCE;
    
    // 当前配置状态
    private final ImFloat distanceValue = new ImFloat((float) ChamferTool.DEFAULT_DISTANCE);
    
    // 优化：使用ChamferTool的常量，确保距离范围一致性
    private static final float MIN_DISTANCE = (float) ChamferTool.MIN_DISTANCE;
    private static final float MAX_DISTANCE = (float) ChamferTool.MAX_DISTANCE;
    private static final float DISTANCE_STEP = 0.5f;
    
    // 图标ID
    private final int chamferIconId;
    
    // 资源管理标志
    private boolean resourcesInitialized;
    
    // 默认图标路径
    private static final String DEFAULT_ICON_PATH = "textures/gui/toolpanel/select.png";

    public ChamferToolOptionRenderer() {
        super("chamfer");
        
        // 安全加载图标，包含错误处理和回退机制
        this.chamferIconId = loadTexture();
        this.resourcesInitialized = true;
        
        LOGGER.debug("ChamferToolOptionRenderer 初始化完成，图标ID: chamfer={}", chamferIconId);
    }
    
    /**
     * 安全加载纹理图标，包含错误处理和回退机制
     */
    private int loadTexture() {
        try {
            return ImGuiUtils.getTextureId(Identifier.of("plot", "textures/gui/toolpanel/chamfer.png"));
        } catch (Exception e) {
            LOGGER.error("加载图标失败: {}, 使用默认图标", "textures/gui/toolpanel/chamfer.png", e);
            try {
                return ImGuiUtils.getTextureId(Identifier.of("plot", DEFAULT_ICON_PATH));
            } catch (Exception fallbackException) {
                LOGGER.error("默认图标也加载失败: {}", DEFAULT_ICON_PATH, fallbackException);
                return -1; // 返回无效纹理ID
            }
        }
    }
    
    @Override
    public float render() {
        float height = 0;
        ImGui.pushID("chamfer_options");
        
        try {
            UITheme.ThemeColors currentTheme = ThemeManager.getInstance().getCurrentTheme();
            
            // === 倒角距离设置 ===
            height += renderDistanceSettings(currentTheme);
            
        } catch (Exception e) {
            LOGGER.error("渲染倒角工具选项时发生错误", e);
            height += renderErrorState();
        } finally {
            ImGui.popID();
        }
        
        return height;
    }
    
    /**
     * 渲染倒角距离设置
     */
    private float renderDistanceSettings(UITheme.ThemeColors theme) {
        float height = 0;
        
        ImGui.tableNextRow();
        ImGui.tableNextColumn();
        ImGui.alignTextToFramePadding();
        ImGui.text(PlotI18n.tr("option.plot.chamfer_distance"));
        
        ImGui.tableNextColumn();
        ImGui.pushItemWidth(-1);
        
        // 非编辑态下从 ChamferTool 回读最新倒角距离（同步滚轮/+/-/键盘输入改出的值）
        if (!ImGui.isAnyItemActive()) {
            syncFromTool();
        }
        
        // 距离滑块
        float[] distanceArray = {distanceValue.get()};
        if (ImGui.dragFloat("##distance", distanceArray, DISTANCE_STEP, MIN_DISTANCE, MAX_DISTANCE, "%.1f")) {
            distanceValue.set(distanceArray[0]);
            updateToolConfig(CONFIG_KEY_DISTANCE, String.valueOf(distanceValue.get()));
        }
        
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("hint.plot.chamfer.distance"));
        }
        
        ImGui.popItemWidth();
        height += ImGui.getFrameHeight() + ImGui.getStyle().getItemSpacingY();
        
        return height;
    }

    /**
     * 渲染错误状态
     */
    private float renderErrorState() {
        float height = 0;
        UITheme.ThemeColors theme = ThemeManager.getInstance().getCurrentTheme();
        
        ImGui.tableNextRow();
        ImGui.tableNextColumn();
        ImGui.alignTextToFramePadding();
        ImGui.textColored(theme.errorText, PlotI18n.tr("status.plot.error"));
        
        ImGui.tableNextColumn();
        ImGui.textColored(theme.errorText, PlotI18n.tr("error.plot.chamfer_render"));
        
        height += ImGui.getFrameHeight() + ImGui.getStyle().getItemSpacingY();
        
        return height;
    }
    
    private void syncFromTool() {
        try {
            var tool = com.plot.core.context.ApplicationContext.getInstance().getToolManager().getTool("chamfer");
            if (tool instanceof com.plot.ui.tools.impl.modify.ChamferTool chamferTool) {
                distanceValue.set((float) chamferTool.getDistance());
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void initialize() {
        syncFromTool();
        LOGGER.debug("倒角工具选项渲染器初始化完成（已从工具同步倒角距离）");
    }
    
    @Override
    public void cleanup() {
        try {
            // 清理资源
            if (resourcesInitialized) {
                // 这里可以清理纹理资源等
                resourcesInitialized = false;
            }
            
            LOGGER.debug("倒角工具选项渲染器清理完成");
            
        } catch (Exception e) {
            LOGGER.error("清理倒角工具选项渲染器失败", e);
        }
    }
}
