package com.plot.plugin.earthwork.voxel;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.earthwork.geometry.EarthworkCanvasScale;
import com.plot.plugin.earthwork.geometry.ZoneBoundaryRetainingEdgeAdapter;
import com.plot.plugin.earthwork.grading.DesignTerrainCell;
import com.plot.plugin.earthwork.grading.DesignTerrainGrid;
import com.plot.plugin.earthwork.model.EarthworkSite;
import com.plot.plugin.earthwork.model.RetainingEdge;
import com.plot.plugin.earthwork.pipeline.EarthworkGenerationResult;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 挡土墙生成器审计回归测试：验证手动挡土墙保留用户标高、虚拟边界零高差不生成冗余墙。
 */
class RetainingWallGeneratorAuditTest {

    @Test
    void manualEdgeKeepsExplicitElevationsAndVirtualEdgeSkipsZeroElevationStep() {
        EarthworkSite site = new EarthworkSite("s1");
        List<Vec2d> boundary = List.of(
            new Vec2d(0, 0), new Vec2d(6, 0), new Vec2d(6, 6), new Vec2d(0, 6));
        site.setSiteBoundary(boundary);
        EarthworkCanvasScale scale = EarthworkCanvasScale.capture(IdentityCoordinateService.INSTANCE, boundary);

        // 零高差网格（所有格 existingGroundY == targetY == 64）
        DesignTerrainGrid flatGrid = new DesignTerrainGrid();
        for (int x = 0; x <= 5; x++) {
            for (int z = 0; z <= 5; z++) {
                DesignTerrainCell cell = new DesignTerrainCell(x, z, new Vec2d(x + 0.5, z + 0.5), 64, true);
                cell.setTargetY(64);
                cell.setZoneId("z1");
                flatGrid.put(x, z, cell);
            }
        }

        // 1. 手动挡土墙明确指定 60..66：即使 grid 为零高差也不应被覆盖
        RetainingEdge manualEdge = new RetainingEdge("manual-1");
        manualEdge.setPolyline(List.of(new Vec2d(1.5, 1.5), new Vec2d(3.5, 1.5)));
        manualEdge.setBottomElevation(60);
        manualEdge.setTopElevation(66);
        manualEdge.setWallMaterial("minecraft:stone_bricks");

        EarthworkGenerationResult manualResult = new EarthworkGenerationResult();
        Map<Long, RetainingWallGenerator.ColumnPlan> manualPlans = new HashMap<>();
        RetainingWallGenerator.generateWall(
            manualEdge, site, null, IdentityCoordinateService.INSTANCE, manualResult, manualPlans, flatGrid, scale);

        // x=1,2,3 共 3 列，每列 y=60..66 共 7 层 = 21 方块
        assertEquals(21, manualResult.placementRecords.size(),
            "手动挡土墙应严格按用户指定的 60..66 标高范围生成，不被 grid 覆盖");
        assertTrue(manualResult.placementRecords.containsKey(new BlockPos(2, 60, 1)));
        assertTrue(manualResult.placementRecords.containsKey(new BlockPos(2, 66, 1)));

        // 2. 虚拟分区边界挡土墙在零高差格点上应跳过，不铺 1 格高的多余墙
        RetainingEdge virtualZeroStep = new RetainingEdge(
            ZoneBoundaryRetainingEdgeAdapter.VIRTUAL_ID_PREFIX + "z1:0");
        virtualZeroStep.setPolyline(List.of(new Vec2d(1.5, 4.5), new Vec2d(3.5, 4.5)));
        virtualZeroStep.setBottomElevation(64);
        virtualZeroStep.setTopElevation(64);
        virtualZeroStep.setWallMaterial("minecraft:stone_bricks");

        EarthworkGenerationResult virtualResult = new EarthworkGenerationResult();
        Map<Long, RetainingWallGenerator.ColumnPlan> virtualPlans = new HashMap<>();
        RetainingWallGenerator.generateWall(
            virtualZeroStep, site, null, IdentityCoordinateService.INSTANCE, virtualResult, virtualPlans, flatGrid, scale);

        assertTrue(virtualResult.placementRecords.isEmpty(),
            "虚拟分区边界挡土墙在 existingGroundY == targetY 零高差处不应生成 1 格多余墙");
    }
}
