package com.plot.plugin.road.tunnel;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.ui.TunnelSegmentPreviewScene;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TunnelAuditRegressionTest {

    @Test
    void horseshoeAndCircularNeverPlaceLiningOnRoadbedWhenSideClearanceIsZero() {
        for (TunnelShape shape : List.of(TunnelShape.HORSESHOE, TunnelShape.CIRCULAR, TunnelShape.ELLIPTICAL)) {
            TunnelCrossSectionMask mask = TunnelCrossSectionMask.build(shape, 7, 0, 5, 1, 64, false);
            for (int lateral = mask.roadMin(); lateral <= mask.roadMax(); lateral++) {
                assertEquals(TunnelCrossSectionMask.CellKind.AIR, mask.kindAt(lateral, 65),
                    shape + " 不应在路幅上方 1 格处放置衬砌: lateral=" + lateral);
                assertEquals(TunnelCrossSectionMask.CellKind.AIR, mask.kindAt(lateral, 66),
                    shape + " 不应在路幅上方 2 格处放置衬砌: lateral=" + lateral);
            }
        }
    }

    @Test
    void relativeElevationMaskCacheProducesIdenticalTranslatedResults() {
        TunnelCrossSectionMask m0 = TunnelCrossSectionMask.build(TunnelShape.ARCH, 7, 1, 6, 1, 0, false);
        TunnelCrossSectionMask m70 = TunnelCrossSectionMask.build(TunnelShape.ARCH, 7, 1, 6, 1, 70, false);
        assertEquals(m0.minY() + 70, m70.minY());
        assertEquals(m0.maxY() + 70, m70.maxY());
        assertEquals(m0.kindAt(0, 5), m70.kindAt(0, 75));
        assertEquals(m0.outerTopY(0) + 70, m70.outerTopY(0));
    }

    @Test
    void embeddedMountRejectsNonFullBlockLights() {
        assertFalse(TunnelLightMountRules.hasValidCrossSectionMount(
            "minecraft:lantern", TunnelLightMount.EMBEDDED, 0, 68, (l, y) -> true));
        assertFalse(TunnelLightMountRules.hasValidCrossSectionMount(
            "minecraft:wall_torch", TunnelLightMount.EMBEDDED, 3, 66, (l, y) -> true));
        assertTrue(TunnelLightMountRules.hasValidCrossSectionMount(
            "minecraft:sea_lantern", TunnelLightMount.EMBEDDED, 0, 68, (l, y) -> true));
    }

    @Test
    void invalidEnumStringsInStorageReturnNullInsteadOfThrowing() {
        assertNull(TunnelLightingMode.fromStored("UNKNOWN_MODE"));
        assertNull(TunnelLightMount.fromStored("UNKNOWN_MOUNT"));
    }

    @Test
    void resolveDoesNotMutateRoadStoredTunnelStyle() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        Road road = new Road("t1");
        TunnelStyle raw = new TunnelStyle();
        raw.setClearHeight(999);
        road.setTunnelStyle(raw);

        ResolvedTunnelStyle resolved = TunnelStyle.resolve(road, config);
        assertEquals(TunnelStyle.MAX_CLEAR_HEIGHT, resolved.clearHeight());
        assertEquals(999, road.getStoredTunnelStyle().getClearHeight(), "只读 resolve 不应原地修改原样式");
    }

    @Test
    void segmentPreviewRendersCustomLightsWhenLightingModeIsNoneAndRespectsLengthCap() {
        TunnelStyle style = new TunnelStyle();
        TunnelPresetCatalog.apply(TunnelPreset.URBAN_UNDERPASS, style);
        assertEquals(TunnelLightMount.EMBEDDED, style.getLightMount());
        assertEquals(TunnelPreset.URBAN_UNDERPASS, TunnelPresetCatalog.findMatching(style));

        // NONE 模式下自定义灯位也应出现在 3D 洞段预览中，且大间距不生成 69 切片
        style.setLightingMode(TunnelLightingMode.NONE);
        style.setLightSpacing(32);
        style.setAccentSpacing(32);
        style.setLightAnchors(List.of(
            new TunnelLightAnchor(0, 5, TunnelLightPlacementResolver.LightType.CEILING)));
        var voxels = TunnelSegmentPreviewScene.build(style, 5);
        assertFalse(voxels.isEmpty());
        boolean hasLight = voxels.stream().anyMatch(v -> "minecraft:sea_lantern".equals(v.block()));
        assertTrue(hasLight, "lightingMode=NONE 时的自定义灯位应在 3D 预览中可见");
        int maxZ = voxels.stream().mapToInt(v -> Math.abs(v.position().getZ())).max().orElse(0);
        assertTrue(maxZ <= 12, "3D 预览半长应限制在 12 格以内以防卡顿");
    }
}
