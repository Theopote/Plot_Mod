package com.plot.ui.tools.impl.drawing;

import com.plot.api.geometry.Vec2d;
import com.plot.core.context.ApplicationContext;
import com.plot.core.geometry.shapes.ArcShape;
import com.plot.core.geometry.shapes.CableShape;
import com.plot.core.geometry.shapes.EllipseShape;
import com.plot.core.geometry.shapes.Polygon;
import com.plot.core.geometry.shapes.RectangleShape;
import com.plot.core.geometry.shapes.SineCurveShape;
import com.plot.core.geometry.shapes.SpiralShape;
import com.plot.core.geometry.shapes.SpiralType;
import com.plot.core.model.Shape;
import com.plot.core.state.AppState;
import com.plot.ui.canvas.CanvasCamera;
import com.plot.ui.tools.helper.NumericInputKeys;
import com.plot.ui.tools.impl.drawing.helper.DrawingToolTestContext;
import com.plot.ui.tools.impl.drawing.helper.PenDrawModeHandler;
import com.plot.ui.tools.impl.drawing.strategy.IInteractionStrategy.InteractionResult;
import com.plot.ui.tools.impl.drawing.strategy.MultiStepInteractionStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrawingToolsLogicRegressionTest {

    private static final int MOUSE_LEFT = 0;
    private static final int MOUSE_RIGHT = 1;
    private static final int GLFW_LEFT_SHIFT = 340;

    private AppState appState;
    private CanvasCamera camera;

    @BeforeEach
    void setUp() {
        appState = ApplicationContext.getInstance().getAppState();
        appState.ensureDefaultLayer();
        camera = new CanvasCamera();
    }

    @Test
    void preDrawMouseMoveDoesNotReportActivelyDrawing() {
        CircleTool circle = new CircleTool(appState, null);
        circle.setCamera(camera);
        circle.onMouseMove(new Vec2d(10, 20));
        assertFalse(circle.isActivelyDrawing());

        RectangleTool rect = new RectangleTool(appState, null);
        rect.setCamera(camera);
        rect.onMouseMove(new Vec2d(10, 20));
        assertFalse(rect.isActivelyDrawing());

        circle.dispose();
        rect.dispose();
    }

    @Test
    void semicircleTwoPointsCounterClockwiseFacesMouseDirectionAndCommitsWithoutMouseMove() {
        SemicircleTool tool = new SemicircleTool(appState, null);
        tool.setCamera(camera);
        tool.updateConfig(SemicircleTool.CONFIG_KEY_MODE, SemicircleTool.CONFIG_MODE_TWO_POINTS);
        tool.updateConfig(SemicircleTool.CONFIG_KEY_CLOCKWISE, "false");

        int before = appState.getShapes().size();
        Vec2d center = new Vec2d(100, 100);
        Vec2d radiusPoint = new Vec2d(150, 100); // midAngle = 0
        assertTrue(tool.onMouseDown(center, MOUSE_LEFT));
        // 故意不调用 onMouseMove，验证无鼠标移动时也能正确提交
        assertTrue(tool.onMouseDown(radiusPoint, MOUSE_LEFT));

        assertEquals(before + 1, appState.getShapes().size());
        ArcShape arc = assertInstanceOf(ArcShape.class, appState.getShapes().getLast());
        // 半圆应包含 midAngle = 0（即点 (150, 100) 在弧中点附近，而非背向 (50, 100)）
        double midAngle = (arc.getStartAngle() + arc.getEndAngle()) / 2.0;
        double midX = arc.getCenter().x + arc.getRadius() * Math.cos(midAngle);
        assertTrue(midX > arc.getCenter().x, "半圆应朝向鼠标点 (+X 方向)，实际 midX=" + midX);
        assertEquals(Math.PI, arc.getEndAngle() - arc.getStartAngle(), 1e-4);
        tool.dispose();
    }

    @Test
    void arcThroughPointPassesThroughMiddlePointEvenWhenCounterClockwise() {
        ArcTool tool = new ArcTool(appState, null);
        tool.setCamera(camera);
        tool.updateConfig(ArcTool.CONFIG_KEY_MODE, ArcTool.CONFIG_MODE_THROUGH_POINT);
        tool.updateConfig(ArcTool.CONFIG_KEY_DIRECTION, "counterclockwise");

        int before = appState.getShapes().size();
        Vec2d start = new Vec2d(100, 0);
        Vec2d through = new Vec2d(0, 100); // 90°
        Vec2d end = new Vec2d(-100, 0);
        tool.onMouseDown(start, MOUSE_LEFT);
        tool.onMouseDown(through, MOUSE_LEFT);
        tool.onMouseDown(end, MOUSE_LEFT);

        assertEquals(before + 1, appState.getShapes().size());
        ArcShape arc = assertInstanceOf(ArcShape.class, appState.getShapes().getLast());
        // 验证弧中点接近 through (0, 100) 而非互补弧 (0, -100)
        double midAngle = (arc.getStartAngle() + arc.getEndAngle()) / 2.0;
        double midY = arc.getCenter().y + arc.getRadius() * Math.sin(midAngle);
        assertTrue(midY > 0, "经过点模式必须经过 throughPoint，实际 midY=" + midY);
        tool.dispose();
    }

    @Test
    void arcCenterStartEndDrawsShortArcOnBothSides() {
        ArcTool tool = new ArcTool(appState, null);
        tool.setCamera(camera);
        tool.updateConfig(ArcTool.CONFIG_KEY_MODE, ArcTool.CONFIG_MODE_CENTER_START_END);

        // 逆时针 90° 短弧
        int before = appState.getShapes().size();
        tool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(100, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(0, 100), MOUSE_LEFT);
        assertEquals(before + 1, appState.getShapes().size());
        ArcShape ccwArc = assertInstanceOf(ArcShape.class, appState.getShapes().getLast());
        assertEquals(Math.PI / 2.0, ccwArc.getEndAngle() - ccwArc.getStartAngle(), 1e-3);

        // 顺时针 90° 短弧
        before = appState.getShapes().size();
        tool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(100, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(0, -100), MOUSE_LEFT);
        assertEquals(before + 1, appState.getShapes().size());
        ArcShape cwArc = assertInstanceOf(ArcShape.class, appState.getShapes().getLast());
        assertEquals(Math.PI / 2.0, cwArc.getEndAngle() - cwArc.getStartAngle(), 1e-3);

        tool.dispose();
    }

    @Test
    void arcCollinearClickDoesNotCommitStalePreview() {
        ArcTool tool = new ArcTool(appState, null);
        tool.setCamera(camera);
        tool.updateConfig(ArcTool.CONFIG_KEY_MODE, ArcTool.CONFIG_MODE_THROUGH_POINT);

        int before = appState.getShapes().size();
        tool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(50, 0), MOUSE_LEFT);
        // 先移动到非共线点产生预览
        tool.onMouseMove(new Vec2d(100, 50));
        // 再点击共线点，必须拒绝而不是提交旧预览
        tool.onMouseDown(new Vec2d(100, 0), MOUSE_LEFT);

        assertEquals(before, appState.getShapes().size());
        tool.dispose();
    }

    @Test
    void rectangleCommitsWithoutMouseMoveAndRespectsGlfwShiftSquareConstraint() {
        RectangleTool tool = new RectangleTool(appState, null);
        tool.setCamera(camera);
        tool.updateConfig("type", "center_point");

        int before = appState.getShapes().size();
        tool.onKeyDown(GLFW_LEFT_SHIFT);
        tool.onMouseDown(new Vec2d(50, 50), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(80, 60), MOUSE_LEFT);
        tool.onKeyUp(GLFW_LEFT_SHIFT);

        assertEquals(before + 1, appState.getShapes().size());
        RectangleShape rect = assertInstanceOf(RectangleShape.class, appState.getShapes().getLast());
        assertEquals(rect.getWidth(), rect.getHeight(), 1e-4);
        assertTrue(rect.getWidth() > 0);
        tool.dispose();
    }

    @Test
    void ellipseAndPolygonCommitDirectlyWithoutIntermediateMouseMove() {
        EllipseTool ellipseTool = new EllipseTool(appState, null);
        ellipseTool.setCamera(camera);
        ellipseTool.updateConfig("mode", "two_points");
        int before = appState.getShapes().size();
        ellipseTool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        ellipseTool.onMouseDown(new Vec2d(40, 20), MOUSE_LEFT);
        assertEquals(before + 1, appState.getShapes().size());
        assertInstanceOf(EllipseShape.class, appState.getShapes().getLast());
        ellipseTool.dispose();

        PolygonTool polygonTool = new PolygonTool(appState, null);
        polygonTool.setCamera(camera);
        before = appState.getShapes().size();
        polygonTool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        polygonTool.onMouseDown(new Vec2d(30, 0), MOUSE_LEFT);
        assertEquals(before + 1, appState.getShapes().size());
        assertInstanceOf(Polygon.class, appState.getShapes().getLast());
        polygonTool.dispose();
    }

    @Test
    void spiralLinearAppliesClockwiseAndResetsStateAfterCompletion() {
        SpiralTool tool = new SpiralTool(appState, null);
        tool.setCamera(camera);
        tool.updateConfig("type", SpiralType.LINEAR.name());
        tool.updateConfig("clockwise", "false");

        int before = appState.getShapes().size();
        tool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(10, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(20, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(60, 0), MOUSE_LEFT);

        assertEquals(before + 1, appState.getShapes().size());
        SpiralShape spiral = assertInstanceOf(SpiralShape.class, appState.getShapes().getLast());
        assertFalse(spiral.isClockwise(), "线性螺旋应保留 clockwise=false 配置");
        assertFalse(tool.isActivelyDrawing(), "提交后工具应回到非绘制状态");
        assertTrue(tool.getControlPoints().isEmpty());

        // 测试 onCancel 清理状态
        tool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        assertEquals(1, tool.getControlPoints().size());
        tool.onCancel();
        assertTrue(tool.getControlPoints().isEmpty());
        assertFalse(tool.isActivelyDrawing());
        tool.dispose();
    }

    @Test
    void sineCurveRejectsZeroWavelengthGracefully() {
        SineCurveTool tool = new SineCurveTool(appState, null);
        tool.setCamera(camera);

        int before = appState.getShapes().size();
        tool.onMouseDown(new Vec2d(10, 10), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(10, 10), MOUSE_LEFT); // 零波长
        tool.onMouseDown(new Vec2d(100, 10), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(55, 40), MOUSE_LEFT);

        assertEquals(before, appState.getShapes().size());

        // 正常 4 点应成功提交
        tool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(20, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(100, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(50, 30), MOUSE_LEFT);
        assertEquals(before + 1, appState.getShapes().size());
        assertInstanceOf(SineCurveShape.class, appState.getShapes().getLast());
        tool.dispose();
    }

    @Test
    void catenarySupportsRightClickCancelAndNormalCommit() {
        CatenaryLineTool tool = new CatenaryLineTool(appState, null);
        tool.setCamera(camera);

        int before = appState.getShapes().size();
        tool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        assertTrue(tool.isActivelyDrawing());
        tool.onMouseDown(new Vec2d(0, 0), MOUSE_RIGHT);
        assertFalse(tool.isActivelyDrawing());

        tool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(100, 0), MOUSE_LEFT);
        tool.onMouseDown(new Vec2d(50, 30), MOUSE_LEFT);
        assertEquals(before + 1, appState.getShapes().size());
        assertInstanceOf(CableShape.class, appState.getShapes().getLast());
        tool.dispose();
    }

    @Test
    void multiStepUnlimitedAllowsMoreThanTwoPointsAndCompletesOnRightClick() {
        MultiStepInteractionStrategy strategy = MultiStepInteractionStrategy.forPolygonTool();
        DrawingToolTestContext ctx = DrawingToolTestContext.lineToolContext();

        assertEquals(InteractionResult.CONTINUE, strategy.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT, ctx));
        assertEquals(InteractionResult.CONTINUE, strategy.onMouseDown(new Vec2d(10, 0), MOUSE_LEFT, ctx));
        assertEquals(InteractionResult.CONTINUE, strategy.onMouseDown(new Vec2d(10, 10), MOUSE_LEFT, ctx));
        assertEquals(3, strategy.getControlPoints().size());

        assertEquals(InteractionResult.COMPLETE, strategy.onMouseDown(new Vec2d(10, 10), MOUSE_RIGHT, ctx));
        assertNotNull(strategy.getFinalShape());
    }

    @Test
    void penModeHandlerMouseUpWhenIdleReturnsIgnored() {
        DrawingToolTestContext.ModeHandlerContext ctx = DrawingToolTestContext.forModeHandler(appState);
        PenDrawModeHandler handler = new PenDrawModeHandler(ctx.getStyleHandler());
        assertEquals(InteractionResult.IGNORED, handler.onMouseUp(new Vec2d(0, 0), MOUSE_LEFT, ctx));
    }

    @Test
    void lineToolEscapeCancelsWithGlfwKeyCode() {
        LineTool tool = new LineTool(appState, null);
        tool.setCamera(camera);
        tool.onMouseDown(new Vec2d(0, 0), MOUSE_LEFT);
        assertTrue(tool.isActivelyDrawing());
        assertTrue(tool.onKeyDown(NumericInputKeys.ESC_KEY_GLFW));
        assertFalse(tool.isActivelyDrawing());
        tool.dispose();
    }
}
