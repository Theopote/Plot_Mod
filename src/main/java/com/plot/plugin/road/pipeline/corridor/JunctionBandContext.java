package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.JunctionGeometryResult;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.RoadJunctionGenerator;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Per-column (or generation-scoped) hints for junction surface-band ownership.
 * Built once per junction stamp pass so fillet radius / owners are not re-queried per voxel.
 */
public record JunctionBandContext(
        boolean allowInferredOuter,
        int filletSlackBlocks,
        Set<String> filletOwnerEdgeIds) {

    public static final JunctionBandContext NONE = new JunctionBandContext(false, 0, Set.of());

    public JunctionBandContext {
        filletOwnerEdgeIds = filletOwnerEdgeIds == null || filletOwnerEdgeIds.isEmpty()
            ? Set.of()
            : Set.copyOf(filletOwnerEdgeIds);
        filletSlackBlocks = Math.max(0, filletSlackBlocks);
    }

    /**
     * Generation-local constants: corner radius slack and fillet metadata.
     * Zone / owner filtering still happens per column via {@link #forColumn}.
     */
    public record GenerationHints(
            int filletSlackBlocks,
            List<JunctionGeometryResult.FilletCorner> fillets) {
        public GenerationHints {
            filletSlackBlocks = Math.max(0, filletSlackBlocks);
            fillets = fillets == null || fillets.isEmpty() ? List.of() : List.copyOf(fillets);
        }

        public static GenerationHints empty() {
            return new GenerationHints(0, List.of());
        }
    }

    /**
     * Only {@link JunctionWorldFootprint.ElevationRole#FILLET} and
     * {@link JunctionWorldFootprint.ElevationRole#SEAM_TRANSITION} may use beyond-hard
     * outermost-band inference; {@code roadCore} stays on real cross-section bands.
     */
    public static JunctionBandContext forColumn(
            JunctionWorldFootprint footprint,
            ColumnKey column,
            Vec2d cellPoint,
            GenerationHints hints) {
        if (footprint == null || column == null || hints == null) {
            return NONE;
        }
        JunctionWorldFootprint.ElevationRole role = footprint.elevationRole(column);
        if (role != JunctionWorldFootprint.ElevationRole.FILLET
                && role != JunctionWorldFootprint.ElevationRole.SEAM_TRANSITION) {
            return NONE;
        }
        if (hints.filletSlackBlocks() <= 0) {
            return NONE;
        }
        Set<String> owners = ownersForCell(hints.fillets(), cellPoint);
        if (owners.isEmpty()) {
            // Seam without a clear fillet owner: do not invent outer bands.
            return NONE;
        }
        return new JunctionBandContext(true, hints.filletSlackBlocks(), owners);
    }

    static Set<String> ownersForCell(
            List<JunctionGeometryResult.FilletCorner> fillets, Vec2d cellPoint) {
        if (fillets == null || fillets.isEmpty() || cellPoint == null) {
            return Set.of();
        }
        JunctionGeometryResult.FilletCorner containing = null;
        JunctionGeometryResult.FilletCorner nearest = null;
        double nearestDist = Double.POSITIVE_INFINITY;
        for (JunctionGeometryResult.FilletCorner fillet : fillets) {
            if (fillet == null) {
                continue;
            }
            List<Vec2d> gore = RoadJunctionGenerator.filletGorePolygon(fillet);
            if (gore.size() >= 3 && RoadGeometryUtils.pointInPolygon(cellPoint, gore)) {
                containing = fillet;
                break;
            }
            if (fillet.center() == null || fillet.radius() <= 1e-9) {
                continue;
            }
            double radial = Math.abs(cellPoint.distance(fillet.center()) - fillet.radius());
            if (radial < nearestDist) {
                nearestDist = radial;
                nearest = fillet;
            }
        }
        JunctionGeometryResult.FilletCorner chosen = containing != null
            ? containing
            : (nearest != null && nearestDist <= Math.max(1.0, nearest.radius() * 0.35)
                ? nearest : null);
        if (chosen == null) {
            return Set.of();
        }
        Set<String> owners = new LinkedHashSet<>(2);
        if (chosen.ownerStartEdgeId() != null && !chosen.ownerStartEdgeId().isBlank()) {
            owners.add(chosen.ownerStartEdgeId());
        }
        if (chosen.ownerEndEdgeId() != null && !chosen.ownerEndEdgeId().isBlank()) {
            owners.add(chosen.ownerEndEdgeId());
        }
        return owners;
    }
}
