package com.plot.plugin.road.solid;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization;

/**
 * 平面坐标 + 标高 + 层类型 + 材质（体素蓝图，不含 BlockPos）。
 */
public record RoadSolidPrimitive(
        Vec2d planPoint,
        int elevation,
        RoadSolidLayer layer,
        String materialId,
        int materialPriority,
        ClearancePurpose clearancePurpose,
        SurfaceOverlayAuthorization overlayAuthorization) {
    public RoadSolidPrimitive(Vec2d planPoint, int elevation, RoadSolidLayer layer, String materialId,
            int materialPriority, ClearancePurpose clearancePurpose) {
        this(planPoint, elevation, layer, materialId, materialPriority, clearancePurpose, null);
    }
    public RoadSolidPrimitive(Vec2d planPoint, int elevation, RoadSolidLayer layer) {
        this(planPoint, elevation, layer, null, RoadSolidMaterialPriority.DEFAULT, null);
    }

    public RoadSolidPrimitive(Vec2d planPoint, int elevation, RoadSolidLayer layer, String materialId) {
        this(planPoint, elevation, layer, materialId, RoadSolidMaterialPriority.DEFAULT, null);
    }

    public RoadSolidPrimitive(
            Vec2d planPoint,
            int elevation,
            RoadSolidLayer layer,
            String materialId,
            int materialPriority) {
        this(planPoint, elevation, layer, materialId, materialPriority, null);
    }

    public RoadSolidPrimitive {
        planPoint = planPoint != null ? planPoint : new Vec2d(0, 0);
    }

    /**
     * 无坐标变换时的去重键：同一层、同一画布 round 格、同一标高。
     * 生成路径应通过 {@link RoadSolidModel#setCoordinateService} 改用世界 BlockPos。
     */
    public String dedupKey() {
        return layer.name()
            + '@' + (int) Math.round(planPoint.x)
            + ',' + (int) Math.round(planPoint.y)
            + ',' + elevation;
    }
}
