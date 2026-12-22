package com.plot.plugin.road;

import com.plot.plugin.road.pipeline.EdgeGenerationResult;

/** Keep the network evidence and aggregate tied to the exact same edge generation. */
public final class BridgePreviewFixture {
    private BridgePreviewFixture() {}

    public static RoadNetworkGenerator.NetworkGenerationResult single(String id, EdgeGenerationResult outcome) {
        var generated = new RoadNetworkGenerator.NetworkGenerationResult();
        generated.recordEdgeOutcome(id, outcome);
        return generated;
    }
}
