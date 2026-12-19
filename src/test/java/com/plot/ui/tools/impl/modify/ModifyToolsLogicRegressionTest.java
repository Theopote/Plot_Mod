package com.plot.ui.tools.impl.modify;

import com.plot.api.geometry.Vec2d;
import com.plot.core.context.ApplicationContext;
import com.plot.core.geometry.shapes.CircleShape;
import com.plot.core.geometry.shapes.LineShape;
import com.plot.core.geometry.shapes.PolylineShape;
import com.plot.core.geometry.shapes.TextShape;
import com.plot.core.graphics.style.ShapeStyle;
import com.plot.core.model.Shape;
import com.plot.core.state.AppState;
import com.plot.ui.tools.helper.NumericInputKeys;
import com.plot.ui.tools.impl.modify.dto.ModifyParameters;
import com.plot.ui.tools.impl.modify.dto.TransformParams;
import com.plot.ui.tools.impl.modify.enums.TransformMode;
import com.plot.ui.tools.impl.modify.helper.AlignHandler;
import com.plot.ui.tools.impl.modify.helper.ArrayHandler;
import com.plot.ui.tools.impl.modify.helper.ChamferHandler;
import com.plot.ui.tools.impl.modify.helper.ExplodeJoinHandler;
import com.plot.ui.tools.impl.modify.helper.MirrorHandler;
import com.plot.ui.tools.impl.modify.helper.OffsetHandler;
import com.plot.ui.tools.impl.modify.helper.TransformHandler;
import com.plot.ui.tools.impl.modify.strategy.BreakStrategy;
import com.plot.ui.tools.impl.modify.strategy.EraserStrategy;
import com.plot.ui.tools.impl.modify.strategy.IModifyStrategy.ModifyResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModifyToolsLogicRegressionTest {

    private AppState appState;

    @BeforeEach
    void setUp() {
        appState = ApplicationContext.getInstance().getAppState();
        appState.ensureDefaultLayer();
    }

    @Test
    void joinPreservesNonLineShapesAndExtendsChainHeadCorrectly() {
        // seg1: (10,0)->(20,0), seg2: (0,0)->(10,0)（需要向链头延伸），外加一个圆不应被删除
        LineShape seg1 = new LineShape(new Vec2d(10, 0), new Vec2d(20, 0));
        LineShape seg2 = new LineShape(new Vec2d(0, 0), new Vec2d(10, 0));
        CircleShape circle = new CircleShape(new Vec2d(50, 50), 10);

        List<Shape> joined = ExplodeJoinHandler.joinShapes(List.of(seg1, seg2, circle));
        assertEquals(2, joined.size(), "非线类图形应被原样保留，两条相连线段应合并为一条多段线");
        assertTrue(joined.stream().anyMatch(CircleShape.class::isInstance));
        PolylineShape polyline = joined.stream()
                .filter(PolylineShape.class::isInstance)
                .map(PolylineShape.class::cast)
                .findFirst()
                .orElseThrow();
        assertEquals(3, polyline.getPoints().size());
        assertEquals(0.0, polyline.getPoints().getFirst().x, 1e-6);
        assertEquals(10.0, polyline.getPoints().get(1).x, 1e-6);
        assertEquals(20.0, polyline.getPoints().getLast().x, 1e-6);
    }

    @Test
    void explodeReportsNoEffectForUnexplodableTextShape() {
        TextShape text = new TextShape(new Vec2d(0, 0), "hello");
        List<Shape> exploded = ExplodeJoinHandler.explodeShapes(List.of(text));
        assertFalse(ExplodeJoinHandler.hasExplodeEffect(List.of(text), exploded));
    }

    @Test
    void rectangularArrayPreservesRelativeOffsetsForMultiSelection() {
        ArrayHandler handler = new ArrayHandler(appState);
        LineShape lineA = new LineShape(new Vec2d(0, 0), new Vec2d(10, 0));
        LineShape lineB = new LineShape(new Vec2d(20, 0), new Vec2d(30, 0));

        ModifyParameters params = new ModifyParameters();
        params.setString("arrayType", "RECTANGULAR");
        params.setInt("rowCount", 1);
        params.setInt("columnCount", 2);
        params.setDouble("columnSpacing", 100.0);
        params.setDouble("rowSpacing", 100.0);
        params.setVec2d("basePoint", new Vec2d(0, 0));

        List<Shape> copies = handler.calculateModifiedShapes(List.of(lineA, lineB), params);
        assertEquals(2, copies.size());
        LineShape copyA = assertInstanceOf(LineShape.class, copies.get(0));
        LineShape copyB = assertInstanceOf(LineShape.class, copies.get(1));
        assertEquals(100.0, copyA.getStart().x, 1e-4);
        assertEquals(120.0, copyB.getStart().x, 1e-4);
    }

    @Test
    void alignHandlerNegativeBoundsAndPreviewDoesNotMutateOriginalStyle() {
        AlignHandler handler = AlignHandler.getInstance();
        LineShape line1 = new LineShape(new Vec2d(-100, -100), new Vec2d(-50, -100));
        LineShape line2 = new LineShape(new Vec2d(-80, -40), new Vec2d(-20, -40));
        ShapeStyle customStyle = new ShapeStyle();
        customStyle.setLineColor(Color.RED);
        line1.setStyle(customStyle);
        line2.setStyle(customStyle.clone());

        ModifyParameters params = new ModifyParameters();
        params.setString("alignMode", "RIGHT");
        params.setString("referenceMode", "SELECTION_BOUNDS");

        List<Shape> previews = handler.createPreviewShapes(List.of(line1, line2), params);
        assertFalse(previews.isEmpty());
        // 原图形样式不应被预览原地篡改
        assertNotEquals(ShapeStyle.PREVIEW, line1.getStyle());
        assertNotEquals(ShapeStyle.PREVIEW, line2.getStyle());

        // 负坐标区域 RIGHT 对齐应把 line1 对齐到 maxX = -20，而不是被 Double.MIN_VALUE 错拉到 0
        List<Shape> aligned = handler.calculateModifiedShapes(List.of(line1, line2), params);
        double alignedLine1MaxX = aligned.get(0).getBoundingBox().getMaxX();
        assertEquals(-20.0, alignedLine1MaxX, 1e-4);
    }

    @Test
    void transformHandlerAllowsTranslationWithNullControlPointType() {
        TransformHandler handler = new TransformHandler(appState);
        LineShape line = new LineShape(new Vec2d(0, 0), new Vec2d(10, 0));
        TransformParams params = TransformParams.builder()
                .mode(TransformMode.FREE)
                .dragVector(new Vec2d(15, 5))
                .controlPointIndex(0)
                .controlPointType(null)
                .build();

        List<Shape> moved = handler.calculateModifiedShapes(List.of(line), params);
        assertEquals(1, moved.size());
        LineShape result = assertInstanceOf(LineShape.class, moved.getFirst());
        assertEquals(15.0, result.getStart().x, 1e-4);
        assertEquals(5.0, result.getStart().y, 1e-4);
        assertNotNull(handler.createModifyCommand(List.of(line), moved, params),
                "内部拖拽平移时 controlPointType == null 应允许创建变换命令");
    }

    @Test
    void mirrorHandlerRecognizesNegativeVerticalAxisAsOrthogonal() {
        MirrorHandler handler = new MirrorHandler(appState);
        // -90° 垂直向下轴
        assertTrue(handler.isOrthogonalAxis(new Vec2d(0, 10), new Vec2d(0, -10)));
        // -180° 水平向左轴
        assertTrue(handler.isOrthogonalAxis(new Vec2d(10, 0), new Vec2d(-10, 0)));
    }

    @Test
    void chamferDoesNotFlipShortSideWhenDistanceExceedsHalfSegmentLength() {
        ChamferHandler handler = new ChamferHandler(appState);
        LineShape line1 = new LineShape(new Vec2d(0, 0), new Vec2d(10, 0));
        LineShape line2 = new LineShape(new Vec2d(0, 0), new Vec2d(0, 10));
        ModifyParameters params = new ModifyParameters();
        params.setDouble("distance", 7.0); // > 线段长度的一半 (5.0)
        params.setVec2d("clickPoint1", new Vec2d(8, 0));
        params.setVec2d("clickPoint2", new Vec2d(0, 8));

        List<Shape> result = handler.calculateModifiedShapes(List.of(line1, line2), params);
        assertEquals(3, result.size());
        LineShape trimmed1 = assertInstanceOf(LineShape.class, result.get(0));
        // 应保留远离交点 (0,0) 的远端 (10,0)，修剪成 (7,0)-(10,0)
        boolean keepsFarEnd = (Math.abs(trimmed1.getStart().x - 10.0) < 1e-4 || Math.abs(trimmed1.getEnd().x - 10.0) < 1e-4)
                && (Math.abs(trimmed1.getStart().x - 7.0) < 1e-4 || Math.abs(trimmed1.getEnd().x - 7.0) < 1e-4);
        assertTrue(keepsFarEnd, "倒角距离大于半长时仍应保留远端 (10,0)，实际: " + trimmed1.getStart() + " -> " + trimmed1.getEnd());
    }

    @Test
    void openPolylineOffsetDoesNotCloseBackToFirstSegment() {
        OffsetHandler handler = new OffsetHandler(appState);
        PolylineShape openPoly = new PolylineShape(
                List.of(new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 10)), false);

        ModifyParameters params = new ModifyParameters();
        params.setDouble("distance", 2.0);
        params.setVec2d("offsetPoint", new Vec2d(5, 5));

        List<Shape> result = handler.calculateModifiedShapes(List.of(openPoly), params);
        assertEquals(1, result.size());
        PolylineShape offsetPoly = assertInstanceOf(PolylineShape.class, result.getFirst());
        assertFalse(offsetPoly.isClosed());
        assertEquals(3, offsetPoly.getPoints().size(), "3 顶点开放折线偏移后应仍为 3 个顶点，不应多出首尾回连交点");
    }

    @Test
    void eraserToolAcceptsEraserRadiusConfigKeyBeforeFirstInteraction() {
        EraserTool tool = new EraserTool(appState, null);
        tool.updateConfig("eraser_radius", "24.5");
        EraserStrategy strategy = tool.getEraserStrategy();
        assertEquals(24.5f, strategy.getEraserRadius(), 1e-4);
        tool.dispose();
    }

    @Test
    void breakAndEraserStrategiesRespondToGlfwEscape() {
        BreakTool breakTool = new BreakTool(appState, null);
        assertTrue(breakTool.onKeyDown(NumericInputKeys.ESC_KEY_GLFW));
        breakTool.dispose();

        EraserTool eraserTool = new EraserTool(appState, null);
        assertTrue(eraserTool.onKeyDown(NumericInputKeys.ESC_KEY_GLFW));
        eraserTool.dispose();
    }
}
