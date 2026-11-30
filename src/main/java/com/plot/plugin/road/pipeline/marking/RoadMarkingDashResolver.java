package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.plugin.road.RoadMarkingPasses;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Shared dashed-marking voxel arbitration for ordinary roads and junction continued markings.
 * <p>
 * Nearest-candidate distance is computed in continuous <em>Minecraft world</em> space against
 * the round-cell center {@code (voxel.x, voxel.z)} — matching {@code WorldCoordinateUtils}
 * {@code Math.round} semantics (MKD01). Canvas plan points must be converted first.
 */
public final class RoadMarkingDashResolver {
    private RoadMarkingDashResolver() {
    }

    public record Candidate(
            Vec2d planPoint,
            Vec2d worldPoint,
            int y,
            double chainageBlocks,
            boolean dashed,
            boolean center,
            String materialId) {
    }

    public record Decision(Candidate chosen, double authorityChainageBlocks, boolean skipAsGap) {
    }

    /** Build a candidate with canvas→world conversion applied once. */
    public static Candidate candidate(
            Vec2d planPoint,
            int y,
            double chainageBlocks,
            boolean dashed,
            boolean center,
            String materialId,
            ICoordinateService coordinates) {
        return new Candidate(
            planPoint,
            toWorld(planPoint, coordinates),
            y,
            chainageBlocks,
            dashed,
            center,
            materialId);
    }

    public static Vec2d toWorld(Vec2d canvasPoint, ICoordinateService coordinates) {
        if (canvasPoint == null) {
            return new Vec2d(0, 0);
        }
        if (coordinates != null) {
            Vec2d world = coordinates.canvasToMinecraftWorld(canvasPoint);
            if (world != null) {
                return world;
            }
        }
        return canvasPoint;
    }

    /**
     * Resolve one world voxel's marking from accumulated samples that already belong to that voxel.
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
            .thenComparingDouble(c -> c.worldPoint() != null ? c.worldPoint().x : 0.0)
            .thenComparingDouble(c -> c.worldPoint() != null ? c.worldPoint().y : 0.0));

        // Round-cell center is the integer column itself (interval [n-0.5, n+0.5]).
        double centerX = voxel.getX();
        double centerZ = voxel.getZ();
        Candidate nearest = null;
        double bestDist = Double.POSITIVE_INFINITY;
        for (Candidate candidate : sorted) {
            if (candidate.worldPoint() == null) {
                continue;
            }
            double dx = candidate.worldPoint().x - centerX;
            double dz = candidate.worldPoint().y - centerZ;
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
