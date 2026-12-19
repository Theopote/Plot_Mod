package com.plot.core.geometry.shapes;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.visitor.IRenderVisitor;
import com.plot.core.geometry.BoundingBox;
import com.plot.core.geometry.GeometryUtils;
import com.plot.core.geometry.AffineTransform;
import com.plot.core.model.Shape;
import com.plot.core.graphics.DrawContext;
import com.plot.api.graphics.LineType;
import com.plot.core.graphics.style.LineStyle;
import com.plot.core.graphics.style.ShapeStyle;
import com.plot.core.geometry.visitor.IShapeVisitor;

import java.util.List;
import java.util.ArrayList;
import com.plot.core.geometry.RasterizationUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 矩形形状
 */
public class RectangleShape extends Shape {
    private static final Logger LOGGER = LoggerFactory.getLogger(RectangleShape.class);
    private Vec2d corner;     // 左下角
    private double width;     // 宽度
    private double height;    // 高度
    private double rotation;  // 旋转角度（弧度）
    private double cornerRadius; // 圆角半径
    
    private List<Vec2d> cachedCorners = null;
    private List<LineShape> cachedEdges = null;
    private BoundingBox cachedBoundingBox = null;
    private boolean cacheValid = false;
    
    public RectangleShape(Vec2d corner, double width, double height, double cornerRadius) {
        super(corner != null ? corner : new Vec2d(0, 0));
        this.corner = corner != null ? corner : new Vec2d(0, 0);
        this.width = Math.max(0, width);
        this.height = Math.max(0, height);
        this.rotation = 0;
        this.cornerRadius = Math.max(0, cornerRadius);
        clampCornerRadiusToSize();
        
        // 验证参数
        if (this.width <= 0 || this.height <= 0) {
            LOGGER.warn("创建矩形时尺寸无效: width={}, height={}", width, height);
        }
    }
    
    public RectangleShape(Vec2d corner, double width, double height, double cornerRadius, double rotation) {
        super(corner != null ? corner : new Vec2d(0, 0));
        this.corner = corner != null ? corner : new Vec2d(0, 0);
        this.width = Math.max(0, width);
        this.height = Math.max(0, height);
        this.rotation = rotation;
        this.cornerRadius = Math.max(0, cornerRadius);
        clampCornerRadiusToSize();
        
        // 验证参数
        if (this.width <= 0 || this.height <= 0) {
            LOGGER.warn("创建矩形时尺寸无效: width={}, height={}", width, height);
        }
    }
    
    public Vec2d getCorner() { return corner; }
    public void setCorner(Vec2d corner) { 
        this.corner = corner; 
        invalidateCache();
    }
    public double getWidth() { return width; }
    public void setWidth(double width) { 
        if (width < 0) {
            LOGGER.warn("设置矩形宽度为负值: {}", width);
        }
        this.width = Math.max(0, width); 
        clampCornerRadiusToSize();
        invalidateCache();
    }
    public double getHeight() { return height; }
    public void setHeight(double height) { 
        if (height < 0) {
            LOGGER.warn("设置矩形高度为负值: {}", height);
        }
        this.height = Math.max(0, height); 
        clampCornerRadiusToSize();
        invalidateCache();
    }
    public double getRotation() { return rotation; }
    public void setRotation(double rotation) { 
        this.rotation = rotation; 
        invalidateCache();
    }
    
    // 圆角半径的getter和setter
    public double getCornerRadius() { return cornerRadius; }
    public void setCornerRadius(double cornerRadius) {
        this.cornerRadius = Math.max(0, cornerRadius);
        clampCornerRadiusToSize();
        invalidateCache();
    }

    private void clampCornerRadiusToSize() {
        double maxRadius = Math.max(0.0, Math.min(width, height) / 2.0);
        cornerRadius = Math.min(cornerRadius, maxRadius);
    }
    
    /**
     * 使所有缓存失效
     */
    private void invalidateCache() {
        cachedCorners = null;
        cachedEdges = null;
        cachedBoundingBox = null;
        cacheValid = false;
    }
    
    // 获取四个角点
    private List<Vec2d> getCorners() {
        if (!cacheValid || cachedCorners == null) {
            updateCorners();
        }
        return new ArrayList<>(cachedCorners); // 返回副本以防止外部修改
    }
    
    // 获取四条边
    private List<LineShape> getEdges() {
        if (!cacheValid || cachedEdges == null) {
            List<Vec2d> corners = getCorners();
            cachedEdges = new ArrayList<>();
            
            for (int i = 0; i < 4; i++) {
                cachedEdges.add(new LineShape(
                    corners.get(i),
                    corners.get((i + 1) % 4)
                ));
            }
        }
        
        return new ArrayList<>(cachedEdges); // 返回副本以防止外部修改
    }
    
    @Override
    public void translate(Vec2d offset) {
        corner = corner.add(offset);
        invalidateCache();
    }
    
    @Override
    public void rotate(double angle, Vec2d center) {
        corner = GeometryUtils.rotate(corner.subtract(center), angle).add(center);
        rotation += angle;
        invalidateCache();
    }
    
    @Override
    public Shape transform(AffineTransform transformMatrix) {
        // 检查是否为均匀变换
        if (transformMatrix.isUniform()) {
            // 均匀变换：可以保持为矩形
            Vec2d newCorner = transformMatrix.transform(corner);
            double scaleFactor = transformMatrix.getScaleX();
            double newRotation = rotation + transformMatrix.getRotation();
            
            // 更新矩形参数
            this.corner = newCorner;
            this.width *= scaleFactor;
            this.height *= scaleFactor;
            this.rotation = newRotation;
            this.cornerRadius *= Math.abs(scaleFactor);
            clampCornerRadiusToSize();
            
            invalidateCache();
            return this; // 返回自身
        } else {
            // 非均匀变换：必须转换为多边形
            List<Vec2d> corners = getCorners();
            List<Vec2d> transformedCorners = new ArrayList<>();
            
            for (Vec2d corner : corners) {
                transformedCorners.add(transformMatrix.transform(corner));
            }
            
            // 用变换后的四个角点创建一个新的多边形
            Polygon result = new Polygon(transformedCorners);
            if (this.getStyle() != null) {
                result.setStyle(this.getStyle().clone());
            }
            return result; // 返回新类型的对象
        }
    }
    
    @Override
    public void scale(Vec2d scale, Vec2d center) {
        corner = center.add(corner.subtract(center).multiply(scale));
        double newWidth = width * Math.abs(scale.x);
        double newHeight = height * Math.abs(scale.y);
        // 负缩放时在局部坐标系下将 corner 平移到新的左下角，避免整体偏移 width/height
        double shiftX = scale.x < 0 ? -newWidth : 0.0;
        double shiftY = scale.y < 0 ? -newHeight : 0.0;
        if (shiftX != 0.0 || shiftY != 0.0) {
            corner = corner.add(new Vec2d(shiftX, shiftY).rotate(rotation));
        }
        width = newWidth;
        height = newHeight;
        cornerRadius *= Math.min(Math.abs(scale.x), Math.abs(scale.y));
        clampCornerRadiusToSize();
        invalidateCache();
    }
    
    @Override
    public BoundingBox getBoundingBox() {
        if (!cacheValid || cachedBoundingBox == null) {
            List<Vec2d> corners = getCorners();
            double minX = Double.POSITIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY;
            double maxY = Double.NEGATIVE_INFINITY;
            
            for (Vec2d point : corners) {
                minX = Math.min(minX, point.x);
                minY = Math.min(minY, point.y);
                maxX = Math.max(maxX, point.x);
                maxY = Math.max(maxY, point.y);
            }
            
            cachedBoundingBox = new BoundingBox(
                new Vec2d(minX, minY),
                new Vec2d(maxX, maxY)
            );
        }
        
        return cachedBoundingBox;
    }
    
    @Override
    public boolean containsPoint(Vec2d point, double tolerance) {
        boolean hasFill = getStyle() != null && getStyle().getFillStyle() != null && getStyle().getFillStyle().isVisible();
        return containsPoint(point, tolerance, hasFill);
    }

    public boolean containsPoint(Vec2d point, double tolerance, boolean checkInterior) {
        double sdf = getSignedDistance(point);
        if (checkInterior) {
            return sdf <= Math.max(0.0, tolerance);
        } else {
            return Math.abs(sdf) <= Math.max(0.0, tolerance);
        }
    }
    
    @Override
    public Vec2d getClosestPoint(Vec2d point) {
        if (point == null) {
            LOGGER.warn("getClosestPoint传入空点");
            return new Vec2d(0, 0);
        }
        
        try {
            // 利用组合模式的优势：遍历四条边，找到距离最小的点
            List<LineShape> edges = getEdges();
            if (edges.isEmpty()) {
                LOGGER.warn("矩形没有边，返回输入点");
                return point;
            }
            
            Vec2d closestPoint = null;
            double minDistance = Double.POSITIVE_INFINITY;
            
            for (LineShape edge : edges) {
                Vec2d edgeClosestPoint = edge.getClosestPoint(point);
                if (edgeClosestPoint != null) {
                    double distance = point.distance(edgeClosestPoint);
                    
                    if (distance < minDistance) {
                        minDistance = distance;
                        closestPoint = edgeClosestPoint;
                    }
                }
            }
            
            return closestPoint != null ? closestPoint : point;
        } catch (Exception e) {
            LOGGER.error("计算最近点时发生错误", e);
            return point;
        }
    }
    
    @Override
    public List<Vec2d> getControlPoints() {
        return getCorners();
    }
    
    @Override
    public void setControlPoint(int index, Vec2d point) {
        if (point == null) {
            LOGGER.warn("设置控制点时传入空点");
            return;
        }
        
        List<Vec2d> corners = getCorners();
        if (index < 0 || index >= corners.size()) {
            LOGGER.warn("控制点索引超出范围: index={}, 有效范围=[0, {}]", index, corners.size() - 1);
            return;
        }
        
        try {
            // 将目标点转换到矩形的局部坐标系
            Vec2d localPoint = point.subtract(corner).rotate(-rotation);
            
            switch (index) {
                case 0: // 左下角 - 移动整个矩形
                    corner = point;
                    break;
                case 1: // 右下角 - 调整宽度，保持高度和旋转
                    width = Math.max(0, localPoint.x);
                    break;
                case 2: // 右上角 - 调整宽度和高度，保持旋转
                    width = Math.max(0, localPoint.x);
                    height = Math.max(0, localPoint.y);
                    break;
                case 3: // 左上角 - 调整高度，保持宽度和旋转
                    height = Math.max(0, localPoint.y);
                    break;
            }
            
            // 约束圆角半径并清除缓存
            clampCornerRadiusToSize();
            invalidateCache();
        } catch (Exception e) {
            LOGGER.error("设置控制点时发生错误: index={}, point={}", index, point, e);
        }
    }
    
    @Override
    public boolean intersects(Shape other) {
        return !getIntersectionPoints(other).isEmpty();
    }
    
    @Override
    public List<Vec2d> getIntersectionPoints(Shape other) {
        List<Vec2d> intersections = new ArrayList<>();
        
        for (LineShape edge : getEdges()) {
            intersections.addAll(edge.getIntersectionPoints(other));
        }
        
        return intersections;
    }
    
    @Override
    public List<Vec2d> getIntersectionsWith(Shape other) {
        return getIntersectionPoints(other);
    }
    
    @Override
    public List<Vec2d> getExtensionIntersectionsWith(Shape other, Vec2d point, double maxDistance) {
        // 矩形不支持延伸
        return new ArrayList<>();
    }
    
    @Override
    public List<Vec2d> getEndpoints() {
        return getCorners();
    }

    @Override
    public List<Vec2d> getKeyPoints() {
        List<Vec2d> keyPoints = new ArrayList<>();
        
        try {
            // 获取四个角点（已考虑旋转）
            List<Vec2d> corners = getCorners();
            keyPoints.addAll(corners);
            
            // 获取四条边的中点（已考虑旋转）
            List<LineShape> edges = getEdges();
            for (LineShape edge : edges) {
                Vec2d start = edge.getStart();
                Vec2d end = edge.getEnd();
                Vec2d midpoint = new Vec2d(
                    (start.x + end.x) * 0.5,
                    (start.y + end.y) * 0.5
                );
                keyPoints.add(midpoint);
            }
            
            // 添加实际几何中心点（已考虑平移/旋转/缩放）
            Vec2d center = corner.add(new Vec2d(width * 0.5, height * 0.5).rotate(rotation));
            keyPoints.add(center);
            
        } catch (Exception e) {
            // 如果计算失败，回退到默认实现
            return super.getKeyPoints();
        }
        
        return keyPoints;
    }
    
    @Override
    public Vec2d getTangentAt(Vec2d point) {
        // 找到最近的边
        LineShape nearestEdge = null;
        double minDistance = Double.POSITIVE_INFINITY;
        
        for (LineShape edge : getEdges()) {
            double distance = edge.getClosestPoint(point).distance(point);
            if (distance < minDistance) {
                minDistance = distance;
                nearestEdge = edge;
            }
        }
        
        return nearestEdge != null ? nearestEdge.getTangentAt(point) : null;
    }
    
    @Override
    public double getSignedDistance(Vec2d point) {
        // 将点转换到矩形的局部坐标系
        Vec2d localPoint = GeometryUtils.rotate(point.subtract(corner), -rotation);

        double halfW = width * 0.5;
        double halfH = height * 0.5;
        double radius = Math.min(cornerRadius, Math.min(halfW, halfH));

        // 以中心为原点，使用圆角矩形解析有符号距离（SDF）
        double px = localPoint.x - halfW;
        double py = localPoint.y - halfH;

        double bx = Math.max(halfW - radius, 0.0);
        double by = Math.max(halfH - radius, 0.0);

        double qx = Math.abs(px) - bx;
        double qy = Math.abs(py) - by;

        double ox = Math.max(qx, 0.0);
        double oy = Math.max(qy, 0.0);
        double outside = Math.hypot(ox, oy);
        double inside = Math.min(Math.max(qx, qy), 0.0);

        return outside + inside - radius;
    }
    
    @Override
    public List<Shape> split(List<Vec2d> points, Vec2d pickPoint) {
        List<Shape> result = new ArrayList<>();
        
        // 将矩形转换为多边形进行分割
        PolylineShape polyline = new PolylineShape(getCorners(), true);
        return polyline.split(points, pickPoint);
    }
    
    @Override
    public Shape extend(Vec2d point, double distance) {
        // 矩形不支持延伸
        return clone();
    }
    
    @Override
    public Shape extend(Vec2d point, Vec2d toPoint) {
        // 矩形不支持延伸
        return clone();
    }
    
    @Override
    public Shape trimToPoint(Vec2d point) {
        // 矩形不支持修剪
        return clone();
    }
    
    @Override
    public Shape createOffset(double distance) {
        // 对于矩形，我们创建一个偏移后的矩形
        // 计算新的尺寸
        double newWidth = width + 2 * distance;
        double newHeight = height + 2 * distance;
        
        // 防止尺寸为非正导致几何异常
        if (newWidth <= 0 || newHeight <= 0) {
            LOGGER.warn("偏移距离 {} 导致矩形尺寸无效，返回原矩形", distance);
            return clone();
        }

        // 计算新的角点位置
        // 在局部坐标系中，角点应该向内或向外移动distance距离
        Vec2d localOffset = new Vec2d(-distance, -distance);
        
        // 将局部偏移转换到全局坐标系
        Vec2d globalOffset = localOffset.rotate(rotation);
        Vec2d newCorner = corner.add(globalOffset);
        
        // 调整圆角半径：仅在原本就有圆角时随偏移变化，直角矩形保持直角
        double newCornerRadius = cornerRadius > 0 ? Math.max(0, cornerRadius + distance) : 0.0;
        
        return new RectangleShape(
            newCorner,
            newWidth,
            newHeight,
            newCornerRadius,
            rotation
        );
    }
    
    @Override
    public List<Vec2d> getIntersectionsWithPolyline(List<Vec2d> points) {
        List<Vec2d> result = new ArrayList<>();
        
        for (LineShape edge : getEdges()) {
            result.addAll(edge.getIntersectionsWithPolyline(points));
        }
        
        return result;
    }
    
    @Override
    public boolean intersectsPolyline(List<Vec2d> points) {
        return !getIntersectionsWithPolyline(points).isEmpty();
    }
    
    @Override
    public Shape clone() {
        Shape shape = super.clone();
        RectangleShape clone = new RectangleShape(
            new Vec2d(corner.x, corner.y),
            width,
            height,
            cornerRadius,
            rotation
        );
        clone.setTransform(getTransform().clone());
        clone.setStyle(getStyle().clone());
        clone.setSelected(isSelected());
        clone.setVisible(isVisible());
        return clone;
    }
    
    @Override
    public String serialize() {
        return String.format("RECTANGLE %.2f,%.2f %.2f,%.2f %.2f",
            corner.x, corner.y, width, height, rotation);
    }
    
    @Override
    public void deserialize(String data) {
        String[] parts = data.split(" ");
        if (parts.length >= 4 && parts[0].equals("RECTANGLE")) {
            String[] c = parts[1].split(",");
            corner = new Vec2d(
                Double.parseDouble(c[0]),
                Double.parseDouble(c[1])
            );
            String[] size = parts[2].split(",");
            width = Math.max(0.0, Double.parseDouble(size[0]));
            height = Math.max(0.0, Double.parseDouble(size[1]));
            rotation = Double.parseDouble(parts[3]);
            if (parts.length >= 5) {
                cornerRadius = Math.max(0.0, Double.parseDouble(parts[4]));
            }
            clampCornerRadiusToSize();
            invalidateCache();
        }
    }
    
    @Override
    public void draw(DrawContext context) {
        // 优先使用DrawContext中设置的样式（用于选中和高亮状态）
        ShapeStyle activeStyle = context.getCurrentStyle();
        if (activeStyle == null) {
            // 如果DrawContext没有设置样式，使用图形自己的样式
            activeStyle = (ShapeStyle) getStyle();
        }
        
        if (!activeStyle.getLineStyle().isVisible()) return;
        
        // 获取变换后的角点
        List<Vec2d> transformedCorners = getCorners().stream()
            .map(p -> getTransform().transform(p))
            .toList();
        
        // 获取线条样式
        LineStyle lineStyle = (activeStyle.getLineStyle() instanceof LineStyle) 
            ? (LineStyle) activeStyle.getLineStyle() 
            : new LineStyle(LineType.SOLID, 1.0f).withColor(activeStyle.getLineStyle().getColor());
        
        // 矩形工具不需要填充，只绘制轮廓
        // 如果需要填充，先绘制填充
        // if (activeStyle.getFillStyle() != null && activeStyle.getFillStyle().isVisible()) {
        //     int fillColor = activeStyle.getFillStyle().getColor().getRGB();
        //     
        //     // 如果有圆角，使用特殊的填充方法
        //     if (cornerRadius > 0) {
        //         fillRoundedRectangle(context, fillColor);
        //     } else {
        //         fillPolygon(context, transformedCorners, fillColor);
        //     }
        // }
        
        // 绘制边框
        if (cornerRadius > 0) {
            // 绘制圆角矩形边框
            drawRoundedRectangle(context, lineStyle);
        } else {
            // 绘制普通矩形边框
            for (int i = 0; i < 4; i++) {
                Vec2d p1 = transformedCorners.get(i);
                Vec2d p2 = transformedCorners.get((i + 1) % 4);
                context.drawLine(p1, p2, lineStyle);
            }
        }
    }
    
    /**
     * 绘制圆角矩形边框
     */
    private void drawRoundedRectangle(DrawContext context, LineStyle lineStyle) {
        // 关键修复：使用 getPoints() 的真实轮廓（已包含 rotation + transform）绘制圆角边界
        List<Vec2d> points = getPoints();
        if (points == null || points.size() < 2) {
            return;
        }

        for (int i = 1; i < points.size(); i++) {
            context.drawLine(points.get(i - 1), points.get(i), lineStyle);
        }

        Vec2d first = points.getFirst();
        Vec2d last = points.getLast();
        if (first != null && last != null && first.distance(last) > 1e-6) {
            context.drawLine(last, first, lineStyle);
        }
    }

    @Override
    public boolean contains(Vec2d point) {
        boolean hasFill = getStyle() != null && 
                          getStyle().getFillStyle() != null && 
                          getStyle().getFillStyle().isVisible();
        double sdf = getSignedDistance(point);
        if (hasFill) {
            return sdf <= 1e-6;
        }
        double lineWidth = (getStyle() != null && getStyle().getLineStyle() != null)
            ? getStyle().getLineStyle().getWidth()
            : 1.0;
        return Math.abs(sdf) <= Math.max(0.5, lineWidth * 0.5);
    }
    
    @Override
    public List<Vec2d> getPoints() {
        List<Vec2d> localPoints = new ArrayList<>();

        double radius = Math.min(cornerRadius, Math.min(width, height) / 2.0);
        if (radius <= 1e-9) {
            localPoints.add(new Vec2d(0, 0));
            localPoints.add(new Vec2d(width, 0));
            localPoints.add(new Vec2d(width, height));
            localPoints.add(new Vec2d(0, height));
            localPoints.add(new Vec2d(0, 0));
        } else {
            int arcSegments = Math.max(8, (int) Math.ceil(radius * 6.0));

            localPoints.add(new Vec2d(radius, 0));
            localPoints.add(new Vec2d(width - radius, 0));
            addArcPoints(localPoints, new Vec2d(width - radius, radius), radius, -Math.PI / 2.0, 0.0, arcSegments);

            localPoints.add(new Vec2d(width, height - radius));
            addArcPoints(localPoints, new Vec2d(width - radius, height - radius), radius, 0.0, Math.PI / 2.0, arcSegments);

            localPoints.add(new Vec2d(radius, height));
            addArcPoints(localPoints, new Vec2d(radius, height - radius), radius, Math.PI / 2.0, Math.PI, arcSegments);

            localPoints.add(new Vec2d(0, radius));
            addArcPoints(localPoints, new Vec2d(radius, radius), radius, Math.PI, Math.PI * 1.5, arcSegments);

            localPoints.add(new Vec2d(radius, 0));
        }

        List<Vec2d> points = new ArrayList<>(localPoints.size());
        for (Vec2d local : localPoints) {
            Vec2d world = rotation != 0
                    ? local.rotate(rotation).add(corner)
                    : new Vec2d(corner.x + local.x, corner.y + local.y);
            points.add(getTransform().transform(world));
        }

        return points;
    }

    private void addArcPoints(List<Vec2d> points, Vec2d center, double radius, double startAngle, double endAngle, int segments) {
        if (segments <= 0) {
            return;
        }

        for (int i = 1; i <= segments; i++) {
            double t = (double) i / segments;
            double angle = startAngle + (endAngle - startAngle) * t;
            points.add(new Vec2d(
                    center.x + radius * Math.cos(angle),
                    center.y + radius * Math.sin(angle)
            ));
        }
    }
    
    /**
     * 获取矩形光栅化后的方块位置
     * 根据是否有填充样式决定返回边框或填充的方块位置
     * 
     * @return 矩形上的方块位置列表
     */
    @Override
    public List<Vec2d> getBlockPositions() {
        // 获取变换后的角点
        List<Vec2d> transformedCorners = getCorners().stream()
            .map(p -> getTransform().transform(p))
            .toList();
        
        if (transformedCorners.size() < 4) {
            return new ArrayList<>();
        }
        
        // 检查是否有填充样式
        ShapeStyle shapeStyle = (ShapeStyle) getStyle();
        boolean hasFill = shapeStyle != null && 
                          shapeStyle.getFillStyle() != null && 
                          shapeStyle.getFillStyle().isVisible();
        
        if (hasFill) {
            // 如果有填充，返回填充矩形的方块位置
            return RasterizationUtils.rasterizeFilledPolygon(transformedCorners);
        } else {
            // 否则返回矩形边框的方块位置
            return RasterizationUtils.rasterizePolygon(transformedCorners);
        }
    }
    
    private void updateCorners() {
        cachedCorners = new ArrayList<>();
        Vec2d[] offsets = {
            new Vec2d(0, 0),         // 左下角
            new Vec2d(width, 0),     // 右下角
            new Vec2d(width, height), // 右上角
            new Vec2d(0, height)     // 左上角
        };
        for (Vec2d offset : offsets) {
            Vec2d point = rotation != 0 ? offset.rotate(rotation).add(corner) : new Vec2d(corner.x + offset.x, corner.y + offset.y);
            cachedCorners.add(point);
        }
        cacheValid = true;
    }
    
    @Override
    public Shape accept(IShapeVisitor visitor) {
        return visitor.visit(this);
    }
    
    @Override
    public void accept(IRenderVisitor visitor,
                       imgui.ImDrawList drawList, com.plot.api.render.ViewTransform camera) {
        visitor.render(this, drawList, camera);
    }
    
    @Override
    public List<Shape> breakShape(Vec2d firstBreakPoint, Vec2d secondBreakPoint, String breakMode) {
        List<Shape> newShapes = new ArrayList<>();
        
        try {
            // 矩形打断：将矩形转换为多段线，然后按多段线处理
            List<Vec2d> points = getPoints();
            PolylineShape polylineShape = new PolylineShape(points, true);
            polylineShape.setStyle(getStyle().clone());
            
            newShapes = polylineShape.breakShape(firstBreakPoint, secondBreakPoint, breakMode);
            
        } catch (Exception e) {
            // 记录错误但不抛出异常，返回空列表
            LOGGER.error("打断矩形时发生错误", e);
        }
        
        return newShapes;
    }
    
    @Override
    public double getDistanceToPoint(Vec2d point) {
        try {
            double sdf = getSignedDistance(point);
            boolean hasFill = getStyle() != null &&
                              getStyle().getFillStyle() != null &&
                              getStyle().getFillStyle().isVisible();
            return hasFill ? Math.max(0.0, sdf) : Math.abs(sdf);
        } catch (Exception e) {
            // 记录错误但不抛出异常，返回最大距离
            LOGGER.error("计算矩形距离时发生错误", e);
            return Double.MAX_VALUE;
        }
    }
    
    @Override
    protected void drawImGui(imgui.ImDrawList drawList, com.plot.api.render.ViewTransform camera) {
        try {
            // 获取变换后的四个角点
            List<Vec2d> transformedCorners = getCorners().stream()
                .map(p -> getTransform().transform(p))
                .toList();
            
            if (transformedCorners.size() < 4) {
                return;
            }
            
            // 转换到屏幕坐标
            imgui.ImVec2[] screenPoints = new imgui.ImVec2[4]; // 4个点
            for (int i = 0; i < 4; i++) {
                Vec2d screenPoint = camera.worldToScreen(transformedCorners.get(i));
                screenPoints[i] = new imgui.ImVec2((float) screenPoint.x, (float) screenPoint.y);
            }
            
            // 检查是否为填充矩形
            boolean isFilled = getStyle() != null && 
                             getStyle().getFillStyle() != null && 
                             getStyle().getFillStyle().isVisible();
            
            if (isFilled) {
                // 填充多边形 - 使用凸多边形填充
                drawList.addConvexPolyFilled(
                    screenPoints, 4, // 4个顶点
                    0x80FFFFFF // 白色，半透明
                );
            } else {
                // 描边多边形 - 绘制四条边
                for (int i = 0; i < 4; i++) {
                    int nextIndex = (i + 1) % 4;
                    drawList.addLine(
                        screenPoints[i].x, screenPoints[i].y,
                        screenPoints[nextIndex].x, screenPoints[nextIndex].y,
                        0x80FFFFFF, 1.0f // 白色，半透明
                    );
                }
            }
            
        } catch (Exception e) {
            // 记录错误但不抛出异常
            LOGGER.error("渲染矩形ImGui时发生错误", e);
        }
    }
} 