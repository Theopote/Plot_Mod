package com.plot.ui.tools.impl.drawing.helper;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.shapes.PolylineShape;
import com.plot.core.graphics.style.ShapeStyle;
import com.plot.core.model.Shape;
import com.plot.ui.tools.impl.drawing.strategy.IInteractionStrategy;
import com.plot.ui.tools.helper.SegmentNumericInputHandler;
import com.plot.ui.tools.helper.ToolPreviewRefresh;
import com.plot.utils.PlotI18n;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import imgui.ImGui;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;

// 导入常量以便使用
import static com.plot.ui.tools.impl.drawing.PolylineTool.Constants.*;

/**
 * 折线绘制模式处理器
 * <p>
 * 负责处理折线模式下的所有交互逻辑，包括：
 * - 点击添加顶点
 * - Shift 正交/45° 约束
 * - 闭合选项下的右键闭合与点击起点自动闭合
 * - 预览渲染
 * - 最终图形生成
 */
public class PolylineDrawModeHandler extends AbstractModeHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(PolylineDrawModeHandler.class);

    /** 闭合折线至少需要 3 个顶点 */
    private static final int MIN_POINTS_FOR_CLOSE = 3;

    // 折线特有状态
    private final List<Vec2d> points = new ArrayList<>();
    private static final double VERTEX_HIT_TOLERANCE = 8.0;
    private int draggingVertexIndex = -1;
    private DrawingGeometrySnapshot dragBeforeSnapshot;
    private final SegmentNumericInputHandler segmentInput = new SegmentNumericInputHandler();
    /** 本次提交是否闭合（在 COMPLETE 时根据选项与条件写入） */
    private boolean closeOnCommit = false;
    /** 最近一次交互时的闭合选项（供预览使用） */
    private boolean closeEnabledHint = false;

    public PolylineDrawModeHandler(StyleHandler styleHandler) {
        super(styleHandler);
    }

    @Override
    public IInteractionStrategy.InteractionResult onMouseDown(Vec2d pos, int button, DrawingToolContext context) {
        LOGGER.debug("PolylineDrawModeHandler.onMouseDown: 位置={}, 按钮={}", pos, button);

        closeEnabledHint = context.isCloseEnabled();
        if (button != 0) { // 非左键
            if (button == 1) { // 右键
                if (isDrawing && points.size() >= 2) {
                    closeOnCommit = shouldCloseOnFinish(context);
                    LOGGER.debug("折线模式右键完成绘制，当前点数：{}，闭合={}", points.size(), closeOnCommit);
                    return IInteractionStrategy.InteractionResult.COMPLETE;
                } else {
                    // 点数不足，取消绘制并重置当前模式状态
                    LOGGER.debug("折线模式右键取消绘制，点数不足");
                    reset();
                    return IInteractionStrategy.InteractionResult.CANCEL;
                }
            }
            LOGGER.debug("忽略非左键按钮: {}", button);
            return IInteractionStrategy.InteractionResult.IGNORED;
        }

        // 处理左键点击
        return handleLeftMouseDown(pos, context);
    }

    @Override
    protected IInteractionStrategy.InteractionResult handleLeftMouseDown(Vec2d pos, DrawingToolContext context) {
        Vec2d worldPoint = getWorldPoint(pos, context);

        LOGGER.debug("折线模式鼠标按下: 位置={}", worldPoint);

        if (!isDrawing) {
            // 开始新的折线
            points.clear();
            closeOnCommit = false;
            segmentInput.clear();
            points.add(worldPoint);
            isDrawing = true;
            context.updateStatusMessage("status.plot.draw.polyline_add_vertex");
            LOGGER.debug("折线模式：开始新的折线");

            // 通知工具更新预览
            notifyPreviewUpdate(context);
        } else {
            int hitIndex = findVertexIndex(worldPoint);
            // 勾选闭合且点数足够时，点击起点自动完成并闭合
            if (hitIndex == 0 && canClose(context)) {
                closeOnCommit = true;
                LOGGER.debug("折线模式：点击起点自动闭合，点数={}", points.size());
                return IInteractionStrategy.InteractionResult.COMPLETE;
            }
            if (hitIndex >= 0) {
                draggingVertexIndex = hitIndex;
                dragBeforeSnapshot = captureGeometrySnapshot();
                LOGGER.debug("折线模式：开始拖拽顶点 {}", hitIndex);
                return IInteractionStrategy.InteractionResult.CONTINUE;
            }

            // 添加新点（Shift 下与预览一致的 45° 正交点）
            boolean shiftDown = ImGui.getIO().getKeyShift();
            if (shiftDown && !points.isEmpty()) {
                if (currentMousePoint != null) {
                    // 与预览一致
                    worldPoint = currentMousePoint;
                } else {
                    worldPoint = OrthogonalConstraint.apply45Degree(points.getLast(), worldPoint);
                }
            }
            segmentInput.clear();
            points.add(worldPoint);
            LOGGER.debug("折线模式：添加新顶点，当前点数：{}", points.size());
            context.updateStatusMessage("status.plot.draw.polyline_add_vertex");

            // 通知工具更新预览
            notifyPreviewUpdate(context);
        }

        return IInteractionStrategy.InteractionResult.CONTINUE;
    }

    // onMouseMove 和 onMouseUp 使用基类的默认实现

    @Override
    public IInteractionStrategy.InteractionResult onMouseMove(Vec2d pos, DrawingToolContext context) {
        closeEnabledHint = context.isCloseEnabled();
        if (draggingVertexIndex >= 0) {
            Vec2d worldPoint = getWorldPoint(pos, context);
            points.set(draggingVertexIndex, worldPoint);
            currentMousePoint = worldPoint;
            notifyPreviewUpdate(context);
            return IInteractionStrategy.InteractionResult.CONTINUE;
        }

        // 基础：获取吸附后的世界坐标
        Vec2d snapped = context.getSnapHandler().getSnappedWorldPoint(pos, context.getCamera());

        // 正交/45° 约束：按住 Shift 时，将预览点约束到相对上一点最近的 45° 倍角
        boolean shiftDown = ImGui.getIO().getKeyShift();
        if (isDrawing && shiftDown && !points.isEmpty()) {
            currentMousePoint = OrthogonalConstraint.apply45Degree(points.getLast(), snapped);
        } else {
            currentMousePoint = snapped;
        }

        if (isDrawing) {
            if (segmentInput.hasInput()) {
                applySegmentDistance(context);
            } else {
                notifyPreviewUpdate(context);
            }
            return IInteractionStrategy.InteractionResult.CONTINUE;
        }
        return IInteractionStrategy.InteractionResult.IGNORED;
    }

    @Override
    public IInteractionStrategy.InteractionResult onMouseUp(Vec2d pos, int button, DrawingToolContext context) {
        if (button == 0 && draggingVertexIndex >= 0) {
            DrawingGeometrySnapshot after = captureGeometrySnapshot();
            DrawingEditHistory.commitGeometryEdit(dragBeforeSnapshot, after);
            draggingVertexIndex = -1;
            dragBeforeSnapshot = null;
            return IInteractionStrategy.InteractionResult.CONTINUE;
        }
        return super.onMouseUp(pos, button, context);
    }

    @Override
    public void renderPreview(DrawingAdapter adapter) {
        if (points.isEmpty()) return;

        // 获取当前图层的颜色
        Color layerColor = getLayerColor();

        // 绘制已确定的线段（使用图层颜色）
        for (int i = 0; i < points.size() - 1; i++) {
            adapter.drawLine(points.get(i), points.get(i + 1), layerColor, Rendering.PREVIEW_LINE_THICKNESS);
        }

        // 绘制到当前鼠标位置的预览线（使用半透明的图层颜色）
        if (currentMousePoint != null && !points.isEmpty()) {
            Vec2d lastPoint = points.getLast();
            Color previewColor = new Color(layerColor.getRed(), layerColor.getGreen(), layerColor.getBlue(), 128);
            adapter.drawLine(lastPoint, currentMousePoint, previewColor, Rendering.PREVIEW_LINE_THICKNESS);
            if (DrawMeasureSettings.isEnabled()) {
                java.awt.Color measureColor = DrawMeasureHelper.getLabelColor();
                if (segmentInput.hasInput()) {
                    adapter.drawText(segmentInput.getText(),
                            DrawMeasureHelper.midpoint(lastPoint, currentMousePoint), measureColor);
                } else {
                    adapter.drawText(
                            DrawMeasureHelper.formatBlocks(DrawMeasureHelper.distanceBlocks(lastPoint, currentMousePoint)),
                            DrawMeasureHelper.midpoint(lastPoint, currentMousePoint),
                            measureColor);
                    double total = DrawMeasureHelper.polylineLengthBlocks(points)
                            + DrawMeasureHelper.distanceBlocks(lastPoint, currentMousePoint);
                    adapter.drawText(DrawMeasureHelper.formatTotal(total), currentMousePoint, measureColor);
                }
            }
        }

        // 闭合预览：勾选闭合且点数足够时显示末点到起点的半透明闭合边
        if (closeEnabledHint && points.size() >= MIN_POINTS_FOR_CLOSE) {
            Color closePreview = new Color(layerColor.getRed(), layerColor.getGreen(), layerColor.getBlue(), 90);
            adapter.drawLine(points.getLast(), points.getFirst(), closePreview, Rendering.PREVIEW_LINE_THICKNESS);
        }

        // 绘制顶点（使用图层颜色）
        for (int i = 0; i < points.size(); i++) {
            Vec2d point = points.get(i);
            adapter.drawCircle(point, Rendering.POINT_SIZE, layerColor, true);
            // 可闭合时高亮起点
            if (i == 0 && closeEnabledHint && points.size() >= MIN_POINTS_FOR_CLOSE) {
                Color startHighlight = new Color(layerColor.getRed(), layerColor.getGreen(), layerColor.getBlue(), 180);
                adapter.drawCircle(point, Rendering.POINT_SIZE + 2.0f, startHighlight, false);
            }
        }

        // 绘制当前鼠标位置的预览点（使用半透明的图层颜色）
        if (currentMousePoint != null) {
            Color previewColor = new Color(layerColor.getRed(), layerColor.getGreen(), layerColor.getBlue(), 128);
            adapter.drawCircle(currentMousePoint, Rendering.POINT_SIZE, previewColor, true);
        }
    }

    @Override
    public Shape getFinalShape() {
        // 修复：只使用用户点击确定的points，不包含鼠标悬停位置
        if (points.size() >= 2) {
            boolean closed = closeOnCommit && points.size() >= MIN_POINTS_FOR_CLOSE;
            // 为安全起见，传入一个副本给构造函数
            PolylineShape polyline = new PolylineShape(new ArrayList<>(points), closed);
            ShapeStyle style = styleHandler.getFinalStyle() instanceof ShapeStyle shapeStyle
                    ? (ShapeStyle) shapeStyle.clone()
                    : new ShapeStyle();
            style.setFillColor(new Color(0, 0, 0, 0));
            if (style.getFillStyle() != null) {
                style.getFillStyle().setVisible(false);
                style.getFillStyle().setOpacity(0.0f);
            }
            polyline.setStyle(style);
            LOGGER.debug("折线模式创建图形: 点数={}, 闭合={}", points.size(), closed);
            return polyline;
        }
        return null;
    }

    @Override
    public void reset() {
        points.clear();
        draggingVertexIndex = -1;
        dragBeforeSnapshot = null;
        closeOnCommit = false;
        closeEnabledHint = false;
        segmentInput.clear();
        super.reset(); // 调用父类的 reset 方法
    }

    private boolean canClose(DrawingToolContext context) {
        return context.isCloseEnabled() && points.size() >= MIN_POINTS_FOR_CLOSE;
    }

    private boolean shouldCloseOnFinish(DrawingToolContext context) {
        return canClose(context);
    }

    private void applySegmentDistance(DrawingToolContext context) {
        Double blocks = segmentInput.parsePositive();
        if (blocks != null && !points.isEmpty() && currentMousePoint != null) {
            currentMousePoint = segmentInput.pointAtDistance(
                points.getLast(), currentMousePoint, blocks);
            notifyPreviewUpdate(context);
        }
        if (blocks == null && segmentInput.hasInput()) {
            context.updateStatusMessage(PlotI18n.status(
                "status.plot.draw.typing_distance", segmentInput.getText()));
        } else if (blocks != null) {
            context.updateStatusMessage(PlotI18n.status("status.plot.draw.typing_distance_ready",
                DrawMeasureHelper.formatBlocks(blocks)));
        }
    }

    private IInteractionStrategy.InteractionResult confirmSegment(DrawingToolContext context) {
        applySegmentDistance(context);
        if (currentMousePoint == null || segmentInput.parsePositive() == null) {
            return IInteractionStrategy.InteractionResult.CONTINUE;
        }
        segmentInput.clear();
        points.add(currentMousePoint);
        context.updateStatusMessage("status.plot.draw.polyline_add_vertex");
        notifyPreviewUpdate(context);
        return IInteractionStrategy.InteractionResult.CONTINUE;
    }

    @Override
    public DrawingGeometrySnapshot captureGeometrySnapshot() {
        return DrawingGeometrySnapshot.polyline(points);
    }

    @Override
    public boolean applyGeometrySnapshot(DrawingGeometrySnapshot snapshot) {
        if (snapshot == null || snapshot.getKind() != DrawingGeometrySnapshot.Kind.POLYLINE) {
            return false;
        }
        points.clear();
        points.addAll(snapshot.getPoints());
        isDrawing = !points.isEmpty();
        closeOnCommit = false;
        return true;
    }

    private int findVertexIndex(Vec2d worldPoint) {
        int nearest = -1;
        double minDistance = VERTEX_HIT_TOLERANCE;
        for (int i = 0; i < points.size(); i++) {
            double distance = worldPoint.distance(points.get(i));
            if (distance <= minDistance) {
                minDistance = distance;
                nearest = i;
            }
        }
        return nearest;
    }

    @Override
    public String getStatusMessage() {
        if (!isDrawing) {
            return "status.plot.draw.polyline_start";
        } else if (points.size() == 1) {
            return "status.plot.draw.polyline_add_enter";
        } else {
            return PlotI18n.status("status.plot.draw.polyline_vertex_count", points.size());
        }
    }

    @Override
    public IInteractionStrategy.InteractionResult onKeyDown(int key, DrawingToolContext context) {
        if (isDrawing && !points.isEmpty() && currentMousePoint != null) {
            IInteractionStrategy.InteractionResult numericResult = segmentInput.onKeyDown(
                key, true, () -> {
                    applySegmentDistance(context);
                    ToolPreviewRefresh.request();
                }, () -> confirmSegment(context));
            if (numericResult != IInteractionStrategy.InteractionResult.IGNORED) {
                return numericResult;
            }
        }
        if (key == 27) {
            LOGGER.debug("折线模式ESC键取消绘制");
            reset();
            context.resetDrawing("ESC键取消");
            return IInteractionStrategy.InteractionResult.CANCEL;
        }
        if (key == 13 && isDrawing && points.size() >= 2 && !segmentInput.hasInput()) {
            closeOnCommit = shouldCloseOnFinish(context);
            LOGGER.debug("折线模式Enter键完成绘制，当前点数：{}，闭合={}", points.size(), closeOnCommit);
            return IInteractionStrategy.InteractionResult.COMPLETE;
        }
        return IInteractionStrategy.InteractionResult.IGNORED;
    }

    @Override
    public IInteractionStrategy.InteractionResult onKeyTyped(char character, DrawingToolContext context) {
        if (!isDrawing || points.isEmpty() || currentMousePoint == null) {
            return IInteractionStrategy.InteractionResult.IGNORED;
        }
        return segmentInput.onKeyTyped(character, true, () -> {
            applySegmentDistance(context);
            ToolPreviewRefresh.request();
        });
    }

    /**
     * 获取当前点列表的只读副本
     */
    public List<Vec2d> getPoints() {
        return new ArrayList<>(points);
    }

    /**
     * 获取当前图层的颜色
     * 优化：移除不必要的try-catch，直接进行类型检查，正确处理透明度
     */
    private Color getLayerColor() {
        Object styleObj = styleHandler.getFinalStyle();
        if (styleObj instanceof ShapeStyle shapeStyle) {
            // 优先使用描边颜色
            int strokeColor = shapeStyle.getStrokeColor();
            if (strokeColor != 0) {
                return new Color(strokeColor, true); // true 表示包含 alpha 通道
            }
            // 其次使用填充颜色
            int fillColor = shapeStyle.getFillColor();
            if (fillColor != 0) {
                return new Color(fillColor, true); // true 表示包含 alpha 通道
            }
        }

        // 回退到默认颜色
        return Colors.LINE;
    }
}
