package com.plot.plugin.road.terrain;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 沿道路中心线密化站采样地表，用于发现「端点不变、中段地形已改」的缓存失效场景。
 * <p>
 * 与 {@link RoadCorridorTerrainPrefetch#fingerprint} 的道路几何指纹分开：本探针只反映世界地表 Y。
 * 每个中心线站额外采样左右侧向点，以便路肩/边坡旁改地也能使指纹变化。
 */
public final class RoadWorldTerrainProbe {
    /** 单次探针中心线站上限，避免巨型路网在预览路径上卡顿。 */
    public static final int MAX_PROBE_STATIONS = 512;
    /** 相对中心线的侧向探针偏移（画布单位，通常≈方块）。 */
    public static final double LATERAL_PROBE_OFFSET = 4.0;

    private RoadWorldTerrainProbe() {
    }

    /**
     * 道路控制点 / 折线几何指纹（不含地表高度）。移动节点会变；改材质不变。
     */
    public static long geometryFingerprint(RoadNetwork network) {
        if (network == null) {
            return 0L;
        }
        var localScope = com.plot.plugin.road.station.RoadStationingReadCache.activeFor(network) == null
            ? new com.plot.plugin.road.station.RoadStationingReadCache(network).activate()
            : null;
        try {
            long hash = 17L;
            hash = 31L * hash + network.getEdges().size();
            hash = 31L * hash + network.getNodes().size();
            List<RoadEdge> edges = new ArrayList<>(network.getEdges().values());
            edges.sort(Comparator.comparing(e -> e != null && e.getId() != null ? e.getId() : ""));
            for (RoadEdge edge : edges) {
                if (edge == null) {
                    continue;
                }
                hash = 31L * hash + edge.getId().hashCode();
                hash = mixPoints(hash, RoadPlanGeometry.resolveEdgeCenterline(network, edge));
                hash = mixPoints(hash, edge.getCenterlinePoints());
            }
            List<RoadNode> nodes = new ArrayList<>(network.getNodes().values());
            nodes.sort(Comparator.comparing(n -> n != null && n.getId() != null ? n.getId() : ""));
            for (RoadNode node : nodes) {
                if (node == null || node.getPosition() == null) {
                    continue;
                }
                hash = 31L * hash + node.getId().hashCode();
                hash = 31L * hash + Double.hashCode(node.getPosition().x);
                hash = 31L * hash + Double.hashCode(node.getPosition().y);
            }
            return hash;
        } finally {
            if (localScope != null) {
                localScope.close();
            }
        }
    }

    /**
     * 沿中心线站及其左右侧向点采样地表 Y 指纹。端点不变而中段抬土、或仅改一侧边坡时会变化。
     */
    public static long surfaceFingerprint(
            RoadNetwork network,
            TerrainSampler terrain,
            RoadSystemConfig config) {
        if (network == null || terrain == null) {
            return 0L;
        }
        double step = config != null ? Math.max(0.5, config.getPathSampleDistance()) : 2.0;
        List<ProbeStation> stations = collectProbeStationsWithNormals(
            network, step, MAX_PROBE_STATIONS);
        long hash = 17L;
        hash = 31L * hash + stations.size();
        hash = 31L * hash + Double.hashCode(LATERAL_PROBE_OFFSET);
        for (ProbeStation station : stations) {
            if (station == null || station.point() == null) {
                continue;
            }
            hash = mixSurfaceSample(hash, terrain, station.point());
            if (station.leftNormal() != null) {
                Vec2d left = station.point().add(station.leftNormal().multiply(LATERAL_PROBE_OFFSET));
                Vec2d right = station.point().add(station.leftNormal().multiply(-LATERAL_PROBE_OFFSET));
                hash = mixSurfaceSample(hash, terrain, left);
                hash = mixSurfaceSample(hash, terrain, right);
            }
        }
        return hash;
    }

    /**
     * LRB01: 按世界区块分组计算地表 Y 指纹，供生产链路判定“已确认局部失效区块之外是否存在未知地形变更”。
     */
    public static java.util.Map<Long, Long> surfaceFingerprintsByChunk(
            RoadNetwork network,
            TerrainSampler terrain,
            RoadSystemConfig config,
            com.plot.api.world.ICoordinateService coordinates) {
        if (network == null || terrain == null) {
            return java.util.Map.of();
        }
        double step = config != null ? Math.max(0.5, config.getPathSampleDistance()) : 2.0;
        List<ProbeStation> stations = collectProbeStationsWithNormals(
            network, step, MAX_PROBE_STATIONS);
        if (stations.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<Long, Long> byChunk = new java.util.LinkedHashMap<>();
        for (ProbeStation station : stations) {
            if (station == null || station.point() == null) {
                continue;
            }
            mixChunkSurfaceSample(byChunk, terrain, station.point(), coordinates);
            if (station.leftNormal() != null) {
                Vec2d left = station.point().add(station.leftNormal().multiply(LATERAL_PROBE_OFFSET));
                Vec2d right = station.point().add(station.leftNormal().multiply(-LATERAL_PROBE_OFFSET));
                mixChunkSurfaceSample(byChunk, terrain, left, coordinates);
                mixChunkSurfaceSample(byChunk, terrain, right, coordinates);
            }
        }
        return java.util.Map.copyOf(byChunk);
    }

    private static void mixChunkSurfaceSample(
            java.util.Map<Long, Long> byChunk,
            TerrainSampler terrain,
            Vec2d station,
            com.plot.api.world.ICoordinateService coordinates) {
        net.minecraft.util.math.BlockPos col =
            com.plot.core.geometry.WorldCoordinateUtils.canvasToBlockXZ(station, coordinates);
        long chunkKey = RoadCorridorTerrainPrefetch.packChunkKey(col.getX(), col.getZ());
        long prev = byChunk.getOrDefault(chunkKey, 17L);
        byChunk.put(chunkKey, mixSurfaceSample(prev, terrain, station));
    }

    /**
     * 中心线密化站；超上限时按步长均匀抽稀。
     */
    public static List<Vec2d> collectProbeStations(
            RoadNetwork network,
            double step,
            int maxStations) {
        List<ProbeStation> framed = collectProbeStationsWithNormals(network, step, maxStations);
        List<Vec2d> points = new ArrayList<>(framed.size());
        for (ProbeStation station : framed) {
            points.add(station.point());
        }
        return points;
    }

    /**
     * 中心线密化站 + 单位左法线（用于侧向地表采样）。
     * <p>
     * TCA05: 两遍虚拟索引直接生成目标采样站，不再先分配整网密化列表再抽稀；
     * 保留与原密化抽稀算法完全一致的站点分布、法线与指纹，且安全处理 {@code maxStations == 1} 边界。
     */
    public static List<ProbeStation> collectProbeStationsWithNormals(
            RoadNetwork network,
            double step,
            int maxStations) {
        if (network == null || maxStations <= 0) {
            return List.of();
        }
        double sampleStep = Math.max(0.5, step);
        List<RoadEdge> edges = new ArrayList<>(network.getEdges().values());
        edges.sort(Comparator.comparing(e -> e != null && e.getId() != null ? e.getId() : ""));

        List<List<Vec2d>> paths = new ArrayList<>(edges.size());
        long totalDense = 0L;
        var localScope = com.plot.plugin.road.station.RoadStationingReadCache.activeFor(network) == null
            ? new com.plot.plugin.road.station.RoadStationingReadCache(network).activate()
            : null;
        try {
            for (RoadEdge edge : edges) {
                if (edge == null) {
                    continue;
                }
                List<Vec2d> path = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
                if (path.size() < 2) {
                    continue;
                }
                long pathCount = countDensifiedStations(path, sampleStep);
                if (pathCount > 0L) {
                    paths.add(path);
                    totalDense += pathCount;
                }
            }
        } finally {
            if (localScope != null) {
                localScope.close();
            }
        }
        if (totalDense <= 0L) {
            return List.of();
        }

        if (totalDense <= maxStations) {
            List<ProbeStation> out = new ArrayList<>((int) totalDense);
            for (List<Vec2d> path : paths) {
                appendDensifiedWithNormals(out, path, sampleStep);
            }
            return out;
        }

        // Compute exact target virtual indices matching the original dense-then-thin distribution.
        long[] targets = new long[maxStations];
        if (maxStations == 1) {
            targets[0] = 0L;
        } else {
            double stride = (totalDense - 1L) / (double) (maxStations - 1);
            for (int i = 0; i < maxStations; i++) {
                targets[i] = Math.min(totalDense - 1L, Math.round(i * stride));
            }
        }

        List<ProbeStation> out = new ArrayList<>(maxStations);
        long cursor = 0L;
        int targetCursor = 0;
        for (int p = 0; p < paths.size() && targetCursor < maxStations; p++) {
            List<Vec2d> path = paths.get(p);
            for (int i = 1; i < path.size() && targetCursor < maxStations; i++) {
                Vec2d prev = path.get(i - 1);
                Vec2d curr = path.get(i);
                double len = prev.distance(curr);
                if (len < 1e-9) {
                    continue;
                }
                int segments = Math.max(1, (int) Math.ceil(len / sampleStep));
                boolean includeStart = (i == 1);
                long segCount = segments + (includeStart ? 1L : 0L);
                long segEnd = cursor + segCount;

                if (targets[targetCursor] < segEnd) {
                    Vec2d tangent = curr.subtract(prev).normalize();
                    Vec2d left = new Vec2d(-tangent.y, tangent.x);
                    while (targetCursor < maxStations && targets[targetCursor] < segEnd) {
                        long localOffset = targets[targetCursor] - cursor;
                        if (includeStart && localOffset == 0L) {
                            out.add(new ProbeStation(prev, left));
                        } else {
                            long s = includeStart ? localOffset : (localOffset + 1L);
                            out.add(new ProbeStation(prev.lerp(curr, (double) s / segments), left));
                        }
                        targetCursor++;
                    }
                }
                cursor = segEnd;
            }
        }
        return out;
    }

    public record ProbeStation(Vec2d point, Vec2d leftNormal) {
    }

    private static long countDensifiedStations(List<Vec2d> path, double step) {
        long count = 0L;
        for (int i = 1; i < path.size(); i++) {
            Vec2d prev = path.get(i - 1);
            Vec2d curr = path.get(i);
            double len = prev.distance(curr);
            if (len < 1e-9) {
                continue;
            }
            int segments = Math.max(1, (int) Math.ceil(len / step));
            count += (i == 1 ? 1L : 0L) + segments;
        }
        return count;
    }

    private static void appendDensifiedWithNormals(List<ProbeStation> out, List<Vec2d> path, double step) {
        for (int i = 1; i < path.size(); i++) {
            Vec2d prev = path.get(i - 1);
            Vec2d curr = path.get(i);
            double len = prev.distance(curr);
            if (len < 1e-9) {
                continue;
            }
            Vec2d tangent = curr.subtract(prev).normalize();
            Vec2d left = new Vec2d(-tangent.y, tangent.x);
            int segments = Math.max(1, (int) Math.ceil(len / step));
            if (i == 1) {
                out.add(new ProbeStation(prev, left));
            }
            for (int s = 1; s <= segments; s++) {
                out.add(new ProbeStation(prev.lerp(curr, (double) s / segments), left));
            }
        }
    }

    private static long mixSurfaceSample(long hash, TerrainSampler terrain, Vec2d station) {
        int surfaceY = terrain.sampleSurfaceY(station);
        hash = 31L * hash + Double.hashCode(station.x);
        hash = 31L * hash + Double.hashCode(station.y);
        return 31L * hash + surfaceY;
    }

    private static long mixPoints(long hash, List<Vec2d> points) {
        if (points == null) {
            return hash;
        }
        hash = 31L * hash + points.size();
        for (Vec2d point : points) {
            if (point == null) {
                continue;
            }
            hash = 31L * hash + Double.hashCode(point.x);
            hash = 31L * hash + Double.hashCode(point.y);
        }
        return hash;
    }
}
