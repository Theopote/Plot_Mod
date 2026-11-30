package com.plot.plugin.road;
import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.*;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadVoxelRasterizer;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Test;
class ScaleFillDebugTest {
  @Test void dump() {
    RoadSystemConfig config = new RoadSystemConfig("test");
    var identity = IdentityCoordinateService.INSTANCE;
    var far = com.plot.test.scale.ScaleInvarianceProjections.FAR;
    var terrain = new FlatTerrainSampler(65);
    RoadNetwork network = new RoadNetwork();
    RoadNode junction = network.createNode(new Vec2d(0, 0));
    network.createEdge(junction.getId(), network.createNode(new Vec2d(0, 10)).getId(), java.util.List.of(new Vec2d(0, 0), new Vec2d(0, 10)));
    network.createEdge(junction.getId(), network.createNode(new Vec2d(10, 0)).getId(), java.util.List.of(new Vec2d(0, 0), new Vec2d(10, 0)));
    network.createEdge(junction.getId(), network.createNode(new Vec2d(-10, 0)).getId(), java.util.List.of(new Vec2d(0, 0), new Vec2d(-10, 0)));
    var idB = new RoadJunctionGenerator(new RoadGenerator(config, identity, BlockProjectionHandler.getInstance())).generateJunction(junction, network, terrain);
    var farB = new RoadJunctionGenerator(new RoadGenerator(config, far, BlockProjectionHandler.getInstance())).generateJunction(junction, network, terrain);
    var idPos = RoadVoxelRasterizer.rasterize(idB.getSolids().primitives(), identity);
    var farPos = RoadVoxelRasterizer.rasterize(farB.getSolids().primitives(), far);
    System.out.println("BASE idPos="+idPos.size()+" farPos="+farPos.size()+" idMark="+idB.getSolids().count(RoadSolidLayer.MARKING)+" farMark="+farB.getSolids().count(RoadSolidLayer.MARKING)+" idAll="+idB.getSolids().primitives().size()+" farAll="+farB.getSolids().primitives().size());
  }
}
