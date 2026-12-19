package com.plot.ui.tools.impl.modify.strategy;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.commands.ModifyCommand;
import com.plot.core.model.Shape;
import com.plot.core.model.ShapeLists;
import com.plot.ui.tools.impl.modify.helper.OffsetHandler;
import com.plot.ui.tools.impl.modify.dto.ModifyParameters;
import com.plot.ui.tools.impl.modify.constants.ModifyConstraints;
import com.plot.ui.tools.impl.modify.helper.IModifyHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.beans.PropertyChangeSupport;
import java.util.List;
import com.plot.utils.PlotI18n;

/**
 * 偏移策略实现 - 策略模式版本
 * 
 * <p>处理图形偏移的交互逻辑，支持：</p>
 * <ul>
 *   <li>距离偏移：指定偏移距离</li>
 *   <li>穿点偏移：通过点击确定偏移位置</li>
 *   <li>多重偏移：连续偏移多个对象</li>
 *   <li>实时预览：显示偏移效果</li>
 *   <li>观察者模式：状态变化时自动通知UI</li>
 * </ul>
 * 
 * @author Plot Team
 * @version 1.2 - PropertyChangeSupport版本
 */
public class OffsetStrategy implements IModifyStrategy {
    private static final Logger LOGGER = LoggerFactory.getLogger(OffsetStrategy.class);
    
    // 偏移模式枚举
    public enum OffsetMode {
        DISTANCE("mode.plot.offset.distance", "mode.plot.offset.distance.desc"),
        THROUGH_POINT("mode.plot.offset.through_point", "mode.plot.offset.through_point.desc");

        private final String nameKey;
        private final String descKey;

        OffsetMode(String nameKey, String descKey) {
            this.nameKey = nameKey;
            this.descKey = descKey;
        }

        public String getDisplayName() { return PlotI18n.modeLabel(nameKey); }
        public String getDescription() { return PlotI18n.modeLabel(descKey); }
    }
    
    // 偏移状态枚举
    private enum OffsetState {
        IDLE("mode.plot.common.idle", "mode.plot.offset.state.idle.desc"),
        SELECTING("mode.plot.offset.state.selecting", "mode.plot.offset.state.selecting.desc"),
        OFFSETTING("mode.plot.offset.state.offsetting", "mode.plot.offset.state.offsetting.desc");

        private final String nameKey;
        private final String descKey;

        OffsetState(String nameKey, String descKey) {
            this.nameKey = nameKey;
            this.descKey = descKey;
        }

        public String getDisplayName() { return PlotI18n.modeLabel(nameKey); }
        public String getDescription() { return PlotI18n.modeLabel(descKey); }
    }
    
    // 常量
    private static final int MOUSE_LEFT = 0;
    private static final int MOUSE_RIGHT = 1;
    private static final int ESC_KEY = 27;
    private static final int D_KEY = 68;
    private static final int T_KEY = 84;
    private static final int M_KEY = 77;
    private static final double HIGHLIGHT_TOLERANCE = 5.0;
    private static final double DEFAULT_DISTANCE = 10.0;
    private static final double MIN_DISTANCE = 0.1;
    private static final double MAX_DISTANCE = 1000.0;
    
    // 策略状态
    private OffsetMode currentMode = OffsetMode.DISTANCE;
    private OffsetState currentState = OffsetState.IDLE;
    private Shape selectedShape;
    private Shape highlightedShape;
    private Vec2d startPoint;
    private Vec2d currentPoint;
    private double distance = DEFAULT_DISTANCE;
    private boolean isMultipleMode = false;
    private ModifyCommand pendingCommand;
    
    // 偏移处理器
    private final OffsetHandler offsetHandler;
    private final ModifyParameters offsetParameters;
    private final ModifyConstraints offsetConstraints;
    
    // 观察者模式支持
    private final PropertyChangeSupport propertyChangeSupport = new PropertyChangeSupport(this);

    /**
     * 构造函数（推荐方式 - 依赖注入）
     * @param offsetHandler 偏移处理器
     */
    public OffsetStrategy(OffsetHandler offsetHandler) {
        this.offsetHandler = offsetHandler;
        this.offsetParameters = new ModifyParameters();
        this.offsetConstraints = new ModifyConstraints();
        reset();
    }

    // ====== 观察者模式支持 ======
    
    /**
     * 设置偏移距离并通知观察者
     * @param newDistance 新的偏移距离
     */
    public void setDistance(double newDistance) {
        double oldDistance = this.distance;
        this.distance = Math.max(MIN_DISTANCE, Math.min(MAX_DISTANCE, Math.abs(newDistance)));
        
        if (Math.abs(oldDistance - this.distance) > 0.001) {
            LOGGER.debug("偏移距离从 {} 更新为 {}", oldDistance, this.distance);
            propertyChangeSupport.firePropertyChange("distance", oldDistance, this.distance);
        }
    }
    
    /**
     * 设置偏移模式并通知观察者
     * @param newMode 新的偏移模式
     */
    public void setCurrentMode(OffsetMode newMode) {
        OffsetMode oldMode = this.currentMode;
        this.currentMode = newMode;
        
        if (oldMode != this.currentMode) {
            LOGGER.debug("偏移模式从 {} 更新为 {}", oldMode, this.currentMode);
            propertyChangeSupport.firePropertyChange("offsetMode", oldMode, this.currentMode);
        }
    }
    
    /**
     * 设置多重模式并通知观察者
     * @param multipleMode 是否启用多重模式
     */
    public void setMultipleMode(boolean multipleMode) {
        boolean oldMultipleMode = this.isMultipleMode;
        this.isMultipleMode = multipleMode;
        
        if (oldMultipleMode != this.isMultipleMode) {
            LOGGER.debug("多重模式从 {} 更新为 {}", oldMultipleMode, this.isMultipleMode);
            propertyChangeSupport.firePropertyChange("multipleMode", oldMultipleMode, this.isMultipleMode);
        }
    }
    
    // ====== 原有方法保持不变 ======
    
    @Override
    public ModifyResult onMouseDown(Vec2d pos, int button, ModifyToolContext context) {
        if (button != MOUSE_LEFT) {
            if (button == MOUSE_RIGHT) {
                // 右键取消操作
                reset();
                context.setStatusMessage("status.plot.offset.cancelled");
                return ModifyResult.CANCEL;
            }
            return ModifyResult.IGNORED;
        }
        
        try {
            // 获取吸附后的点
            Vec2d snappedPoint = context.getSnapHandler().getSnappedWorldPoint(pos, context.getCamera());
            
            if (currentState == OffsetState.IDLE) {
                // 查找要偏移的图形
                Shape targetShape = findShapeAtPoint(snappedPoint, context);
                
                if (targetShape == null) {
                    context.setStatusMessage("status.plot.offset.no_shape_at_click");
                    return ModifyResult.CONTINUE;
                }
                
                // 选择图形
                selectedShape = targetShape;
                startPoint = snappedPoint;
                currentState = OffsetState.SELECTING;
                
                if (currentMode == OffsetMode.THROUGH_POINT) {
                    context.setStatusMessage("status.plot.offset.click_point");
                } else {
                    context.setStatusMessage("status.plot.offset.click_direction");
                }
                return ModifyResult.CONTINUE;
                
            } else if (currentState == OffsetState.SELECTING) {
                // 执行偏移
                return performOffset(snappedPoint, context);
            }
            
        } catch (Exception e) {
            LOGGER.error("偏移策略鼠标按下处理失败: {}", e.getMessage(), e);
            return ModifyResult.CANCEL;
        }
        
        return ModifyResult.IGNORED;
    }
    
    @Override
    public ModifyResult onMouseMove(Vec2d pos, ModifyToolContext context) {
        try {
            // 获取吸附后的点
            Vec2d snappedPoint = context.getSnapHandler().getSnappedWorldPoint(pos, context.getCamera());
            currentPoint = snappedPoint;
            
            if (currentState == OffsetState.IDLE) {
                // 更新高亮显示
                updateHighlight(snappedPoint, context);
                return ModifyResult.CONTINUE;
                
            } else if (currentState == OffsetState.SELECTING) {
                // 更新预览
                updatePreview(snappedPoint, context);
                return ModifyResult.CONTINUE;
            }
            
        } catch (Exception e) {
            LOGGER.error("偏移策略鼠标移动处理失败: {}", e.getMessage(), e);
        }
        
        return ModifyResult.CONTINUE;
    }
    
    @Override
    public ModifyResult onMouseUp(Vec2d pos, int button, ModifyToolContext context) {
        // 偏移工具主要使用点击模式，鼠标释放事件通常被忽略
        return ModifyResult.IGNORED;
    }
    
    @Override
    public ModifyResult onKeyDown(int keyCode, ModifyToolContext context) {
        if (com.plot.ui.tools.helper.NumericInputKeys.isEscape(keyCode)) {
            return handleEscapeKey(context);
        }
        switch (keyCode) {
            case D_KEY -> {
                if (currentState == OffsetState.IDLE) {
                    // 切换到距离模式
                    setCurrentMode(OffsetMode.DISTANCE);
                    context.setStatusMessage(PlotI18n.status("status.plot.offset.distance_mode", distance));
                    return ModifyResult.CONTINUE;
                }
            }
            case T_KEY -> {
                if (currentState == OffsetState.IDLE) {
                    // 切换偏移模式
                    OffsetMode newMode = (currentMode == OffsetMode.THROUGH_POINT) ? OffsetMode.DISTANCE : OffsetMode.THROUGH_POINT;
                    setCurrentMode(newMode);
                    context.setStatusMessage(PlotI18n.status("status.plot.offset.mode_click",
                            currentMode.getDisplayName()));
                    return ModifyResult.CONTINUE;
                }
            }
            case M_KEY -> {
                // 切换多重模式
                setMultipleMode(!isMultipleMode);
                context.setStatusMessage(PlotI18n.status(
                        isMultipleMode ? "status.plot.offset.multiple_enabled" : "status.plot.offset.multiple_disabled"));
                return ModifyResult.CONTINUE;
            }
            default -> {
                return ModifyResult.IGNORED;
            }
        }
        return ModifyResult.IGNORED;
    }

    /**
     * 执行偏移操作
     */
    private ModifyResult performOffset(Vec2d point, ModifyToolContext context) {
        if (selectedShape == null || offsetHandler == null) {
            return ModifyResult.CANCEL;
        }
        
        try {
            // 准备偏移参数
            if (currentMode == OffsetMode.THROUGH_POINT) {
                offsetParameters.setVec2d("offsetPoint", point);
            } else {
                double offsetDistance = calculateDistance(point);
                offsetParameters.setDouble("offsetDistance", offsetDistance);
            }
            
            // 应用约束
            IModifyHandler.ModifyParameters constrainedParameters = offsetHandler.applyConstraints(offsetParameters, offsetConstraints);
            
            // 验证偏移操作
            IModifyHandler.ValidationResult validation = offsetHandler.validateModification(List.of(selectedShape), constrainedParameters);
            if (!validation.isValid()) {
                context.setStatusMessage(PlotI18n.status("status.plot.offset.invalid", validation.getLocalizedErrorMessage()));
                return ModifyResult.CONTINUE;
            }
            
            // 计算偏移后的图形
            List<Shape> modifiedShapes = offsetHandler.calculateModifiedShapes(List.of(selectedShape), constrainedParameters);
            
            // 检查偏移操作是否成功
            if (modifiedShapes == null || modifiedShapes.isEmpty()) {
                context.setStatusMessage("status.plot.offset.retry");
                return ModifyResult.CANCEL;
            }
            
            // 获取警告消息并显示
            List<String> warnings = offsetHandler.getWarningMessages();
            String statusMessage;
            if (!warnings.isEmpty()) {
                String warningText = String.join("; ", warnings);
                statusMessage = PlotI18n.status("status.plot.offset.complete_warning", warningText);
                LOGGER.warn("偏移操作警告: {}", warningText);
            } else {
                statusMessage = PlotI18n.status("status.plot.offset.complete");
            }
            
            // 创建偏移命令
            pendingCommand = offsetHandler.createModifyCommand(List.of(selectedShape), modifiedShapes, constrainedParameters);
            if (pendingCommand != null) {
                // 执行命令
                context.executeModifyCommand(pendingCommand);
                
                if (!isMultipleMode) {
                    // 单次模式：重置状态
                    reset();
                    String finalMessage = warnings.isEmpty() ?
                        PlotI18n.status("status.plot.offset.idle_hint", distance) :
                        PlotI18n.status("status.plot.offset.idle_hint_with_status", statusMessage, distance);
                    context.setStatusMessage(finalMessage);
                    return ModifyResult.COMPLETE;
                } else {
                    // 多重模式：继续选择对象
                    selectedShape = null;
                    startPoint = null;
                    currentState = OffsetState.IDLE;
                    context.setStatusMessage(warnings.isEmpty() ?
                        PlotI18n.status("status.plot.offset.next_object") :
                        PlotI18n.status("status.plot.offset.next_object_with_status", statusMessage));
                    return ModifyResult.CONTINUE;
                }
            } else {
                context.setStatusMessage("status.plot.offset.command_failed");
                return ModifyResult.CANCEL;
            }
            
        } catch (Exception e) {
            LOGGER.error("执行偏移操作失败: {}", e.getMessage(), e);
            context.setStatusMessage("status.plot.offset.failed");
            return ModifyResult.CANCEL;
        }
    }
    
    /**
     * 处理ESC键
     */
    private ModifyResult handleEscapeKey(ModifyToolContext context) {
        reset();
        context.setStatusMessage("status.plot.offset.cancelled");
        return ModifyResult.CANCEL;
    }
    
    /**
     * 查找点击位置的图形
     */
    private Shape findShapeAtPoint(Vec2d point, ModifyToolContext context) {
        List<Shape> allShapes = ShapeLists.of(context.getAppState().getActiveLayer().getShapes());
        
        Shape nearest = null;
        double minDistance = Double.MAX_VALUE;
        
        for (Shape shape : allShapes) {
            double distance = shape.distanceTo(point);
            if (distance < HIGHLIGHT_TOLERANCE && distance < minDistance) {
                minDistance = distance;
                nearest = shape;
            }
        }
        
        return nearest;
    }
    
    /**
     * 更新高亮显示
     */
    private void updateHighlight(Vec2d point, ModifyToolContext context) {
        Shape newHighlighted = findShapeAtPoint(point, context);
        
        if (newHighlighted != highlightedShape) {
            if (highlightedShape != null) {
                highlightedShape.setHighlighted(false);
            }
            highlightedShape = newHighlighted;
            if (highlightedShape != null) {
                highlightedShape.setHighlighted(true);
            }
        }
    }
    
    /**
     * 更新预览
     */
    private void updatePreview(Vec2d point, ModifyToolContext context) {
        if (selectedShape != null) {
            double offsetDistance;
            if (currentMode == OffsetMode.THROUGH_POINT) {
                offsetDistance = calculateThroughPointDistance(point);
            } else {
                offsetDistance = calculateDistance(point);
            }
            selectedShape.setPreviewOffset(offsetDistance);
            context.setStatusMessage(PlotI18n.status("status.plot.offset.distance_preview", Math.abs(offsetDistance)));
        }
    }
    
    /**
     * 计算偏移距离
     */
    private double calculateDistance(Vec2d point) {
        if (selectedShape == null) {
            return distance;
        }

        double sign = Math.signum(selectedShape.getSignedDistance(point));
        if (sign == 0.0) {
            sign = 1.0;
        }

        double magnitude = Math.max(MIN_DISTANCE, Math.min(MAX_DISTANCE, Math.abs(distance)));
        return sign * magnitude;
    }

    private double calculateThroughPointDistance(Vec2d point) {
        if (selectedShape == null || point == null) {
            return 0.0;
        }

        try {
            Vec2d closestPoint = selectedShape.getClosestPoint(point);
            if (closestPoint == null) {
                return selectedShape.getSignedDistance(point);
            }

            double actualDistance = point.distance(closestPoint);
            double sign = Math.signum(selectedShape.getSignedDistance(point));
            if (sign == 0.0) {
                sign = 1.0;
            }

            return sign * actualDistance;
        } catch (Exception e) {
            return selectedShape.getSignedDistance(point);
        }
    }

    @Override
    public ModifyCommand getModifyCommand() {
        return pendingCommand;
    }
    
    @Override
    public void reset() {
        LOGGER.debug("偏移策略重置");
        
        // 清除高亮
        if (highlightedShape != null) {
            highlightedShape.setHighlighted(false);
        }
        if (selectedShape != null) {
            selectedShape.clearPreviewOffset();
        }
        
        // 重置状态
        currentState = OffsetState.IDLE;
        selectedShape = null;
        highlightedShape = null;
        startPoint = null;
        currentPoint = null;
        pendingCommand = null;
        
        // 清理参数
        if (offsetParameters != null) {
            offsetParameters.clear();
        }
        
        // 重置约束配置
        if (offsetConstraints != null) {
            offsetConstraints.setConstraintEnabled("distanceConstraint", false);
        }
    }
    
    @Override
    public String getStrategyName() {
        return PlotI18n.modeLabel("strategy.plot.name.offset");
    }
    
    @Override
    public String getStrategyDescription() {
        return currentMode.getDescription();
    }
    
    @Override
    public boolean requiresSelection() {
        return false; // 偏移工具自己管理图形选择
    }
    
    @Override
    public int getMinimumSelectionCount() {
        return 0; // 不依赖预选择
    }
    
    @Override
    public int getMaximumSelectionCount() {
        return 0; // 不依赖预选择
    }
    
    // ====== 访问器方法 ======
    
    public OffsetMode getCurrentMode() {
        return currentMode;
    }
    
    public OffsetState getCurrentState() {
        return currentState;
    }
    
    public double getDistance() {
        return distance;
    }

} 