package com.plot.ui.tools.impl.modify;

import com.plot.api.geometry.Vec2d;
import com.plot.api.model.ICanvas;
import com.plot.api.model.ILayer;
import com.plot.api.graphics.IShapeStyle;
import com.plot.api.state.IAppState;
import com.plot.core.command.commands.ModifyCommand;
import com.plot.core.command.commands.TextEditCommand;
import com.plot.core.geometry.shapes.TextShape;
import com.plot.core.graphics.DrawContext;
import com.plot.core.graphics.style.ShapeStyle;
import com.plot.core.log.LogManager;
import com.plot.core.tool.BaseTool;
import com.plot.core.tool.ToolManager;
import com.plot.core.context.ApplicationContext;
import com.plot.core.state.AppState;
import com.plot.core.shortcut.ShortcutManager;
import com.plot.infrastructure.event.EventBus;
import com.plot.ui.component.Icons;
import com.plot.ui.theme.ThemeManager;
import com.plot.core.graphics.style.TextStyle;
import com.plot.utils.ExceptionDebug;
import com.plot.core.graphics.style.TextAlignment;
import com.plot.ui.dialog.TextInputDialog;
import com.plot.utils.PlotI18n;
import com.plot.infrastructure.event.EventListener;
import com.plot.infrastructure.event.base.Event;
import com.plot.infrastructure.event.tool.ToolConfigEvent;
import org.jetbrains.annotations.NotNull;

import java.awt.*;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 增强文字工具 - 支持多行文字和性能优化
 * <p>
 * 功能特性：
 * 1. 选中工具后弹出输入框，确认后在画布点击放置文字
 * 2. 支持字体大小调整（Shift+Plus/Minus）
 * 3. 支持转换为图形路径
 * 4. 双击现有文字进行编辑
 * 5. 支持多行文字输入
 * 6. 性能优化的缓存机制和空间索引
 */
public class TextTool extends BaseTool {
    
    // ---- 工具标识 ----
    private static final String TOOL_ID = "text";
    private static final String DEFAULT_TEXT = PlotI18n.tr("tool.plot.text.default_content");
    
    // ---- 光标定义 ----
    private static final String CURSOR_TEXT = "text";
    private static final String CURSOR_CROSSHAIR = "crosshair";
    private static final String CURSOR_DEFAULT = "default";
    private static final String TOOL_MARKER_TEXT = "T";
    private static final double TOOL_MARKER_OFFSET_X_PX = 12.0;
    private static final double TOOL_MARKER_OFFSET_Y_PX = -14.0;
    
    // ---- 键盘快捷键 ----
    private static final int KEY_ENTER = KeyEvent.VK_ENTER;
    private static final int KEY_ESCAPE = KeyEvent.VK_ESCAPE;
    private static final int KEY_BACKSPACE = KeyEvent.VK_BACK_SPACE;
    private static final int KEY_DELETE = KeyEvent.VK_DELETE;
    private static final int KEY_PLUS = KeyEvent.VK_PLUS;
    private static final int KEY_MINUS = KeyEvent.VK_MINUS;
    private static final int KEY_EQUALS = KeyEvent.VK_EQUALS;

    // ---- 字体配置 ----
    private static final float FONT_SIZE_STEP = 2.0f;
    private static final float MIN_FONT_SIZE = TextStyle.MIN_FONT_SIZE;
    private static final float MAX_FONT_SIZE = TextStyle.MAX_FONT_SIZE;
    private static final float DEFAULT_FONT_SIZE = TextStyle.DEFAULT_FONT_SIZE;

    // ---- 空间索引配置 ----
    private static final double SPATIAL_INDEX_GRID_SIZE = 100.0; // 网格大小
    private static final double TEXT_SELECTION_TOLERANCE = 5.0; // 文字选择容差

    /**
     * 工具状态枚举 - 提高代码清晰度和可维护性
     */
    private enum ToolState {
        IDLE,      // 空闲状态
        PLACING,   // 正在放置预览文字
        EDITING    // 正在编辑现有文字
    }

    // ---- 配置相关 ----
    private boolean useDialog = true; // 默认启用对话框
    private float configFontSize = DEFAULT_FONT_SIZE;
    private boolean configBold = false;
    private boolean configItalic = false;
    private Color configColor = TextStyle.DEFAULT_COLOR;
    private TextAlignment.Horizontal configHorizontalAlignment = TextAlignment.Horizontal.LEFT;
    private TextAlignment.Vertical configVerticalAlignment = TextAlignment.Vertical.TOP;
    private float configLineHeight = TextStyle.DEFAULT_LINE_HEIGHT;

    // ---- 状态管理 ----
    private final ICanvas canvas;
    private final Component parentComponent; // 父组件引用，提高健壮性
    private TextShape activeText;
    private String editingOriginalText;
    private ToolState currentState; // 使用枚举替代多个布尔值
    private String pendingText;
    private TextShape previewText;
    private TextStyle pendingTextStyle; // 用于保存对话框样式，等待用户点击画布定位

    // ---- 空间索引支持 ----
    private final ConcurrentHashMap<String, java.util.Set<TextShape>> spatialIndex = new ConcurrentHashMap<>();
    private final AtomicInteger spatialIndexVersion = new AtomicInteger(0);

    // ---- 事件处理器 ----
    private final EventListener toolConfigHandler = this::handleToolConfig;

    /**
     * 构造函数 - 支持父组件注入，提高健壮性
     */
    public TextTool(ICanvas canvas, Component parentComponent) {
        super(TOOL_ID, PlotI18n.toolDescription(TOOL_ID), Icons.TEXT_IDENTIFIER, PlotI18n.toolLabel(TOOL_ID),
                ApplicationContext.getInstance().getAppState(), ApplicationContext.getInstance().getEventBus(), ShortcutManager.getInstance());
        this.canvas = canvas;
        this.parentComponent = parentComponent;
        this.currentState = ToolState.IDLE;

        // 配置工具
        config.setDescription(PlotI18n.toolDescription(TOOL_ID));
        config.setTooltip(PlotI18n.toolUsageHint(TOOL_ID));
        config.setIcon(Icons.TEXT);
        config.setShortcutKey("T");
        config.setPriority(50);

        // 订阅配置事件
        subscribeToEvents();
        
        // 初始化默认配置
        initializeDefaultConfig();
        
        // 验证初始配置
        LogManager.getInstance().debug("TextTool: 初始化完成，配置状态 - {}", getDebugInfo());
    }

    /**
     * 向后兼容的构造函数
     */
    public TextTool(ICanvas canvas) {
        this(canvas, null);
    }

    /**
     * 初始化默认配置
     */
    private void initializeDefaultConfig() {
        // 确保默认配置被正确设置
        useDialog = true;
        configFontSize = DEFAULT_FONT_SIZE;
        configBold = false;
        configItalic = false;
        configColor = TextStyle.DEFAULT_COLOR;
        configHorizontalAlignment = TextAlignment.Horizontal.LEFT;
        configVerticalAlignment = TextAlignment.Vertical.TOP;
        configLineHeight = TextStyle.DEFAULT_LINE_HEIGHT;
        
        LogManager.getInstance().debug("TextTool: 初始化默认配置完成 - useDialog: {}", true);
    }

    /**
     * 订阅相关事件
     */
    private void subscribeToEvents() {
        try {
            eventBus.subscribe(ToolConfigEvent.class, toolConfigHandler);
            LogManager.getInstance().debug("TextTool 事件订阅完成");
        } catch (Exception e) {
            LogManager.getInstance().error("TextTool 事件订阅失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 处理工具配置事件
     */
    private void handleToolConfig(Event event) {
        if (event instanceof ToolConfigEvent configEvent) {
            if (!TOOL_ID.equals(configEvent.getToolId())) {
                return; // 不是文字工具的配置事件
            }

            String key = configEvent.getOptionName();
            String value = String.valueOf(configEvent.getValue());

            LogManager.getInstance().debug("TextTool: 收到配置事件 - key: {}, value: {}", key, value);

            try {
                switch (key) {
                    case "fontSize":
                        configFontSize = Float.parseFloat(value);
                        LogManager.getInstance().debug("TextTool: 字体大小配置更新为 {}", configFontSize);
                        break;
                    case "bold":
                        configBold = Boolean.parseBoolean(value);
                        LogManager.getInstance().debug("TextTool: 粗体配置更新为 {}", configBold);
                        break;
                    case "italic":
                        configItalic = Boolean.parseBoolean(value);
                        LogManager.getInstance().debug("TextTool: 斜体配置更新为 {}", configItalic);
                        break;
                    case "color":
                        configColor = new Color(Integer.parseInt(value));
                        LogManager.getInstance().debug("TextTool: 颜色配置更新为 {}", configColor);
                        break;
                    case "useDialog":
                        boolean oldUseDialog = useDialog;
                        useDialog = Boolean.parseBoolean(value);
                        LogManager.getInstance().debug("TextTool: 对话框配置从 {} 更新为 {}", oldUseDialog, useDialog);
                        break;
                    case "horizontalAlignment":
                        try {
                            configHorizontalAlignment = TextAlignment.Horizontal.valueOf(value);
                            LogManager.getInstance().debug("TextTool: 水平对齐更新为 {}", configHorizontalAlignment);
                        } catch (IllegalArgumentException ex) {
                            LogManager.getInstance().warn("TextTool: 非法的水平对齐值: {}", value);
                        }
                        break;
                    case "verticalAlignment":
                        try {
                            configVerticalAlignment = TextAlignment.Vertical.valueOf(value);
                            LogManager.getInstance().debug("TextTool: 垂直对齐更新为 {}", configVerticalAlignment);
                        } catch (IllegalArgumentException ex) {
                            LogManager.getInstance().warn("TextTool: 非法的垂直对齐值: {}", value);
                        }
                        break;
                    case "lineHeight":
                        try {
                            configLineHeight = Float.parseFloat(value);
                            LogManager.getInstance().debug("TextTool: 行高更新为 {}", configLineHeight);
                        } catch (NumberFormatException ex) {
                            LogManager.getInstance().warn("TextTool: 非法的行高值: {}", value);
                        }
                        break;
                    case "convertSelected":
                        if (activeText != null) {
                            convertTextToGraphics();
                        }
                        break;
                    default:
                        LogManager.getInstance().debug("TextTool: 未知配置键: {}", key);
                        break;
                }
            } catch (Exception e) {
                LogManager.getInstance().error("TextTool: 处理配置事件失败: {}", e.getMessage(), e);
            }
        }
    }

    /**
     * 判断是否应该使用对话框
     */
    private boolean shouldUseDialog() {
        // 仅依据配置决定是否使用对话框，同时记录当前环境信息
        boolean headless = GraphicsEnvironment.isHeadless();
        LogManager.getInstance().debug("TextTool: 当前useDialog配置: {}, headless: {}", useDialog, headless);
        return useDialog;
    }

    /**
     * 调试方法：获取当前配置状态
     */
    public String getDebugInfo() {
        return String.format("TextTool配置 - useDialog: %s, fontSize: %.1f, bold: %s, italic: %s", 
                           useDialog, configFontSize, configBold, configItalic);
    }

    // ====== 配置Getter方法 ======
    
    /**
     * 获取字体大小
     */
    public float getFontSize() {
        return configFontSize;
    }
    
    /**
     * 获取粗体设置
     */
    public boolean isBold() {
        return configBold;
    }
    
    /**
     * 获取斜体设置
     */
    public boolean isItalic() {
        return configItalic;
    }
    
    /**
     * 获取颜色设置
     */
    public Color getColor() {
        return configColor;
    }
    
    /**
     * 获取对话框使用设置
     */
    public boolean isUseDialog() {
        return useDialog;
    }
    
    /**
     * 获取水平对齐设置
     */
    public TextAlignment.Horizontal getHorizontalAlignment() {
        return configHorizontalAlignment;
    }
    
    /**
     * 获取垂直对齐设置
     */
    public TextAlignment.Vertical getVerticalAlignment() {
        return configVerticalAlignment;
    }
    
    /**
     * 获取行高设置
     */
    public float getLineHeight() {
        return configLineHeight;
    }

    /**
     * 创建默认文字样式
     */
    private TextStyle createDefaultTextStyle() {
        return new TextStyle.Builder()
            .fontSize(configFontSize)
            .color(getCurrentLayerColor())
            .bold(configBold)
            .italic(configItalic)
            .horizontalAlignment(configHorizontalAlignment)
            .verticalAlignment(configVerticalAlignment)
            .lineHeight(configLineHeight)
            .build();
    }

    /**
     * 获取当前图层（当前样式）的线条颜色作为文字颜色
     */
    private Color getCurrentLayerColor() {
        try {
            // 1) 优先使用 AppState 当前样式的线条颜色
            var style = appState != null ? appState.getCurrentShapeStyle() : null;
            if (style != null && style.getLineStyle() != null && style.getLineStyle().getColor() != null) {
                return style.getLineStyle().getColor();
            }

            // 2) 回退到当前图层：优先图层的 LineStyle 颜色，其次图层颜色
            ILayer layer = canvas != null ? canvas.getCurrentLayer() : null;
            if (layer != null) {
                if (layer.getLineStyle() != null && layer.getLineStyle().getColor() != null) {
                    return layer.getLineStyle().getColor();
                }
                if (layer.getColor() != null) {
                    return layer.getColor();
                }
            }
        } catch (Exception e) { ExceptionDebug.log("TextTool: resolve text color from layer", e); }
        // 3) 最后回退到默认颜色
        return TextStyle.DEFAULT_COLOR;
    }

    @Override
    public boolean onMouseDown(Vec2d worldPoint, int button) {
        LogManager.getInstance().debug("TextTool: 鼠标按下，当前配置状态 - {}", getDebugInfo());
        
        if (button == 0) { // 左键
            if (currentState == ToolState.IDLE) {
                if (!shouldUseDialog()) {
                    useDefaultText(worldPoint);
                    return true;
                }
                return false;
            } else if (currentState == ToolState.PLACING && pendingText != null && pendingTextStyle != null) {
                ensurePreviewText(worldPoint);
                finalizePlacement(worldPoint);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean onMouseMove(Vec2d pos) {
        super.onMouseMove(pos);

        if (currentState == ToolState.PLACING && pendingText != null && pendingTextStyle != null) {
            ensurePreviewText(pos);
            previewText.setPosition(pos);
            canvas.refresh(); // 立即刷新，提供更好的用户体验
            return true;
        }

        if (isActive()) {
            canvas.refresh();
            return true;
        }

        return false;
    }

    @Override
    public boolean onMouseDoubleClick(Vec2d pos, int button) {
        LogManager.getInstance().debug("TextTool.onMouseDoubleClick: pos={}, button={}", pos, button);
        
        String textId = findTextAtPoint(pos);
        if (textId != null) {
            // 开始编辑文字
            startEditing(textId);
            return true;
        }
        return false;
    }

    @Override
    public boolean onKeyDown(int keyCode) {
        super.onKeyDown(keyCode);
        boolean isEsc = com.plot.ui.tools.helper.NumericInputKeys.isEscape(keyCode);
        boolean isEnter = keyCode == KEY_ENTER || com.plot.ui.tools.helper.NumericInputKeys.isEnter(keyCode);
        boolean isBackspace = keyCode == KEY_BACKSPACE || com.plot.ui.tools.helper.NumericInputKeys.isBackspace(keyCode);
        boolean isDelete = keyCode == KEY_DELETE || keyCode == 261;

        if (currentState == ToolState.PLACING) {
            if (isEsc) {
                returnToSelectionTool();
                return true;
            }
        } else if (currentState == ToolState.EDITING && activeText != null) {
            if (isEnter) {
                if (isControlDown) {
                    // Ctrl+Enter 完成编辑
                    finishEditing();
                    return true;
                }
                // 普通Enter添加换行符
                return false;
            }
            if (isEsc) {
                cancelEditing();
                return true;
            }
            if (isBackspace) {
                deleteLastChar();
                return true;
            }
            if (isDelete) {
                deleteFirstChar();
                return true;
            }
        } else if (activeText != null) {
            // 非编辑状态下调整字体大小
            switch (keyCode) {
                case KEY_PLUS:
                case KEY_EQUALS:
                    if (isShiftDown) {
                        increaseFontSize();
                        return true;
                    }
                    break;
                case KEY_MINUS:
                    if (isShiftDown) {
                        decreaseFontSize();
                        return true;
                    }
                    break;
            }
        }
        return false;
    }

    @Override
    public boolean onKeyTyped(char character) {
        if (currentState == ToolState.EDITING && activeText != null) {
            // 处理可打印字符和换行符
            if (character == '\n' || !Character.isISOControl(character)) {
                updateTextAndRefresh(activeText.getText() + character);
                return true;
            }
        }
        return false;
    }

    /**
     * 显示文字输入对话框；确认后进入放置模式，在画布点击完成放置。
     */
    private void showTextDialogForPlacement() {
        if (TextInputDialog.getInstance().isVisible()) {
            return;
        }

        LogManager.getInstance().debug("TextTool: 显示文字输入对话框");
        try {
            TextInputDialog.TextInputPreset preset = new TextInputDialog.TextInputPreset(
                    configFontSize,
                    configBold,
                    configItalic,
                    configHorizontalAlignment,
                    configVerticalAlignment,
                    configLineHeight
            );

            TextInputDialog.getInstance().scheduleOpen(
                    "",
                    preset,
                    result -> {
                        if (result == null) {
                            returnToSelectionTool();
                            return;
                        }
                        String text = result.text();
                        if (text == null || text.isEmpty()) {
                            returnToSelectionTool();
                            return;
                        }
                        TextStyle finalStyle = new TextStyle.Builder()
                                .fontSize(result.fontSize())
                                .bold(result.bold())
                                .italic(result.italic())
                                .horizontalAlignment(result.hAlign())
                                .verticalAlignment(result.vAlign())
                                .lineHeight(result.lineHeight())
                                .color(getCurrentLayerColor())
                                .build();
                        beginPlacingMode(text, finalStyle);
                    },
                    this::returnToSelectionTool
            );
        } catch (Exception ex) {
            LogManager.getInstance().error("TextTool: ImGui 文字对话框不可用", ex);
            returnToSelectionTool();
        }
    }

    private void beginPlacingMode(String text, TextStyle style) {
        pendingText = text;
        pendingTextStyle = style;
        previewText = null;
        currentState = ToolState.PLACING;
        canvas.setCursor(CURSOR_CROSSHAIR);
        canvas.refresh();
        LogManager.getInstance().debug("TextTool: 等待在画布上放置文字");
    }

    private void ensurePreviewText(Vec2d point) {
        if (previewText != null || pendingText == null || pendingTextStyle == null || point == null) {
            return;
        }
        previewText = new TextShape(point, pendingText);
        previewText.setTextStyle(pendingTextStyle);
    }

    /**
     * 使用默认文字
     */
    private void useDefaultText(Vec2d point) {
        LogManager.getInstance().info("TextTool: 使用默认文字");
        beginPlacingMode(DEFAULT_TEXT, createDefaultTextStyle());
        ensurePreviewText(point);
        LogManager.getInstance().debug("TextTool: 使用默认文字: {}", pendingText);
    }

    /**
     * 完成放置并将文字作为图形提交到当前图层
     * 注意：文字会自动转换为线图形
     */
    private void finalizePlacement(Vec2d point) {
        if (previewText == null) {
            return;
        }
        // 最终位置
        previewText.setPosition(point);
        // 使用BaseTool的提交机制
        this.previewShape = previewText;
        commit();
        // 提交后重建本地索引，保证双击编辑可及时命中
        rebuildSpatialIndex();
        returnToSelectionTool();
    }

    /**
     * 文字输入/放置流程结束后回到选择工具，避免停留在无法再次触发输入框的状态。
     */
    private void returnToSelectionTool() {
        try {
            ToolManager toolManager = ApplicationContext.getInstance().getToolManager();
            var selectTool = toolManager.getTool("select");
            if (selectTool instanceof BaseTool baseTool) {
                toolManager.setActiveTool(selectTool);
                if (appState instanceof AppState concreteAppState) {
                    concreteAppState.setCurrentTool(baseTool);
                }
                return;
            }
        } catch (Exception e) {
            LogManager.getInstance().error("TextTool: 切换回选择工具失败", e);
        }
        resetToIdle();
    }

    /**
     * 查找指定点的文字 - 使用空间索引优化性能
     */
    private String findTextAtPoint(Vec2d point) {
        // 使用空间索引进行快速查找
        java.util.Set<TextShape> candidates = getCandidatesFromSpatialIndex(point);
        
        // 在候选形状中查找精确匹配
        for (TextShape textShape : candidates) {
            if (textShape.containsPoint(point, TEXT_SELECTION_TOLERANCE)) {
                // 找到匹配的文字，返回其ID
                return textShape.getId();
            }
        }
        
        // 如果空间索引未命中，回退到传统方法
        return findTextAtPointFallback(point);
    }

    /**
     * 从空间索引获取候选形状
     */
    private java.util.Set<TextShape> getCandidatesFromSpatialIndex(Vec2d point) {
        String gridKey = getGridKey(point);
        return spatialIndex.getOrDefault(gridKey, java.util.Set.of());
    }

    /**
     * 获取网格键
     */
    private String getGridKey(Vec2d point) {
        int gridX = (int) (point.x / SPATIAL_INDEX_GRID_SIZE);
        int gridY = (int) (point.y / SPATIAL_INDEX_GRID_SIZE);
        return gridX + "," + gridY;
    }

    /**
     * 回退的文字查找方法
     */
    private String findTextAtPointFallback(Vec2d point) {
        for (ILayer layer : canvas.getLayers()) {
            if (!layer.isVisible()) continue;

            for (String shapeId : layer.getShapeIds()) {
                var shape = layer.getShape(shapeId);
                if (shape instanceof TextShape && shape.containsPoint(point, TEXT_SELECTION_TOLERANCE)) {
                    return shapeId;
                }
            }
        }
        return null;
    }

    /**
     * 添加到空间索引
     */
    private void addToSpatialIndex(TextShape textShape) {
        String gridKey = getGridKey(textShape.getPosition());
        spatialIndex.computeIfAbsent(gridKey, k -> ConcurrentHashMap.newKeySet()).add(textShape);
        spatialIndexVersion.incrementAndGet();
    }

    /**
     * 从空间索引移除
     */
    private void removeFromSpatialIndex(TextShape textShape) {
        String gridKey = getGridKey(textShape.getPosition());
        java.util.Set<TextShape> shapes = spatialIndex.get(gridKey);
        if (shapes != null) {
            shapes.remove(textShape);
            if (shapes.isEmpty()) {
                spatialIndex.remove(gridKey);
            }
            spatialIndexVersion.incrementAndGet();
        }
    }

    /**
     * 重建空间索引
     */
    private void rebuildSpatialIndex() {
        spatialIndex.clear();
        for (ILayer layer : canvas.getLayers()) {
            if (!layer.isVisible()) continue;
            
            for (String shapeId : layer.getShapeIds()) {
                var shape = layer.getShape(shapeId);
                if (shape instanceof TextShape) {
                    addToSpatialIndex((TextShape) shape);
                }
            }
        }
        LogManager.getInstance().debug("TextTool: 空间索引重建完成，包含 {} 个网格", spatialIndex.size());
    }

    private void selectText(String textId) {
        for (ILayer layer : canvas.getLayers()) {
            if (layer.hasShape(textId)) {
                var shape = layer.getShape(textId);
                if (shape instanceof TextShape) {
                    activeText = (TextShape) shape;
                    LogManager.getInstance().debug("TextTool: 选中文字: {}", activeText.getText());
                    break;
                }
            }
        }
    }

    private void startEditing(String textId) {
        selectText(textId);
        if (activeText != null) {
            // 保存原始文字用于取消编辑
            editingOriginalText = activeText.getText();
            activeText.saveOriginalText();
            
            currentState = ToolState.EDITING;
            canvas.setCursor(CURSOR_TEXT);
            LogManager.getInstance().info("TextTool: 开始编辑文字: {}", activeText.getText());
        }
    }

    private void finishEditing() {
        if (activeText != null) {
            String text = activeText.getText().trim();
            if (text.isEmpty()) {
                executeShapeReplaceCommand(List.of(activeText), List.of(), "删除空文字");
            } else if (editingOriginalText != null && !editingOriginalText.equals(activeText.getText())) {
                requireAppState().getCommandService().execute(new TextEditCommand(activeText, editingOriginalText, activeText.getText()));
                LogManager.getInstance().info("TextTool: 完成编辑文字: {}", text);
            } else {
                LogManager.getInstance().info("TextTool: 完成编辑文字: {}", text);
            }
        }
        
        resetToIdle();
    }

    private void cancelEditing() {
        if (activeText != null) {
            // 恢复原始文字
            activeText.restoreOriginalText();
            
            // 如果恢复后文字为空，删除形状
            if (activeText.getText().isEmpty()) {
                ILayer owningLayer = findOwningLayer(activeText);
                if (owningLayer != null) {
                    owningLayer.removeShape(activeText);
                    removeFromSpatialIndex(activeText);
                    LogManager.getInstance().info("TextTool: 取消编辑，删除空文字");
                }
            } else {
                LogManager.getInstance().info("TextTool: 取消编辑，恢复原始文字: {}", activeText.getText());
            }
        }
        
        resetToIdle();
    }

    private void deleteLastChar() {
        if (activeText != null) {
            String currentText = activeText.getText();
            if (!currentText.isEmpty()) {
                updateTextAndRefresh(currentText.substring(0, currentText.length() - 1));
            }
        }
    }

    /**
     * 删除第一个字符 - 重命名方法，明确行为
     */
    private void deleteFirstChar() {
        if (activeText != null) {
            String currentText = activeText.getText();
            if (!currentText.isEmpty()) {
                updateTextAndRefresh(currentText.substring(1));
            }
        }
    }

    /**
     * 统一的文本更新和画布刷新方法
     */
    private void updateTextAndRefresh(String newText) {
        if (activeText != null) {
            activeText.setText(newText);
            canvas.refresh(); // 立即刷新，提供更好的用户体验
        }
    }

    /**
     * 重置到空闲状态
     */
    private void resetToIdle() {
        currentState = ToolState.IDLE;
        activeText = null;
        editingOriginalText = null;
        previewText = null;
        pendingText = null;
        pendingTextStyle = null;
        canvas.setCursor(isActive() ? CURSOR_TEXT : CURSOR_DEFAULT);
        canvas.refresh();
    }

    /**
     * 增大字体大小 - 修复刷新问题
     */
    private void increaseFontSize() {
        if (activeText != null && activeText.getTextStyle() != null) {
            float currentSize = activeText.getFontSize();
            float newSize = Math.min(currentSize + FONT_SIZE_STEP, MAX_FONT_SIZE);
            if (newSize != currentSize) { // 仅在值改变时刷新
                activeText.setFontSize(newSize);
                canvas.refresh(); // 立即刷新
                LogManager.getInstance().debug("TextTool: 字体大小增加到 {}", newSize);
            }
        }
    }

    /**
     * 减小字体大小 - 修复刷新问题
     */
    private void decreaseFontSize() {
        if (activeText != null && activeText.getTextStyle() != null) {
            float currentSize = activeText.getFontSize();
            float newSize = Math.max(currentSize - FONT_SIZE_STEP, MIN_FONT_SIZE);
            if (newSize != currentSize) { // 仅在值改变时刷新
                activeText.setFontSize(newSize);
                canvas.refresh(); // 立即刷新
                LogManager.getInstance().debug("TextTool: 字体大小减少到 {}", newSize);
            }
        }
    }

    /**
     * 将文字转换为图形
     */
    public void convertTextToGraphics() {
        if (activeText == null) return;
        
        List<com.plot.core.model.Shape> graphics = activeText.convertToGraphics();
        if (!graphics.isEmpty()) {
            executeShapeReplaceCommand(List.of(activeText), graphics, "文字转换为图形");
            LogManager.getInstance().info("TextTool: 文字已转换为 {} 个图形", graphics.size());
            canvas.refresh();
        }
    }

    private ILayer findOwningLayer(TextShape textShape) {
        if (textShape == null) {
            return null;
        }
        for (ILayer layer : canvas.getLayers()) {
            if (layer.hasShape(textShape.getId())) {
                return layer;
            }
        }
        return null;
    }

    /**
     * 重写commit方法，使文字在提交到画布时自动转换为线图形
     */
    @Override
    public void commit() {
        // 检查预览图形是否是TextShape
        if (previewShape instanceof TextShape textShape) {
            // 将文字转换为图形路径
            List<com.plot.core.model.Shape> graphics = textShape.convertToGraphics();
            
            if (!graphics.isEmpty()) {
                ILayer activeLayer = appState.getActiveLayer();
                
                if (activeLayer == null) {
                    LogManager.getInstance().error("没有活动图层，无法提交图形");
                    return;
                }
                
                if (activeLayer.isLocked()) {
                    LogManager.getInstance().warn("活动图层 '{}' 已锁定，无法提交图形", activeLayer.getName());
                    return;
                }
                
                try {
                    LogManager.getInstance().debug("TextTool: 将文字转换为 {} 个图形并提交到活动图层 '{}'", 
                        graphics.size(), activeLayer.getName());
                    
                    // 为每个转换后的图形设置样式
                    IShapeStyle defaultStyle = appState.getCurrentShapeStyle();
                    
                    // 添加转换后的图形到图层
                    for (com.plot.core.model.Shape graphic : graphics) {
                        // 确保图形有样式
                        if (graphic.getStyle() == null) {
                            if (defaultStyle != null) {
                                graphic.setStyle(defaultStyle.clone());
                            } else {
                                // 使用文字的颜色创建默认样式
                                ShapeStyle shapeStyle = getShapeStyle(textShape);
                                graphic.setStyle(shapeStyle);
                            }
                        }
                        
                    }
                    executeShapeReplaceCommand(List.of(), graphics, "文字创建图形");
                    
                    LogManager.getInstance().info("TextTool: 文字已转换为 {} 个图形并添加到画布", graphics.size());
                    
                    // 清理预览状态
                    clearPreview();
                    markDirty();
                    
                } catch (Exception e) {
                    LogManager.getInstance().error("TextTool: 提交转换后的图形失败", e);
                }
            } else {
                LogManager.getInstance().warn("TextTool: 文字转换后没有生成图形");
                clearPreview();
            }
        } else {
            // 如果不是TextShape，使用父类的默认行为
            super.commit();
        }
    }

    private void executeShapeReplaceCommand(List<com.plot.core.model.Shape> oldShapes,
                                            List<com.plot.core.model.Shape> newShapes,
                                            String actionName) {
        try {
            ModifyCommand command = new ModifyCommand(
                new ArrayList<>(oldShapes),
                new ArrayList<>(newShapes),
                requireAppState(),
                actionName
            );
            requireAppState().getCommandService().execute(command);
            LogManager.getInstance().debug("TextTool: 命令已执行 - {}", actionName);
        } catch (Exception e) {
            LogManager.getInstance().error("TextTool: 执行命令失败 - {}", actionName, e);
        }
    }

    private static @NotNull ShapeStyle getShapeStyle(TextShape textShape) {
        ShapeStyle shapeStyle =
            new ShapeStyle();
        if (textShape.getTextStyle() != null && textShape.getTextStyle().getColor() != null) {
            shapeStyle.setStrokeColor(textShape.getTextStyle().getColor());
        } else {
            shapeStyle.setStrokeColor(toColor(ThemeManager.getInstance().getCurrentTheme().text));
        }
        shapeStyle.setStrokeWidth(1.0f);
        return shapeStyle;
    }

    @Override
    protected void renderPreview(DrawContext context) {
        // 绘制预览文字
        if (currentState == ToolState.PLACING && previewText != null) {
            previewText.draw(context);
        }

        // 在鼠标附近显示文字工具标识，便于用户识别当前工具
        drawToolMarker(context);
    }

    private void drawToolMarker(DrawContext context) {
        if (!isActive() || currentPoint == null || context == null) {
            return;
        }

        double offsetX = TOOL_MARKER_OFFSET_X_PX;
        double offsetY = TOOL_MARKER_OFFSET_Y_PX;

        var camera = context.getCamera();
        if (camera != null) {
            offsetX = camera.screenToWorldDistance(TOOL_MARKER_OFFSET_X_PX);
            offsetY = camera.screenToWorldDistance(TOOL_MARKER_OFFSET_Y_PX);
        }

        Vec2d markerPos = new Vec2d(currentPoint.x + offsetX, currentPoint.y + offsetY);
        context.drawText(TOOL_MARKER_TEXT, markerPos, getToolMarkerColor());
    }

    private static Color getToolMarkerColor() {
        return toColor(ThemeManager.getInstance().getCurrentTheme().warningText);
    }

    private static Color toColor(int argb) {
        int alpha = (argb >>> 24) & 0xFF;
        int red = (argb >>> 16) & 0xFF;
        int green = (argb >>> 8) & 0xFF;
        int blue = argb & 0xFF;
        return new Color(red, green, blue, alpha);
    }

    @Override
    protected void onActivate() {
        super.onActivate();
        LogManager.getInstance().debug("TextTool: 激活文字工具");
        // 重新订阅配置事件，避免首次停用退订后再次激活失效
        try {
            eventBus.unsubscribe(ToolConfigEvent.class, toolConfigHandler);
            eventBus.subscribe(ToolConfigEvent.class, toolConfigHandler);
        } catch (Exception e) {
            LogManager.getInstance().error("TextTool 重新订阅配置事件失败: {}", e.getMessage(), e);
        }
        canvas.setCursor(CURSOR_TEXT);

        rebuildSpatialIndex();

        if (shouldUseDialog()) {
            showTextDialogForPlacement();
        } else {
            LogManager.getInstance().debug("TextTool: 文字工具已激活，点击画布放置默认文字");
        }
    }

    @Override
    protected void onDeactivate() {
        super.onDeactivate();
        LogManager.getInstance().debug("TextTool: 停用文字工具");
        if (currentState == ToolState.EDITING) {
            finishEditing();
        }
        resetToIdle();

        // 取消事件订阅
        try {
            eventBus.unsubscribe(ToolConfigEvent.class, toolConfigHandler);
            LogManager.getInstance().debug("TextTool 事件取消订阅完成");
        } catch (Exception e) {
            LogManager.getInstance().error("TextTool 事件取消订阅失败: {}", e.getMessage(), e);
        }
    }

    @Override
    public void reset() {
        super.reset();
        if (currentState == ToolState.EDITING) {
            cancelEditing();
        }
        resetToIdle();
    }

    @Override
    public String getDefaultCursor() {
        return CURSOR_TEXT;
    }

    /**
     * 获取当前状态 - 用于调试和监控
     */
    public ToolState getCurrentState() {
        return currentState;
    }

    @Override
    public String getName() {
        return PlotI18n.toolLabel(TOOL_ID);
    }

    @Override
    public String getDescription() {
        return PlotI18n.toolDescription(TOOL_ID);
    }

    private AppState requireAppState() {
        if (appState instanceof AppState concreteAppState) {
            return concreteAppState;
        }
        throw new IllegalStateException("TextTool requires AppState implementation");
    }
}
