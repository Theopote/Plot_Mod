package com.plot.plugin.road.benchmark;

import com.plot.core.command.BlockRecord;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Phase 2.6.2.5 跨 Git SHA 规范化生成结果导出器（兼容 1d1d8a7 / 5c9446e / 5146b3e / 当前提交）。
 * <p>
 * 仅使用 4 个历史提交均存在的公共 API，并按确定性世界坐标/节点位置归一化，
 * 以便在不同 Git worktree 下导出并做精确逐坐标差异比对。
 */
public final class CrossShaEquivalenceExporter {
    private static final List<String> EXTENDED_IDS = List.of("G01", "C04_SMOOTH", "M03", "F02");
    private static final Comparator<BlockPos> POS_ORDER = Comparator
        .comparingInt(BlockPos::getX)
        .thenComparingInt(BlockPos::getY)
        .thenComparingInt(BlockPos::getZ);

    private CrossShaEquivalenceExporter() {
    }

    public static void main(String[] args) throws Exception {
        Path outDir = Path.of(args.length > 0 ? args[0] : "build/cross-sha");
        Files.createDirectories(outDir);

        // 1) N01 (100-edge chain)
        exportOne(
            outDir,
            "N01",
            RoadNetworkBenchmarkFactory.chainNetwork(100),
            RoadBenchmarkHarness.benchmarkConfig(),
            new com.plot.core.terrain.FlatTerrainSampler(64));

        // 2) Extended scenarios (G01, C04_SMOOTH, M03, F02) — compatible with 1d1d8a7+
        for (var spec : RoadBenchmarkScenarioCatalog.allExtendedScenarios(false)) {
            if (EXTENDED_IDS.contains(spec.id())) {
                exportOne(outDir, spec.id(), spec.networkSupplier().get(), spec.config(), spec.terrain());
            }
        }
    }

    private static void exportOne(
            Path outDir,
            String id,
            RoadNetwork network,
            com.plot.plugin.config.RoadSystemConfig config,
            com.plot.core.terrain.TerrainSampler terrain) throws Exception {
        RoadGenerator gen = new RoadGenerator(
            config,
            IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);
        var preview = netGen.generatePreview(network, terrain);
        List<String> lines = serialize(id, network, preview);
        Path outFile = outDir.resolve(id + ".canon.txt");
        Files.write(outFile, lines, StandardCharsets.UTF_8);
        System.out.println("[CrossShaExport] " + id + " " + lines.getFirst() + " placements="
            + preview.aggregate().placementRecords.size());
    }

    private static List<String> serialize(
            String id,
            RoadNetwork network,
            RoadNetworkGenerator.PreviewResult preview) throws Exception {
        RoadGenerationResult r = preview.aggregate();
        TreeMap<BlockPos, String> placements = new TreeMap<>(POS_ORDER);
        r.placementRecords.forEach((k, v) -> {
            if (k != null && v != null) {
                placements.put(k.toImmutable(), String.valueOf(v.newBlockId));
            }
        });
        TreeMap<BlockPos, String> layers = new TreeMap<>(POS_ORDER);
        r.placementLayers.forEach((k, v) -> {
            if (k != null && v != null) {
                layers.put(k.toImmutable(), v.name());
            }
        });
        TreeMap<BlockPos, Integer> priorities = new TreeMap<>(POS_ORDER);
        r.placementMaterialPriorities.forEach((k, v) -> {
            if (k != null && v != null) {
                priorities.put(k.toImmutable(), v);
            }
        });
        TreeMap<BlockPos, String> purposes = new TreeMap<>(POS_ORDER);
        r.placementClearancePurposes.forEach((k, v) -> {
            if (k != null && v != null) {
                purposes.put(k.toImmutable(), v.name());
            }
        });
        List<String> cavity = new ArrayList<>();
        for (BlockPos p : r.expectedTunnelCavity) {
            if (p != null) {
                cavity.add(fmtPos(p));
            }
        }
        cavity.sort(String::compareTo);
        List<String> lining = new ArrayList<>();
        for (BlockPos p : r.expectedTunnelLining) {
            if (p != null) {
                lining.add(fmtPos(p));
            }
        }
        lining.sort(String::compareTo);
        List<String> lamps = new ArrayList<>();
        for (BlockPos p : r.streetlightBlocks) {
            if (p != null) {
                lamps.add(fmtPos(p));
            }
        }
        lamps.sort(String::compareTo);
        TreeMap<String, Integer> nodeYByPos = new TreeMap<>();
        if (preview.nodeElevations() != null) {
            for (Map.Entry<String, Integer> e : preview.nodeElevations().entrySet()) {
                RoadNode node = network.getNode(e.getKey());
                if (node != null && node.getPosition() != null && e.getValue() != null) {
                    String posKey = String.format(Locale.ROOT, "%.2f,%.2f", node.getPosition().x, node.getPosition().y);
                    nodeYByPos.put(posKey, e.getValue());
                }
            }
        }
        String acc = String.format(
            Locale.ROOT,
            "missingSurf=%d uncleared=%d missingLining=%d unclearedCav=%d floatingLight=%d "
                + "rails=%d railOrphan=%d railDisc=%d railUnsup=%d railRunBreak=%d lamps=%d",
            r.missingRoadSurfaceCount,
            r.unclearedObstructionCount,
            r.missingTunnelLiningCount,
            r.unclearedTunnelCavityCount,
            r.floatingTunnelLightCount,
            r.railBlockCount,
            r.railOrphanCount,
            r.railShapeDiscontinuityCount,
            r.railUnsupportedCount,
            r.railExpectedRunBreakCount,
            r.streetlightCount);

        List<String> body = new ArrayList<>();
        body.add("SCENARIO=" + id);
        body.add("ACC=" + acc);
        for (var e : nodeYByPos.entrySet()) {
            body.add("NE|" + e.getKey() + "=" + e.getValue());
        }
        for (var e : placements.entrySet()) {
            body.add("P|" + fmtPos(e.getKey()) + "=" + e.getValue());
        }
        for (var e : layers.entrySet()) {
            body.add("L|" + fmtPos(e.getKey()) + "=" + e.getValue());
        }
        for (var e : priorities.entrySet()) {
            body.add("R|" + fmtPos(e.getKey()) + "=" + e.getValue());
        }
        for (var e : purposes.entrySet()) {
            body.add("C|" + fmtPos(e.getKey()) + "=" + e.getValue());
        }
        for (int i = 0; i < cavity.size(); i++) {
            body.add("TC|" + i + "=" + cavity.get(i));
        }
        for (int i = 0; i < lining.size(); i++) {
            body.add("TL|" + i + "=" + lining.get(i));
        }
        for (int i = 0; i < lamps.size(); i++) {
            body.add("SL|" + i + "=" + lamps.get(i));
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (String line : body) {
            md.update((line + "\n").getBytes(StandardCharsets.UTF_8));
        }
        String sha = HexFormat.of().formatHex(md.digest());
        List<String> out = new ArrayList<>(body.size() + 1);
        out.add("SHA256=" + sha);
        out.addAll(body);
        return out;
    }

    private static String fmtPos(BlockPos p) {
        return "(" + p.getX() + "," + p.getY() + "," + p.getZ() + ")";
    }
}
