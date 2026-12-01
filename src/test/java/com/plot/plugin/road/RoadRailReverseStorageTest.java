package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.block.BlockSpec;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver;
import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RLB02/RLB08: forward and reverse path storage must land the same rail columns/materials/shapes.
 */
class RoadRailReverseStorageTest {

    @Test
    void forwardAndReverseDiagonalRailsMatch() {
        RoadSystemConfig config = new RoadSystemConfig("rail-reverse");
        config.setRoadWidth(5);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setCenterLineStyle(CenterLineStyle.RAIL);

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());

        RoadGenerationResult forward = generator.generateFromPathPoints(
            List.of(new Vec2d(0, 0), new Vec2d(12, 12)),
            new FlatTerrainSampler(64));
        RoadGenerationResult reverse = generator.generateFromPathPoints(
            List.of(new Vec2d(12, 12), new Vec2d(0, 0)),
            new FlatTerrainSampler(64));

        Map<Long, String> forwardRails = railColumnMaterials(forward);
        Map<Long, String> reverseRails = railColumnMaterials(reverse);
        assertFalse(forwardRails.isEmpty());
        assertEquals(forwardRails.keySet(), reverseRails.keySet(),
            "reverse storage must occupy the same world columns");
        for (Map.Entry<Long, String> entry : forwardRails.entrySet()) {
            assertEquals(entry.getValue(), reverseRails.get(entry.getKey()),
                "material/shape mismatch at column key " + entry.getKey());
        }
    }

    @Test
    void poweredDiagonalUsesVanillaRailOnCorners() {
        RoadSystemConfig config = new RoadSystemConfig("rail-powered-diag");
        config.setRoadWidth(5);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setCenterLineStyle(CenterLineStyle.RAIL);
        config.setMarkingMaterial("minecraft:powered_rail");

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadGenerationResult result = generator.generateFromPathPoints(
            List.of(new Vec2d(0, 0), new Vec2d(10, 10)),
            new FlatTerrainSampler(64));

        int powered = 0;
        int vanilla = 0;
        int curvedVanilla = 0;
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record == null || !RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
                continue;
            }
            BlockSpec spec = BlockSpec.parse(record.newBlockId);
            String id = spec.blockId();
            if ("minecraft:powered_rail".equals(id)) {
                powered++;
            } else if ("minecraft:rail".equals(id)) {
                vanilla++;
                String shape = spec.property("shape");
                if (shape != null && shape.contains("_")
                        && !shape.startsWith("ascending")
                        && !shape.equals("north_south")
                        && !shape.equals("east_west")) {
                    curvedVanilla++;
                }
            }
        }
        assertTrue(powered + vanilla >= 8, "expected diagonal rails");
        assertTrue(vanilla > 0 || curvedVanilla > 0,
            "powered diagonal must fall back to vanilla rail on ortho corners");
    }

    private static Map<Long, String> railColumnMaterials(RoadGenerationResult result) {
        Map<Long, String> rails = new HashMap<>();
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record == null || !RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
                continue;
            }
            BlockPos pos = entry.getKey();
            BlockSpec spec = BlockSpec.parse(record.newBlockId);
            String shape = spec.property("shape");
            rails.put(BlockPos.asLong(pos.getX(), 0, pos.getZ()),
                spec.blockId() + "|" + (shape != null ? shape : ""));
        }
        return rails;
    }
}
