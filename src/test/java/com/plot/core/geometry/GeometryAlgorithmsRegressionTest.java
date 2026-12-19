package com.plot.core.geometry;

import com.plot.api.geometry.Matrix3d;
import com.plot.api.geometry.Vec2d;
import com.plot.api.geometry.util.PathUtils;
import com.plot.core.geometry.polygon.PolygonBoolean;
import com.plot.core.geometry.polygon.PolygonNormalizer;
import com.plot.core.geometry.polygon.PolygonOffset;
import com.plot.core.geometry.polygon.PolygonTriangulator;
import com.plot.core.geometry.polygon.PolygonValidator;
import com.plot.core.geometry.polygon.RegionTriangulator;
import com.plot.core.geometry.polygon.StraightSkeleton;
import com.plot.core.geometry.shapes.ArcShape;
import com.plot.core.geometry.shapes.BezierCurveShape;
import com.plot.core.geometry.shapes.CableShape;
import com.plot.core.geometry.shapes.CircleShape;
import com.plot.core.geometry.shapes.EllipseShape;
import com.plot.core.geometry.shapes.EllipticalArcShape;
import com.plot.core.geometry.shapes.FreeDrawPath;
import com.plot.core.geometry.shapes.LineShape;
import com.plot.core.geometry.shapes.Polygon;
import com.plot.core.geometry.shapes.PolylineShape;
import com.plot.core.geometry.shapes.RectangleShape;
import com.plot.core.geometry.shapes.SineCurveShape;
import com.plot.core.geometry.shapes.SpiralShape;
import com.plot.core.geometry.shapes.SpiralType;
import com.plot.core.geometry.shapes.TextShape;
import com.plot.core.model.Shape;
import com.plot.ui.utils.GeometryCalculationUtils;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeometryAlgorithmsRegressionTest {

    // ==================== 第 1 批：核心几何基础、矩阵、空间索引与工具类 ====================

    @Test
    void matrix3dCloneIsDeepCopy() {
        Matrix3d original = new Matrix3d();
        original.setTranslation(10.0, 20.0);
        Matrix3d cloned = original.clone();
        cloned.setTranslation(99.0, 88.0);

        Vec2d p = original.transform(new Vec2d(0, 0));
        assertEquals(10.0, p.x, 1e-6);
        assertEquals(20.0, p.y, 1e-6);
    }

    @Test
    void affineTransformIsRotationRejectsShearAndReflection() {
        AffineTransform pureRot = AffineTransform.createRotation(Math.PI / 4);
        assertTrue(pureRot.isRotation());

        AffineTransform reflection = AffineTransform.createScale(-1.0, 1.0);
        assertFalse(reflection.isRotation(), "镜像反射矩阵不应被判为纯旋转");

        AffineTransform shear = new AffineTransform(1.0, 0.5, 0.0, 0.0, 1.0, 0.0);
        assertFalse(shear.isRotation(), "斜切矩阵不应被判为纯旋转");
    }

    @Test
    void negativeCoordinateBoundsAndPathUtilsDoNotClampMaxToZero() {
        LineShape line = new LineShape(new Vec2d(-100, -80), new Vec2d(-40, -20));
        BoundingBox bbox = BoundingBox.createFromShapes(List.of(line));
        assertNotNull(bbox);
        assertEquals(-40.0, bbox.getMax().x, 1e-6);
        assertEquals(-20.0, bbox.getMax().y, 1e-6);

        Vec2d[] pathBounds = PathUtils.getPathBounds(List.of(new Vec2d(-50, -30), new Vec2d(-10, -5)));
        assertEquals(-10.0, pathBounds[1].x, 1e-6);
        assertEquals(-5.0, pathBounds[1].y, 1e-6);

        Vec2d posAtZeroWithDuplicateStart = PathUtils.getPositionAtLength(
            List.of(new Vec2d(5, 5), new Vec2d(5, 5), new Vec2d(15, 5)), 0.0);
        assertFalse(Double.isNaN(posAtZeroWithDuplicateStart.x));
        assertEquals(5.0, posAtZeroWithDuplicateStart.x, 1e-6);
    }

    @Test
    void quadTreeRetainsBoundarySpanningShapesAndRespectsQueryTolerance() {
        QuadTree tree = new QuadTree(0, new BoundingBox(0, 0, 100, 100));
        for (int i = 0; i < 15; i++) {
            tree.insert(new LineShape(new Vec2d(5 + i, 5), new Vec2d(5 + i, 10)));
        }
        // 跨越中线 x=50 的图形在分裂后插入不应被静默丢弃
        LineShape spanning = new LineShape(new Vec2d(40, 50), new Vec2d(60, 50));
        tree.insert(spanning);

        List<Shape> hits = new ArrayList<>();
        tree.queryPoint(new Vec2d(50, 50), 2.0, hits);
        assertTrue(hits.contains(spanning), "跨象限图形插入分裂后的 QuadTree 不应丢失");

        // 象限边缘外带 tolerance 查询应命中相邻象限内图形
        LineShape nearEdge = new LineShape(new Vec2d(51, 80), new Vec2d(51, 90));
        tree.insert(nearEdge);
        List<Shape> tolHits = new ArrayList<>();
        tree.queryPoint(new Vec2d(49.5, 85), 3.0, tolHits);
        assertTrue(tolHits.contains(nearEdge), "queryPoint 应考虑 tolerance 跨象限命中");
    }

    @Test
    void rasterizeArcUsesCenterRelativeAngleAndHandlesWrapAround() {
        List<Vec2d> arcPts = RasterizationUtils.rasterizeArc(new Vec2d(100, 100), 20, -Math.PI / 4, Math.PI / 4);
        assertFalse(arcPts.isEmpty(), "非原点跨 0° 圆弧光栅化不应为空");
        // 所有点应在圆心右侧（x >= 100）
        for (Vec2d p : arcPts) {
            assertTrue(p.x >= 100, "圆弧点应位于右象限: " + p);
        }

        // 大半径椭圆不应发生 int 溢出死循环
        List<Vec2d> largeEllipse = RasterizationUtils.rasterizeEllipse(new Vec2d(0, 0), 600, 500);
        assertFalse(largeEllipse.isEmpty());
    }

    @Test
    void cwOuterRingWithHoleSubtractsHoleArea() {
        // 10x10 顺时针外环（signedArea = -100）+ 2x2 孔（area = 4）=> 净面积应为 96（而非 104）
        List<Vec2d> cwOuter = List.of(new Vec2d(0, 0), new Vec2d(0, 10), new Vec2d(10, 10), new Vec2d(10, 0));
        List<Vec2d> hole = List.of(new Vec2d(4, 4), new Vec2d(6, 4), new Vec2d(6, 6), new Vec2d(4, 6));
        double signedArea = PolygonRegionUtils.computeSignedArea(cwOuter, List.of(hole));
        assertEquals(-96.0, signedArea, 1e-6);
    }

    @Test
    void geometryCalculationUtilsRayCastingAndClampAngle() {
        List<Vec2d> hugeSquare = List.of(
            new Vec2d(0, 0), new Vec2d(5000, 0), new Vec2d(5000, 5000), new Vec2d(0, 5000));
        assertTrue(GeometryCalculationUtils.isPointInPolygonByRayCasting(new Vec2d(10, 2500), hugeSquare),
            "大尺寸多边形（>1000）内点应被正确判定为在多边形内");

        double clamped = GeometryCalculationUtils.clampAngle(-0.5, 0.0, Math.PI);
        assertTrue(clamped >= 0.0 && clamped <= Math.PI, "clampAngle 应将角度钳制在 [0, π]，实际: " + clamped);
    }

    // ==================== 第 2 批：线性与多边形图形 ====================

    @Test
    void rectangleShapeRotatedDistanceAndNegativeScale() {
        RectangleShape rect = new RectangleShape(new Vec2d(0, 0), 10, 10, 0);
        rect.scale(new Vec2d(-1, 1), new Vec2d(0, 0));
        BoundingBox mirroredBox = rect.getBoundingBox();
        assertEquals(-10.0, mirroredBox.getMin().x, 1e-4);
        assertEquals(0.0, mirroredBox.getMax().x, 1e-4);

        RectangleShape rotated = new RectangleShape(new Vec2d(0, 0), 10, 2, Math.PI / 4);
        // 点 (0, 6) 在旋转细长矩形的 AABB 内部但在真实矩形外部，距离应明显大于 0
        assertTrue(rotated.getDistanceToPoint(new Vec2d(0, 6)) > 1.0);
    }

    @Test
    void polygonAndPolylineClosingEdgeDistanceAndSplit() {
        Polygon square = new Polygon(List.of(
            new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 10), new Vec2d(0, 10)), true);
        // 点 (0, 5) 位于闭合边 (0,10)->(0,0) 上，距离必须为 0
        assertEquals(0.0, square.getDistanceToPoint(new Vec2d(0, 5)), 1e-6);

        PolylineShape closedPoly = new PolylineShape(List.of(
            new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 10), new Vec2d(0, 10)), false);
        closedPoly.setClosed(true);
        assertEquals(0.0, closedPoly.getDistanceToPoint(new Vec2d(0, 5)), 1e-6);

        // PolylineShape.split 应在分割点而非原始顶点处切分
        PolylineShape openPoly = new PolylineShape(List.of(
            new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 10)), false);
        List<Shape> split = openPoly.split(List.of(new Vec2d(5, 0)), new Vec2d(5, 0));
        assertEquals(2, split.size(), "单个分割点应把折线分为 2 段而非按原顶点切碎");
    }

    @Test
    void freeDrawPathEllipseLineIntersectionAndTextShapeNegativeScale() {
        FreeDrawPath path = new FreeDrawPath(List.of(new Vec2d(-20, 0), new Vec2d(20, 0)));
        EllipseShape ellipse = new EllipseShape(new Vec2d(0, 0), 10, 5, 0);
        List<Vec2d> hits = path.getIntersectionsWith(ellipse);
        assertEquals(2, hits.size(), "水平线穿过椭圆应有 2 个精确交点");
        for (Vec2d hit : hits) {
            assertEquals(10.0, Math.abs(hit.x), 1e-3);
            assertEquals(0.0, hit.y, 1e-3);
        }

        TextShape text = new TextShape(new Vec2d(-50, -50), "Plot");
        text.scale(new Vec2d(-1, 1), new Vec2d(0, 0));
        assertFalse(Float.isNaN(text.getTextStyle().getFontSize()), "单轴负缩放不应使字号变为 NaN");
    }

    // ==================== 第 3 批：圆形与曲线图形 ====================

    @Test
    void arcShapeFullCircleAndComplementaryArcDistance() {
        ArcShape fullArc = new ArcShape(new Vec2d(0, 0), 10, 0, 2 * Math.PI);
        assertEquals(2 * Math.PI, fullArc.getEndAngle() - fullArc.getStartAngle(), 1e-6,
            "整圆弧 [0, 2π] 不应被折叠为 0 扫掠角");

        ArcShape upperSemi = new ArcShape(new Vec2d(0, 0), 10, 0, Math.PI);
        // 下半圆互补弧上的点 (0, -10) 距上半圆弧的最近距离应为到端点的距离 sqrt(200) ≈ 14.14，而非 0
        assertEquals(Math.sqrt(200.0), upperSemi.getDistanceToPoint(new Vec2d(0, -10)), 1e-4);
    }

    @Test
    void circleTransformShearProducesExactPrincipalAxesAndEllipseNegativeScale() {
        CircleShape circle = new CircleShape(new Vec2d(0, 0), 10);
        // 旋转 45° 后沿 X 轴缩放 2 倍
        AffineTransform tx = AffineTransform.createScale(2.0, 1.0)
            .multiply(AffineTransform.createRotation(Math.PI / 4));
        EllipseShape transformed = assertInstanceOf(EllipseShape.class, circle.transform(tx));
        assertEquals(20.0, transformed.getRadiusX(), 1e-4);
        assertEquals(10.0, transformed.getRadiusY(), 1e-4);
        assertEquals(0.0, transformed.getRotation(), 1e-4);

        EllipticalArcShape eArc = new EllipticalArcShape(new Vec2d(0, 0), 10, 5, 0, 0, Math.PI / 2);
        eArc.rotate(Math.PI / 2, new Vec2d(0, 0));
        // 仅旋转 rotation，局部 startAngle/endAngle 不应被双重旋转
        assertEquals(0.0, eArc.getStartAngle(), 1e-6);
        assertEquals(Math.PI / 2, eArc.getEndAngle(), 1e-6);
    }

    @Test
    void bezierCableSineAndSpiralFixes() {
        // BezierCurveShape: 有限线段 containsPoint 不应命中延长线
        BezierCurveShape bezier = new BezierCurveShape(
            List.of(new Vec2d(0, 0), new Vec2d(10, 0)),
            List.<Vec2d[]>of(new Vec2d[]{new Vec2d(3, 0), new Vec2d(7, 0)}),
            false);
        assertFalse(bezier.containsPoint(new Vec2d(50, 0), 0.5), "延长线上的远处点不应命中贝塞尔曲线");

        // CableShape: 负坐标包围盒 maxX/maxY 不应被钳制到 ~0
        CableShape cable = new CableShape(new Vec2d(-100, -50), new Vec2d(-20, -50), 0.2, 16);
        BoundingBox cableBox = cable.getBoundingBox();
        assertTrue(cableBox.getMax().x <= -19.9, "负坐标悬链线包围盒 maxX 不应被拉到 0");

        // SineCurveShape: 从起点延伸后原起点处相位应保持连续
        SineCurveShape sine = new SineCurveShape(new Vec2d(0, 0), new Vec2d(20, 0), 5.0, 10.0, 0.5);
        SineCurveShape extended = assertInstanceOf(SineCurveShape.class, sine.extend(new Vec2d(0, 0), 2.5));
        double phaseAtOldStart = (2.5 / 10.0) * 2.0 * Math.PI + extended.getPhase();
        assertEquals(Math.sin(0.5), Math.sin(phaseAtOldStart), 1e-6, "从起点延伸正弦曲线后原起点波形应连续");

        // SpiralShape: 等比缩放应缩放 spacing 而不应破坏对数螺旋方向，且 clone 为深拷贝
        SpiralShape spiral = new SpiralShape(new Vec2d(0, 0), 10.0, 2.0, 5.0, SpiralType.LOGARITHMIC);
        double origSpacing = spiral.getSpacing();
        spiral.transform(AffineTransform.createScale(2.0, 2.0));
        assertEquals(origSpacing * 2.0, spiral.getSpacing(), 1e-6, "等比缩放应缩放 spacing");
        SpiralShape clonedSpiral = assertInstanceOf(SpiralShape.class, spiral.clone());
        clonedSpiral.translate(new Vec2d(50.0, 0.0));
        assertEquals(0.0, spiral.getCenter().x, 1e-6, "克隆体平移不应污染原螺旋线中心或缓存点");
    }

    // ==================== 第 4 批：多边形高级几何算法 ====================

    @Test
    void polygonOffsetHandlesCwOutwardConcaveAndRejectsInversion() {
        // 顺时针正方形内缩应成功
        List<Vec2d> cwSquare = List.of(new Vec2d(0, 0), new Vec2d(0, 10), new Vec2d(10, 10), new Vec2d(10, 0));
        PolygonOffset.OffsetResult cwInward = PolygonOffset.offset(cwSquare, 1.0);
        assertTrue(cwInward.success(), "顺时针多边形偏移应自动适配绕向");

        // L 形凹多边形外扩（distance < 0）不应因凹角误用 Bevel 导致自交失败
        List<Vec2d> lShape = List.of(
            new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 4),
            new Vec2d(4, 4), new Vec2d(4, 10), new Vec2d(0, 10));
        PolygonOffset.OffsetResult lOutward = PolygonOffset.offsetOutward(lShape, 1.0);
        assertTrue(lOutward.success(), "凹多边形外扩应成功，实际失败原因: " + lOutward.warnings());

        // 10x4 矩形过度内缩 3.0 会翻转绕向，必须拦截失败
        List<Vec2d> rect10x4 = List.of(new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 4), new Vec2d(0, 4));
        PolygonOffset.OffsetResult inverted = PolygonOffset.offset(rect10x4, 3.0);
        assertFalse(inverted.success(), "过度内缩导致多边形翻转必须返回失败");
    }

    @Test
    void triangulatorsSupportCwPolygonAndRegionWithHole() {
        List<Vec2d> cwSquare = List.of(new Vec2d(0, 0), new Vec2d(0, 10), new Vec2d(10, 10), new Vec2d(10, 0));
        PolygonTriangulator.TriangulationResult cwTri = PolygonTriangulator.triangulate(cwSquare);
        assertTrue(cwTri.success(), "顺时针多边形三角化应成功");
        assertEquals(2, cwTri.triangles().size());

        List<Vec2d> outer = List.of(new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 10), new Vec2d(0, 10));
        List<Vec2d> hole = List.of(new Vec2d(3, 3), new Vec2d(7, 3), new Vec2d(7, 7), new Vec2d(3, 7));
        RegionGeometry region = RegionGeometry.of(outer, List.of(hole));
        PolygonTriangulator.TriangulationResult holeTri = RegionTriangulator.triangulate(region);
        assertTrue(holeTri.success(), "带孔区域三角化应成功: " + holeTri);
        assertFalse(holeTri.triangles().isEmpty());
    }

    @Test
    void normalizerBooleanValidatorAndStraightSkeletonFixes() {
        // 180° 折返毛刺去除后不应双删角点 (10, 10)
        List<Vec2d> spikeSquare = List.of(
            new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 10),
            new Vec2d(15, 15), new Vec2d(10, 10), new Vec2d(0, 10));
        List<Vec2d> cleaned = PolygonNormalizer.removeCollinearVertices(spikeSquare);
        assertEquals(4, cleaned.size(), "去除 180° 毛刺后正方形应保留全部 4 个角点");

        // 穿过菱形两顶点的线段应判相交
        List<Vec2d> diamond = List.of(new Vec2d(-1, 0), new Vec2d(0, 1), new Vec2d(1, 0), new Vec2d(0, -1));
        assertTrue(PolygonBoolean.intersectsSegment(diamond, new Vec2d(-2, 0), new Vec2d(2, 0)));

        // Validator: 含 null 顶点不应抛 NPE；3 点折返开放折线应检出自重叠
        List<Vec2d> withNull = new ArrayList<>();
        withNull.add(new Vec2d(0, 0));
        withNull.add(null);
        withNull.add(new Vec2d(1, 1));
        assertFalse(PolygonValidator.validateSimplePolygon(withNull).valid());
        assertTrue(PolygonValidator.hasOpenPolylineSelfOverlap(
            List.of(new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(0, 0))));

        // StraightSkeleton: L 形多边形中，凹口内侧边延长线不应在主翼内部产生 0 距离裂缝
        List<Vec2d> lShape = List.of(
            new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 4),
            new Vec2d(4, 4), new Vec2d(4, 10), new Vec2d(0, 10));
        StraightSkeleton.Result skeleton = StraightSkeleton.compute(lShape);
        assertTrue(skeleton.success());
        // 点 (2, 7) 位于竖翼中间，距 x=0 和 x=4 檐口均为 2.0，不受底部 y=4 内侧边延长线干扰
        assertEquals(2.0, skeleton.gableEaveDistance(new Vec2d(2, 7), new Vec2d(0, 1)), 1e-4);
    }
}
