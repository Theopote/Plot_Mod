package com.plot.plugin.road.benchmark;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * PFC01: 确定性完整生成结果摘要与差异定位工具。
 * <p>
 * 比较最终放置坐标/材质、图层、覆盖优先级、清障用途、路面期望、隧道洞腔与衬砌期望及归属、
 * 嵌入式灯具设计、铁路设计运行线、路口铁轨授权、路灯放置及终态验收计数；
 * 出现差异时输出首批具体世界坐标及变化内容，而非仅报告哈希不同。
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
    private final TreeMap<BlockPos, String> tunnelCavity = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, String> tunnelLining = new TreeMap<>(POS_ORDER);
    private final TreeMap<BlockPos, String> embeddedLights = new TreeMap<>(POS_ORDER);
    private final List<String> railRuns = new ArrayList<>();
    private final List<String> authorizedJunctionRails = new ArrayList<>();
    private final List<String> streetlightBlocks = new ArrayList<>();
    private final String acceptanceSummary;
    private final String sha256;

    private GenerationResultDigest(RoadGenerationResult result) {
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
                        authorizedJunctionRails.add(formatPos(p));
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
            this.acceptanceSummary = String.format(
                "missingSurf=%d uncleared=%d missingLining=%d unclearedCav=%d floatingLight=%d "
                    + "rails=%d railOrphan=%d railDisc=%d railUnsup=%d railRunBreak=%d lamps=%d",
                result.missingRoadSurfaceCount,
                result.unclearedObstructionCount,
                result.missingTunnelLiningCount,
                result.unclearedTunnelCavityCount,
                result.floatingTunnelLightCount,
                result.railBlockCount,
                result.railOrphanCount,
                result.railShapeDiscontinuityCount,
                result.railUnsupportedCount,
                result.railExpectedRunBreakCount,
                result.streetlightCount);
        } else {
            this.acceptanceSummary = "null";
        }
        this.sha256 = computeSha256();
    }

    public static GenerationResultDigest capture(RoadGenerationResult result) {
        return new GenerationResultDigest(result);
    }

    public String sha256() {
        return sha256;
    }

    public int placementCount() {
        return placements.size();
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
        diffMap("placement", this.placements, other.placements, diffs, maxDiffs);
        diffMap("layer", this.layers, other.layers, diffs, maxDiffs);
        diffMap("priority", this.priorities, other.priorities, diffs, maxDiffs);
        diffMap("clearancePurpose", this.clearancePurposes, other.clearancePurposes, diffs, maxDiffs);
        diffMap("expectedSurface", this.expectedSurfaces, other.expectedSurfaces, diffs, maxDiffs);
        diffMap("tunnelCavity", this.tunnelCavity, other.tunnelCavity, diffs, maxDiffs);
        diffMap("tunnelLining", this.tunnelLining, other.tunnelLining, diffs, maxDiffs);
        diffMap("embeddedLight", this.embeddedLights, other.embeddedLights, diffs, maxDiffs);
        if (diffs.size() < maxDiffs && !this.railRuns.equals(other.railRuns)) {
            diffs.add("railRuns differ: before=" + this.railRuns.size() + " after=" + other.railRuns.size());
        }
        if (diffs.size() < maxDiffs && !this.authorizedJunctionRails.equals(other.authorizedJunctionRails)) {
            diffs.add("authorizedJunctionRails differ: before=" + this.authorizedJunctionRails.size()
                + " after=" + other.authorizedJunctionRails.size());
        }
        if (diffs.size() < maxDiffs && !this.streetlightBlocks.equals(other.streetlightBlocks)) {
            diffs.add("streetlightBlocks differ: before=" + this.streetlightBlocks.size()
                + " after=" + other.streetlightBlocks.size());
        }
        if (diffs.size() < maxDiffs && !this.acceptanceSummary.equals(other.acceptanceSummary)) {
            diffs.add("acceptance differ: before=[" + this.acceptanceSummary + "] after=[" + other.acceptanceSummary + "]");
        }
        return diffs;
    }

    private static <V> void diffMap(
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

    private String computeSha256() {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            feedMap(md, "P", placements);
            feedMap(md, "L", layers);
            feedMap(md, "R", priorities);
            feedMap(md, "C", clearancePurposes);
            feedMap(md, "S", expectedSurfaces);
            feedMap(md, "TC", tunnelCavity);
            feedMap(md, "TL", tunnelLining);
            feedMap(md, "EL", embeddedLights);
            feedList(md, "RR", railRuns);
            feedList(md, "AJR", authorizedJunctionRails);
            feedList(md, "SL", streetlightBlocks);
            md.update(acceptanceSummary.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static <V> void feedMap(MessageDigest md, String tag, TreeMap<BlockPos, V> map) {
        md.update(tag.getBytes(StandardCharsets.UTF_8));
        for (Map.Entry<BlockPos, V> e : map.entrySet()) {
            String line = formatPos(e.getKey()) + "=" + e.getValue() + "\n";
            md.update(line.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void feedList(MessageDigest md, String tag, List<String> list) {
        md.update(tag.getBytes(StandardCharsets.UTF_8));
        for (String item : list) {
            md.update((item + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String sortedJoin(Set<String> items) {
        if (items == null || items.isEmpty()) {
            return "";
        }
        List<String> sorted = new ArrayList<>(items);
        sorted.sort(String::compareTo);
        return String.join(",", sorted);
    }

    private static String formatPos(BlockPos pos) {
        return pos == null ? "null" : "(" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ")";
    }
}
