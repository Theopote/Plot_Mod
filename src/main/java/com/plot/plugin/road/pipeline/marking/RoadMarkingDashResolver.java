package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadMarkingPasses;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Shared dashed-marking voxel arbitration for ordinary roads and junction continued markings (MKC05).
 * <p>
 * Decision uses the candidate nearest the world block center in plan, not the median of the
 * sample multiset — so denser sampling converges instead of flipping phase.
 */
public final class RoadMarkingDashResolver {
    private RoadMarkingDashResolver() {
    }

    public record Candidate(
            Vec2d planPoint,
            int y,
            double chainageBlocks,
            boolean dashed,
            boolean center,
            String materialId) {
    }

    public record Decision(Candidate chosen, double authorityChainageBlocks, boolean skipAsGap) {
    }

    /**
     * Resolve one world voxel's marking from accumulated samples.
     * Center solid candidates outrank dashed lane dividers when they share a voxel.
     */
    public static Optional<Decision> resolve(BlockPos voxel, List<Candidate> group) {
        if (voxel == null || group == null || group.isEmpty()) {
            return Optional.empty();
        }
        List<Candidate> sorted = new ArrayList<>(group);
        sorted.sort(Comparator
            .comparingDouble(Candidate::chainageBlocks)
            .thenComparing((Candidate c) -> c.center() ? 0 : 1)
            .thenComparing(c -> c.materialId() != null ? c.materialId() : "")
            .thenComparingDouble(c -> c.planPoint() != null ? c.planPoint().x : 0.0)
            .thenComparingDouble(c -> c.planPoint() != null ? c.planPoint().y : 0.0));

        double centerX = voxel.getX() + 0.5;
        double centerZ = voxel.getZ() + 0.5;
        Candidate nearest = null;
        double bestDist = Double.POSITIVE_INFINITY;
        for (Candidate candidate : sorted) {
            if (candidate.planPoint() == null) {
                continue;
            }
            double dx = candidate.planPoint().x - centerX;
            double dz = candidate.planPoint().y - centerZ;
            double dist = dx * dx + dz * dz;
            if (dist < bestDist) {
                bestDist = dist;
                nearest = candidate;
            }
        }
        if (nearest == null) {
            nearest = sorted.get(sorted.size() / 2);
        }

        Candidate chosen = nearest;
        for (Candidate candidate : sorted) {
            if (candidate.center() && !candidate.dashed()) {
                chosen = candidate;
                break;
            }
        }
        // Prefer center-line material when a center candidate ties on the authority station.
        if (!chosen.center()) {
            for (Candidate candidate : sorted) {
                if (candidate.center()
                        && Math.abs(candidate.chainageBlocks() - nearest.chainageBlocks()) < 1e-6) {
                    chosen = candidate;
                    break;
                }
            }
        }

        double authority = nearest.chainageBlocks();
        boolean skip = chosen.dashed() && RoadMarkingPasses.isDashedGapAtChainage(authority);
        return Optional.of(new Decision(chosen, authority, skip));
    }
}
