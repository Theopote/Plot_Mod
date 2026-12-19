package com.plot.ui.toolbar.group;

import com.plot.camera.CameraManager;
import com.plot.camera.ViewRangeSettings;
import com.plot.client.WorldTimeManager;
import com.plot.core.state.AppState;
import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.view.OpacityChangeEvent;
import com.plot.ui.layout.UILayout;
import com.plot.ui.theme.ThemeManager;
import com.plot.ui.theme.UITheme;
import com.plot.ui.toolbar.ToolbarUIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiStyleVar;

/**
 * 控制滑动条组
 * 包含视图范围、画布透明度等滑动条控件
 */
public class ControlSlidersGroup extends AbstractToolbarGroup {
    public static final float MIN_COMPACT_SLIDER_WIDTH = 96.0f;
    public static final float MAX_COMPACT_SLIDER_WIDTH = 240.0f;

    // 本地滑动条状态，避免每帧从管理器获取导致的冲突
    private float[] viewDistanceValue = new float[1];
    private float[] opacityValue = new float[1];
    private float[] dayTimeValue = new float[1];
    
    // 单滑块维度激活状态（替代全局 isMouseDown(0)，避免键盘/弹窗输入被 16ms 同步覆盖）
    private boolean viewSliderActive = false;
    private boolean opacitySliderActive = false;
    private boolean dayTimeSliderActive = false;

    // 时间命令节流：拖动时最多每 150ms 发送一次，松手立即提交，防止 /time set 刷屏
    private long lastDayTimeCommitMs = 0L;
    private static final long DAY_TIME_THROTTLE_MS = 150L;
    private static final float MAX_DAY_TIME = 23999.0f;
    private static final float DEFAULT_VIEW_DISTANCE = 50.0f;
    private static final float DEFAULT_OPACITY_PERCENT = 100.0f;
    private static final float DEFAULT_DAY_TIME = 6000.0f;

    // 上次同步的时间戳，用于避免频繁同步
    private long lastSyncTime = 0;
    private static final long SYNC_INTERVAL_MS = 16; // 约60fps的同步频率
    
    public ControlSlidersGroup() {
        super("toolbar.plot.group.control_sliders");
        initializeValues();
    }
    
    public ControlSlidersGroup(AppState appState, EventBus eventBus) {
        super("toolbar.plot.group.control_sliders", appState, eventBus);
        initializeValues();
    }
    
    /**
     * 初始化滑动条的本地值
     */
    private void initializeValues() {
        // 构造阶段 ImGui 尚未进入帧（甚至上下文未创建），严禁调用 ImGui.isPopupOpen
        syncValuesFromManagers(false);
    }
    
    /**
     * 从管理器同步当前值到本地状态
     * @param checkImGuiState 是否在 ImGui 渲染帧内检查弹窗打开状态
     */
    private void syncValuesFromManagers(boolean checkImGuiState) {
        boolean viewPopupOpen = checkImGuiState && ImGui.isPopupOpen(getViewPopupId());
        boolean opacityPopupOpen = checkImGuiState && ImGui.isPopupOpen(getOpacityPopupId());
        boolean dayTimePopupOpen = checkImGuiState && ImGui.isPopupOpen(getDayTimePopupId());
        if (!viewSliderActive && !viewPopupOpen) {
            viewDistanceValue[0] = CameraManager.getInstance().getViewDistance();
        }
        if (!opacitySliderActive && !opacityPopupOpen) {
            opacityValue[0] = appState != null ? appState.getOpacity() * 100.0f : 0.0f;
        }
        if (!dayTimeSliderActive && !dayTimePopupOpen) {
            dayTimeValue[0] = WorldTimeManager.getInstance().getCurrentDayTime();
        }
        lastSyncTime = System.currentTimeMillis();
    }

    private String getViewPopupId() {
        return "##popup_view_distance_" + System.identityHashCode(viewDistanceValue);
    }

    private String getOpacityPopupId() {
        return "##popup_opacity_" + System.identityHashCode(opacityValue);
    }

    private String getDayTimePopupId() {
        return "##popup_day_time_" + System.identityHashCode(dayTimeValue);
    }

    private void applyOpacity(float percent) {
        float clamped = Math.max(0.0f, Math.min(100.0f, percent));
        opacityValue[0] = clamped;
        float normalizedOpacity = clamped / 100.0f;
        if (appState != null) {
            appState.setOpacity(normalizedOpacity);
        }
        if (eventBus != null) {
            eventBus.publish(new OpacityChangeEvent(normalizedOpacity));
        }
    }

    private void commitDayTime(float ticks, boolean force) {
        float clamped = Math.max(0.0f, Math.min(MAX_DAY_TIME, ticks));
        dayTimeValue[0] = clamped;
        long now = System.currentTimeMillis();
        if (force || now - lastDayTimeCommitMs >= DAY_TIME_THROTTLE_MS) {
            WorldTimeManager.getInstance().setDayTime(clamped);
            lastDayTimeCommitMs = now;
        }
    }

    private static String formatGameClock(float ticks) {
        int totalMinutes = Math.round(((ticks + 6000.0f) % 24000.0f) / 1000.0f * 60.0f);
        int hour = (totalMinutes / 60) % 24;
        int minute = totalMinutes % 60;
        return String.format("%02d:%02d", hour, minute);
    }
    
    @Override
    protected void renderGroupContent() {
        // 定期同步值，但不要在拖拽过程中同步以避免冲突
        long currentTime = System.currentTimeMillis();
        if (currentTime - lastSyncTime > SYNC_INTERVAL_MS && !isAnySliderActive()) {
            syncValuesFromManagers(true);
        }
        
        // 计算所有标签文本的宽度（用于布局计算，但标题和滑动条现在是分两行的）
        float zoomLabelWidth = ImGui.calcTextSize(PlotI18n.tr("panel.plot.view_range") + ":").x;
        float opacityLabelWidth = ImGui.calcTextSize(PlotI18n.tr("panel.plot.canvas_opacity") + ":").x;
        float dayTimeLabelWidth = ImGui.calcTextSize(PlotI18n.tr("panel.plot.day_time") + ":").x;

        // 找出最宽的标签宽度（虽然标题和滑动条分两行，但保留用于可能的布局计算）
        float maxLabelWidth = Math.max(zoomLabelWidth, Math.max(opacityLabelWidth, dayTimeLabelWidth));
        
        // 计算单个滑动条的宽度（标题在上，滑动条在下，所以只需要滑动条宽度）
        float singleSliderWidth = UILayout.Toolbar.SLIDER_WIDTH;
        // 三个滑动条在一行需要的总宽度（包括间距）
        float threeSlidersWidth = singleSliderWidth * 3 + UILayout.Toolbar.ITEM_SPACING * 2;
        
        // 获取可用宽度（从当前光标位置到内容区域右边缘）
        float currentX = ImGui.getCursorPosX();
        float contentMaxX = ImGui.getWindowContentRegionMaxX();
        float actualAvailableWidth = contentMaxX - currentX;
        
        try {
            setupSliderStyles();
            
            // 根据可用宽度决定布局方式
            if (actualAvailableWidth >= threeSlidersWidth) {
                // 宽度足够，三个滑动条在同一行显示
                renderSlidersInOneRow(maxLabelWidth, zoomLabelWidth, opacityLabelWidth);
            } else {
                // 宽度不够，滑动条分行显示
                renderSlidersInTwoRows(maxLabelWidth, zoomLabelWidth, opacityLabelWidth);
            }
        } catch (Exception e) {
            LOGGER.error("Error rendering control sliders group", e);
        } finally {
            cleanupSliderStyles();
        }
    }

    /**
     * 顶部控制面板紧凑渲染（单行）
     */
    public void renderCompactSingleRow(float targetHeight, float sliderWidth) {
        long currentTime = System.currentTimeMillis();
        if (currentTime - lastSyncTime > SYNC_INTERVAL_MS) {
            syncValuesFromManagers(true);
        }

        float textHeight = ImGui.getTextLineHeight();
        float framePaddingY = Math.max(0, (targetHeight - textHeight) / 2.0f);
        setupCompactSliderStyles(framePaddingY);
        try {
            boolean isLocked = CameraManager.getInstance().getOrthographicCamera().isLocked();
            String viewPopupId = getViewPopupId();
            String opacityPopupId = getOpacityPopupId();
            String dayTimePopupId = getDayTimePopupId();

            // 视距
            ImGui.alignTextToFramePadding();
            ImGui.text(PlotI18n.tr("panel.plot.view_range"));
            ImGui.sameLine(0, UILayout.Toolbar.ITEM_SPACING);
            ImGui.pushItemWidth(sliderWidth);
            try {
                if (isLocked) {
                    ImGui.beginDisabled();
                }
                String sliderID1 = "##slider_viewDistance_compact_" + System.identityHashCode(viewDistanceValue);
                if (ImGui.sliderFloat(
                        sliderID1,
                        viewDistanceValue,
                        ViewRangeSettings.getSliderMin(),
                        ViewRangeSettings.getSliderMax(),
                        "%.0f")) {
                    CameraManager.getInstance().setViewDistance(viewDistanceValue[0]);
                }
                viewSliderActive = ImGui.isItemActive();
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    CameraManager.getInstance().refreshChunksForViewDistanceNow();
                }
                if (!isLocked && ImGui.isItemHovered() && ImGui.isMouseDoubleClicked(0)) {
                    float def = Math.max(ViewRangeSettings.getSliderMin(),
                        Math.min(ViewRangeSettings.getSliderMax(), DEFAULT_VIEW_DISTANCE));
                    viewDistanceValue[0] = def;
                    CameraManager.getInstance().setViewDistance(def);
                    CameraManager.getInstance().refreshChunksForViewDistanceNow();
                }
                if (isLocked) {
                    ImGui.endDisabled();
                }
                if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                    ToolbarUIUtils.renderThemedTooltip(
                        String.format("%s: %.0f", PlotI18n.tr("panel.plot.view_range"), viewDistanceValue[0]));
                    if (!isLocked && ImGui.isMouseClicked(1)) {
                        ImGui.openPopup(viewPopupId);
                    }
                }
            } finally {
                ImGui.popItemWidth();
            }
            ToolbarUIUtils.renderInputPopup(
                viewPopupId,
                PlotI18n.tr("toolbar.plot.input_view_range"),
                viewDistanceValue[0],
                ViewRangeSettings.getSliderMin(),
                ViewRangeSettings.getSliderMax(),
                newValue -> {
                    viewDistanceValue[0] = newValue;
                    CameraManager.getInstance().setViewDistance(newValue);
                    CameraManager.getInstance().refreshChunksForViewDistanceNow();
                }
            );

            ImGui.sameLine(0, UILayout.Toolbar.ITEM_SPACING * 2.0f);

            // 透明
            ImGui.alignTextToFramePadding();
            ImGui.text(PlotI18n.tr("panel.plot.canvas_opacity"));
            ImGui.sameLine(0, UILayout.Toolbar.ITEM_SPACING);
            ImGui.pushItemWidth(sliderWidth);
            try {
                String sliderID2 = "##slider_opacity_compact_" + System.identityHashCode(opacityValue);
                if (ImGui.sliderFloat(sliderID2, opacityValue, 0.0f, 100.0f, "%.0f%%")) {
                    applyOpacity(opacityValue[0]);
                }
                opacitySliderActive = ImGui.isItemActive();
                if (ImGui.isItemHovered()) {
                    ToolbarUIUtils.renderThemedTooltip(
                        String.format("%s: %.0f%%", PlotI18n.tr("panel.plot.canvas_opacity"), opacityValue[0]));
                    if (ImGui.isMouseDoubleClicked(0)) {
                        applyOpacity(DEFAULT_OPACITY_PERCENT);
                    } else if (ImGui.isMouseClicked(1)) {
                        ImGui.openPopup(opacityPopupId);
                    }
                }
            } finally {
                ImGui.popItemWidth();
            }
            ToolbarUIUtils.renderInputPopup(
                opacityPopupId,
                PlotI18n.tr("toolbar.plot.input_opacity"), opacityValue[0], 0.0f, 100.0f,
                this::applyOpacity
            );

            ImGui.sameLine(0, UILayout.Toolbar.ITEM_SPACING * 2.0f);

            // 时间（0..23999，拖动节流 + 松手提交避免 /time set 刷屏）
            ImGui.alignTextToFramePadding();
            ImGui.text(PlotI18n.tr("panel.plot.day_time"));
            ImGui.sameLine(0, UILayout.Toolbar.ITEM_SPACING);
            ImGui.pushItemWidth(sliderWidth);
            try {
                String sliderID3 = "##slider_dayTime_compact_" + System.identityHashCode(dayTimeValue);
                if (ImGui.sliderFloat(sliderID3, dayTimeValue, 0.0f, MAX_DAY_TIME, "%.0f")) {
                    commitDayTime(dayTimeValue[0], false);
                }
                dayTimeSliderActive = ImGui.isItemActive();
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    commitDayTime(dayTimeValue[0], true);
                }
                if (ImGui.isItemHovered()) {
                    ToolbarUIUtils.renderThemedTooltip(
                        String.format("%s: %.0f (%s)", PlotI18n.tr("panel.plot.day_time"),
                            dayTimeValue[0], formatGameClock(dayTimeValue[0])));
                    if (ImGui.isMouseDoubleClicked(0)) {
                        commitDayTime(DEFAULT_DAY_TIME, true);
                    } else if (ImGui.isMouseClicked(1)) {
                        ImGui.openPopup(dayTimePopupId);
                    }
                }
            } finally {
                ImGui.popItemWidth();
            }
            ToolbarUIUtils.renderInputPopup(
                dayTimePopupId,
                PlotI18n.tr("toolbar.plot.input_day_time"), dayTimeValue[0], 0.0f, MAX_DAY_TIME,
                newValue -> commitDayTime(newValue, true)
            );
        } finally {
            cleanupCompactSliderStyles();
        }
    }

    public float getCompactWidth(float sliderWidth) {
        float itemWidth = compactItemWidth("panel.plot.view_range", sliderWidth)
            + compactItemWidth("panel.plot.canvas_opacity", sliderWidth)
            + compactItemWidth("panel.plot.day_time", sliderWidth);
        return itemWidth + UILayout.Toolbar.ITEM_SPACING * 4.0f;
    }

    private float compactItemWidth(String labelKey, float sliderWidth) {
        return ImGui.calcTextSize(PlotI18n.tr(labelKey)).x
            + UILayout.Toolbar.ITEM_SPACING + sliderWidth;
    }

    private void setupCompactSliderStyles(float framePaddingY) {
        UITheme.ThemeColors currentTheme = ThemeManager.getInstance().getCurrentTheme();
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 4, framePaddingY);
        ImGui.pushStyleVar(ImGuiStyleVar.FrameBorderSize, 1.0f);
        ImGui.pushStyleVar(ImGuiStyleVar.FrameRounding, 0.0f);
        ImGui.pushStyleColor(ImGuiCol.Border, currentTheme.buttonBorder);
        ImGui.pushStyleColor(ImGuiCol.FrameBg, currentTheme.buttonNormal);
        ImGui.pushStyleColor(ImGuiCol.FrameBgHovered, currentTheme.buttonHovered);
        ImGui.pushStyleColor(ImGuiCol.FrameBgActive, currentTheme.buttonActive);
        ImGui.pushStyleColor(ImGuiCol.SliderGrab, currentTheme.sliderGrab);
        ImGui.pushStyleColor(ImGuiCol.SliderGrabActive, currentTheme.sliderGrabActive);
    }

    private void cleanupCompactSliderStyles() {
        ImGui.popStyleColor(6);
        ImGui.popStyleVar(3);
    }
    
    /**
     * 检查是否有任何滑动条正在被拖拽
     * 这个方法需要在渲染滑动条之后调用才有效，这里作为简单的实现
     */
    private boolean isAnySliderActive() {
        return viewSliderActive || opacitySliderActive || dayTimeSliderActive;
    }
    
    /**
     * 设置滑动条样式
     */
    private void setupSliderStyles() {
        UITheme.ThemeColors currentTheme = ThemeManager.getInstance().getCurrentTheme();
        
        // 设置滑动条高度和内边距
        float sliderHeight = UILayout.Toolbar.SLIDER_HEIGHT;
        float textHeight = ImGui.getTextLineHeight();
        float framePaddingY = Math.max(0, (sliderHeight - textHeight) / 2.0f);
        
        // 设置滑动条样式
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 4, framePaddingY);
        ImGui.pushStyleVar(ImGuiStyleVar.FrameBorderSize, 1.0f);
        ImGui.pushStyleVar(ImGuiStyleVar.FrameRounding, 0.0f);  // 滑动条不需要圆角
        
        // 设置滑动条颜色
        ImGui.pushStyleColor(ImGuiCol.Border, currentTheme.buttonBorder);
        ImGui.pushStyleColor(ImGuiCol.FrameBg, currentTheme.buttonNormal);
        ImGui.pushStyleColor(ImGuiCol.FrameBgHovered, currentTheme.buttonHovered);
        ImGui.pushStyleColor(ImGuiCol.FrameBgActive, currentTheme.buttonActive);
        ImGui.pushStyleColor(ImGuiCol.SliderGrab, currentTheme.sliderGrab);
        ImGui.pushStyleColor(ImGuiCol.SliderGrabActive, currentTheme.sliderGrabActive);
    }
    
    /**
     * 清理滑动条样式
     */
    private void cleanupSliderStyles() {
        ImGui.popStyleColor(6);
        ImGui.popStyleVar(3);
    }
    
    /**
     * 在同一行渲染两个滑动条（标题在上，滑动条在下）
     */
    private void renderSlidersInOneRow(float maxLabelWidth, float zoomLabelWidth, float opacityLabelWidth) {
        boolean isLocked = CameraManager.getInstance().getOrthographicCamera().isLocked();
        
        // 保存起始位置
        float startX = ImGui.getCursorPosX();
        float startY = ImGui.getCursorPosY();
        float sliderHeight = UILayout.Toolbar.SLIDER_HEIGHT;
        // 标题和滑动条之间的间距使用 ITEM_SPACING 的一半，使间距更紧凑
        float lineSpacing = UILayout.Toolbar.ITEM_SPACING * 0.5f;
        
        // 第一个滑动条：视图范围
        // 第一行：标签
        ImGui.setCursorPos(startX, startY);
        ImGui.text(PlotI18n.tr("panel.plot.view_range") + ":");
        
        // 第二行：滑动条
        // ImGui.text() 已经将光标移动到文本底部，所以只需要加上间距即可
        float sliderY = ImGui.getCursorPosY() + lineSpacing;
        ImGui.setCursorPos(startX, sliderY);
        ImGui.pushItemWidth(UILayout.Toolbar.SLIDER_WIDTH);
        try {
            if (isLocked) {
                ImGui.beginDisabled();
            }
            String sliderID1 = "##slider_viewDistance_" + System.identityHashCode(viewDistanceValue);
            if (ImGui.sliderFloat(
                    sliderID1,
                    viewDistanceValue,
                    ViewRangeSettings.getSliderMin(),
                    ViewRangeSettings.getSliderMax(),
                    "%.0f")) {
                CameraManager.getInstance().setViewDistance(viewDistanceValue[0]);
            }
            if (ImGui.isItemDeactivatedAfterEdit()) {
                CameraManager.getInstance().refreshChunksForViewDistanceNow();
            }
            if (ImGui.isItemHovered() && ImGui.isMouseClicked(1)) {
                String uniquePopupTitle = "视图范围输入_" + System.identityHashCode(viewDistanceValue);
                ImGui.openPopup(uniquePopupTitle);
            }
            if (isLocked) {
                ImGui.endDisabled();
            }
        } finally {
            ImGui.popItemWidth();
        }
        // 渲染输入弹窗
        String uniquePopupTitle1 = "视图范围输入_" + System.identityHashCode(viewDistanceValue);
        ToolbarUIUtils.renderInputPopup(
                uniquePopupTitle1,
                PlotI18n.tr("toolbar.plot.input_view_range"),
                viewDistanceValue[0],
                ViewRangeSettings.getSliderMin(),
                ViewRangeSettings.getSliderMax(),
                newValue -> {
            viewDistanceValue[0] = newValue;
            CameraManager.getInstance().setViewDistance(newValue);
            CameraManager.getInstance().refreshChunksForViewDistanceNow();
        });
        
        // 第二个滑动条：画布透明度（右侧）
        float secondX = startX + UILayout.Toolbar.SLIDER_WIDTH + UILayout.Toolbar.ITEM_SPACING;
        
        // 第一行：标签
        ImGui.setCursorPos(secondX, startY);
        ImGui.text(PlotI18n.tr("panel.plot.canvas_opacity") + ":");
        
        // 第二行：滑动条
        // ImGui.text() 已经将光标移动到文本底部，所以只需要加上间距即可
        float sliderY2 = ImGui.getCursorPosY() + lineSpacing;
        ImGui.setCursorPos(secondX, sliderY2);
        ImGui.pushItemWidth(UILayout.Toolbar.SLIDER_WIDTH);
        try {
            String sliderID2 = "##slider_opacity_" + System.identityHashCode(opacityValue);
            if (ImGui.sliderFloat(sliderID2, opacityValue, 0.0f, 100.0f, "%.0f%%")) {
                float normalizedOpacity = opacityValue[0] / 100.0f;
                eventBus.publish(new OpacityChangeEvent(normalizedOpacity));
                appState.setOpacity(normalizedOpacity);
            }
            if (ImGui.isItemHovered() && ImGui.isMouseClicked(1)) {
                String uniquePopupTitle2 = "画布透明度输入_" + System.identityHashCode(opacityValue);
                ImGui.openPopup(uniquePopupTitle2);
            }
        } finally {
            ImGui.popItemWidth();
        }
        // 渲染输入弹窗
        String uniquePopupTitle2 = "画布透明度输入_" + System.identityHashCode(opacityValue);
        ToolbarUIUtils.renderInputPopup(uniquePopupTitle2, PlotI18n.tr("toolbar.plot.input_opacity"), opacityValue[0], 0.0f, 100.0f, newValue -> {
            opacityValue[0] = newValue;
            float normalizedOpacity = newValue / 100.0f;
            eventBus.publish(new OpacityChangeEvent(normalizedOpacity));
            appState.setOpacity(normalizedOpacity);
        });

        // 第三个滑动条：时间（最右侧）
        float thirdX = secondX + UILayout.Toolbar.SLIDER_WIDTH + UILayout.Toolbar.ITEM_SPACING;

        // 第一行：标签
        ImGui.setCursorPos(thirdX, startY);
        ImGui.text(PlotI18n.tr("panel.plot.day_time") + ":");

        // 第二行：滑动条
        float sliderY3 = ImGui.getCursorPosY() + lineSpacing;
        ImGui.setCursorPos(thirdX, sliderY3);
        ImGui.pushItemWidth(UILayout.Toolbar.SLIDER_WIDTH);
        try {
            String sliderID3 = "##slider_dayTime_" + System.identityHashCode(dayTimeValue);
            if (ImGui.sliderFloat(sliderID3, dayTimeValue, 0.0f, 24000.0f, "%.0f")) {
                WorldTimeManager.getInstance().setDayTime(dayTimeValue[0]);
            }
            if (ImGui.isItemHovered() && ImGui.isMouseClicked(1)) {
                String uniquePopupTitle3 = "时间输入_" + System.identityHashCode(dayTimeValue);
                ImGui.openPopup(uniquePopupTitle3);
            }
        } finally {
            ImGui.popItemWidth();
        }
        // 渲染输入弹窗
        String uniquePopupTitle3 = "时间输入_" + System.identityHashCode(dayTimeValue);
        ToolbarUIUtils.renderInputPopup(uniquePopupTitle3, PlotI18n.tr("toolbar.plot.input_day_time"), dayTimeValue[0], 0.0f, 24000.0f, newValue -> {
            dayTimeValue[0] = newValue;
            WorldTimeManager.getInstance().setDayTime(newValue);
        });

        // 移动到下一行
        // 使用三个滑动条中较高的那个作为总高度
        float totalHeight = Math.max(sliderY + sliderHeight - startY,
                Math.max(sliderY2 + sliderHeight - startY, sliderY3 + sliderHeight - startY));
        ImGui.setCursorPosY(startY + totalHeight);
    }

    /**
     * 分多行渲染滑动条（标题在上，滑动条在下）
     */
    private void renderSlidersInTwoRows(float maxLabelWidth, float zoomLabelWidth, float opacityLabelWidth) {
        boolean isLocked = CameraManager.getInstance().getOrthographicCamera().isLocked();
        
        // 第一个滑动条：视图范围（标题在上，滑动条在下）
        float startY = ImGui.getCursorPosY();
        ToolbarUIUtils.renderSliderTwoRowsWithInput(
            PlotI18n.tr("panel.plot.view_range") + ":", UILayout.Toolbar.SLIDER_WIDTH,
            viewDistanceValue,
            ViewRangeSettings.getSliderMin(),
            ViewRangeSettings.getSliderMax(),
            "%.0f", isLocked,
            () -> CameraManager.getInstance().setViewDistance(viewDistanceValue[0]),
            () -> CameraManager.getInstance().refreshChunksForViewDistanceNow(),
            "view_range_input", PlotI18n.tr("toolbar.plot.input_view_range")
        );
        
        // 计算第一个滑动条的总高度（标签高度 + 间距 + 滑动条高度）
        float labelHeight = ImGui.getTextLineHeight();
        float sliderHeight = UILayout.Toolbar.SLIDER_HEIGHT;
        float totalHeight = labelHeight + UILayout.Toolbar.ITEM_SPACING + sliderHeight;
        
        // 换行：移动到下一行（上下间距与按钮间距统一）
        float lineSpacing = UILayout.Toolbar.ITEM_SPACING;
        ImGui.setCursorPosY(startY + totalHeight + lineSpacing);
        
        // 第二个滑动条：画布透明度（标题在上，滑动条在下）
        ToolbarUIUtils.renderSliderTwoRowsWithInput(
                PlotI18n.tr("panel.plot.canvas_opacity") + ":", UILayout.Toolbar.SLIDER_WIDTH,
                opacityValue, 0.0f, 100.0f, "%.0f%%", false,
                () -> {
                    float normalizedOpacity = opacityValue[0] / 100.0f;
                    eventBus.publish(new OpacityChangeEvent(normalizedOpacity));
                    appState.setOpacity(normalizedOpacity);
                },
                "opacity_input", PlotI18n.tr("toolbar.plot.input_opacity")
        );

        // 换行：移动到第三行
        ImGui.setCursorPosY(startY + totalHeight * 2 + lineSpacing * 2);

        // 第三个滑动条：时间（标题在上，滑动条在下）
        ToolbarUIUtils.renderSliderTwoRowsWithInput(
                PlotI18n.tr("panel.plot.day_time") + ":", UILayout.Toolbar.SLIDER_WIDTH,
                dayTimeValue, 0.0f, 24000.0f, "%.0f", false,
                () -> WorldTimeManager.getInstance().setDayTime(dayTimeValue[0]),
                "day_time_input", PlotI18n.tr("toolbar.plot.input_day_time")
        );
    }
    
    @Override
    public float getGroupWidth() {
        return UILayout.Toolbar.SLIDER_WIDTH * 3 + UILayout.Toolbar.ITEM_SPACING * 2;
    }
    
    @Override
    public boolean needsSeparator() {
        return super.needsSeparator();
    }
}
