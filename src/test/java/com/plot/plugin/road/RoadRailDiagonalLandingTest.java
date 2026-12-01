package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.marking.RoadRailConnectivityValidator;
import com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver;
import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RLA01/RLA08: production placementRecords must contain face-adjacent rails on a 45° path.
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
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record != null && RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
                rails.add(entry.getKey());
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
            } else if (rails.size() > 1) {
                // isolated or only corner-touching
                if (hasCornerNeighbor(pos, railKeys)) {
                    cornerOnlyPairs++;
                }
            }
        }
        assertTrue(faceAdjacentLinks >= rails.size() - 2,
            "most rails must have a face neighbor; face=" + faceAdjacentLinks + " total=" + rails.size());
        assertTrue(cornerOnlyPairs == 0,
            "no rail should only touch neighbors at corners; cornerOnly=" + cornerOnlyPairs);

        RoadRailConnectivityValidator.Report report = RoadRailConnectivityValidator.validate(result);
        assertFalse(report.shortGaps() > 0 && report.componentCount() > 2,
            "unexpected fragmentation on continuous 45° rail");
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
