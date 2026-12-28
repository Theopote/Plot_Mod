package com.plot.plugin.road;

import com.plot.api.world.RoadSectionView;
import com.plot.api.world.RoadSectionView.Cell;
import com.plot.api.world.RoadSectionView.Position;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.util.math.BlockPos;

/** Bounded copy taken before deactivation drops the road preview. No live plan or world references. */
public final class RoadSectionSnapshot {
    private static final int MAX_RECORDS = 32768;
    private final RoadSectionView section;
    private final long epoch;
    private final Map<Position, Cell> cells;

    public static RoadSectionView.Bands bands(ResolvedCrossSection section, String theme) {
        int median = section.includeMedian ? section.medianWidth : 0;
        int start = median == 0 ? 0 : RoadDimensionUtils.maxLateralOffset(section.carriagewayWidth)
            - section.medianMaxLateral;
        var mix = section.carriagewayMaterial;
        String travel = mix.getPrimaryMaterial();
        var palette = new RoadSectionView.Palette(travel,
            section.includeShoulder ? section.shoulderMaterial : travel,
            section.includeBikeLane ? section.bikeLaneMaterial : travel,
            section.includeSidewalk ? section.sidewalkMaterial : travel,
            median > 0 ? section.medianMaterial : travel,
            mix.hasAccent() ? new RoadSectionView.Accent(mix.getAccentMaterial(), mix.getAccentRatio()) : null);
        return new RoadSectionView.Bands(section.includeShoulder ? section.shoulderWidth : 0,
            section.includeBikeLane ? section.bikeLaneWidth : 0, section.includeSidewalk ? section.sidewalkWidth : 0,
            start, median, theme, palette);
    }

    public RoadSectionSnapshot(RoadSectionView section, long epoch, RoadGenerationResult plan) {
        this(section, epoch, plan, null, null);
    }

    public RoadSectionSnapshot(RoadSectionView section, long epoch, RoadGenerationResult plan,
                               RoadNetwork network, RoadNetworkGenerator.NetworkGenerationResult generated) {
        this.epoch = epoch;
        if ((long) plan.placementRecords.size() + plan.expectedRoadSurfaces.size() > MAX_RECORDS) {
            // Preserve import, but do not present a truncated comparison.
            cells = null;
            this.section = section;
            return;
        }
        this.section = alignRaster(section, plan);
        cells = new java.util.LinkedHashMap<>();
        var edge = singleEdge(section, network, generated, plan);
        for (var p : plan.placementRecords.keySet()) copy(plan, p, edge);
        for (var p : plan.expectedRoadSurfaces.keySet())
            if (!plan.placementRecords.containsKey(p)) copy(plan, p, null);
    }

    private static RoadGenerationResult singleEdge(RoadSectionView view, RoadNetwork network,
            RoadNetworkGenerator.NetworkGenerationResult generated, RoadGenerationResult plan) {
        if (network == null || generated == null || generated.hasPartialFailure() || !generated.getErrors().isEmpty()
                || network.getEdges().size() != 1 || !network.getStackCrossings().isEmpty() || !network.getCrossings().isEmpty()
                || !generated.getJunctionResults().isEmpty() || generated.getEdgeResults().size() != 1) return null;
        var edge = network.getEdge(view.edge());
        var result = generated.getEdgeResults().get(view.edge());
        if (edge == null || !view.road().equals(edge.getRoadId()) || result == null
                || (result.edgeId != null && !view.edge().equals(result.edgeId))
                || !sameBridgeEvidence(plan, result) || hasTunnel(plan) || hasTunnel(result)) return null;
        return result;
    }

    private static boolean sameBridgeEvidence(RoadGenerationResult plan, RoadGenerationResult edge) {
        // Automatic bridges may coexist with ordinary subgrade on a single sloped road.
        if (plan.bridgeCount != edge.bridgeCount || plan.bridgeBlocks.size() > MAX_RECORDS
                || plan.placementLayers.size() > MAX_RECORDS || edge.placementLayers.size() > MAX_RECORDS
                || !plan.bridgeBlocks.equals(edge.bridgeBlocks)) return false;
        var members = new java.util.HashSet<>(plan.bridgeBlocks);
        if (members.isEmpty() != (plan.bridgeCount == 0)) return false;
        for (var p : members) {
            var merged = plan.placementRecords.get(p);
            var raw = edge.placementRecords.get(p);
            if (p == null || merged == null || raw == null || !p.equals(merged.pos) || !p.equals(raw.pos)
                    || merged.newBlockId == null || !merged.newBlockId.equals(raw.newBlockId)) return false;
        }
        for (var result : java.util.List.of(plan, edge)) {
            for (var p : members) if (result.placementLayers.get(p) != RoadSolidLayer.BRIDGE) return false;
            for (var entry : result.placementLayers.entrySet())
                if (entry.getValue() == RoadSolidLayer.BRIDGE && !members.contains(entry.getKey())) return false;
        }
        return true;
    }

    private static boolean hasTunnel(RoadGenerationResult plan) {
        // Incomplete structure metadata must not authorize treating the whole edge as ordinary road.
        if (plan.tunnelCount != 0
            || !plan.expectedTunnelCavity.isEmpty() || !plan.expectedTunnelLining.isEmpty()
            || !plan.expectedTunnelCavityOwners.isEmpty() || !plan.expectedTunnelLiningOwners.isEmpty()
            || !plan.embeddedTunnelLightDesigns.isEmpty()
            || plan.tunnelBlocks.size() > MAX_RECORDS || plan.placementClearancePurposes.size() > MAX_RECORDS
            || plan.placementClearancePurposes.containsValue(ClearancePurpose.TUNNEL_INTERIOR)
            || plan.placementClearancePurposes.containsValue(ClearancePurpose.GRADE_SEPARATION)) return true;
        for (var entry : plan.placementLayers.entrySet()) {
            if (entry.getValue() == RoadSolidLayer.TUNNEL && !ordinaryClear(plan, entry.getKey())) return true;
        }
        for (var pos : plan.tunnelBlocks) {
            if (plan.placementLayers.get(pos) == RoadSolidLayer.TUNNEL) continue;
            // A road surface can supersede the original excavation at this coordinate.
            var surface = plan.expectedRoadSurfaces.get(pos);
            var record = plan.placementRecords.get(pos);
            if (plan.placementLayers.get(pos) != RoadSolidLayer.ROAD || surface == null
                    || surface.layer() != RoadSolidLayer.ROAD || record == null || !pos.equals(record.pos)
                    || record.newBlockId == null || !record.newBlockId.equals(surface.materialId())) return true;
        }
        return false;
    }

    // The rasterizer also uses TUNNEL for explicitly classified open-road air writes.
    private static boolean ordinaryClear(RoadGenerationResult plan, BlockPos pos) {
        var purpose = plan.placementClearancePurposes.get(pos);
        var record = plan.placementRecords.get(pos);
        return (purpose == ClearancePurpose.ROAD_HEADROOM || purpose == ClearancePurpose.SLOPE_EXCAVATION)
            && plan.placementLayers.get(pos) == RoadSolidLayer.TUNNEL
            && record != null && pos.equals(record.pos) && "minecraft:air".equals(record.newBlockId);
    }

    // Road coordinates denote block indices, whereas bridge outlines bound whole cells.
    // Only infer a transverse center when every interior row proves the same complete strip.
    private static RoadSectionView alignRaster(RoadSectionView s, RoadGenerationResult plan) {
        boolean alongX = s.z0() == s.z1();
        if (!s.via().isEmpty() || (!alongX && s.x0() != s.x1()) || s.length() < 5) return s;
        double a = alongX ? s.x0() : s.z0(), b = alongX ? s.x1() : s.z1();
        double low = Math.min(a, b) + 1, high = Math.max(a, b) - 1;
        var rows = new HashMap<Integer, java.util.Set<Integer>>();
        var elevations = new HashMap<Integer, Integer>();
        boolean uniform = !s.heights().isEmpty() && a == Math.rint(a) && b == Math.rint(b);
        for (var surface : plan.expectedRoadSurfaces.values()) {
            if (!s.edge().equals(surface.roadId())) continue;
            var p = surface.position();
            int station = alongX ? p.getX() : p.getZ();
            if (station < low || station >= high) continue;
            Integer previous = elevations.putIfAbsent(station, p.getY());
            if (previous != null && previous != p.getY()) uniform = false;
            rows.computeIfAbsent(station, k -> new java.util.HashSet<>()).add(alongX ? p.getZ() : p.getX());
        }
        if (rows.size() != Math.ceil(high) - Math.ceil(low)) return s;
        var strip = rows.values().iterator().next();
        if (strip.size() != s.totalWidth() || !rows.values().stream().allMatch(strip::equals)) return s;
        int min = java.util.Collections.min(strip), max = java.util.Collections.max(strip);
        if ((long) max - min + 1 != strip.size()) return s;
        double center = min + strip.size() * .5;
        double raw = alongX ? s.z0() : s.x0();
        if (Math.abs(center - raw) > 1) return s;
        // A road sample at integer station i is not necessarily the deck cell containing
        // i + 0.5, particularly in reverse. Require complete, level, same-edge rows.
        var heights = s.heights();
        if (uniform) {
            var adjusted = new java.util.ArrayList<>(heights);
            for (var row : elevations.entrySet()) {
                int index = (int) Math.floor(Math.abs(row.getKey() + .5 - a));
                if (index <= 0 || index >= heights.size() - 1
                        || Math.abs((long) heights.get(index) - row.getValue()) > 1) {
                    uniform = false;
                    break;
                }
                adjusted.set(index, row.getValue());
            }
            if (uniform) heights = adjusted;
        }
        if (center == raw && heights.equals(s.heights())) return s;
        var old = s.bands();
        var bands = new RoadSectionView.Bands(old.shoulder(), old.bike(), old.sidewalk(), old.medianStart(),
            old.medianWidth(), old.theme(), old.palette(), center);
        return new RoadSectionView(s.project(), s.file(), s.world(), s.dimension(), s.projection(), s.road(),
            s.edge(), s.revision(), s.x0(), s.z0(), s.x1(), s.z1(), s.surfaceY(), s.carriagewayWidth(),
            s.from(), s.to(), bands, heights, s.via());
    }

    private void copy(RoadGenerationResult plan, BlockPos pos, RoadGenerationResult edge) {
        var record = plan.placementRecords.get(pos);
        // GenerateRoadCommand consumes record.pos, not the placement map key.
        if (plan.placementRecords.containsKey(pos)
                && (record == null || !pos.equals(record.pos) || record.newBlockId == null))
            throw new IllegalArgumentException("road_source");
        var layer = plan.placementLayers.get(pos);
        var surface = plan.expectedRoadSurfaces.get(pos);
        // ExpectedRoadSurface.roadId carries the generating edge ID, not the parent road.
        // Junction carriers and sibling edges must never count as selected-edge pavement.
        boolean selected = surface != null && section.edge().equals(surface.roadId());
        var purpose = plan.placementClearancePurposes.get(pos);
        var raw = edge == null ? null : edge.placementRecords.get(pos);
        // Profile copying can clear the optional geometry ID. Require both the network result's
        // edge key and the selected edge's identical pavement directly above the subgrade.
        boolean matched = raw != null && record != null && record.newBlockId != null
            && record.newBlockId.equals(raw.newBlockId) && layer != null && layer == edge.placementLayers.get(pos)
            && "SUBGRADE".equals(layer.name()) && purpose == null && edge.placementClearancePurposes.get(pos) == null
            && surface == null && !edge.expectedRoadSurfaces.containsKey(pos);
        if (matched) {
            var above = pos.up();
            var pavement = edge.expectedRoadSurfaces.get(above);
            matched = pavement != null && section.edge().equals(pavement.roadId())
                && pavement.equals(plan.expectedRoadSurfaces.get(above));
        }
        cells.put(new Position(pos.getX(), pos.getY(), pos.getZ()),
            new Cell(record == null ? null : record.newBlockId, layer == null ? "" : layer.name(),
                selected ? section.road() : null, surface == null ? null : surface.materialId(),
                surface == null ? null : surface.layer().name(),
                purpose == null ? RoadSectionView.Clearance.UNKNOWN : RoadSectionView.Clearance.valueOf(purpose.name()),
                matched ? section.edge() : null));
    }

    public RoadSectionView current(long revision, long terrainEpoch) {
        return section.revision() == revision && epoch == terrainEpoch ? section : null;
    }

    public Map<Position, Cell> columns(java.util.Set<RoadSectionView.Column> requested) {
        if (cells == null) throw new IllegalArgumentException("road_compare_budget");
        var result = new HashMap<Position, Cell>();
        cells.forEach((p, c) -> {
            if (requested.contains(p.column())) result.put(p, c);
        });
        return result;
    }
    public Cell inspect(Position p) {
        if (cells == null) throw new IllegalArgumentException("road_compare_budget");
        return cells.get(p);
    }

    public Map<Position, Cell> planCells() {
        if (cells == null) throw new IllegalArgumentException("road_compare_budget");
        return java.util.Collections.unmodifiableMap(cells);
    }

    public java.util.Set<Position> surfaces() {
        if (cells == null) throw new IllegalArgumentException("road_compare_budget");
        var selected = new java.util.HashSet<Position>();
        cells.forEach((pos, cell) -> {
            if (section.road().equals(cell.surfaceRoad())) selected.add(pos);
        });
        return java.util.Set.copyOf(selected);
    }
}
