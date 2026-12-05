package com.plot.plugin.road.benchmark;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.lamp.RoadLampCompiler;
import com.plot.plugin.road.lamp.RoadLampPlanner;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * PFC01/PGC03: 确定性完整生成结果摘要与精确坐标级差异定位工具。
 * <p>
 * 覆盖：
 * <ul>
 *   <li>放置坐标与目标材质、图层、覆盖优先级、清障用途；</li>
 *   <li>设计路面期望、结构面覆盖授权（surfaceOverlayAuthorizations）、路口广场参与边（junctionPlazaParticipantEdges）、
 *       桥梁期望桥面（expectedBridgeDeckSurfaces）、开放路肩净空顶高（openRoadClearanceTops）；</li>
 *   <li>隧道洞腔/衬砌期望及归属、嵌入式灯具设计；</li>
 *   <li>铁路设计运行线、路口铁轨授权（含参与边）；</li>
 *   <li>路灯放置坐标及终态接受路灯实例（acceptedRoadLamps）；</li>
 *   <li>节点标高、失败边、权威纵断面与关键建造标高（PreviewResult 捕获时）；</li>
 *   <li>完整终态验收指标（路面、隧道、铁路、桥梁、中央分隔带、边坡、路灯）。</li>
 * </ul>
 * 同时提供规范化文本导出与跨 Git SHA 文件级对比入口（供 Phase 2.6.2.5 全量跨版本等价性复测使用）。
 */
public final class GenerationResultDigest {
    private static final Comparator<BlockPos> POS_ORDER = Comparator
        .comparingInt(BlockPos::getX)
        .thenComparingInt(BlockPos::getY)
        .thenComparingInt(BlockPos::getZ);

    private final TreeMap<BlockPos, String> placements = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, String> layers = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, Integer> priorities = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, String> clearancePurposes = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, String> expectedSurfaces = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, String> surfaceOverlays = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, String> junctionPlazaParticipants = new TreeMap<>(POS_ORDER);
    private final List<String> expectedBridgeDecks = new ArrayList<>();
    private final TreeMap<BlockPos, Integer> openRoadClearanceTops = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, String> tunnelCavity = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, String> tunnelLining = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, String> embeddedLights = new TreeMap<>(POS_ORDER);
    private final List<String> railRuns = new ArrayList<>();
    private final List<String> authorizedJunctionRails = new ArrayList<>();
    private final List<String> streetlightBlocks = new ArrayList<>();
    private final List<String> acceptedRoadLamps = new ArrayList<>();
    private final TreeMap<String, Integer> nodeElevations = new TreeMap<>();
    private final List<String> failedEdges = new ArrayList<>();
    private final List<String> networkErrors = new ArrayList<>();
    private final TreeMap<String, String> edgeProfiles = new TreeMap<>();
    private final TreeMap<String, String> junctionManifests = new TreeMap<>();
    private final String acceptanceSummary;
    private final String sha256;

    private GenerationResultDigest(
            RoadGenerationResult result,
            Map<String, Integer> nodes,
            List<String> failedEdgeIds,
            List<String> errors,
            Map<String, RoadGenerationResult> perEdgeResults,
            Map<String, com.plot.plugin.road.JunctionBlocks> perJunctionResults) {
        if (result != null) {
            if (result.placementRecords != null) {
                for (Map.Entry<BlockPos, BlockRecord> e : result.placementRecords.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        placements.put(e.getKey().toImmutable(), String.valueOf(e.getValue().newBlockId));
                    }
                }
            }
            if (result.placementLayers != null) {
                for (Map.Entry<BlockPos, RoadSolidLayer> e : result.placementLayers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        layers.put(e.getKey().toImmutable(), e.getValue().name());
                    }
                }
            }
            if (result.placementMaterialPriorities != null) {
                for (Map.Entry<BlockPos, Integer> e : result.placementMaterialPriorities.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        priorities.put(e.getKey().toImmutable(), e.getValue());
                    }
                }
            }
            if (result.placementClearancePurposes != null) {
                for (Map.Entry<BlockPos, ClearancePurpose> e : result.placementClearancePurposes.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        clearancePurposes.put(e.getKey().toImmutable(), e.getValue().name());
                    }
                }
            }
            if (result.expectedRoadSurfaces != null) {
                for (Map.Entry<BlockPos, ExpectedRoadSurface> e : result.expectedRoadSurfaces.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        ExpectedRoadSurface s = e.getValue();
                        expectedSurfaces.put(
                            e.getKey().toImmutable(),
                            s.layer() + "|" + s.materialId() + "|" + s.roadId());
                    }
                }
            }
            if (result.surfaceOverlayAuthorizations != null) {
                for (Map.Entry<BlockPos, SurfaceOverlayAuthorization> e : result.surfaceOverlayAuthorizations.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        SurfaceOverlayAuthorization auth = e.getValue();
                        surfaceOverlays.put(
                            e.getKey().toImmutable(),
                            auth.overlayLayer() + "|" + auth.materialId() + "|" + auth.ownerId()
                                + "|" + auth.expectedSurfaceLayer() + "|" + auth.targetSurfaceOwnerId()
                                + "|perm=" + sortedJoin(auth.permittedSurfaceOwners()));
                    }
                }
            }
            if (result.junctionPlazaParticipantEdges != null) {
                for (Map.Entry<BlockPos, Set<String>> e : result.junctionPlazaParticipantEdges.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                        junctionPlazaParticipants.put(e.getKey().toImmutable(), sortedJoin(e.getValue()));
                    }
                }
            }
            if (result.expectedBridgeDeckSurfaces != null) {
                for (ExpectedRoadSurface s : result.expectedBridgeDeckSurfaces) {
                    if (s != null && s.position() != null) {
                        expectedBridgeDecks.add(
                            formatPos(s.position()) + "|" + s.layer() + "|" + s.materialId() + "|" + s.roadId());
                    }
                }
                expectedBridgeDecks.sort(String::compareTo);
            }
            if (result.openRoadClearanceTops != null) {
                for (Map.Entry<BlockPos, Integer> e : result.openRoadClearanceTops.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        openRoadClearanceTops.put(e.getKey().toImmutable(), e.getValue());
                    }
                }
            }
            if (result.expectedTunnelCavity != null) {
                for (BlockPos p : result.expectedTunnelCavity) {
                    if (p != null) {
                        BlockPos key = p.toImmutable();
                        Set<String> owners = result.expectedTunnelCavityOwners != null
                            ? result.expectedTunnelCavityOwners.get(key) : null;
                        tunnelCavity.put(key, sortedJoin(owners));
                    }
                }
            }
            if (result.expectedTunnelLining != null) {
                for (BlockPos p : result.expectedTunnelLining) {
                    if (p != null) {
                        BlockPos key = p.toImmutable();
                        Set<String> owners = result.expectedTunnelLiningOwners != null
                            ? result.expectedTunnelLiningOwners.get(key) : null;
                        tunnelLining.put(key, sortedJoin(owners));
                    }
                }
            }
            if (result.embeddedTunnelLightDesigns != null) {
                for (var e : result.embeddedTunnelLightDesigns.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        embeddedLights.put(e.getKey().toImmutable(), e.getValue().toString());
                    }
                }
            }
            if (result.expectedRailRuns != null) {
                for (int i = 0; i < result.expectedRailRuns.size(); i++) {
                    List<BlockPos> run = result.expectedRailRuns.get(i);
                    String owner = result.expectedRailRunEdgeId(i);
                    StringBuilder sb = new StringBuilder();
                    sb.append(owner).append(":");
                    if (run != null) {
                        for (BlockPos p : run) {
                            sb.append(formatPos(p)).append(";");
                        }
                    }
                    railRuns.add(sb.toString());
                }
                railRuns.sort(String::compareTo);
            }
            if (result.authorizedJunctionRails != null) {
                for (BlockPos p : result.authorizedJunctionRails) {
                    if (p != null) {
                        BlockPos key = p.toImmutable();
                        Set<String> participants = result.authorizedJunctionRailParticipants != null
                            ? result.authorizedJunctionRailParticipants.get(key)
                            : null;
                        authorizedJunctionRails.add(formatPos(key) + "|" + sortedJoin(participants));
                    }
                }
                authorizedJunctionRails.sort(String::compareTo);
            }
            if (result.streetlightBlocks != null) {
                for (BlockPos p : result.streetlightBlocks) {
                    if (p != null) {
                        streetlightBlocks.add(formatPos(p));
                    }
                }
                streetlightBlocks.sort(String::compareTo);
            }
            if (result.acceptedRoadLamps != null) {
                for (RoadLampPlanner.Candidate c : result.acceptedRoadLamps) {
                    if (c == null) {
                        continue;
                    }
                    StringBuilder sb = new StringBuilder();
                    ExpectedRoadSurface f = c.foundation();
                    sb.append(f != null ? formatPos(f.position()) + "|" + f.layer() + "|" + f.roadId() : "null")
                        .append("|deck=").append(c.bridgeDeck()).append("|v=");
                    if (c.voxels() != null) {
                        List<String> vox = new ArrayList<>(c.voxels().size());
                        for (RoadLampCompiler.Voxel v : c.voxels()) {
                            if (v != null) {
                                vox.add(formatPos(v.position()) + ":" + v.block());
                            }
                        }
                        vox.sort(String::compareTo);
                        sb.append(String.join(",", vox));
                    }
                    acceptedRoadLamps.add(sb.toString());
                }
                acceptedRoadLamps.sort(String::compareTo);
            }
            if (result.edgeId != null && !result.edgeId.isBlank() && !result.profileBuildHeights.isEmpty()) {
                edgeProfiles.put(result.edgeId, formatProfileSummary(result));
            }
            StringBuilder ctypes = new StringBuilder();
            if (result.constructionTypes != null) {
                for (int i = 0; i < result.constructionTypes.size(); i++) {
                    if (i > 0) ctypes.append(',');
                    ctypes.append(result.constructionTypes.get(i));
                }
            }
            this.acceptanceSummary = String.format(
                Locale.ROOT,
                "missingSurf=%d uncleared=%d unsupPave=%d orphanSlope=%d seamGap=%d structSlope=%d "
                    + "slopeCap=%d brokenSlope=%d unresSlope=%d needsWall=%d shoulderTraceGap=%d "
                    + "missingBridgeSup=%d lowClearBridgeEx=%d bridgeSupConf=%d "
                    + "medianMismatch=%d unsupMedian=%d medianClearConf=%d "
                    + "missingLining=%d unclearedCav=%d floatingLight=%d "
                    + "rails=%d railOrphan=%d railDisc=%d railUnsup=%d railSupUnk=%d "
                    + "railComp=%d railShortGap=%d railRunBrk=%d railExpRunBrk=%d "
                    + "lamps=%d acceptedLamps=%d manFeas=%s waterFeas=%s "
                    + "portals=%d/%d cut=%d fill=%d bridges=%d tunnels=%d dropped=%d "
                    + "len=%.2f/%.2f/%.2f/%.2f ctypes=[%s]",
                result.missingRoadSurfaceCount,
                result.unclearedObstructionCount,
                result.unsupportedPavementCount,
                result.orphanSlopePillarCount,
                result.roadShoulderSeamGapCount,
                result.structureInteriorSlopeCellCount,
                result.slopeBatterWidthCapCount,
                result.brokenSlopeSurfaceCount,
                result.unresolvedSlopeConstructionCount,
                result.needsRetainingWallCount,
                result.shoulderTraceGapCount,
                result.missingFinalBridgeSupportCount,
                result.lowClearanceBridgeSupportExemptionCount,
                result.finalBridgeSupportConflictCount,
                result.finalMedianMismatchCount,
                result.unsupportedFinalMedianColumnCount,
                result.finalMedianClearanceConflictCount,
                result.missingTunnelLiningCount,
                result.unclearedTunnelCavityCount,
                result.floatingTunnelLightCount,
                result.railBlockCount,
                result.railOrphanCount,
                result.railShapeDiscontinuityCount,
                result.railUnsupportedCount,
                result.railSupportUnknownCount,
                result.railComponentCount,
                result.railShortGapCount,
                result.railRunBreakCount,
                result.railExpectedRunBreakCount,
                result.streetlightCount,
                result.acceptedRoadLamps != null ? result.acceptedRoadLamps.size() : 0,
                result.manualEndpointConstraintFeasible,
                result.waterConstraintFeasible,
                result.portalFoundCount,
                result.portalNotFoundCount,
                result.cutVolume,
                result.fillVolume,
                result.bridgeCount,
                result.tunnelCount,
                result.droppedSolidCount,
                result.pathLength,
                result.bridgeLength,
                result.tunnelLength,
                result.normalRoadLength,
                ctypes);
        } else {
            this.acceptanceSummary = "null";
        }
        if (nodes != null) {
            for (Map.Entry<String, Integer> e : nodes.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    nodeElevations.put(e.getKey(), e.getValue());
                }
            }
        }
        if (failedEdgeIds != null) {
            for (String id : failedEdgeIds) {
                if (id != null && !id.isBlank()) {
                    failedEdges.add(id);
                }
            }
            failedEdges.sort(String::compareTo);
        }
        if (errors != null) {
            for (String err : errors) {
                if (err != null && !err.isBlank()) {
                    networkErrors.add(err);
                }
            }
            networkErrors.sort(String::compareTo);
        }
        if (perEdgeResults != null) {
            for (Map.Entry<String, RoadGenerationResult> e : perEdgeResults.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    edgeProfiles.put(e.getKey(), formatProfileSummary(e.getValue()));
                }
            }
        }
        if (perJunctionResults != null) {
            for (Map.Entry<String, com.plot.plugin.road.JunctionBlocks> e : perJunctionResults.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    var jb = e.getValue();
                    var m = jb.validationManifest();
                    var ctx = jb.constructionContext();
                    List<String> elevEdges = new ArrayList<>(jb.elevatedParticipantEdgeIds());
                    elevEdges.sort(String::compareTo);
                    String solidsSig = hashCanonicalCollection(jb.getSolids().primitives());
                    String elevSolidsSig = hashCanonicalCollection(jb.getElevatedSolids().primitives());
                    String surfExpSig = m != null ? hashCanonicalCollection(m.surfaceExpectations()) : "none";
                    String protSig = m != null ? hashCanonicalCollection(m.expectedProtectedBlocks()) : "none";
                    String portalSig = m != null ? hashCanonicalCollection(m.tunnelPortalSeeds()) : "none";
                    junctionManifests.put(e.getKey(), String.format(Locale.ROOT,
                        "solids=%d(%s) elevSolids=%d(%s) elevRoad=%s elevEdges=%s failClosed=%s jY=%d deckY=%s surfExp=%d(%s) prot=%d(%s) portals=%d(%s)",
                        jb.getSolids().primitives().size(),
                        solidsSig,
                        jb.getElevatedSolids().primitives().size(),
                        elevSolidsSig,
                        jb.resolvedElevatedRoadId(),
                        elevEdges,
                        ctx != null && ctx.failClosed(),
                        m != null ? m.junctionY() : 0,
                        m != null ? m.elevatedDeckY() : null,
                        m != null ? m.surfaceExpectations().size() : 0,
                        surfExpSig,
                        m != null ? m.expectedProtectedBlocks().size() : 0,
                        protSig,
                        m != null ? m.tunnelPortalSeeds().size() : 0,
                        portalSig));
                }
            }
        }
        this.sha256 = computeSha256();
    }

    public static GenerationResultDigest capture(RoadGenerationResult result) {
        return new GenerationResultDigest(result, null, null, null, null, null);
    }

    public static GenerationResultDigest capture(RoadNetworkGenerator.PreviewResult preview) {
        if (preview == null) {
            return new GenerationResultDigest(null, null, null, null, null, null);
        }
        List<String> failed = new ArrayList<>();
        List<String> errs = new ArrayList<>();
        Map<String, com.plot.plugin.road.JunctionBlocks> junctions = null;
        if (preview.networkResult() != null) {
            if (preview.networkResult().getFailedEdgeIds() != null) {
                failed.addAll(preview.networkResult().getFailedEdgeIds());
            }
            if (preview.networkResult().getSkippedEdgeIds() != null) {
                for (String sid : preview.networkResult().getSkippedEdgeIds()) {
                    errs.add("skippedEdge:" + sid);
                }
            }
            if (preview.networkResult().getSkippedJunctionIds() != null) {
                for (String sj : preview.networkResult().getSkippedJunctionIds()) {
                    errs.add("skippedJunction:" + sj);
                }
            }
            if (preview.networkResult().getFailClosedJunctionIds() != null) {
                for (String fc : preview.networkResult().getFailClosedJunctionIds()) {
                    errs.add("failClosedJunction:" + fc);
                }
            }
            if (preview.networkResult().getErrors() != null) {
                errs.addAll(preview.networkResult().getErrors());
            }
            junctions = preview.networkResult().getJunctionResults();
        }
        return new GenerationResultDigest(
            preview.aggregate(),
            preview.nodeElevations(),
            failed,
            errs,
            preview.edgeResults(),
            junctions);
    }

    public String sha256() {
        return sha256;
    }

    public int placementCount() {
        return placements.size();
    }

    public int nodeElevationCount() {
        return nodeElevations.size();
    }

    public int edgeProfileCount() {
        return edgeProfiles.size();
    }

    public List<String> diff(GenerationResultDigest other, int maxDiffs) {
        List<String> diffs = new ArrayList<>();
        if (other == null) {
            diffs.add("other digest is null");
            return diffs;
        }
        if (this.sha256.equals(other.sha256)) {
            return diffs;
        }
        diffPosMap("placement", this.placements, other.placements, diffs, maxDiffs);
        diffPosMap("layer", this.layers, other.layers, diffs, maxDiffs);
        diffPosMap("priority", this.priorities, other.priorities, diffs, maxDiffs);
        diffPosMap("clearancePurpose", this.clearancePurposes, other.clearancePurposes, diffs, maxDiffs);
        diffPosMap("expectedSurface", this.expectedSurfaces, other.expectedSurfaces, diffs, maxDiffs);
        diffPosMap("surfaceOverlay", this.surfaceOverlays, other.surfaceOverlays, diffs, maxDiffs);
        diffPosMap("junctionPlazaParticipants", this.junctionPlazaParticipants, other.junctionPlazaParticipants, diffs, maxDiffs);
        diffList("expectedBridgeDeck", this.expectedBridgeDecks, other.expectedBridgeDecks, diffs, maxDiffs);
        diffPosMap("openRoadClearanceTop", this.openRoadClearanceTops, other.openRoadClearanceTops, diffs, maxDiffs);
        diffPosMap("tunnelCavity", this.tunnelCavity, other.tunnelCavity, diffs, maxDiffs);
        diffPosMap("tunnelLining", this.tunnelLining, other.tunnelLining, diffs, maxDiffs);
        diffPosMap("embeddedLight", this.embeddedLights, other.embeddedLights, diffs, maxDiffs);
        diffStringMap("nodeElevation", this.nodeElevations, other.nodeElevations, diffs, maxDiffs);
        diffStringMap("edgeProfile", this.edgeProfiles, other.edgeProfiles, diffs, maxDiffs);
        diffList("railRuns", this.railRuns, other.railRuns, diffs, maxDiffs);
        diffList("authorizedJunctionRails", this.authorizedJunctionRails, other.authorizedJunctionRails, diffs, maxDiffs);
        diffList("streetlightBlocks", this.streetlightBlocks, other.streetlightBlocks, diffs, maxDiffs);
        diffList("acceptedRoadLamps", this.acceptedRoadLamps, other.acceptedRoadLamps, diffs, maxDiffs);
        diffList("failedEdges", this.failedEdges, other.failedEdges, diffs, maxDiffs);
        diffList("networkErrors", this.networkErrors, other.networkErrors, diffs, maxDiffs);
        diffStringMap("junctionManifests", this.junctionManifests, other.junctionManifests, diffs, maxDiffs);
        if (diffs.size() < maxDiffs && !this.acceptanceSummary.equals(other.acceptanceSummary)) {
            diffs.add("acceptance differ: before=[" + this.acceptanceSummary + "] after=[" + other.acceptanceSummary + "]");
        }
        return diffs;
    }

    /**
     * PGC03: 导出规范化行文本，供跨 Git SHA / worktree 离线落盘与精确差异比对（Phase 2.6.2.5 使用）。
     */
    public List<String> toCanonicalLines() {
        List<String> lines = new ArrayList<>();
        lines.add("SHA256=" + sha256);
        lines.add("ACC=" + acceptanceSummary);
        appendPosMapLines(lines, "P", placements);
        appendPosMapLines(lines, "L", layers);
        appendPosMapLines(lines, "R", priorities);
        appendPosMapLines(lines, "C", clearancePurposes);
        appendPosMapLines(lines, "S", expectedSurfaces);
        appendPosMapLines(lines, "OV", surfaceOverlays);
        appendPosMapLines(lines, "JP", junctionPlazaParticipants);
        appendListLines(lines, "BD", expectedBridgeDecks);
        appendPosMapLines(lines, "OC", openRoadClearanceTops);
        appendPosMapLines(lines, "TC", tunnelCavity);
        appendPosMapLines(lines, "TL", tunnelLining);
        appendPosMapLines(lines, "EL", embeddedLights);
        for (var e : nodeElevations.entrySet()) {
            lines.add("NE|" + e.getKey() + "=" + e.getValue());
        }
        for (var e : edgeProfiles.entrySet()) {
            lines.add("EP|" + e.getKey() + "=" + e.getValue());
        }
        for (var e : junctionManifests.entrySet()) {
            lines.add("JM|" + e.getKey() + "=" + e.getValue());
        }
        appendListLines(lines, "RR", railRuns);
        appendListLines(lines, "JR", authorizedJunctionRails);
        appendListLines(lines, "SL", streetlightBlocks);
        appendListLines(lines, "AL", acceptedRoadLamps);
        appendListLines(lines, "FE", failedEdges);
        appendListLines(lines, "ERR", networkErrors);
        return lines;
    }

    public void writeToFile(Path path) throws IOException {
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        Files.write(path, toCanonicalLines(), StandardCharsets.UTF_8);
    }

    /**
     * PGC03: 跨 Git SHA 规范化文件比对入口；返回首批具体键值差异（空列表表示完全等价）。
     */
    public static List<String> diffCanonicalFiles(Path beforeFile, Path afterFile, int maxDiffs) throws IOException {
        List<String> beforeLines = Files.readAllLines(beforeFile, StandardCharsets.UTF_8);
        List<String> afterLines = Files.readAllLines(afterFile, StandardCharsets.UTF_8);
        List<String> diffs = new ArrayList<>();
        if (!beforeLines.isEmpty() && !afterLines.isEmpty()
                && beforeLines.getFirst().equals(afterLines.getFirst())) {
            return diffs;
        }
        TreeMap<String, String> beforeMap = parseCanonicalLines(beforeLines);
        TreeMap<String, String> afterMap = parseCanonicalLines(afterLines);
        for (Map.Entry<String, String> e : beforeMap.entrySet()) {
            if (diffs.size() >= maxDiffs) {
                return diffs;
            }
            String other = afterMap.get(e.getKey());
            if (!Objects.equals(e.getValue(), other)) {
                diffs.add(e.getKey() + ": " + e.getValue() + " -> " + other);
            }
        }
        for (Map.Entry<String, String> e : afterMap.entrySet()) {
            if (diffs.size() >= maxDiffs) {
                return diffs;
            }
            if (!beforeMap.containsKey(e.getKey())) {
                diffs.add(e.getKey() + ": null -> " + e.getValue());
            }
        }
        return diffs;
    }

    private static TreeMap<String, String> parseCanonicalLines(List<String> lines) {
        TreeMap<String, String> map = new TreeMap<>();
        int listIdx = 0;
        for (String line : lines) {
            if (line == null || line.isBlank() || line.startsWith("SHA256=")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0) {
                map.put(line.substring(0, eq), line.substring(eq + 1));
            } else {
                map.put("LINE#" + (listIdx++), line);
            }
        }
        return map;
    }

    private static String formatProfileSummary(RoadGenerationResult edge) {
        StringBuilder sb = new StringBuilder();
        sb.append("manFeas=").append(edge.manualEndpointConstraintFeasible)
            .append(",waterFeas=").append(edge.waterConstraintFeasible)
            .append(",bpActive=").append(edge.buildProfile != null && edge.buildProfile.isActive())
            .append(",n=").append(edge.profileBuildHeights.size());
        if (!edge.profileDistances.isEmpty()) {
            sb.append(",dist=[");
            int n = edge.profileDistances.size();
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(String.format(Locale.ROOT, "%.2f", edge.profileDistances.get(i)));
            }
            sb.append(']');
        }
        if (!edge.profileBuildHeights.isEmpty()) {
            sb.append(",buildY=[");
            int n = edge.profileBuildHeights.size();
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(edge.profileBuildHeights.get(i));
            }
            sb.append(']');
        }
        if (!edge.profileDesignElevations.isEmpty()) {
            sb.append(",designY=[");
            int n = edge.profileDesignElevations.size();
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(String.format(Locale.ROOT, "%.3f", edge.profileDesignElevations.get(i)));
            }
            sb.append(']');
        }
        return sb.toString();
    }

    private static <V> void diffPosMap(
            String section,
            TreeMap<BlockPos, V> a,
            TreeMap<BlockPos, V> b,
            List<String> diffs,
            int maxDiffs) {
        if (diffs.size() >= maxDiffs) {
            return;
        }
        for (Map.Entry<BlockPos, V> e : a.entrySet()) {
            if (diffs.size() >= maxDiffs) {
                return;
            }
            BlockPos pos = e.getKey();
            V otherVal = b.get(pos);
            if (!Objects.equals(e.getValue(), otherVal)) {
                diffs.add(section + "@" + formatPos(pos) + ": " + e.getValue() + " -> " + otherVal);
            }
        }
        for (Map.Entry<BlockPos, V> e : b.entrySet()) {
            if (diffs.size() >= maxDiffs) {
                return;
            }
            BlockPos pos = e.getKey();
            if (!a.containsKey(pos)) {
                diffs.add(section + "@" + formatPos(pos) + ": null -> " + e.getValue());
            }
        }
    }

    private static <V> void diffStringMap(
            String section,
            TreeMap<String, V> a,
            TreeMap<String, V> b,
            List<String> diffs,
            int maxDiffs) {
        if (diffs.size() >= maxDiffs) {
            return;
        }
        for (Map.Entry<String, V> e : a.entrySet()) {
            if (diffs.size() >= maxDiffs) {
                return;
            }
            V otherVal = b.get(e.getKey());
            if (!Objects.equals(e.getValue(), otherVal)) {
                diffs.add(section + "[" + e.getKey() + "]: " + e.getValue() + " -> " + otherVal);
            }
        }
        for (Map.Entry<String, V> e : b.entrySet()) {
            if (diffs.size() >= maxDiffs) {
                return;
            }
            if (!a.containsKey(e.getKey())) {
                diffs.add(section + "[" + e.getKey() + "]: null -> " + e.getValue());
            }
        }
    }

    private static void diffList(
            String section,
            List<String> a,
            List<String> b,
            List<String> diffs,
            int maxDiffs) {
        if (diffs.size() >= maxDiffs || a.equals(b)) {
            return;
        }
        int max = Math.max(a.size(), b.size());
        for (int i = 0; i < max && diffs.size() < maxDiffs; i++) {
            String va = i < a.size() ? a.get(i) : null;
            String vb = i < b.size() ? b.get(i) : null;
            if (!Objects.equals(va, vb)) {
                diffs.add(section + "[" + i + "]: " + va + " -> " + vb);
            }
        }
    }

    private static <V> void appendPosMapLines(List<String> lines, String tag, TreeMap<BlockPos, V> map) {
        for (Map.Entry<BlockPos, V> e : map.entrySet()) {
            lines.add(tag + "|" + formatPos(e.getKey()) + "=" + e.getValue());
        }
    }

    private static void appendListLines(List<String> lines, String tag, List<String> list) {
        for (int i = 0; i < list.size(); i++) {
            lines.add(tag + "|" + i + "=" + list.get(i));
        }
    }

    private String computeSha256() {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            feedPosMap(md, "P", placements);
            feedPosMap(md, "L", layers);
            feedPosMap(md, "R", priorities);
            feedPosMap(md, "C", clearancePurposes);
            feedPosMap(md, "S", expectedSurfaces);
            feedPosMap(md, "OV", surfaceOverlays);
            feedPosMap(md, "JP", junctionPlazaParticipants);
            feedList(md, "BD", expectedBridgeDecks);
            feedPosMap(md, "OC", openRoadClearanceTops);
            feedPosMap(md, "TC", tunnelCavity);
            feedPosMap(md, "TL", tunnelLining);
            feedPosMap(md, "EL", embeddedLights);
            feedStringMap(md, "NE", nodeElevations);
            feedStringMap(md, "EP", edgeProfiles);
            feedList(md, "RR", railRuns);
            feedList(md, "JR", authorizedJunctionRails);
            feedList(md, "SL", streetlightBlocks);
            feedList(md, "AL", acceptedRoadLamps);
            feedList(md, "FE", failedEdges);
            feedList(md, "ERR", networkErrors);
            update(md, "ACC:" + acceptanceSummary + "\n");
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static <V> void feedPosMap(MessageDigest md, String tag, TreeMap<BlockPos, V> map) {
        update(md, tag + ":" + map.size() + "\n");
        for (Map.Entry<BlockPos, V> e : map.entrySet()) {
            update(md, formatPos(e.getKey()) + "=" + e.getValue() + "\n");
        }
    }

    private static <V> void feedStringMap(MessageDigest md, String tag, TreeMap<String, V> map) {
        update(md, tag + ":" + map.size() + "\n");
        for (Map.Entry<String, V> e : map.entrySet()) {
            update(md, e.getKey() + "=" + e.getValue() + "\n");
        }
    }

    private static void feedList(MessageDigest md, String tag, List<String> list) {
        update(md, tag + ":" + list.size() + "\n");
        for (String item : list) {
            update(md, item + "\n");
        }
    }

    private static void update(MessageDigest md, String text) {
        md.update(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String sortedJoin(Set<String> set) {
        if (set == null || set.isEmpty()) {
            return "";
        }
        List<String> list = new ArrayList<>(set);
        list.sort(String::compareTo);
        return String.join(",", list);
    }

    private static String formatPos(BlockPos pos) {
        return pos == null ? "null" : "(" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ")";
    }

    /** IEC04: 对集合元素按确定性字典序计算内容指纹（覆盖位置、材质、归属与方向，而非仅比较数量）。 */
    private static String hashCanonicalCollection(Iterable<?> items) {
        if (items == null) {
            return "empty";
        }
        List<String> canonical = new ArrayList<>();
        for (Object item : items) {
            canonical.add(String.valueOf(item));
        }
        if (canonical.isEmpty()) {
            return "empty";
        }
        canonical.sort(String::compareTo);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String s : canonical) {
                update(md, s + "\n");
            }
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
