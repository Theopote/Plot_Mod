package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.FilletArcSweep;
import com.plot.plugin.road.JunctionGeometryResult;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.RoadJunctionGenerator;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.section.ResolvedCrossSection;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Per-column (or generation-scoped) hints for junction surface-band ownership.
 * Built once per junction stamp pass so fillet radius / owners / gores are not re-queried per voxel.
 */
public record JunctionBandContext(
        boolean allowInferredOuter,
        int filletSlackBlocks,
        Set<String> filletOwnerEdgeIds) {

    public static final JunctionBandContext NONE = new JunctionBandContext(false, 0, Set.of());

    /** One world-block seam search radius, expressed in canvas units. */
    static final double SEAM_ARC_TOLERANCE_BLOCKS = 1.0;

    public JunctionBandContext {
        filletOwnerEdgeIds = filletOwnerEdgeIds == null || filletOwnerEdgeIds.isEmpty()
            ? Set.of()
            : Set.copyOf(filletOwnerEdgeIds);
        filletSlackBlocks = Math.max(0, filletSlackBlocks);
    }

    /**
     * Generation-local constants: corner radius slack, precomputed fillet geometry, optional
     * widest-road stamp targets (avoid per-voxel re-resolve).
     */
    public record GenerationHints(
            int filletSlackBlocks,
            double unitsPerBlock,
            List<FilletOwnerHint> filletHints,
            RoadEdge widestEdge,
            ResolvedCrossSection widestSection) {
        public GenerationHints {
            filletSlackBlocks = Math.max(0, filletSlackBlocks);
            unitsPerBlock = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
            filletHints = filletHints == null || filletHints.isEmpty()
                ? List.of()
                : List.copyOf(filletHints);
        }

        public static GenerationHints empty() {
            return new GenerationHints(0, 1.0, List.of(), null, null);
        }

        public static GenerationHints fromFillets(
                int filletSlackBlocks,
                double unitsPerBlock,
                List<JunctionGeometryResult.FilletCorner> fillets,
                RoadEdge widestEdge,
                ResolvedCrossSection widestSection) {
            return new GenerationHints(
                filletSlackBlocks,
                unitsPerBlock,
                FilletOwnerHint.precompute(fillets),
                widestEdge,
                widestSection);
        }
    }

    /** Precomputed gore + finite arc for one fillet corner (SBC01 / SBC06). */
    public record FilletOwnerHint(
            JunctionGeometryResult.FilletCorner fillet,
            List<Vec2d> gorePolygon,
            List<Vec2d> arcSamples,
            Set<String> ownerEdgeIds) {
        public FilletOwnerHint {
            gorePolygon = gorePolygon == null || gorePolygon.isEmpty()
                ? List.of() : List.copyOf(gorePolygon);
            arcSamples = arcSamples == null || arcSamples.isEmpty()
                ? List.of() : List.copyOf(arcSamples);
            ownerEdgeIds = ownerEdgeIds == null || ownerEdgeIds.isEmpty()
                ? Set.of() : Set.copyOf(ownerEdgeIds);
        }

        static List<FilletOwnerHint> precompute(List<JunctionGeometryResult.FilletCorner> fillets) {
            if (fillets == null || fillets.isEmpty()) {
                return List.of();
            }
            List<FilletOwnerHint> hints = new ArrayList<>(fillets.size());
            for (JunctionGeometryResult.FilletCorner fillet : fillets) {
                if (fillet == null) {
                    continue;
                }
                List<Vec2d> gore = RoadJunctionGenerator.filletGorePolygon(fillet);
                List<Vec2d> arc = FilletArcSweep.sample(
                    fillet.center(),
                    fillet.tangentStart(),
                    fillet.tangentEnd(),
                    fillet.radius(),
                    fillet.sweepRadians(),
                    16).points();
                Set<String> owners = new LinkedHashSet<>(2);
                if (fillet.ownerStartEdgeId() != null && !fillet.ownerStartEdgeId().isBlank()) {
                    owners.add(fillet.ownerStartEdgeId());
                }
                if (fillet.ownerEndEdgeId() != null && !fillet.ownerEndEdgeId().isBlank()) {
                    owners.add(fillet.ownerEndEdgeId());
                }
                if (owners.isEmpty()) {
                    continue;
                }
                hints.add(new FilletOwnerHint(fillet, gore, arc, owners));
            }
            return List.copyOf(hints);
        }

        double distanceToFiniteArc(Vec2d point) {
            if (point == null || arcSamples.isEmpty()) {
                return Double.POSITIVE_INFINITY;
            }
            double best = Double.POSITIVE_INFINITY;
            for (Vec2d sample : arcSamples) {
                if (sample == null) {
                    continue;
                }
                best = Math.min(best, point.distance(sample));
            }
            // Also measure against chord segments between samples for denser coverage.
            for (int i = 0; i < arcSamples.size() - 1; i++) {
                Vec2d a = arcSamples.get(i);
                Vec2d b = arcSamples.get(i + 1);
                if (a == null || b == null) {
                    continue;
                }
                best = Math.min(best, distanceToSegment(point, a, b));
            }
            return best;
        }

        private static double distanceToSegment(Vec2d point, Vec2d a, Vec2d b) {
            Vec2d ab = b.subtract(a);
            double len2 = ab.lengthSquared();
            if (len2 < 1e-12) {
                return point.distance(a);
            }
            double t = Math.clamp(point.subtract(a).dot(ab) / len2, 0.0, 1.0);
            return point.distance(a.lerp(b, t));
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
        Set<String> owners = ownersForCell(hints.filletHints(), cellPoint, hints.unitsPerBlock());
        if (owners.isEmpty()) {
            // Seam without a clear fillet owner: do not invent outer bands.
            return NONE;
        }
        return new JunctionBandContext(true, hints.filletSlackBlocks(), owners);
    }

    static Set<String> ownersForCell(
            List<FilletOwnerHint> filletHints, Vec2d cellPoint, double unitsPerBlock) {
        if (filletHints == null || filletHints.isEmpty() || cellPoint == null) {
            return Set.of();
        }
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        double seamTol = SEAM_ARC_TOLERANCE_BLOCKS * scale;

        FilletOwnerHint containing = null;
        FilletOwnerHint nearest = null;
        double nearestDist = Double.POSITIVE_INFINITY;
        for (FilletOwnerHint hint : filletHints) {
            if (hint == null) {
                continue;
            }
            if (hint.gorePolygon().size() >= 3
                    && RoadGeometryUtils.pointInPolygon(cellPoint, hint.gorePolygon())) {
                containing = hint;
                break;
            }
            double arcDist = hint.distanceToFiniteArc(cellPoint);
            if (arcDist < nearestDist) {
                nearestDist = arcDist;
                nearest = hint;
            }
        }
        FilletOwnerHint chosen = containing != null
            ? containing
            : (nearest != null && nearestDist <= seamTol ? nearest : null);
        return chosen != null ? chosen.ownerEdgeIds() : Set.of();
    }
}
