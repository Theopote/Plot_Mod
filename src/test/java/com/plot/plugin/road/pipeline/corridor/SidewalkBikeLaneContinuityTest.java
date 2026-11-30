package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.JunctionGeometryResult;
import com.plot.plugin.road.JunctionPreviewGeometry;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.alignment.RoadJunctionCenterlineResolver;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadLoopSeam;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.overlay.JunctionFilletArcSampler;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidLayerPriority;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.5.3.2-A — sidewalk / bike lane geometry, ownership and continuity (SB01–SB05).
 */
class SidewalkBikeLaneContinuityTest {

    @Test
    void roadPriorityStrictlyBeatsBikeLane() {
        assertTrue(RoadSolidLayerPriority.of(RoadSolidLayer.ROAD)
            > RoadSolidLayerPriority.of(RoadSolidLayer.BIKE_LANE));
        assertTrue(RoadSolidLayerPriority.of(RoadSolidLayer.BIKE_LANE)
            > RoadSolidLayerPriority.of(RoadSolidLayer.SIDEWALK));
    }

    /** SB01: mask must keep ROAD when bike tries to last-write the same column. */
    @Test
    void surfaceMaskKeepsCarriagewayWhenBikeWritesSameColumn() {
        RoadSurfaceMask mask = new RoadSurfaceMask();
        ColumnKey key = new ColumnKey(10, 0);
        mask.put(key, new SurfaceCell(new Vec2d(10, 0), 64, RoadSolidLayer.ROAD, "minecraft:stone"));
        mask.put(key, new SurfaceCell(new Vec2d(10, 0), 64, RoadSolidLayer.BIKE_LANE, "minecraft:blue_concrete"));
        SurfaceCell cell = mask.get(key);
        assertNotNull(cell);
        assertEquals(RoadSolidLayer.ROAD, cell.layer());
        assertEquals("minecraft:stone", cell.materialId());
    }

    /** SB01 / SBA06: sharp U-bend — bike must not replace expected carriageway footprint columns. */
    @Test
    void sharpBendBikeLaneDoesNotOverwriteCarriageway() {
        RoadGenerationResult result = generatePolyline(List.of(
            new Vec2d(0, 0), new Vec2d(30, 0), new Vec2d(30, 4), new Vec2d(0, 4)),
            fullBands(false), false);
        Map<BlockPos, String> road = materialByPosition(result, RoadSolidLayer.ROAD);
        Map<BlockPos, String> bike = materialByPosition(result, RoadSolidLayer.BIKE_LANE);
        assertFalse(road.isEmpty(), "carriageway must exist");
        assertFalse(bike.isEmpty(), "bike lane must exist outside carriageway");
        for (BlockPos bikePos : bike.keySet()) {
            assertFalse(road.containsKey(bikePos),
                "bike must not share BlockPos with ROAD: " + bikePos);
        }
        // Expected lower-arm carriageway footprint (even width 6 → z in [-2,3] around centerline z=0).
        for (int x = 8; x <= 22; x++) {
            for (int z = -2; z <= 2; z++) {
                assertEquals("minecraft:smooth_stone", roadMaterialAt(result, x, z),
                    "expected carriageway column must stay ROAD at " + x + "," + z);
                assertFalse(hasLayerAt(result, x, z, RoadSolidLayer.BIKE_LANE),
                    "bike must not claim expected carriageway at " + x + "," + z);
            }
        }
    }

    /**
     * SBB01: roadCore beyond hard edge must NOT inherit inferred sidewalk merely because R&gt;0.
     */
    @Test
    void roadCoreDoesNotInferOuterBandFromCornerRadiusAlone() {
        RoadSystemConfig config = baseConfig();
        CrossroadsFixture fx = crossroadsWithSidewalk(config, 8.0);
        JunctionGeometryResult geometry = JunctionPreviewGeometry.fromNode(
            fx.network(), config, fx.junction(), null);
        JunctionWorldFootprint footprint = JunctionWorldFootprint.from(
            geometry, IdentityCoordinateService.INSTANCE);
        assertFalse(footprint.roadCore().isEmpty(), "precondition: roadCore exists");

        JunctionBandContext.GenerationHints hints = JunctionBandContext.GenerationHints.fromFillets(
            JunctionCrossSectionFill.filletBeyondHardSlackBlocks(
                fx.network(), fx.junction().getId(), config),
            1.0,
            geometry.fillets(),
            null,
            null);
        var centerlines = RoadJunctionCenterlineResolver.forNetwork(fx.network());

        ColumnKey coreCol = footprint.roadCore().stream()
            .filter(c -> !footprint.filletAdditions().contains(c)
                && !footprint.seamTransition().contains(c))
            .findFirst()
            .orElse(null);
        assertNotNull(coreCol, "precondition: exclusive roadCore column exists");
        Vec2d corePoint = new Vec2d(coreCol.worldX(), coreCol.worldZ());
        JunctionBandContext ctx = JunctionBandContext.forColumn(
            footprint, coreCol, corePoint, hints);
        assertFalse(ctx.allowInferredOuter(),
            "roadCore must not enable beyond-hard outer inference");

        // Same geometric sample with fillet inference forced ON would invent sidewalk;
        // with roadCore context it must stay plaza ROAD when beyond real hard bands.
        Vec2d beyondHard = new Vec2d(18, 9);
        RoadSolidLayer withNone = JunctionCrossSectionFill.resolveSurfaceLayer(
            beyondHard, fx.junction().getId(), fx.edges(),
            fx.network(), config, 1.0, centerlines, JunctionBandContext.NONE);
        assertEquals(RoadSolidLayer.ROAD, withNone,
            "without fillet zone, beyond-hard must not invent sidewalk");
        JunctionBandContext forcedFillet = new JunctionBandContext(
            true, hints.filletSlackBlocks(),
            Set.copyOf(fx.edges().stream().map(RoadEdge::getId).toList()));
        RoadSolidLayer inferred = JunctionCrossSectionFill.resolveSurfaceLayer(
            beyondHard, fx.junction().getId(), fx.edges(),
            fx.network(), config, 1.0, centerlines, forcedFillet);
        assertEquals(RoadSolidLayer.SIDEWALK, inferred,
            "precondition: beyond-hard sample is in outermost-band reach when inference allowed");
    }

    /**
     * SBC03: far tangent-ray past an interior vertex must not steal a competing sidewalk.
     * (ROAD alone is ambiguous — real carriageway and plaza fallback both return ROAD.)
     */
    @Test
    void interiorVertexProjectionRejectsFarTangentRayCarriagewayClaim() {
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode c = network.createNode(new Vec2d(30, 30));
        Road bentRoad = network.createRoad("bent");
        bentRoad.setDesignEntryNodeId(a.getId());
        applyBands(bentRoad, 6, 1, 0, 3);
        RoadEdge bent = network.createEdge(
            a.getId(), c.getId(),
            List.of(new Vec2d(0, 0), new Vec2d(30, 0), new Vec2d(30, 30)), bentRoad.getId());

        // Competitor: horizontal at y=-6 so (40,-1) sits in its real SIDEWALK lateral.
        RoadNode west = network.createNode(new Vec2d(0, -6));
        RoadNode east = network.createNode(new Vec2d(60, -6));
        Road competitorRoad = network.createRoad("competitor");
        competitorRoad.setDesignEntryNodeId(west.getId());
        applyBands(competitorRoad, 6, 1, 0, 3);
        RoadEdge competitor = network.createEdge(
            west.getId(), east.getId(),
            List.of(west.getPosition(), east.getPosition()), competitorRoad.getId());

        Vec2d farRay = new Vec2d(40, -1);
        var lines = rawCenterlines();
        RoadSolidLayer layer = JunctionCrossSectionFill.resolveSurfaceLayer(
            farRay, a.getId(), List.of(bent, competitor),
            network, config, 1.0, lines);
        assertEquals(RoadSolidLayer.SIDEWALK, layer,
            "after vertex envelope fix, competitor sidewalk must win over bent tangent-ray ROAD claim");
    }

    /**
     * SBA03 / SBB04: fillet gore mid-arc keeps SIDEWALK only inside fillet responsibility,
     * with 4-neighbour connectivity along each fillet arc.
     */
    @Test
    void filletGoreKeepsSidewalkContinuityBeyondHardEdge() {
        RoadSystemConfig config = baseConfig();
        CrossroadsFixture fx = crossroadsWithSidewalk(config, 6.0);

        JunctionGeometryResult geometry = JunctionPreviewGeometry.fromNode(
            fx.network(), config, fx.junction(), null);
        assertFalse(geometry.fillets().isEmpty(), "precondition: fillets exist");
        JunctionWorldFootprint footprint = JunctionWorldFootprint.from(
            geometry, IdentityCoordinateService.INSTANCE);
        assertFalse(footprint.filletAdditions().isEmpty(), "precondition: fillet additions exist");

        JunctionBandContext.GenerationHints hints = JunctionBandContext.GenerationHints.fromFillets(
            JunctionCrossSectionFill.filletBeyondHardSlackBlocks(
                fx.network(), fx.junction().getId(), config),
            1.0,
            geometry.fillets(),
            null,
            null);
        var centerlines = RoadJunctionCenterlineResolver.forNetwork(fx.network());

        int sidewalkHits = 0;
        for (List<Vec2d> arc : JunctionFilletArcSampler.sampleArcs(geometry, 16)) {
            for (int i = 1; i < arc.size() - 1; i++) {
                Vec2d onArc = arc.get(i);
                Vec2d towardCenter = fx.junction().getPosition().subtract(onArc);
                if (towardCenter.lengthSquared() < 1e-12) {
                    continue;
                }
                Vec2d sample = onArc.add(towardCenter.normalize().multiply(0.6));
                ColumnKey key = new ColumnKey(
                    (int) Math.round(sample.x), (int) Math.round(sample.y));
                JunctionBandContext ctx = JunctionBandContext.forColumn(
                    footprint, key, sample, hints);
                if (!ctx.allowInferredOuter()) {
                    continue;
                }
                RoadSolidLayer layer = JunctionCrossSectionFill.resolveSurfaceLayer(
                    sample, fx.junction().getId(), fx.edges(),
                    fx.network(), config, 1.0, centerlines, ctx);
                assertEquals(RoadSolidLayer.SIDEWALK, layer,
                    "fillet gore sample must stay SIDEWALK, got " + layer + " at " + sample);
                sidewalkHits++;
            }
        }
        assertTrue(sidewalkHits >= 4, "must sample several fillet mid-arc sidewalk cells");

        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var preview = new RoadNetworkGenerator(generator)
            .generatePreview(fx.network(), new FlatTerrainSampler(64));
        assertNotNull(preview);
        RoadGenerationResult aggregate = preview.aggregate();
        assertFilletSidewalkConnectivity(aggregate, footprint, geometry, fx.junction().getPosition());
    }

    /**
     * SBA04 / SBB03: near-vertex outer sample keeps SIDEWALK under reverse storage
     * without relying on an unlimited interior-vertex overhang waiver.
     */
    @Test
    void sameEdgeVertexProjectionTieKeepsOuterBandUnderReverseStorage() {
        RoadSystemConfig config = baseConfig();
        List<Vec2d> design = List.of(new Vec2d(0, 0), new Vec2d(30, 0), new Vec2d(30, 30));
        // Pure lateral from the bend vertex onto the incoming arm (overhang 0 on AB).
        Vec2d outerCorner = new Vec2d(30, -5);

        BentEdge forward = bentEdge(design, false);
        BentEdge reverse = bentEdge(design, true);

        var lines = rawCenterlines();
        RoadSolidLayer forwardLayer = JunctionCrossSectionFill.resolveSurfaceLayer(
            outerCorner, forward.start().getId(), List.of(forward.edge()),
            forward.network(), config, 1.0, lines);
        RoadSolidLayer reverseLayer = JunctionCrossSectionFill.resolveSurfaceLayer(
            outerCorner, reverse.start().getId(), List.of(reverse.edge()),
            reverse.network(), config, 1.0, lines);
        assertEquals(forwardLayer, reverseLayer,
            "vertex-tangent tie must not flip outer-band layer under reverse storage");
        assertEquals(RoadSolidLayer.SIDEWALK, forwardLayer,
            "near-vertex outer sample should resolve to SIDEWALK");
    }

    /** SBC02: equal-|along| vertex tie stays identical under reverse storage. */
    @Test
    void equalAlongVertexTieIsStorageDirectionIndependent() {
        RoadSystemConfig config = baseConfig();
        // Point on the angle bisector of a 90° bend → equal |along| for both tangents.
        List<Vec2d> design = List.of(new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(20, 20));
        Vec2d bisector = new Vec2d(20 + 2, -2);
        BentEdge forward = bentEdge(design, false);
        BentEdge reverse = bentEdge(design, true);
        var lines = rawCenterlines();
        RoadSolidLayer fwd = JunctionCrossSectionFill.resolveSurfaceLayer(
            bisector, forward.start().getId(), List.of(forward.edge()),
            forward.network(), config, 1.0, lines);
        RoadSolidLayer rev = JunctionCrossSectionFill.resolveSurfaceLayer(
            bisector, reverse.start().getId(), List.of(reverse.edge()),
            reverse.network(), config, 1.0, lines);
        assertEquals(fwd, rev, "equal-|along| vertex tie must not flip under reverse storage");
    }

    /** SBC05: unequal-width 4-arm crossroads keep ROAD priority and fillet sidewalk. */
    @Test
    void unequalFourArmCrossroadsKeepsRoadAndFilletSidewalk() {
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(5.0);
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode west = network.createNode(new Vec2d(-40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));
        RoadNode south = network.createNode(new Vec2d(0, -40));
        Road wide = network.createRoad("wide");
        applyBands(wide, 10, 1, 2, 3);
        wide.setDesignEntryNodeId(junction.getId());
        Road narrow = network.createRoad("narrow");
        applyBands(narrow, 6, 1, 0, 2);
        narrow.setDesignEntryNodeId(junction.getId());
        network.createEdge(junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), wide.getId());
        network.createEdge(junction.getId(), west.getId(),
            List.of(junction.getPosition(), west.getPosition()), wide.getId());
        network.createEdge(junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), narrow.getId());
        network.createEdge(junction.getId(), south.getId(),
            List.of(junction.getPosition(), south.getPosition()), narrow.getId());

        var preview = new RoadNetworkGenerator(new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()))
            .generatePreview(network, new FlatTerrainSampler(64));
        assertNotNull(preview);
        RoadGenerationResult aggregate = preview.aggregate();
        boolean narrowRoad = aggregate.placementLayers.entrySet().stream().anyMatch(e -> {
            BlockPos p = e.getKey();
            return e.getValue() == RoadSolidLayer.ROAD
                && Math.abs(p.getX()) <= 1
                && p.getZ() >= 10 && p.getZ() <= 18
                && !"minecraft:air".equals(aggregate.placementRecords.get(p).newBlockId);
        });
        assertTrue(narrowRoad, "narrow arm mid-line must keep ROAD");
        boolean outerOverRoad = aggregate.placementLayers.entrySet().stream().anyMatch(e -> {
            BlockPos p = e.getKey();
            return (e.getValue() == RoadSolidLayer.SIDEWALK || e.getValue() == RoadSolidLayer.BIKE_LANE)
                && Math.abs(p.getX()) <= 1
                && p.getZ() >= 10 && p.getZ() <= 18
                && !"minecraft:air".equals(aggregate.placementRecords.get(p).newBlockId);
        });
        assertFalse(outerOverRoad, "outer bands must not overwrite narrow mid-line ROAD");
        assertFalse(materialByPosition(aggregate, RoadSolidLayer.SIDEWALK).isEmpty(),
            "unequal crossroads must still stamp sidewalk");
        JunctionGeometryResult geometry = JunctionPreviewGeometry.fromNode(
            network, config, junction, null);
        assertFalse(geometry.fillets().isEmpty(), "unequal crossroads should produce fillets");
    }

    /** SBC05: T-junction sidewalk connects without inventing sidewalk on the stem tip. */
    @Test
    void teeJunctionSidewalkConnectsWithoutInventingStemTip() {
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(4.0);
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode west = network.createNode(new Vec2d(-40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));
        Road bar = network.createRoad("bar");
        applyBands(bar, 6, 1, 0, 3);
        bar.setDesignEntryNodeId(junction.getId());
        Road stem = network.createRoad("stem");
        applyBands(stem, 6, 1, 0, 0);
        stem.setIncludeSidewalk(false);
        stem.setDesignEntryNodeId(junction.getId());
        network.createEdge(junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), bar.getId());
        network.createEdge(junction.getId(), west.getId(),
            List.of(junction.getPosition(), west.getPosition()), bar.getId());
        network.createEdge(junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), stem.getId());

        var preview = new RoadNetworkGenerator(new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()))
            .generatePreview(network, new FlatTerrainSampler(64));
        assertNotNull(preview);
        RoadGenerationResult aggregate = preview.aggregate();
        assertFalse(materialByPosition(aggregate, RoadSolidLayer.SIDEWALK).isEmpty(),
            "T-junction bar must stamp sidewalk");
        assertEquals(RoadSolidLayer.ROAD,
            aggregate.placementLayers.entrySet().stream()
                .filter(e -> e.getKey().getX() == 0 && e.getKey().getZ() == 16
                    && e.getKey().getY() == 64
                    && !"minecraft:air".equals(
                        aggregate.placementRecords.get(e.getKey()).newBlockId))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null),
            "stem without sidewalk must keep ROAD mid-arm");
    }

    /** SBC05: true 45° skew crossroads (not a rotated orthogonal pair). */
    @Test
    void skew45CrossroadsOuterBandsRespectCarriageway() {
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(4.0);
        double s = Math.sin(Math.PI / 4.0);
        RoadNode a = network.createNode(new Vec2d(40, 0));
        RoadNode b = network.createNode(new Vec2d(-40, 0));
        RoadNode c = network.createNode(new Vec2d(40 * s, 40 * s));
        RoadNode d = network.createNode(new Vec2d(-40 * s, -40 * s));
        Road primary = network.createRoad("primary");
        applyBands(primary, 8, 1, 1, 2);
        primary.setDesignEntryNodeId(junction.getId());
        Road skew = network.createRoad("skew");
        applyBands(skew, 6, 1, 2, 2);
        skew.setDesignEntryNodeId(junction.getId());
        network.createEdge(junction.getId(), a.getId(),
            List.of(junction.getPosition(), a.getPosition()), primary.getId());
        network.createEdge(junction.getId(), b.getId(),
            List.of(junction.getPosition(), b.getPosition()), primary.getId());
        network.createEdge(junction.getId(), c.getId(),
            List.of(junction.getPosition(), c.getPosition()), skew.getId());
        network.createEdge(junction.getId(), d.getId(),
            List.of(junction.getPosition(), d.getPosition()), skew.getId());

        var preview = new RoadNetworkGenerator(new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()))
            .generatePreview(network, new FlatTerrainSampler(64));
        assertNotNull(preview);
        RoadGenerationResult aggregate = preview.aggregate();
        assertFalse(materialByPosition(aggregate, RoadSolidLayer.SIDEWALK).isEmpty());
        assertFalse(materialByPosition(aggregate, RoadSolidLayer.BIKE_LANE).isEmpty());
        assertTrue(hasLayerAtY(aggregate, 16, 64, 0, RoadSolidLayer.ROAD),
            "primary arm mid carriageway must stay ROAD on 45° skew crossroads");
        assertFalse(hasLayerAtY(aggregate, 16, 64, 0, RoadSolidLayer.BIKE_LANE));
        assertFalse(hasLayerAtY(aggregate, 16, 64, 0, RoadSolidLayer.SIDEWALK));
    }

    /** SB02: generated even-width columns match signed lateral map. */
    @Test
    void evenWidthStraightPlacesDistinctOuterBandMaterials() {
        RoadGenerationResult result = generatePolyline(
            List.of(new Vec2d(0, 0), new Vec2d(40, 0)), fullBands(false), false);
        assertEquals("minecraft:smooth_stone", layerMaterialAt(result, 20, 0, RoadSolidLayer.ROAD));
        assertEquals("minecraft:andesite", layerMaterialAt(result, 20, -3, RoadSolidLayer.SHOULDER));
        assertEquals("minecraft:andesite", layerMaterialAt(result, 20, 4, RoadSolidLayer.SHOULDER));
        assertEquals("minecraft:blue_concrete", layerMaterialAt(result, 20, -5, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:blue_concrete", layerMaterialAt(result, 20, 6, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:stone_bricks", layerMaterialAt(result, 20, -8, RoadSolidLayer.SIDEWALK));
        assertEquals("minecraft:stone_bricks", layerMaterialAt(result, 20, 9, RoadSolidLayer.SIDEWALK));
    }

    /** SB02 / reverse storage: same BlockPos→layer/material map. */
    @Test
    void reverseStorageKeepsOuterBandMaterialMap() {
        List<Vec2d> design = List.of(new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(28, 8), new Vec2d(40, 8));
        RoadGenerationResult forward = generatePolyline(design, fullBands(false), false);
        RoadGenerationResult reverse = generatePolyline(design, fullBands(false), true);
        assertEquals(materialByPosition(forward, RoadSolidLayer.ROAD),
            materialByPosition(reverse, RoadSolidLayer.ROAD));
        assertEquals(materialByPosition(forward, RoadSolidLayer.BIKE_LANE),
            materialByPosition(reverse, RoadSolidLayer.BIKE_LANE));
        assertEquals(materialByPosition(forward, RoadSolidLayer.SIDEWALK),
            materialByPosition(reverse, RoadSolidLayer.SIDEWALK));
        assertEquals(materialByPosition(forward, RoadSolidLayer.SHOULDER),
            materialByPosition(reverse, RoadSolidLayer.SHOULDER));
    }

    /** SB03: disabled bike/sidewalk leave no placements of those layers. */
    @Test
    void disabledOuterBandsProduceNoPlacements() {
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setWidth(6);
        section.getShoulder().setEnabled(true);
        section.getShoulder().setWidth(1);
        section.getBikeLane().setEnabled(false);
        section.getSidewalk().setEnabled(false);
        RoadGenerationResult result = generatePolyline(
            List.of(new Vec2d(0, 0), new Vec2d(30, 0)), section, false);
        assertTrue(materialByPosition(result, RoadSolidLayer.BIKE_LANE).isEmpty());
        assertTrue(materialByPosition(result, RoadSolidLayer.SIDEWALK).isEmpty());
        assertFalse(materialByPosition(result, RoadSolidLayer.SHOULDER).isEmpty());
    }

    /**
     * SB04: unequal crossroads — sidewalk of wide road must not claim narrow ROAD columns;
     * both roads keep sidewalk materials where they own the outer band.
     */
    @Test
    void unequalCrossroadsOuterBandsRespectCarriagewayPriority() {
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(4.0);
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));
        Road wide = network.createRoad("wide");
        applyBands(wide, 10, 1, 2, 3);
        wide.setDesignEntryNodeId(junction.getId());
        Road narrow = network.createRoad("narrow");
        applyBands(narrow, 6, 1, 0, 2);
        narrow.setDesignEntryNodeId(junction.getId());
        RoadEdge wideEdge = network.createEdge(
            junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), wide.getId());
        RoadEdge narrowEdge = network.createEdge(
            junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), narrow.getId());

        var centerlines = RoadJunctionCenterlineResolver.forNetwork(network);
        // Near narrow centerline inside its carriageway → ROAD even when wide sidewalk is closer in plan.
        Vec2d onNarrowRoad = new Vec2d(1.0, 12.0);
        assertEquals(RoadSolidLayer.ROAD,
            JunctionCrossSectionFill.resolveSurfaceLayer(
                onNarrowRoad, junction.getId(), List.of(wideEdge, narrowEdge),
                network, config, 1.0, centerlines));

        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var preview = new RoadNetworkGenerator(generator)
            .generatePreview(network, new FlatTerrainSampler(64));
        assertNotNull(preview);
        RoadGenerationResult aggregate = preview.aggregate();
        assertFalse(materialByPosition(aggregate, RoadSolidLayer.SIDEWALK).isEmpty(),
            "junction network must stamp sidewalk");
        // Carriageway columns must not be sidewalk/bike at mid-approach of each arm.
        assertEquals(RoadSolidLayer.ROAD, aggregate.placementLayers.entrySet().stream()
            .filter(e -> e.getKey().getX() == 20 && Math.abs(e.getKey().getZ()) <= 1
                && !"minecraft:air".equals(aggregate.placementRecords.get(e.getKey()).newBlockId))
            .map(Map.Entry::getValue)
            .findFirst()
            .orElse(null));
        assertEquals(RoadSolidLayer.ROAD, aggregate.placementLayers.entrySet().stream()
            .filter(e -> e.getKey().getZ() == 20 && Math.abs(e.getKey().getX()) <= 1
                && !"minecraft:air".equals(aggregate.placementRecords.get(e.getKey()).newBlockId))
            .map(Map.Entry::getValue)
            .findFirst()
            .orElse(null));
    }

    /** SB04: diagonal unequal crossroads must still respect carriageway ownership (ROAD beats bike/sidewalk). */
    @Test
    void diagonalUnequalCrossroadsOuterBandsRespectCarriagewayPriority() {
        double radians = Math.toRadians(30.0);
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();

        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(4.0);

        RoadNode east = network.createNode(rotate(new Vec2d(40, 0), radians));
        RoadNode west = network.createNode(rotate(new Vec2d(-40, 0), radians));
        RoadNode north = network.createNode(rotate(new Vec2d(0, 40), radians));
        RoadNode south = network.createNode(rotate(new Vec2d(0, -40), radians));

        Road wide = network.createRoad("wide-diag");
        applyBands(wide, 10, 1, 2, 3);
        wide.setDesignEntryNodeId(junction.getId());
        Road narrow = network.createRoad("narrow-diag");
        applyBands(narrow, 6, 1, 0, 2);
        narrow.setDesignEntryNodeId(junction.getId());

        RoadEdge wideEdge = network.createEdge(
            junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), wide.getId());
        RoadEdge narrowEdge = network.createEdge(
            junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), narrow.getId());

        var centerlines = RoadJunctionCenterlineResolver.forNetwork(network);
        // Axis-aligned sample point (1,12) inside the narrow arm: rotate it with the whole network.
        Vec2d onNarrowRoad = rotate(new Vec2d(1.0, 12.0), radians);
        assertEquals(RoadSolidLayer.ROAD,
            JunctionCrossSectionFill.resolveSurfaceLayer(
                onNarrowRoad, junction.getId(), List.of(wideEdge, narrowEdge),
                network, config, 1.0, centerlines));

        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var preview = new RoadNetworkGenerator(generator)
            .generatePreview(network, new FlatTerrainSampler(64));
        assertNotNull(preview);
        RoadGenerationResult aggregate = preview.aggregate();

        assertFalse(materialByPosition(aggregate, RoadSolidLayer.BIKE_LANE).isEmpty(),
            "diagonal junction must stamp some bike lane");
        assertFalse(materialByPosition(aggregate, RoadSolidLayer.SIDEWALK).isEmpty(),
            "diagonal junction must stamp some sidewalk");

        int x = (int) Math.round(onNarrowRoad.x);
        int z = (int) Math.round(onNarrowRoad.y);
        assertTrue(hasLayerAt(aggregate, x, z, RoadSolidLayer.ROAD),
            "junction ROAD must win at the chosen narrow-carriageway point");
        assertFalse(hasLayerAt(aggregate, x, z, RoadSolidLayer.BIKE_LANE),
            "bike lane must not overwrite ROAD at the expected narrow-carriageway point");
        assertFalse(hasLayerAt(aggregate, x, z, RoadSolidLayer.SIDEWALK),
            "sidewalk must not overwrite ROAD at the expected narrow-carriageway point");
    }

    /** SB05 / SBA05: STEP sidewalk 0→4 and bike 1→3 — full outer columns, no ROAD intrusion. */
    @Test
    void stepWidenOuterBandsWithoutInvadingCarriageway() {
        RoadCrossSection narrow = sectionBands(6, 1, 1, 0, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:blue_concrete", "minecraft:stone_bricks");
        RoadCrossSection wide = sectionBands(6, 1, 3, 4, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:light_blue_concrete", "minecraft:bricks");
        RoadGenerationResult result = generateVariable(
            List.of(new Vec2d(0, 0), new Vec2d(60, 0)),
            List.of(StationCrossSection.at(30, wide)),
            narrow,
            VariableCrossSectionTransitionMode.STEP,
            false);

        assertTrue(materialByPosition(result, RoadSolidLayer.SIDEWALK).isEmpty()
                || !hasLayerAt(result, 20, -8, RoadSolidLayer.SIDEWALK),
            "before STEP sidewalk width 0 must not pave outer sidewalk");
        assertEquals("minecraft:blue_concrete",
            layerMaterialAt(result, 20, -4, RoadSolidLayer.BIKE_LANE));
        // After STEP: bike width 3 occupies even-width laterals on both sides.
        assertEquals("minecraft:light_blue_concrete",
            layerMaterialAt(result, 40, -6, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:light_blue_concrete",
            layerMaterialAt(result, 40, -5, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:light_blue_concrete",
            layerMaterialAt(result, 40, -4, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:light_blue_concrete",
            layerMaterialAt(result, 40, 5, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:light_blue_concrete",
            layerMaterialAt(result, 40, 6, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:light_blue_concrete",
            layerMaterialAt(result, 40, 7, RoadSolidLayer.BIKE_LANE));
        // Sidewalk width 4 — full negative and positive columns.
        for (int z : new int[] {-10, -9, -8, -7, 8, 9, 10, 11}) {
            assertEquals("minecraft:bricks",
                layerMaterialAt(result, 40, z, RoadSolidLayer.SIDEWALK),
                "STEP sidewalk full-column at z=" + z);
        }
        // Carriageway footprint stays ROAD after widen.
        for (int z = -2; z <= 2; z++) {
            assertEquals("minecraft:smooth_stone",
                layerMaterialAt(result, 40, z, RoadSolidLayer.ROAD),
                "carriageway must stay ROAD at z=" + z);
        }
        Map<BlockPos, String> road = materialByPosition(result, RoadSolidLayer.ROAD);
        for (BlockPos bikePos : materialByPosition(result, RoadSolidLayer.BIKE_LANE).keySet()) {
            assertFalse(road.containsKey(bikePos), "STEP widen bike must not claim ROAD cells");
        }
    }

    /** SB05: SMOOTH sidewalk 4→0 disappears without residual bricks in late stations. */
    @Test
    void smoothSidewalkCollapseRemovesOuterMaterial() {
        RoadCrossSection withSw = sectionBands(6, 1, 1, 4, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:blue_concrete", "minecraft:bricks");
        RoadCrossSection noSw = sectionBands(6, 1, 1, 0, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:blue_concrete", "minecraft:bricks");
        RoadGenerationResult result = generateVariable(
            List.of(new Vec2d(0, 0), new Vec2d(60, 0)),
            List.of(StationCrossSection.at(0, withSw), StationCrossSection.at(50, noSw)),
            withSw,
            VariableCrossSectionTransitionMode.SMOOTH,
            false);
        assertEquals("minecraft:bricks",
            layerMaterialAt(result, 5, 9, RoadSolidLayer.SIDEWALK));
        assertFalse(hasLayerAt(result, 55, 9, RoadSolidLayer.SIDEWALK),
            "after SMOOTH collapse outer sidewalk column must be empty");
    }

    /** SBB05: STEP fully disables sidewalk and bike after the event station. */
    @Test
    void stepFullyClosesSidewalkAndBikeLane() {
        RoadCrossSection open = sectionBands(6, 1, 2, 3, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:blue_concrete", "minecraft:bricks");
        RoadCrossSection closed = sectionBands(6, 1, 0, 0, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:blue_concrete", "minecraft:bricks");
        closed.getBikeLane().setEnabled(false);
        closed.getSidewalk().setEnabled(false);
        RoadGenerationResult result = generateVariable(
            List.of(new Vec2d(0, 0), new Vec2d(60, 0)),
            List.of(StationCrossSection.at(30, closed)),
            open,
            VariableCrossSectionTransitionMode.STEP,
            false);
        assertEquals("minecraft:blue_concrete",
            layerMaterialAt(result, 20, -5, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:bricks",
            layerMaterialAt(result, 20, -8, RoadSolidLayer.SIDEWALK));
        assertFalse(hasLayerAt(result, 40, -5, RoadSolidLayer.BIKE_LANE),
            "STEP close must remove bike lane");
        assertFalse(hasLayerAt(result, 40, -8, RoadSolidLayer.SIDEWALK),
            "STEP close must remove sidewalk");
        assertEquals("minecraft:smooth_stone",
            layerMaterialAt(result, 40, 0, RoadSolidLayer.ROAD));
    }

    /** SBB05: SMOOTH bike 2→0 removes outer bike without leaving residual columns. */
    @Test
    void smoothBikeLaneCollapseRemovesOuterMaterial() {
        RoadCrossSection withBike = sectionBands(6, 1, 2, 0, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:blue_concrete", "minecraft:bricks");
        RoadCrossSection noBike = sectionBands(6, 1, 0, 0, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:blue_concrete", "minecraft:bricks");
        noBike.getBikeLane().setEnabled(false);
        RoadGenerationResult result = generateVariable(
            List.of(new Vec2d(0, 0), new Vec2d(60, 0)),
            List.of(StationCrossSection.at(0, withBike), StationCrossSection.at(50, noBike)),
            withBike,
            VariableCrossSectionTransitionMode.SMOOTH,
            false);
        assertEquals("minecraft:blue_concrete",
            layerMaterialAt(result, 5, -5, RoadSolidLayer.BIKE_LANE));
        assertFalse(hasLayerAt(result, 55, -5, RoadSolidLayer.BIKE_LANE),
            "after SMOOTH bike collapse outer bike column must be empty");
    }

    /** SB05: STEP reverse storage must keep outer-band material maps identical. */
    @Test
    void stepWidenOuterBandsReverseStorageKeepsOuterBandMaterials() {
        RoadCrossSection narrow = sectionBands(6, 1, 1, 0,
            "minecraft:smooth_stone",
            "minecraft:andesite",
            "minecraft:cyan_concrete",
            "minecraft:mossy_stone_bricks");
        RoadCrossSection wide = sectionBands(6, 1, 3, 4,
            "minecraft:smooth_stone",
            "minecraft:andesite",
            "minecraft:light_blue_concrete",
            "minecraft:bricks");

        var forward = generateVariable(
            List.of(new Vec2d(0, 0), new Vec2d(60, 0)),
            List.of(StationCrossSection.at(30, wide)),
            narrow,
            VariableCrossSectionTransitionMode.STEP,
            false);
        var reverse = generateVariable(
            List.of(new Vec2d(0, 0), new Vec2d(60, 0)),
            List.of(StationCrossSection.at(30, wide)),
            narrow,
            VariableCrossSectionTransitionMode.STEP,
            true);

        assertEquals(materialByPosition(forward, RoadSolidLayer.BIKE_LANE),
            materialByPosition(reverse, RoadSolidLayer.BIKE_LANE),
            "bike material map must match under reverse storage");
        assertEquals(materialByPosition(forward, RoadSolidLayer.SIDEWALK),
            materialByPosition(reverse, RoadSolidLayer.SIDEWALK),
            "sidewalk material map must match under reverse storage");
    }

    /** SB05: LOOP seam changes outer-band ownership without residual columns. */
    @Test
    void loopSeamChangesBikeAndSidewalkOuterBands() {
        RoadSystemConfig config = baseConfig();
        RoadCrossSection base = sectionBands(6, 1, 1, 0,
            "minecraft:smooth_stone",
            "minecraft:andesite",
            "minecraft:blue_concrete",
            "minecraft:stone_bricks");
        RoadCrossSection wide = sectionBands(6, 1, 3, 4,
            "minecraft:smooth_stone",
            "minecraft:andesite",
            "minecraft:light_blue_concrete",
            "minecraft:bricks");

        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(60, 0));
        RoadNode b = network.createNode(new Vec2d(60, 40));
        RoadNode c = network.createNode(new Vec2d(0, 40));

        Road road = network.createRoad("loop-bands");
        road.setWidth(6);
        road.setDesignEntryNodeId(start.getId());
        road.setCrossSection(base.copy());
        road.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(100, wide)
        ), VariableCrossSectionTransitionMode.STEP));
        road.setTopologyMode(RoadTopologyMode.LOOP);

        RoadEdge seamEdge = network.createEdge(
            start.getId(), end.getId(),
            List.of(start.getPosition(), end.getPosition()), road.getId());
        network.createEdge(end.getId(), b.getId(),
            List.of(end.getPosition(), b.getPosition()), road.getId());
        network.createEdge(b.getId(), c.getId(),
            List.of(b.getPosition(), c.getPosition()), road.getId());
        network.createEdge(c.getId(), start.getId(),
            List.of(c.getPosition(), start.getPosition()), road.getId());

        road.setLoopSeam(RoadLoopSeam.onSegment(new Vec2d(30, 0), seamEdge.getId(), 0.5));

        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var preview = new RoadNetworkGenerator(generator)
            .generatePreview(network, new FlatTerrainSampler(64));
        assertNotNull(preview);
        var aggregate = preview.aggregate();

        // Before seam: bike is wide (z=+7 and -7), sidewalk exists (z=+8 and -10).
        assertEquals("minecraft:light_blue_concrete",
            layerMaterialAt(aggregate, 29, 7, RoadSolidLayer.BIKE_LANE));
        // Even-width outer bands are asymmetric: for bikeLaneWidth=3 with shoulder=1 on
        // the negative side the band occupies z=-6..-4 (not -7..-5).
        assertEquals("minecraft:light_blue_concrete",
            layerMaterialAt(aggregate, 29, -6, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:bricks",
            layerMaterialAt(aggregate, 29, 8, RoadSolidLayer.SIDEWALK));
        assertEquals("minecraft:bricks",
            layerMaterialAt(aggregate, 29, -10, RoadSolidLayer.SIDEWALK));

        // On/after seam: bike is base only (z=+5 and -4), sidewalk absent.
        assertEquals("minecraft:blue_concrete",
            layerMaterialAt(aggregate, 30, 5, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:blue_concrete",
            layerMaterialAt(aggregate, 30, -4, RoadSolidLayer.BIKE_LANE));
        assertFalse(hasLayerAt(aggregate, 30, 7, RoadSolidLayer.BIKE_LANE));
        assertFalse(hasLayerAt(aggregate, 30, -6, RoadSolidLayer.BIKE_LANE));
        assertFalse(hasLayerAt(aggregate, 30, 8, RoadSolidLayer.SIDEWALK));
        assertFalse(hasLayerAt(aggregate, 30, -10, RoadSolidLayer.SIDEWALK));
    }

    private static java.util.function.Function<RoadEdge, List<Vec2d>> rawCenterlines() {
        return edge -> edge != null ? edge.getCenterlinePoints() : List.of();
    }

    private record BentEdge(RoadNetwork network, RoadEdge edge, RoadNode start, RoadNode end) {
    }

    private record CrossroadsFixture(
            RoadNetwork network, RoadNode junction, List<RoadEdge> edges) {
    }

    private static CrossroadsFixture crossroadsWithSidewalk(RoadSystemConfig config, double cornerRadius) {
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(cornerRadius);
        RoadNode east = network.createNode(new Vec2d(50, 0));
        RoadNode west = network.createNode(new Vec2d(-50, 0));
        RoadNode north = network.createNode(new Vec2d(0, 50));
        RoadNode south = network.createNode(new Vec2d(0, -50));
        Road ew = network.createRoad("ew");
        applyBands(ew, 6, 1, 0, 3);
        ew.setDesignEntryNodeId(junction.getId());
        Road ns = network.createRoad("ns");
        applyBands(ns, 6, 1, 0, 3);
        ns.setDesignEntryNodeId(junction.getId());
        List<RoadEdge> edges = List.of(
            network.createEdge(junction.getId(), east.getId(),
                List.of(junction.getPosition(), east.getPosition()), ew.getId()),
            network.createEdge(junction.getId(), west.getId(),
                List.of(junction.getPosition(), west.getPosition()), ew.getId()),
            network.createEdge(junction.getId(), north.getId(),
                List.of(junction.getPosition(), north.getPosition()), ns.getId()),
            network.createEdge(junction.getId(), south.getId(),
                List.of(junction.getPosition(), south.getPosition()), ns.getId()));
        return new CrossroadsFixture(network, junction, edges);
    }

    /**
     * Per-fillet local sidewalk continuity at design Y, plus expected ROAD core footprint.
     */
    private static void assertFilletSidewalkConnectivity(
            RoadGenerationResult aggregate,
            JunctionWorldFootprint footprint,
            JunctionGeometryResult geometry,
            Vec2d junctionCenter) {
        final int designY = 64;
        Set<ColumnKey> sidewalkAtY = sidewalkColumnsAtY(aggregate, designY);
        assertFalse(sidewalkAtY.isEmpty(), "network must stamp some SIDEWALK at Y=" + designY);

        // Expected carriageway footprint near the junction (even width 6 → laterals in [-2,3]).
        int coreRoad = 0;
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                if (hasLayerAtY(aggregate, x, designY, z, RoadSolidLayer.ROAD)) {
                    coreRoad++;
                }
            }
        }
        assertTrue(coreRoad >= 9,
            "junction core expected ROAD footprint must stay intact, got " + coreRoad);

        int connectedFillets = 0;
        for (JunctionGeometryResult.FilletCorner fillet : geometry.fillets()) {
            if (fillet == null || fillet.tangentStart() == null || fillet.tangentEnd() == null) {
                continue;
            }
            Set<ColumnKey> local = localFilletCorridor(fillet, footprint, 3);
            Set<ColumnKey> localSw = new HashSet<>();
            for (ColumnKey key : sidewalkAtY) {
                if (local.contains(key)) {
                    localSw.add(key);
                }
            }
            assertFalse(localSw.isEmpty(),
                "fillet local corridor must include SIDEWALK: " + fillet.tangentStart());
            // Walk the fillet arc: each sample must see a nearby sidewalk, and consecutive
            // anchors must stay connected inside this fillet's local window (not via other corners).
            List<Vec2d> arc = com.plot.plugin.road.FilletArcSweep.sample(
                fillet.center(),
                fillet.tangentStart(),
                fillet.tangentEnd(),
                fillet.radius(),
                fillet.sweepRadians(),
                10).points();
            if (arc.size() < 3) {
                continue;
            }
            ColumnKey prev = null;
            int anchored = 0;
            for (int i = 1; i < arc.size() - 1; i++) {
                Vec2d onArc = arc.get(i);
                Vec2d inward = junctionCenter.subtract(onArc);
                Vec2d sample = inward.lengthSquared() > 1e-12
                    ? onArc.add(inward.normalize().multiply(0.5))
                    : onArc;
                ColumnKey sw = nearestInSet(localSw, sample, 2);
                if (sw == null) {
                    continue;
                }
                anchored++;
                if (prev != null && !prev.equals(sw)) {
                    int chebyshev = Math.max(
                        Math.abs(prev.worldX() - sw.worldX()),
                        Math.abs(prev.worldZ() - sw.worldZ()));
                    assertTrue(chebyshev <= 2 || sidewalkPathExists(localSw, prev, sw, 48),
                        "arc sidewalk must stay connected inside fillet local window: "
                            + prev + " → " + sw);
                }
                prev = sw;
            }
            assertTrue(anchored >= 3, "fillet arc must anchor ≥3 local sidewalk columns");
            connectedFillets++;
        }
        assertTrue(connectedFillets >= 2, "at least two fillets must show local sidewalk continuity");
    }

    private static Set<ColumnKey> sidewalkColumnsAtY(RoadGenerationResult aggregate, int y) {
        Set<ColumnKey> cols = new HashSet<>();
        for (var entry : aggregate.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.SIDEWALK) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getY() != y) {
                continue;
            }
            var record = aggregate.placementRecords.get(pos);
            if (record == null || "minecraft:air".equals(record.newBlockId)) {
                continue;
            }
            cols.add(new ColumnKey(pos.getX(), pos.getZ()));
        }
        return cols;
    }

    private static boolean hasLayerAtY(
            RoadGenerationResult result, int x, int y, int z, RoadSolidLayer layer) {
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != layer) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getX() != x || pos.getY() != y || pos.getZ() != z) {
                continue;
            }
            var record = result.placementRecords.get(pos);
            return record != null && !"minecraft:air".equals(record.newBlockId);
        }
        return false;
    }

    /**
     * Spatial window for one fillet: gore/arc neighbourhood + approach connection bands near
     * both tangents. Intentionally excludes other fillets' far quadrants.
     */
    private static Set<ColumnKey> localFilletCorridor(
            JunctionGeometryResult.FilletCorner fillet,
            JunctionWorldFootprint footprint,
            int pad) {
        Set<ColumnKey> local = new HashSet<>();
        if (fillet.center() == null) {
            return local;
        }
        double reach = Math.max(fillet.radius(), 1.0) + pad + 2.0;
        for (ColumnKey col : footprint.filletAdditions()) {
            if (Math.hypot(col.worldX() - fillet.center().x, col.worldZ() - fillet.center().y)
                    <= reach) {
                local.add(col);
            }
        }
        for (ColumnKey col : footprint.seamTransition()) {
            if (Math.hypot(col.worldX() - fillet.center().x, col.worldZ() - fillet.center().y)
                    <= reach + 1.0) {
                local.add(col);
            }
        }
        // Approach connection bands near each tangent (real sidewalk that meets the fillet).
        addNeighbourhood(local, fillet.tangentStart(), pad + 2);
        addNeighbourhood(local, fillet.tangentEnd(), pad + 2);
        addNeighbourhood(local, fillet.center(), pad + 1);
        return local;
    }

    private static void addNeighbourhood(Set<ColumnKey> into, Vec2d point, int radius) {
        if (point == null) {
            return;
        }
        int cx = (int) Math.round(point.x);
        int cz = (int) Math.round(point.y);
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                into.add(new ColumnKey(cx + dx, cz + dz));
            }
        }
    }

    private static ColumnKey nearestInSet(Set<ColumnKey> keys, Vec2d point, int radius) {
        if (keys == null || point == null) {
            return null;
        }
        int cx = (int) Math.round(point.x);
        int cz = (int) Math.round(point.y);
        ColumnKey best = null;
        int bestDist = Integer.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                ColumnKey key = new ColumnKey(cx + dx, cz + dz);
                if (!keys.contains(key)) {
                    continue;
                }
                int dist = Math.abs(dx) + Math.abs(dz);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = key;
                }
            }
        }
        return best;
    }

    private static boolean sidewalkPathExists(
            Set<ColumnKey> sidewalks, ColumnKey start, ColumnKey end, int maxNodes) {
        if (start.equals(end)) {
            return false;
        }
        Set<ColumnKey> seen = new HashSet<>();
        ArrayList<ColumnKey> queue = new ArrayList<>();
        queue.add(start);
        seen.add(start);
        // 8-neighbour: fillet arcs are diagonal, so orthogonal-only BFS false-fails on thin bands.
        int[][] neigh = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
        };
        int head = 0;
        while (head < queue.size() && seen.size() <= maxNodes) {
            ColumnKey cur = queue.get(head++);
            for (int[] d : neigh) {
                ColumnKey n = new ColumnKey(cur.worldX() + d[0], cur.worldZ() + d[1]);
                if (!sidewalks.contains(n) || !seen.add(n)) {
                    continue;
                }
                if (n.equals(end)) {
                    return true;
                }
                queue.add(n);
            }
        }
        return false;
    }

    private static BentEdge bentEdge(List<Vec2d> designPoints, boolean reversedStorage) {
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(designPoints.getFirst());
        RoadNode end = network.createNode(designPoints.getLast());
        Road road = network.createRoad("bent");
        road.setDesignEntryNodeId(start.getId());
        applyBands(road, 6, 1, 0, 3);
        RoadNode from = reversedStorage ? end : start;
        RoadNode to = reversedStorage ? start : end;
        ArrayList<Vec2d> centerline = new ArrayList<>(designPoints);
        if (reversedStorage) {
            java.util.Collections.reverse(centerline);
        }
        RoadEdge edge = network.createEdge(from.getId(), to.getId(), centerline, road.getId());
        return new BentEdge(network, edge, from, to);
    }

    private static RoadCrossSection fullBands(boolean reverseMaterials) {
        return sectionBands(6, 1, 2, 3,
            reverseMaterials ? "minecraft:cobblestone" : "minecraft:smooth_stone",
            "minecraft:andesite",
            "minecraft:blue_concrete",
            "minecraft:stone_bricks");
    }

    private static RoadCrossSection sectionBands(
            int roadW, int shoulderW, int bikeW, int sidewalkW,
            String roadMat, String shoulderMat, String bikeMat, String sidewalkMat) {
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setWidth(roadW);
        section.getCarriageway().setMaterial(roadMat);
        section.getShoulder().setEnabled(shoulderW > 0);
        section.getShoulder().setWidth(Math.max(0, shoulderW));
        section.getShoulder().setMaterial(shoulderMat);
        section.getBikeLane().setEnabled(bikeW > 0);
        section.getBikeLane().setWidth(Math.max(0, bikeW));
        section.getBikeLane().setMaterial(bikeMat);
        section.getSidewalk().setEnabled(sidewalkW > 0);
        section.getSidewalk().setWidth(Math.max(0, sidewalkW));
        section.getSidewalk().setMaterial(sidewalkMat);
        return section;
    }

    private static void applyBands(Road road, int roadW, int shoulderW, int bikeW, int sidewalkW) {
        road.setWidth(roadW);
        road.setIncludeShoulder(shoulderW > 0);
        road.setShoulderWidth(shoulderW);
        road.setIncludeBikeLane(bikeW > 0);
        if (bikeW > 0) {
            road.setBikeLaneWidth(bikeW);
        }
        road.setIncludeSidewalk(sidewalkW > 0);
        if (sidewalkW > 0) {
            road.setSidewalkWidth(sidewalkW);
        }
        road.getCrossSection().getCarriageway().setMaterial("minecraft:smooth_stone");
        road.getCrossSection().getShoulder().setMaterial("minecraft:andesite");
        road.getCrossSection().getBikeLane().setMaterial("minecraft:blue_concrete");
        road.getCrossSection().getSidewalk().setMaterial("minecraft:stone_bricks");
    }

    private static RoadSystemConfig baseConfig() {
        RoadSystemConfig config = new RoadSystemConfig("sidewalk-bike");
        config.setRoadWidth(6);
        config.setIncludeShoulder(true);
        config.setShoulderWidth(1);
        config.setIncludeBikeLane(false);
        config.setIncludeSidewalk(false);
        config.setIncludeSlopeBatter(false);
        config.setPathSampleDistance(5.0);
        config.setDefaultCornerRadius(4.0f);
        return config;
    }

    private static RoadGenerationResult generatePolyline(
            List<Vec2d> designPoints, RoadCrossSection template, boolean reversedStorage) {
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(designPoints.getFirst());
        RoadNode end = network.createNode(designPoints.getLast());
        Road road = network.createRoad("bands");
        road.setDesignEntryNodeId(start.getId());
        road.setCrossSection(template.copy());
        RoadNode from = reversedStorage ? end : start;
        RoadNode to = reversedStorage ? start : end;
        java.util.ArrayList<Vec2d> centerline = new java.util.ArrayList<>(designPoints);
        if (reversedStorage) {
            java.util.Collections.reverse(centerline);
        }
        RoadEdge edge = network.createEdge(from.getId(), to.getId(), centerline, road.getId());
        return new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance())
            .generateEdge(network, edge, from, to, new FlatTerrainSampler(64), null);
    }

    private static RoadGenerationResult generateVariable(
            List<Vec2d> designPoints,
            List<StationCrossSection> events,
            RoadCrossSection base,
            VariableCrossSectionTransitionMode mode,
            boolean reversedStorage) {
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(designPoints.getFirst());
        RoadNode end = network.createNode(designPoints.getLast());
        Road road = network.createRoad("vcs-bands");
        road.setDesignEntryNodeId(start.getId());
        road.setCrossSection(base.copy());
        road.setVariableCrossSections(new RoadVariableCrossSections(events, mode));
        RoadNode from = reversedStorage ? end : start;
        RoadNode to = reversedStorage ? start : end;
        java.util.ArrayList<Vec2d> centerline = new java.util.ArrayList<>(designPoints);
        if (reversedStorage) {
            java.util.Collections.reverse(centerline);
        }
        RoadEdge edge = network.createEdge(from.getId(), to.getId(), centerline, road.getId());
        return new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance())
            .generateEdge(network, edge, from, to, new FlatTerrainSampler(64), null);
    }

    private static Vec2d rotate(Vec2d p, double radians) {
        if (p == null) return null;
        double c = Math.cos(radians);
        double s = Math.sin(radians);
        return new Vec2d(p.x * c - p.y * s, p.x * s + p.y * c);
    }

    private static Map<BlockPos, String> materialByPosition(
            RoadGenerationResult result, RoadSolidLayer layer) {
        Map<BlockPos, String> map = new TreeMap<>((a, b) -> {
            int c = Integer.compare(a.getX(), b.getX());
            if (c != 0) return c;
            c = Integer.compare(a.getY(), b.getY());
            if (c != 0) return c;
            return Integer.compare(a.getZ(), b.getZ());
        });
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != layer) {
                continue;
            }
            var record = result.placementRecords.get(entry.getKey());
            if (record == null || "minecraft:air".equals(record.newBlockId)) {
                continue;
            }
            map.put(entry.getKey(), record.newBlockId);
        }
        return map;
    }

    private static String layerMaterialAt(
            RoadGenerationResult result, int x, int z, RoadSolidLayer layer) {
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != layer) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getX() != x || pos.getZ() != z) {
                continue;
            }
            var record = result.placementRecords.get(pos);
            if (record == null || "minecraft:air".equals(record.newBlockId)) {
                continue;
            }
            return record.newBlockId;
        }
        return null;
    }

    private static String roadMaterialAt(RoadGenerationResult result, int x, int z) {
        return layerMaterialAt(result, x, z, RoadSolidLayer.ROAD);
    }

    private static boolean hasLayerAt(RoadGenerationResult result, int x, int z, RoadSolidLayer layer) {
        return layerMaterialAt(result, x, z, layer) != null;
    }
}
