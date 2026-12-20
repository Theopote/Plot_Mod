package com.plot.plugin.earthwork;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.WorldViewBounds;
import com.plot.core.geometry.RegionGeometry;
import com.plot.plugin.earthwork.design.DesignSurfaceResolver;
import com.plot.plugin.earthwork.design.MultiPlaneSurfaceEvaluator;
import com.plot.plugin.earthwork.geometry.EarthworkCanvasScale;
import com.plot.plugin.earthwork.geometry.ZoneBoundarySlopeApplicator;
import com.plot.plugin.earthwork.grading.DesignTerrainCell;
import com.plot.plugin.earthwork.grading.DesignTerrainGrid;
import com.plot.plugin.earthwork.grading.ZoneOverlapAnalyzer;
import com.plot.plugin.earthwork.model.CompositionPolicy;
import com.plot.plugin.earthwork.model.DesignSurface;
import com.plot.plugin.earthwork.model.DesignSurfaceFacet;
import com.plot.plugin.earthwork.model.DesignSurfaceKind;
import com.plot.plugin.earthwork.model.EarthworkProject;
import com.plot.plugin.earthwork.model.EarthworkSite;
import com.plot.plugin.earthwork.model.EdgeTreatment;
import com.plot.plugin.earthwork.model.GradingRegion;
import com.plot.plugin.earthwork.model.GradingSurfaceMode;
import com.plot.plugin.earthwork.model.GradingZone;
import com.plot.plugin.earthwork.terrain.TerrainSnapshot;
import com.plot.plugin.earthwork.validation.EarthworkValidationReport;
import com.plot.plugin.earthwork.validation.EarthworkValidator;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static com.plot.plugin.earthwork.EarthworkTestFixtures.rectangleOutline;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 土方平衡插件全面审计修复回归测试：
 * 覆盖放坡坐标转换/坡脚求值/孔洞感知、重叠分析、多坡面未加载过滤、
 * 预检查全分区校验去重、Esc 取消状态反馈。
 */
class EarthworkPluginAuditRegressionTest {

    /** 带原点偏移的坐标服务（canvas -> world + (offsetX, offsetZ)），用于验证非恒等映射。 */
    private static ICoordinateService offsetCoordinates(double offsetX, double offsetZ) {
        return new ICoordinateService() {
            @Override
            public Vec2d canvasToMinecraftWorld(Vec2d canvasPos) {
                return new Vec2d(canvasPos.x + offsetX, canvasPos.y + offsetZ);
            }

            @Override
            public WorldViewBounds getMinecraftWorldViewBounds() {
                return new WorldViewBounds(-10000, 10000, -10000, 10000);
            }
        };
    }

    @Test
    void exteriorSlopeSamplesGroundInWorldCoordinatesUnderOffsetProjection() {
        double offsetX = 1000.0;
        double offsetZ = 2000.0;
        ICoordinateService coords = offsetCoordinates(offsetX, offsetZ);
        List<Vec2d> outline = rectangleOutline(0, 5, 0, 5);
        EarthworkCanvasScale scale = EarthworkCanvasScale.capture(coords, outline);

        GradingZone zone = new GradingZone("z1", outline);
        zone.getRegion().setAutoBalance(false);
        zone.getRegion().setManualTargetElevation(70);
        zone.getEdgeSettings().setDefaultTreatment(EdgeTreatment.CUT_FILL_SLOPE);
        zone.getEdgeSettings().setFillSlopePitchNumerator(1);
        zone.getEdgeSettings().setFillSlopePitchDenominator(1);
        zone.getEdgeSettings().setMaximumReachBlocks(8);

        // 在区外 x=6..12 构造陡坎：x=7 处地面已升到 70（形成日照截断），x=9 处又跌回 60
        DesignTerrainGrid grid = new DesignTerrainGrid();
        for (int cx = 0; cx <= 12; cx++) {
            for (int cz = 0; cz <= 5; cz++) {
                int wx = (int) (cx + offsetX);
                int wz = (int) (cz + offsetZ);
                int groundY = (cx == 7) ? 70 : 60;
                DesignTerrainCell cell = new DesignTerrainCell(wx, wz, new Vec2d(cx + 0.5, cz + 0.5), groundY, true);
                if (cx <= 5) {
                    cell.setTargetY(70);
                    cell.setZoneId("z1");
                }
                grid.put(wx, wz, cell);
            }
        }

        Map<String, DesignSurfaceResolver.ZoneTargetEvaluator> evaluators =
            Map.of("z1", cell -> 70);
        ZoneBoundarySlopeApplicator.apply(grid, List.of(zone), evaluators, scale);

        // x=9 (worldX=1009) 在 x=7 日照截断之后，正确采样世界坐标应保持原状 60，而不被继续填坡
        DesignTerrainCell beyondDaylight = grid.get(1009, 2002);
        assertNotNull(beyondDaylight);
        assertEquals(60, beyondDaylight.targetY(),
            "带偏移投影下沿程采样必须转换到世界坐标，日照截断后的格点应维持现状标高");
    }

    @Test
    void exteriorSlopeEvaluatesToeElevationAtBoundaryInsteadOfExtrapolatingExteriorCell() {
        List<Vec2d> outline = rectangleOutline(0, 5, 0, 5);
        EarthworkCanvasScale scale = EarthworkCanvasScale.capture(IdentityCoordinateService.INSTANCE, outline);

        GradingZone zone = new GradingZone("sloped", outline);
        zone.getRegion().setAutoBalance(false);
        zone.getEdgeSettings().setDefaultTreatment(EdgeTreatment.CUT_FILL_SLOPE);
        zone.getEdgeSettings().setFillSlopePitchNumerator(1);
        zone.getEdgeSettings().setFillSlopePitchDenominator(1);
        zone.getEdgeSettings().setMaximumReachBlocks(6);

        // 区内沿 +X 抬升：worldX=5 边界处为 65，但若错误外推到区外 worldX=8 则会变成 68
        DesignSurfaceResolver.ZoneTargetEvaluator slopedEval = cell -> 60 + cell.worldX();

        DesignTerrainGrid grid = new DesignTerrainGrid();
        for (int x = 0; x <= 10; x++) {
            for (int z = 0; z <= 5; z++) {
                DesignTerrainCell cell = new DesignTerrainCell(x, z, new Vec2d(x + 0.5, z + 0.5), 60, true);
                if (x <= 5) {
                    cell.setTargetY(slopedEval.evaluateAt(cell));
                    cell.setZoneId("sloped");
                }
                grid.put(x, z, cell);
            }
        }

        ZoneBoundarySlopeApplicator.apply(grid, List.of(zone), Map.of("sloped", slopedEval), scale);

        // 边界 x=5..6 处坡顶标高为 65（而非外推的 68），距边界 2.5 格（x=8）1:1 放坡后应 <= 63，绝不能 >= 65
        DesignTerrainCell exterior = grid.get(8, 2);
        assertNotNull(exterior);
        assertTrue(exterior.targetY() <= 63,
            "斜坡外侧放坡应从边界坡脚标高起坡，而不是把区内斜率外推到区外格点，实际=" + exterior.targetY());
    }

    @Test
    void zoneOverlapAnalyzerIgnoresZonePlacedInsideHoleAndRespectsPolicyWinnerName() {
        List<Vec2d> outerA = rectangleOutline(0, 19, 0, 19);
        List<Vec2d> holeA = rectangleOutline(5, 14, 5, 14);
        List<Vec2d> innerB = rectangleOutline(7, 12, 7, 12);

        GradingZone zoneA = new GradingZone("a", RegionGeometry.of(outerA, List.of(holeA)));
        zoneA.setName("ZoneA");
        GradingZone zoneB = new GradingZone("b", innerB);
        zoneB.setName("ZoneB");

        EarthworkSite siteWithHole = new EarthworkSite("site1");
        siteWithHole.addZone(zoneA);
        siteWithHole.addZone(zoneB);

        assertTrue(ZoneOverlapAnalyzer.findOverlaps(siteWithHole).isEmpty(),
            "位于另一分区孔洞内部的分区不应被误报为重叠");

        // 重叠场景验证 winnerZoneName(policy) 遵循合成策略
        GradingZone zSmall = new GradingZone("small", rectangleOutline(0, 5, 0, 5));
        zSmall.setName("SmallHigh");
        zSmall.setPriority(200);

        GradingZone zLarge = new GradingZone("large", rectangleOutline(0, 15, 0, 15));
        zLarge.setName("LargeLow");
        zLarge.setPriority(10);

        EarthworkSite overlapSite = new EarthworkSite("site2");
        overlapSite.addZone(zSmall);
        overlapSite.addZone(zLarge);

        List<ZoneOverlapAnalyzer.ZoneOverlap> overlaps = ZoneOverlapAnalyzer.findOverlaps(overlapSite);
        assertEquals(1, overlaps.size());
        CompositionPolicy largestWins = new CompositionPolicy();
        largestWins.setOverlapResolution(CompositionPolicy.OVERLAP_LARGEST_ZONE_WINS);
        assertEquals("LargeLow", overlaps.getFirst().winnerZoneName(largestWins));
        assertEquals("SmallHigh", overlaps.getFirst().winnerZoneName(CompositionPolicy.DEFAULT));
    }

    @Test
    void multiPlaneEvaluatorIgnoresUnloadedColumnsWhenFittingFacet() {
        List<Vec2d> outline = rectangleOutline(0, 5, 0, 5);
        GradingZone zone = new GradingZone("mp", outline);

        DesignSurface facetPlane = new DesignSurface();
        facetPlane.setKind(DesignSurfaceKind.LEVEL_PAD);
        facetPlane.setElevation(null); // 自动平衡 / 依赖已加载样本

        DesignSurfaceFacet facet = new DesignSurfaceFacet("f1", RegionGeometry.of(outline));
        facet.setPlane(facetPlane);
        DesignSurface multiSurface = new DesignSurface();
        multiSurface.setKind(DesignSurfaceKind.MULTI_PLANE);
        multiSurface.setFacets(List.of(facet));

        List<TerrainSnapshot.Column> columns = new ArrayList<>();
        for (int x = 0; x <= 5; x++) {
            for (int z = 0; z <= 5; z++) {
                boolean loaded = !(x == 0 && z == 0);
                int groundY = loaded ? 70 : -64;
                columns.add(new TerrainSnapshot.Column(new Vec2d(x + 0.5, z + 0.5), x, z, groundY, "", loaded));
            }
        }
        TerrainSnapshot terrain = TerrainSnapshot.forColumns(columns);

        DesignSurfaceResolver.ZoneTargetEvaluator evaluator =
            MultiPlaneSurfaceEvaluator.createEvaluator(zone, multiSurface, terrain, IdentityCoordinateService.INSTANCE);
        assertNotNull(evaluator);
        DesignTerrainCell probe = new DesignTerrainCell(2, 2, new Vec2d(2.5, 2.5), 70, true);
        assertEquals(70, evaluator.evaluateAt(probe),
            "未加载列的占位高程 (-64) 不应拉偏多坡面子面的拟合标高");
    }

    @Test
    void validatorChecksNonSelectedZonesAndDoesNotDuplicatePreviewRegionErrors() {
        EarthworkProject project = new EarthworkProject();
        EarthworkSite site = project.getActiveSite();

        GradingZone selectedZone = new GradingZone("r1", rectangleOutline(0, 10, 0, 10));
        GradingRegion selected = selectedZone.getRegion();
        selected.setName("Selected");
        selected.setAutoBalance(false);
        selected.setManualTargetElevation(null); // 缺失手动标高：应只报错一次，不重复上报
        site.addZone(selectedZone);

        GradingZone otherZone = new GradingZone("r2", rectangleOutline(20, 30, 0, 10));
        GradingRegion other = otherZone.getRegion();
        other.setName("Other");
        other.setAutoBalance(false);
        other.setManualTargetElevation(null); // 非选中分区也缺失手动标高
        other.setSurfaceMode(GradingSurfaceMode.THREE_POINT_PLANE);
        // 三点共线退化
        other.setThreePointControl(0, new Vec2d(20, 0), 64);
        other.setThreePointControl(1, new Vec2d(25, 0), 64);
        other.setThreePointControl(2, new Vec2d(30, 0), 64);
        site.addZone(otherZone);

        EarthworkValidationReport report = EarthworkValidator.analyzePrePreview(
            project, selected, null, null, IdentityCoordinateService.INSTANCE);

        long manualMissingCount = report.errors().stream()
            .filter(item -> "plugin.earthwork.validation.manual_elevation_missing".equals(item.messageKey()))
            .count();
        assertEquals(2, manualMissingCount,
            "选中分区与非选中分区应各报一次手动标高缺失（共 2 次，既不漏检也不重复）");

        boolean caughtOtherCollinear = report.errors().stream()
            .anyMatch(item -> "plugin.earthwork.validation.three_point_collinear".equals(item.messageKey()));
        assertTrue(caughtOtherCollinear, "预检查应捕获非当前选中分区的三点共线退化");
    }

    @Test
    void escapeShortcutListenerCancelsActivePickAndNotifiesStatus() {
        EarthworkRegionPickSession regionPick = new EarthworkRegionPickSession();
        EarthworkThreePointPickSession threePointPick = new EarthworkThreePointPickSession();
        EarthworkHolePickSession holePick = new EarthworkHolePickSession();
        AtomicReference<String> lastStatus = new AtomicReference<>("");

        EarthworkPickEscapeShortcutListener listener = new EarthworkPickEscapeShortcutListener(
            regionPick, threePointPick, holePick, lastStatus::set);

        threePointPick.begin(1);
        assertTrue(threePointPick.isActive());
        assertTrue(listener.onShortcutTriggered("escape"));
        assertFalse(threePointPick.isActive());
        assertFalse(lastStatus.get().isEmpty(), "Esc 取消三点拾取后应通知状态栏更新");

        lastStatus.set("");
        regionPick.begin();
        assertTrue(listener.onShortcutTriggered("escape"));
        assertFalse(regionPick.isActive());
        assertFalse(lastStatus.get().isEmpty(), "Esc 取消区域拾取后应通知状态栏更新");
    }
}
