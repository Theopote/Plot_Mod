package com.plot.plugin.road.pipeline;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.terrain.RoadTerrainStyle;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.geometry.RoadCorridorWidth;
import com.plot.plugin.road.pipeline.corridor.GradeSeparationBuildContext;
import com.plot.plugin.road.pipeline.corridor.GradeSeparationBuildContextFactory;
import com.plot.plugin.road.pipeline.corridor.JunctionCorridorBuildContext;
import com.plot.plugin.road.pipeline.corridor.JunctionCorridorTrim;
import com.plot.plugin.road.pipeline.profile.EndpointElevationSnapResolver;
import com.plot.plugin.road.pipeline.profile.JunctionEndpointSnapTargets;
import com.plot.plugin.road.pipeline.profile.EndpointElevationSnaps;
import com.plot.plugin.road.pipeline.profile.ProfileSolveResult;
import com.plot.plugin.road.pipeline.profile.RoadProfileSolveCoordinator;
import com.plot.plugin.road.pipeline.profile.RoadProfileSolver;
import com.plot.plugin.road.pipeline.profile.SegmentHeightInfo;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.vertical.ResolvedProfileAuthority;
import com.plot.core.terrain.TerrainSampler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

/**
 * Orchestrates profile solving and {@link RoadGenerationPipeline} for a single centerline.
 */
public final class RoadEdgeBuildOrchestrator {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadEdgeBuild");

    private final RoadProfileSolveCoordinator profileSolve;
    private final RoadGenerationPipeline pipeline = new RoadGenerationPipeline();

    public RoadEdgeBuildOrchestrator(RoadProfileSolveCoordinator profileSolve) {
        this.profileSolve = profileSolve;
    }

    /**
     * 仅求解纵断面采样（地形 / 引导线 / 目标标高），不执行横断面、土方与方块落地。
     */
    public RoadGenerationResult sampleEdgeProfile(
            RoadNetwork network,
            RoadEdge edge,
            RoadNode startNode,
            RoadNode endNode,
            TerrainSampler terrain,
            Map<String, Integer> networkNodeElevations,
            RoadGenerationPipelineHost host) {
        if (edge == null || terrain == null) {
            return new RoadGenerationResult(0);
        }

        List<Vec2d> pathPoints = RoadPlanGeometry.resolveEdgeCenterline(
            network,
            edge,
            host.config().getPathSampleDistance());
        if (pathPoints.size() < 2) {
            return new RoadGenerationResult(0);
        }

        try {
            List<PathSegment> segments = samplePath(pathPoints, host);
            ProfileSolveResult heightCalculation = profileSolve.solveForEdge(
                segments, terrain, network, edge, startNode, endNode, true, networkNodeElevations);
            RoadGenerationResult result = RoadProfileSolver.toProfileSnapshot(heightCalculation);
            result.edgeId = edge.getId();
            return result;
        } catch (Exception e) {
            LOGGER.warn("纵断面采样失败 edge {}: {}", edge.getId(), e.getMessage());
            return new RoadGenerationResult(0);
        }
    }

    public EdgeGenerationResult generateEdge(
            RoadNetwork network,
            RoadEdge edge,
            RoadNode startNode,
            RoadNode endNode,
            TerrainSampler terrain,
            Map<String, Integer> networkNodeElevations,
            RoadGenerationPipelineHost host) {
        if (edge == null || terrain == null) {
            LOGGER.warn("道路边或地形为空，无法生成");
            return EdgeGenerationResult.skipped("edge or terrain is null");
        }

        long pStart = RoadEdgeStageProfiler.start();
        List<Vec2d> pathPoints = RoadPlanGeometry.resolveEdgeCenterline(
            network,
            edge,
            host.config().getPathSampleDistance());
        pStart = RoadEdgeStageProfiler.record("01_centerline", pStart);
        if (pathPoints.size() < 2) {
            LOGGER.warn("道路中心线点数不足");
            return EdgeGenerationResult.skipped("centerline has fewer than 2 points");
        }

        try {
            ResolvedCrossSection crossSection = RoadModelUtils.resolveCrossSection(network, edge, host.config());
            CrossSectionBuildContext crossSections = CrossSectionBuildContext.forEdge(network, edge, host.config());
            pStart = RoadEdgeStageProfiler.record("02_road_section_station", pStart);
            if (crossSections.isVariableInvalid()) {
                return EdgeGenerationResult.failed("invalid variable cross-section definition");
            }
            List<PathSegment> segments = samplePath(pathPoints, host);
            pStart = RoadEdgeStageProfiler.record("03_path_discretize", pStart);
            ProfileSolveResult heightCalculation = profileSolve.solveForEdge(
                segments, terrain, network, edge, startNode, endNode, true, networkNodeElevations);
            DesignElevationSource designElevation = DesignElevationSource.forEdge(network, edge, segments);
            double pathLength = RoadGeometryUtils.calculatePathLength(pathPoints);
            Road road = network.getRoadForEdge(edge);
            // Hard fails only when confirmed design authority (EDITED/FLAT) violates hard endpoint
            // locks/grade-separation constraints. Water clearance on EDITED/FLAT remains a diagnostic
            // warning (waterConstraintFeasible=false on chart) rather than aborting edge construction.
            ResolvedProfileAuthority.Kind authorityKind =
                ResolvedProfileAuthority.resolve(network, road).kind();
            boolean designAuthority = authorityKind == ResolvedProfileAuthority.Kind.EDITED
                || authorityKind == ResolvedProfileAuthority.Kind.FLAT
                || ResolvedProfileAuthority.isIllegalEditedClaim(network, road);
            pStart = RoadEdgeStageProfiler.record("04_profile_solve", pStart);
            if (designAuthority && !heightCalculation.manualEndpointConstraintFeasible()) {
                String reason = formatManualEndpointConflict(
                    startNode, endNode, heightCalculation, networkNodeElevations);
                return EdgeGenerationResult.failed(reason);
            }
            RoadTerrainStyle effectiveStyle = RoadTerrainStyle.effective(road, host.config());
            RoadTerrainStyle terrainStyle = authorityKind == ResolvedProfileAuthority.Kind.EDITED
                    && effectiveStyle == RoadTerrainStyle.FOLLOW
                ? RoadTerrainStyle.BALANCED
                : effectiveStyle;
            com.plot.plugin.road.tunnel.ResolvedTunnelStyle tunnelStyle =
                com.plot.plugin.road.tunnel.TunnelStyle.resolve(road, host.config());
            com.plot.plugin.road.pipeline.crosssection.ResolvedBridgeStructure bridgeStructure =
                com.plot.plugin.road.pipeline.crosssection.ResolvedBridgeStructure.resolve(
                    road, host.config());
            int bridgeThreshold = com.plot.plugin.road.pipeline.construction.RoadConstructionHeuristics
                .bridgeThreshold(road, host.config());
            double unitsPerBlock = host.estimateCanvasUnitsPerBlock(pathPoints, segments);
            EndpointElevationSnaps endpointSnaps = resolveEndpointSnaps(
                network,
                edge,
                startNode,
                endNode,
                heightCalculation.heightInfos(),
                networkNodeElevations,
                crossSection,
                unitsPerBlock,
                host);
            StationFacilityBuildContext stationFacilities = StationFacilityBuildContext.forEdge(network, edge);
            JunctionCorridorBuildContext junctionCorridor = JunctionCorridorTrim.forEdge(
                network, edge, crossSection, host.config(), unitsPerBlock, host.coordinateTransformer());
            GradeSeparationBuildContext gradeSeparation = GradeSeparationBuildContextFactory.forEdge(
                network,
                edge,
                networkNodeElevations,
                host.config(),
                host::resolveElevatedRoadId);
            RoadEdgeStageProfiler.record("05_edge_request_contexts", pStart);
            RoadGenerationResult result = buildFromCenterline(
                pathPoints,
                terrain,
                crossSection,
                crossSections,
                heightCalculation.heightInfos(),
                pathLength,
                endpointSnaps,
                edge.getId(),
                stationFacilities,
                designElevation,
                heightCalculation.buildProfile(),
                heightCalculation.profileWaterCrossings(),
                terrainStyle,
                tunnelStyle,
                bridgeStructure,
                bridgeThreshold,
                junctionCorridor,
                gradeSeparation,
                host);
            result.edgeId = edge.getId();
            result.copyProfileFrom(RoadProfileSolver.toProfileSnapshot(heightCalculation));
            return completeOutcome(result);
        } catch (java.util.concurrent.CancellationException ce) {
            // B41-05: 协作取消必须立刻向上传播，绝不吞掉为普通边失败
            throw ce;
        } catch (com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException itse) {
            // B41-06: 地形快照缺失/未加载/失效必须 fail-closed 向上传播，绝不静默跳过或发布残缺结果
            throw itse;
        } catch (Exception e) {
            LOGGER.error("生成道路边失败: {}", e.getMessage(), e);
            return EdgeGenerationResult.failed(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    public RoadGenerationResult generateFromPathPoints(
            List<Vec2d> pathPoints,
            TerrainSampler terrain,
            Integer manualRoadElevation,
            RoadGenerationPipelineHost host) {
        if (pathPoints == null || pathPoints.size() < 2 || terrain == null) {
            return new RoadGenerationResult(0);
        }
        List<PathSegment> segments = samplePath(pathPoints, host);
        ProfileSolveResult heightCalculation = manualRoadElevation != null
            ? profileSolve.solveWithManualElevation(segments, terrain, manualRoadElevation)
            : profileSolve.solveStandalone(segments, terrain);
        double pathLength = segments.stream().mapToDouble(segment -> segment.distance).sum();
        ResolvedCrossSection crossSection = ResolvedCrossSection.fromConfig(host.config());
        CrossSectionBuildContext crossSections = CrossSectionBuildContext.fixed(crossSection);
        RoadGenerationResult result = buildFromCenterline(
            pathPoints, terrain, crossSection, crossSections, heightCalculation.heightInfos(), pathLength, null, "standalone",
            StationFacilityBuildContext.EMPTY,
            DesignElevationSource.inactive(),
            heightCalculation.buildProfile(),
            heightCalculation.profileWaterCrossings(),
            null,
            com.plot.plugin.road.tunnel.ResolvedTunnelStyle.defaults(),
            com.plot.plugin.road.pipeline.crosssection.ResolvedBridgeStructure.fromConfig(host.config()),
            com.plot.plugin.road.pipeline.construction.RoadConstructionHeuristics.bridgeThreshold(host.config()),
            com.plot.plugin.road.pipeline.corridor.JunctionCorridorBuildContext.NONE,
            GradeSeparationBuildContext.NONE,
            host);
        result.copyProfileFrom(RoadProfileSolver.toProfileSnapshot(heightCalculation));
        return result;
    }

    private RoadGenerationResult buildFromCenterline(
            List<Vec2d> pathPoints,
            TerrainSampler terrain,
            ResolvedCrossSection crossSection,
            CrossSectionBuildContext crossSections,
            List<SegmentHeightInfo> heightInfos,
            double pathLength,
            EndpointElevationSnaps endpointSnaps,
            String carriagewaySeedKey,
            StationFacilityBuildContext stationFacilities,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            List<com.plot.plugin.road.pipeline.profile.environment.WaterCrossing> profileWaterCrossings,
            RoadTerrainStyle terrainStyle,
            com.plot.plugin.road.tunnel.ResolvedTunnelStyle tunnelStyle,
            com.plot.plugin.road.pipeline.crosssection.ResolvedBridgeStructure bridgeStructure,
            int bridgeThreshold,
            com.plot.plugin.road.pipeline.corridor.JunctionCorridorBuildContext junctionCorridor,
            GradeSeparationBuildContext gradeSeparation,
            RoadGenerationPipelineHost host) {
        return pipeline.execute(
            new RoadGenerationBuildRequest(
                pathPoints,
                terrain,
                crossSection,
                crossSections,
                heightInfos,
                pathLength,
                endpointSnaps,
                carriagewaySeedKey,
                stationFacilities,
                designElevation,
                buildProfile,
                profileWaterCrossings,
                terrainStyle,
                tunnelStyle,
                bridgeStructure,
                bridgeThreshold,
                junctionCorridor,
                gradeSeparation),
            host);
    }

    static EdgeGenerationResult completeOutcome(RoadGenerationResult result) {
        if (result != null && result.droppedSolidCount > 0) {
            return EdgeGenerationResult.failed(
                result,
                "solid capacity exceeded, dropped " + result.droppedSolidCount);
        }
        return EdgeGenerationResult.success(result);
    }

    private static List<PathSegment> samplePath(List<Vec2d> pathPoints, RoadGenerationPipelineHost host) {
        return com.plot.plugin.road.pipeline.geometry.RoadGeometrySampler.sample(
            pathPoints,
            host.config().getPathSampleDistance(),
            host::estimateCanvasUnitsPerBlock);
    }

    private static EndpointElevationSnaps resolveEndpointSnaps(
            RoadNetwork network,
            RoadEdge edge,
            RoadNode startNode,
            RoadNode endNode,
            List<SegmentHeightInfo> heightInfos,
            Map<String, Integer> networkNodeElevations,
            ResolvedCrossSection crossSection,
            double unitsPerBlock,
            RoadGenerationPipelineHost host) {
        if (networkNodeElevations == null || networkNodeElevations.isEmpty()) {
            return null;
        }
        ResolvedCrossSection startSection = startNode != null
            ? RoadModelUtils.resolveCrossSectionAtNode(network, edge, startNode.getId(), host.config())
            : crossSection;
        ResolvedCrossSection endSection = endNode != null
            ? RoadModelUtils.resolveCrossSectionAtNode(network, edge, endNode.getId(), host.config())
            : crossSection;
        double startHalfWidth = RoadDimensionUtils.halfExtentFromCenter(
            (startSection != null ? startSection : crossSection).carriagewayWidth) * unitsPerBlock;
        double endHalfWidth = RoadDimensionUtils.halfExtentFromCenter(
            (endSection != null ? endSection : crossSection).carriagewayWidth) * unitsPerBlock;
        JunctionEndpointSnapTargets.ElevatedRoadIdResolver elevatedResolver = host::resolveElevatedRoadId;
        Integer startY = endpointSnapElevation(
            startNode, edge, network, networkNodeElevations, heightInfos, true, elevatedResolver);
        Integer endY = endpointSnapElevation(
            endNode, edge, network, networkNodeElevations, heightInfos, false, elevatedResolver);
        JunctionCorridorBuildContext trim = JunctionCorridorTrim.forEdge(
            network, edge, crossSection, host.config(), unitsPerBlock, host.coordinateTransformer());
        double skipStart = trim.endpointTrim().skipStart();
        double skipEnd = trim.endpointTrim().skipEnd();
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        double transition = RoadCorridorWidth.PORTAL_TRANSITION_CLEAR_BAND_BLOCKS * scale;
        double startFallbackBlend = EndpointElevationSnapResolver.blendRadius(startHalfWidth, unitsPerBlock);
        double endFallbackBlend = EndpointElevationSnapResolver.blendRadius(endHalfWidth, unitsPerBlock);
        double startCore = skipStart > 1e-9 ? skipStart : 0.0;
        double endCore = skipEnd > 1e-9 ? skipEnd : 0.0;
        double startBlend = startCore > 1e-9 ? startCore + transition : startFallbackBlend;
        double endBlend = endCore > 1e-9 ? endCore + transition : endFallbackBlend;
        return EndpointElevationSnapResolver.resolveForEdge(
            startNode,
            endNode,
            startY,
            endY,
            startBlend,
            endBlend,
            startCore,
            endCore);
    }

    /**
     * Elevated roads keep their solved deck profile through grade-separated nodes;
     * endpoint snaps would flatten the span toward the underpass network Y.
     */
    private static Integer endpointSnapElevation(
            RoadNode node,
            RoadEdge edge,
            RoadNetwork network,
            Map<String, Integer> networkNodeElevations,
            List<SegmentHeightInfo> heightInfos,
            boolean start,
            JunctionEndpointSnapTargets.ElevatedRoadIdResolver elevatedResolver) {
        if (JunctionEndpointSnapTargets.skipSnapForElevatedRoad(node, edge, network, elevatedResolver)) {
            return null;
        }
        return JunctionEndpointSnapTargets.snapTargetY(
            node, edge, network, networkNodeElevations, heightInfos, start, elevatedResolver);
    }

    private static String formatManualEndpointConflict(
            RoadNode startNode,
            RoadNode endNode,
            ProfileSolveResult heightCalculation,
            Map<String, Integer> networkNodeElevations) {
        StringBuilder sb = new StringBuilder("manual endpoint elevation conflict");
        List<Integer> build = heightCalculation != null ? heightCalculation.profileBuildHeights() : List.of();
        if (build != null && !build.isEmpty()) {
            int startDesignY = build.getFirst();
            int endDesignY = build.getLast();
            Integer startNetY = startNode != null && networkNodeElevations != null
                ? networkNodeElevations.get(startNode.getId()) : null;
            Integer endNetY = endNode != null && networkNodeElevations != null
                ? networkNodeElevations.get(endNode.getId()) : null;
            // 立交上跨方向与编辑纵断面高低矛盾时，给出明确中文排查建议
            String gsHint = buildGradeSeparationContradictionHint(startNode, startDesignY, startNetY);
            if (gsHint == null) {
                gsHint = buildGradeSeparationContradictionHint(endNode, endDesignY, endNetY);
            }
            if (gsHint != null) {
                sb.append(" — ").append(gsHint);
            }
            sb.append(" (startNode=").append(startNode != null ? startNode.getId() : "null")
                .append(" designY=").append(startDesignY)
                .append(" netY=").append(startNetY)
                .append(" manualY=").append(startNode != null ? startNode.getManualElevation() : null)
                .append(startNode != null && (startNode.isGradeSeparated() || startNode.isStackGradeSeparated())
                    ? " GS" : "")
                .append("; endNode=").append(endNode != null ? endNode.getId() : "null")
                .append(" designY=").append(endDesignY)
                .append(" netY=").append(endNetY)
                .append(" manualY=").append(endNode != null ? endNode.getManualElevation() : null)
                .append(endNode != null && (endNode.isGradeSeparated() || endNode.isStackGradeSeparated())
                    ? " GS" : "")
                .append(')');
        }
        return sb.toString();
    }

    private static String buildGradeSeparationContradictionHint(
            RoadNode node, int designY, Integer netY) {
        if (node == null || netY == null) {
            return null;
        }
        if ((node.isGradeSeparated() || node.isStackGradeSeparated()) && designY != netY) {
            String shortId = node.getId() != null && node.getId().length() > 8
                ? node.getId().substring(0, 8) : String.valueOf(node.getId());
            if (designY > netY) {
                return "立交节点 " + shortId + " 上跨设置与纵断面高低矛盾（编辑曲线 Y=" + designY
                    + " 高于下穿标高 Y=" + netY + "），请将上跨道路切换为当前道路或设为「自动」";
            }
            return "立交节点 " + shortId + " 上跨纵断面过低（编辑曲线 Y=" + designY
                + " 低于最小净空要求），请抬高上跨纵断面或调整立交设置";
        }
        return null;
    }
}
