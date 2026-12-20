package com.plot.plugin.earthwork.geometry;
import com.plot.plugin.earthwork.design.DesignSurfaceResolver;
import com.plot.plugin.earthwork.design.DesignTerrainComposer;
import com.plot.plugin.earthwork.grading.DesignTerrainCell;
import com.plot.plugin.earthwork.grading.DesignTerrainGrid;
import com.plot.plugin.earthwork.grading.SlopeDaylightSolver;
import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.GeometryUtils;
import com.plot.core.geometry.RegionGeometry;
import com.plot.plugin.earthwork.model.EdgeTreatment;
import com.plot.plugin.earthwork.model.GradingZone;
import com.plot.plugin.earthwork.model.ZoneEdgeSettings;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 在 {@link DesignTerrainComposer} 合成后，按分区边界策略修正目标高程。
 */
public final class ZoneBoundarySlopeApplicator {

  private ZoneBoundarySlopeApplicator() {
  }

  public static void apply(
      DesignTerrainGrid grid,
      List<GradingZone> zones,
      Map<String, DesignSurfaceResolver.ZoneTargetEvaluator> zoneEvaluators,
      EarthworkCanvasScale canvasScale) {
    if (grid == null || zones == null || zones.isEmpty()) {
      return;
    }
    EarthworkCanvasScale scale = Objects.requireNonNull(canvasScale, "canvasScale");
    List<ZoneContext> contexts = buildContexts(zones, zoneEvaluators, scale);
    if (contexts.isEmpty()) {
      return;
    }
    List<ZonePolygon> zonePolygons = contexts.stream()
        .map(context -> new ZonePolygon(context.zoneId(), context.priority(), context.geometry(), context.outerBounds()))
        .toList();

    for (DesignTerrainCell cell : grid.cells().values()) {
      if (!cell.participatesInEarthwork()) {
        continue;
      }
      applyInteriorMatchExisting(cell, contexts, zonePolygons, scale);
      applyExteriorSlopes(grid, cell, contexts, zonePolygons, scale);
    }
    grid.finalizeStats();
  }

  private static void applyInteriorMatchExisting(
      DesignTerrainCell cell,
      List<ZoneContext> contexts,
      List<ZonePolygon> zonePolygons,
      EarthworkCanvasScale scale) {
    Vec2d center = cell.center();
    for (ZoneContext context : contexts) {
      if (!context.outerBounds().contains(center) || !context.containsPoint(center)) {
        continue;
      }
      BoundaryProximity proximity = nearestBoundary(context.outerPoints(), center);
      if (worldDistanceBlocks(proximity, center, scale)
          > context.settings().getMaximumReachBlocks()) {
        continue;
      }
      EdgeTreatment treatment = context.settings().resolveTreatment(proximity.edgeIndex());
      if (treatment != EdgeTreatment.MATCH_EXISTING) {
        continue;
      }
      cell.setTargetY(cell.existingGroundY());
      cell.setZoneId(context.zoneId());
      return;
    }
  }

  private static void applyExteriorSlopes(
      DesignTerrainGrid grid,
      DesignTerrainCell cell,
      List<ZoneContext> contexts,
      List<ZonePolygon> zonePolygons,
      EarthworkCanvasScale scale) {
    Integer bestTarget = null;
    String bestZoneId = null;
    int bestPriority = Integer.MIN_VALUE;
    Vec2d center = cell.center();

    for (ZoneContext context : contexts) {
      if (!context.reachBounds().contains(center)) {
        continue;
      }
      if (context.containsPoint(center)) {
        continue;
      }
      if (isInsideAnotherZone(center, context.zoneId(), zonePolygons)) {
        continue;
      }
      BoundaryProximity proximity = nearestBoundary(context.outerPoints(), center);
      if (worldDistanceBlocks(proximity, center, scale)
          > context.settings().getMaximumReachBlocks()) {
        continue;
      }
      EdgeTreatment treatment = context.settings().resolveTreatment(proximity.edgeIndex());
      if (treatment != EdgeTreatment.CUT_FILL_SLOPE) {
        continue;
      }
      DesignSurfaceResolver.ZoneTargetEvaluator evaluator = context.evaluator();
      if (evaluator == null) {
        continue;
      }
      int toeY = evaluateToeElevation(grid, cell, proximity.closestPoint(), context, evaluator, scale);
      int slopeTarget = computeExteriorSlopeTarget(
          grid,
          cell,
          toeY,
          proximity,
          context.settings(),
          scale);
      if (slopeTarget == cell.targetY()) {
        continue;
      }
      if (context.priority() >= bestPriority) {
        bestTarget = slopeTarget;
        bestZoneId = context.zoneId();
        bestPriority = context.priority();
      }
    }

    if (bestTarget != null) {
      cell.setTargetY(bestTarget);
      cell.setZoneId(bestZoneId);
    }
  }

  private static int evaluateToeElevation(
      DesignTerrainGrid grid,
      DesignTerrainCell exteriorCell,
      Vec2d closestBoundaryPoint,
      ZoneContext context,
      DesignSurfaceResolver.ZoneTargetEvaluator evaluator,
      EarthworkCanvasScale scale) {
    if (closestBoundaryPoint == null) {
      return evaluator.evaluateAt(exteriorCell);
    }
    BlockPos toeBlock = EarthworkGeometryUtils.canvasToBlockXZ(
        closestBoundaryPoint, scale.resolveCoordinates(null));
    DesignTerrainCell existingBoundaryCell = grid != null
        ? grid.get(toeBlock.getX(), toeBlock.getZ())
        : null;
    if (existingBoundaryCell != null && context.containsPoint(existingBoundaryCell.center())) {
      return evaluator.evaluateAt(existingBoundaryCell);
    }
    int groundY = existingBoundaryCell != null
        ? existingBoundaryCell.existingGroundY()
        : exteriorCell.existingGroundY();
    DesignTerrainCell boundaryProbe = new DesignTerrainCell(
        toeBlock.getX(), toeBlock.getZ(), closestBoundaryPoint, groundY, true);
    return evaluator.evaluateAt(boundaryProbe);
  }

  static int computeExteriorSlopeTarget(
      DesignTerrainGrid grid,
      DesignTerrainCell cell,
      int toeY,
      BoundaryProximity proximity,
      ZoneEdgeSettings settings,
      EarthworkCanvasScale canvasScale) {
    EarthworkCanvasScale scale = Objects.requireNonNull(canvasScale, "canvasScale");
    double worldDistance = worldDistanceBlocks(proximity, cell.center(), scale);
    if (worldDistance <= 0.0) {
      return toeY;
    }
    SlopeDaylightSolver.SlopeMode mode = SlopeDaylightSolver.modeFor(
        cell.existingGroundY(), toeY);
    double pitchRatio = mode == SlopeDaylightSolver.SlopeMode.CUT
        ? settings.getCutSlopePitchRatio()
        : settings.getFillSlopePitchRatio();
    return SlopeDaylightSolver.resolveExteriorTargetY(
        toeY,
        cell.existingGroundY(),
        worldDistance,
        mode,
        pitchRatio,
        settings.getBenchWidthBlocks(),
        buildGroundProfile(grid, cell, proximity.closestPoint(), scale),
        settings.getMaximumReachBlocks());
  }

  static int computeExteriorSlopeTarget(
      int existingGroundY,
      int toeY,
      double distanceToBoundary,
      ZoneEdgeSettings settings,
      EarthworkCanvasScale canvasScale) {
    if (distanceToBoundary <= 0.0) {
      return toeY;
    }
    SlopeDaylightSolver.SlopeMode mode = SlopeDaylightSolver.modeFor(existingGroundY, toeY);
    double pitchRatio = mode == SlopeDaylightSolver.SlopeMode.CUT
        ? settings.getCutSlopePitchRatio()
        : settings.getFillSlopePitchRatio();
    return SlopeDaylightSolver.resolveExteriorTargetY(
        toeY,
        existingGroundY,
        distanceToBoundary,
        mode,
        pitchRatio,
        settings.getBenchWidthBlocks(),
        offset -> existingGroundY,
        settings.getMaximumReachBlocks());
  }

  private static java.util.function.IntUnaryOperator buildGroundProfile(
      DesignTerrainGrid grid,
      DesignTerrainCell cell,
      Vec2d closestBoundaryPoint,
      EarthworkCanvasScale scale) {
    if (grid == null || cell == null || closestBoundaryPoint == null) {
      return offset -> cell != null ? cell.existingGroundY() : 64;
    }
    Vec2d delta = cell.center().subtract(closestBoundaryPoint);
    double length = delta.length();
    if (length < 1e-9) {
      return offset -> cell.existingGroundY();
    }
    Vec2d unit = delta.multiply(1.0 / length);
    int fallback = cell.existingGroundY();
    return offset -> sampleGroundAt(grid, closestBoundaryPoint, unit, offset, fallback, scale);
  }

  private static int sampleGroundAt(
      DesignTerrainGrid grid,
      Vec2d origin,
      Vec2d unitDir,
      int offsetBlocks,
      int fallback,
      EarthworkCanvasScale scale) {
    double canvasOffset = scale.blocksToCanvas(offsetBlocks, origin, unitDir);
    Vec2d point = origin.add(unitDir.multiply(canvasOffset));
    BlockPos block = EarthworkGeometryUtils.canvasToBlockXZ(point, scale.resolveCoordinates(null));
    DesignTerrainCell sample = grid.get(block.getX(), block.getZ());
    return sample != null ? sample.existingGroundY() : fallback;
  }

  private static double worldDistanceBlocks(
      BoundaryProximity proximity,
      Vec2d point,
      EarthworkCanvasScale scale) {
    if (proximity == null || proximity.distance() <= 0.0 || point == null) {
      return 0.0;
    }
    Vec2d direction = point.subtract(proximity.closestPoint());
    if (direction.lengthSquared() < 1e-12) {
      return 0.0;
    }
    return scale.canvasToBlocks(proximity.distance(), point, direction);
  }

  private static boolean isInsideAnotherZone(Vec2d point, String ownerZoneId, List<ZonePolygon> zones) {
    for (ZonePolygon zone : zones) {
      if (zone.zoneId().equals(ownerZoneId)) {
        continue;
      }
      if (zone.outerBounds().contains(point)
          && EarthworkGeometryUtils.containsCanvasPoint(zone.geometry(), point)) {
        return true;
      }
    }
    return false;
  }

  private static List<ZoneContext> buildContexts(
      List<GradingZone> zones,
      Map<String, DesignSurfaceResolver.ZoneTargetEvaluator> zoneEvaluators,
      EarthworkCanvasScale scale) {
    List<ZoneContext> contexts = new ArrayList<>();
    for (GradingZone zone : zones) {
      if (zone == null || !zone.isEnabled() || !zone.isSupportedInComposer()) {
        continue;
      }
      ZoneEdgeSettings settings = zone.getEdgeSettings();
      if (!settings.hasActiveTreatment()) {
        continue;
      }
      List<Vec2d> outerPoints = zone.getOuterPoints();
      if (outerPoints.size() < 3) {
        continue;
      }
      DesignSurfaceResolver.ZoneTargetEvaluator evaluator = zoneEvaluators != null
          ? zoneEvaluators.get(zone.getId())
          : null;
      if (evaluator == null) {
        continue;
      }
      Bounds2d outerBounds = Bounds2d.fromPoints(outerPoints);
      double padCanvas = scale.uniformBlocksToCanvas(settings.getMaximumReachBlocks() + 1.0, outerPoints);
      Bounds2d reachBounds = outerBounds.expanded(padCanvas);
      contexts.add(new ZoneContext(
          zone.getId(),
          zone.getPriority(),
          outerPoints,
          zone.getGeometry(),
          outerBounds,
          reachBounds,
          settings,
          evaluator));
    }
    contexts.sort(Comparator.comparingInt(ZoneContext::priority).reversed());
    return contexts;
  }

  static BoundaryProximity nearestBoundary(List<Vec2d> polygon, Vec2d point) {
    if (polygon == null || polygon.size() < 2 || point == null) {
      return new BoundaryProximity(0.0, 0, point);
    }
    double minDistance = Double.MAX_VALUE;
    int nearestEdge = 0;
    Vec2d nearestPoint = point;
    int count = polygon.size();
    for (int edgeIndex = 0; edgeIndex < count; edgeIndex++) {
      Vec2d start = polygon.get(edgeIndex);
      Vec2d end = polygon.get((edgeIndex + 1) % count);
      if (start == null || end == null) {
        continue;
      }
      Vec2d projected = GeometryUtils.projectPointOnLine(point, start, end);
      projected = clampToSegment(projected, start, end);
      double distance = point.distance(projected);
      if (distance < minDistance) {
        minDistance = distance;
        nearestEdge = edgeIndex;
        nearestPoint = projected;
      }
    }
    return new BoundaryProximity(minDistance, nearestEdge, nearestPoint);
  }

  private static Vec2d clampToSegment(Vec2d point, Vec2d start, Vec2d end) {
    if (start.distance(end) <= 1e-9) {
      return start;
    }
    Vec2d segment = end.subtract(start);
    double t = point.subtract(start).dot(segment) / segment.dot(segment);
    t = Math.max(0.0, Math.min(1.0, t));
    return start.add(segment.multiply(t));
  }

  /**
   * 单分区生成路径：在平面设计高程上应用边界策略。
   */
  public static int resolveTargetY(
      Vec2d canvasCenter,
      int existingGroundY,
      int designTargetY,
      List<Vec2d> outerPoints,
      ZoneEdgeSettings settings,
      EarthworkCanvasScale canvasScale) {
    EarthworkCanvasScale scale = Objects.requireNonNull(canvasScale, "canvasScale");
    if (settings == null || !settings.hasActiveTreatment() || outerPoints == null || outerPoints.size() < 3) {
      return designTargetY;
    }
    boolean inside = EarthworkGeometryUtils.containsCanvasPoint(outerPoints, canvasCenter);
    BoundaryProximity proximity = nearestBoundary(outerPoints, canvasCenter);
    double worldDistance = worldDistanceBlocks(proximity, canvasCenter, scale);
    EdgeTreatment treatment = settings.resolveTreatment(proximity.edgeIndex());
    if (inside) {
      if (treatment == EdgeTreatment.MATCH_EXISTING
          && worldDistance <= settings.getMaximumReachBlocks()) {
        return existingGroundY;
      }
      return designTargetY;
    }
    if (treatment != EdgeTreatment.CUT_FILL_SLOPE
        || worldDistance > settings.getMaximumReachBlocks()) {
      return existingGroundY;
    }
    return computeExteriorSlopeTarget(
        existingGroundY,
        designTargetY,
        worldDistance,
        settings,
        scale);
  }

  record BoundaryProximity(double distance, int edgeIndex, Vec2d closestPoint) {
  }

  private record Bounds2d(double minX, double minY, double maxX, double maxY) {
    static Bounds2d fromPoints(List<Vec2d> points) {
      double minX = Double.POSITIVE_INFINITY;
      double minY = Double.POSITIVE_INFINITY;
      double maxX = Double.NEGATIVE_INFINITY;
      double maxY = Double.NEGATIVE_INFINITY;
      for (Vec2d point : points) {
        if (point == null) {
          continue;
        }
        minX = Math.min(minX, point.x);
        minY = Math.min(minY, point.y);
        maxX = Math.max(maxX, point.x);
        maxY = Math.max(maxY, point.y);
      }
      return new Bounds2d(minX, minY, maxX, maxY);
    }

    Bounds2d expanded(double pad) {
      return new Bounds2d(minX - pad, minY - pad, maxX + pad, maxY + pad);
    }

    boolean contains(Vec2d point) {
      return point != null
          && point.x >= minX && point.x <= maxX
          && point.y >= minY && point.y <= maxY;
    }
  }

  private record ZonePolygon(String zoneId, int priority, RegionGeometry geometry, Bounds2d outerBounds) {
  }

  private record ZoneContext(
      String zoneId,
      int priority,
      List<Vec2d> outerPoints,
      RegionGeometry geometry,
      Bounds2d outerBounds,
      Bounds2d reachBounds,
      ZoneEdgeSettings settings,
      DesignSurfaceResolver.ZoneTargetEvaluator evaluator) {
    boolean containsPoint(Vec2d point) {
      return EarthworkGeometryUtils.containsCanvasPoint(geometry, point);
    }
  }
}
