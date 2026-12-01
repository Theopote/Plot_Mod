package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.block.BlockSpec;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.marking.RoadRailConnectivityValidator;
import com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver;
import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RLB08: a single flat 45° rail must be one connected component with shape continuity.
 */
class RoadRailDiagonalLandingTest {

    @Test
    void fortyFiveDegreeRailPlacementsAreFourConnected() {
        RoadSystemConfig config = new RoadSystemConfig("rail-diagonal");
        config.setRoadWidth(5);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setCenterLineStyle(CenterLineStyle.RAIL);

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadGenerationResult result = generator.generateFromPathPoints(
            List.of(new Vec2d(0, 0), new Vec2d(16, 16)),
            new FlatTerrainSampler(64));

        List<BlockPos> rails = new ArrayList<>();
        Map<BlockPos, String> shapes = new HashMap<>();
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record != null && RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
                rails.add(entry.getKey());
                String shape = BlockSpec.parse(record.newBlockId).property("shape");
                shapes.put(entry.getKey(), shape != null ? shape : "north_south");
            }
        }
        assertTrue(rails.size() >= 8, "expected multiple rail cells on diagonal, got " + rails.size());

        Set<Long> railKeys = new HashSet<>();
        for (BlockPos pos : rails) {
            railKeys.add(BlockPos.asLong(pos.getX(), pos.getY(), pos.getZ()));
        }

        int cornerOnlyPairs = 0;
        int faceAdjacentLinks = 0;
        for (BlockPos pos : rails) {
            boolean face = hasFaceNeighbor(pos, railKeys);
            if (face) {
                faceAdjacentLinks++;
            } else if (rails.size() > 1 && hasCornerNeighbor(pos, railKeys)) {
                cornerOnlyPairs++;
            }
        }
        assertTrue(faceAdjacentLinks >= rails.size() - 2,
            "most rails must have a face neighbor; face=" + faceAdjacentLinks + " total=" + rails.size());
        assertEquals(0, cornerOnlyPairs, "no rail should only touch neighbors at corners");

        RoadRailConnectivityValidator.Report report = RoadRailConnectivityValidator.validate(result);
        assertEquals(1, report.componentCount(), "single continuous 45° rail must be one component");
        assertEquals(0, report.orphanRails());
        assertEquals(0, report.shortGaps());
        assertEquals(0, report.runBreaks());
        assertEquals(0, report.shapeDiscontinuities());
        assertEquals(0, report.expectedRunBreaks());
        assertTrue(endpointShapePathExists(rails, shapes),
            "start and end of the rail set must be mutually shape-connected");
    }

    private static boolean endpointShapePathExists(List<BlockPos> rails, Map<BlockPos, String> shapes) {
        if (rails.size() < 2) {
            return true;
        }
        BlockPos start = rails.get(0);
        BlockPos end = rails.get(0);
        for (BlockPos pos : rails) {
            if (pos.getX() + pos.getZ() < start.getX() + start.getZ()) {
                start = pos;
            }
            if (pos.getX() + pos.getZ() > end.getX() + end.getZ()) {
                end = pos;
            }
        }
        java.util.Queue<BlockPos> queue = new java.util.ArrayDeque<>();
        Set<BlockPos> seen = new HashSet<>();
        queue.add(start);
        seen.add(start);
        while (!queue.isEmpty()) {
            BlockPos pos = queue.poll();
            if (pos.equals(end)) {
                return true;
            }
            String shape = shapes.get(pos);
            for (RoadRailShapeResolver.Cardinal dir : RoadRailShapeResolver.Cardinal.values()) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos next = switch (dir) {
                        case NORTH -> new BlockPos(pos.getX(), pos.getY() + dy, pos.getZ() - 1);
                        case SOUTH -> new BlockPos(pos.getX(), pos.getY() + dy, pos.getZ() + 1);
                        case EAST -> new BlockPos(pos.getX() + 1, pos.getY() + dy, pos.getZ());
                        case WEST -> new BlockPos(pos.getX() - 1, pos.getY() + dy, pos.getZ());
                    };
                    if (!shapes.containsKey(next) || !seen.add(next)) {
                        continue;
                    }
                    String other = shapes.get(next);
                    if (RoadRailShapeResolver.mutuallyConnected(shape, dir, other, dy)) {
                        queue.add(next);
                    } else {
                        seen.remove(next);
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasFaceNeighbor(BlockPos pos, Set<Long> rails) {
        int[][] deltas = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : deltas) {
            for (int dy = -1; dy <= 1; dy++) {
                if (rails.contains(BlockPos.asLong(pos.getX() + d[0], pos.getY() + dy, pos.getZ() + d[1]))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasCornerNeighbor(BlockPos pos, Set<Long> rails) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 || dz == 0) {
                    continue;
                }
                if (rails.contains(BlockPos.asLong(pos.getX() + dx, pos.getY(), pos.getZ() + dz))) {
                    return true;
                }
            }
        }
        return false;
    }
}
