package com.plot.plugin.road.profile;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.station.RoadStationing;

import java.util.LinkedHashMap;
import java.util.Map;

/** 在 profile 采样网络上预组装 road-level 纵断面图数据。 */
public final class RoadProfileSamplingAssembler {

    private RoadProfileSamplingAssembler() {
    }

    public static Map<String, RoadProfileChartData> assembleAll(
            RoadNetwork profileNetwork,
            Map<String, RoadGenerationResult> edgeResults,
            RoadSystemConfig config) {
        return assembleAll(
            profileNetwork, edgeResults, config,
            com.plot.plugin.road.async.RoadPreviewCancellationToken.none());
    }

    /** APB09: 支持协作取消检查点的 road-level 纵断面图预组装。 */
    public static Map<String, RoadProfileChartData> assembleAll(
            RoadNetwork profileNetwork,
            Map<String, RoadGenerationResult> edgeResults,
            RoadSystemConfig config,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        Map<String, RoadProfileChartData> roadProfiles = new LinkedHashMap<>();
        if (profileNetwork == null || edgeResults == null || config == null || edgeResults.isEmpty()) {
            return roadProfiles;
        }
        for (Road road : profileNetwork.getRoads().values()) {
            cancel.throwIfCancelled();
            long t0 = com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.start();
            boolean stationable = RoadStationing.isStationable(profileNetwork, road);
            t0 = com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.record("profile_01_is_stationable", t0);
            if (!stationable) {
                continue;
            }
            RoadProfileChartAssembler.assemble(profileNetwork, road, config, edgeResults)
                .ifPresent(chart -> roadProfiles.put(road.getId(), chart));
            com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.record("profile_02_chart_assemble", t0);
        }
        return roadProfiles;
    }
}
