package com.plot.plugin.road.pipeline.corridor;

import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;

/** Resolves the actual carriageway base of an intact, owned median stack. */
public final class MedianSupport {
    private MedianSupport() {
    }

    public static BlockPos pavementBelow(RoadGenerationResult result, ExpectedRoadSurface median) {
        BlockPos pos = median.position();
        while (true) {
            var design = result.expectedRoadSurfaces.get(pos);
            var actual = result.placementRecords.get(pos);
            var layer = result.placementLayers.get(pos);
            if (design == null || actual == null || !design.roadId().equals(median.roadId())
                    || RoadPavementSupportMaterials.isNonLoadBearingId(actual.newBlockId)) {
                return null;
            }
            if (design.layer() == RoadSolidLayer.MEDIAN) {
                // Intact median stack requires matching layer AND designed material on every course.
                if (layer != RoadSolidLayer.MEDIAN
                        || !design.materialId().equals(actual.newBlockId)) {
                    return null;
                }
                pos = pos.down();
                continue;
            }
            if (design.layer() != RoadSolidLayer.ROAD) {
                return null;
            }
            return (layer == RoadSolidLayer.ROAD && design.materialId().equals(actual.newBlockId)
                || FinalPlacementAcceptanceValidator.isAuthorizedSurfaceOverlay(
                    result, pos, layer, design.layer(), actual.newBlockId)) ? pos : null;
        }
    }
}
