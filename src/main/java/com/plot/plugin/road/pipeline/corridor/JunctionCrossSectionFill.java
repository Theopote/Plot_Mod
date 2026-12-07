package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.core.material.MaterialMixResolver;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.FilletArcSweep;
import com.plot.plugin.road.JunctionCornerRadius;
import com.plot.plugin.road.JunctionGeometryResult;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.RoadSlopeUtils;
import com.plot.plugin.road.RoadTerrainClearanceUtils;
import com.plot.plugin.road.alignment.RoadJunctionCenterlineResolver;
import com.plot.plugin.road.geometry.RoadCorridorWidth;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionResolver;
import com.plot.plugin.road.pipeline.construction.RoadConstructionHeuristics;
import com.plot.plugin.road.pipeline.construction.RoadEarthworkPolicy;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.road.tunnel.TunnelColumnConstruction;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Stamps full cross-section surface bands and shoulder batters inside junction fill polygons.
 * Shoulder batters route through {@link SlopeProfileSample} → {@link SlopeSurfaceConsolidator}
 * → consolidated column emission (same path as corridor edges).
 */
public final class JunctionCrossSectionFill {
    /**
     * World/canvas-unit overhang past a segment endpoint still accepted as on-approach.
     * Fixed distance (not a fraction of segment length) so densify density cannot change ownership.
     */
    static final double APPROACH_ENDPOINT_TOLERANCE = 0.75;

    /**
     * Extra along-chain slack at an interior polyline vertex (beyond {@link #APPROACH_ENDPOINT_TOLERANCE}).
     * Caps the free pass so far tangent-ray samples like (40,-1) on a (0,0)→(30,0)→(30,30) bend
     * cannot claim carriageway via an unlimited interior-vertex waiver.
     */
    static final double INTERIOR_VERTEX_ALONG_SLACK = 1.0;

    private JunctionCrossSectionFill() {
    }

    public interface MaterialResolver {
        String resolve(String materialId);

        BlockPos canvasToBlockPos(Vec2d planPoint);
    }

    /**
     * 边坡列清障上限：封闭隧道列返回洞顶 cap；开敞列返回 null（露天到地表）；
     * 立交列可返回上层承重约束。禁止整路口共用一个 maxClearY。
     */
    @FunctionalInterface
    public interface ColumnClearCapResolver {
        Integer resolve(ColumnKey column, Vec2d planPoint, int designSurfaceY);
    }

    /**
     * @return true when a surface layer was stamped at {@code junctionY}
     */
    public static boolean fillCell(
            RoadSolidModel solids,
            Vec2d cellPoint,
            int junctionY,
            String nodeId,
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            MaterialResolver materials,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver,
            double unitsPerBlock,
            TerrainSampler terrain,
            int tunnelThreshold,
            int bridgeThreshold,
            String fillMaterialId) {
        return fillCell(
            solids, cellPoint, junctionY, nodeId, edges, network, config, materials, columnResolver,
            unitsPerBlock, terrain, tunnelThreshold, bridgeThreshold, fillMaterialId, null);
    }

    public static boolean fillCell(
            RoadSolidModel solids,
            Vec2d cellPoint,
            int junctionY,
            String nodeId,
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            MaterialResolver materials,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver,
            double unitsPerBlock,
            TerrainSampler terrain,
            int tunnelThreshold,
            int bridgeThreshold,
            String fillMaterialId,
            Integer maxClearY) {
        return fillCell(
            solids, cellPoint, junctionY, nodeId, edges, network, config, materials, columnResolver,
            unitsPerBlock, terrain, tunnelThreshold, bridgeThreshold, fillMaterialId, maxClearY, junctionY);
    }

    /**
     * @param surfaceY 本格路面标高；倒圆补铺可为路缘放样值，核区一般为 {@code junctionY}
     */
    public static boolean fillCell(
            RoadSolidModel solids,
            Vec2d cellPoint,
            int junctionY,
            String nodeId,
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            MaterialResolver materials,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver,
            double unitsPerBlock,
            TerrainSampler terrain,
            int tunnelThreshold,
            int bridgeThreshold,
            String fillMaterialId,
            Integer maxClearY,
            int surfaceY) {
        return fillCell(solids, cellPoint, junctionY, nodeId, edges, network, config, materials,
            columnResolver, unitsPerBlock, terrain, tunnelThreshold, bridgeThreshold, fillMaterialId,
            maxClearY, surfaceY, RoadJunctionCenterlineResolver.forNetwork(network));
    }

    /** Reuse a generation-local centerline resolver across every plaza voxel. */
    public static boolean fillCell(
            RoadSolidModel solids, Vec2d cellPoint, int junctionY, String nodeId,
            List<RoadEdge> edges, RoadNetwork network, RoadSystemConfig config, MaterialResolver materials,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver, double unitsPerBlock,
            TerrainSampler terrain, int tunnelThreshold, int bridgeThreshold, String fillMaterialId,
            Integer maxClearY, int surfaceY, Function<RoadEdge, List<Vec2d>> centerlineResolver) {
        return fillCellResult(
            solids, cellPoint, junctionY, nodeId, edges, network, config, materials,
            columnResolver, unitsPerBlock, terrain, tunnelThreshold, bridgeThreshold, fillMaterialId,
            maxClearY, surfaceY, centerlineResolver).isPresent();
    }

    /**
     * Stamp plaza cell and return the surface layer actually applied (for expectations /
     * avoiding a second resolveSurfaceLayer pass).
     */
    public static Optional<RoadSolidLayer> fillCellResult(
            RoadSolidModel solids, Vec2d cellPoint, int junctionY, String nodeId,
            List<RoadEdge> edges, RoadNetwork network, RoadSystemConfig config, MaterialResolver materials,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver, double unitsPerBlock,
            TerrainSampler terrain, int tunnelThreshold, int bridgeThreshold, String fillMaterialId,
            Integer maxClearY, int surfaceY, Function<RoadEdge, List<Vec2d>> centerlineResolver) {
        return fillCellResult(
            solids, cellPoint, junctionY, nodeId, edges, network, config, materials,
            columnResolver, unitsPerBlock, terrain, tunnelThreshold, bridgeThreshold, fillMaterialId,
            maxClearY, surfaceY, centerlineResolver, JunctionBandContext.NONE, null);
    }

    /**
     * Stamp with a generation-local {@link JunctionBandContext} so beyond-hard outer bands
     * only apply inside real fillet / seam columns.
     */
    public static Optional<RoadSolidLayer> fillCellResult(
            RoadSolidModel solids, Vec2d cellPoint, int junctionY, String nodeId,
            List<RoadEdge> edges, RoadNetwork network, RoadSystemConfig config, MaterialResolver materials,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver, double unitsPerBlock,
            TerrainSampler terrain, int tunnelThreshold, int bridgeThreshold, String fillMaterialId,
            Integer maxClearY, int surfaceY, Function<RoadEdge, List<Vec2d>> centerlineResolver,
            JunctionBandContext bandContext) {
        return fillCellResult(
            solids, cellPoint, junctionY, nodeId, edges, network, config, materials,
            columnResolver, unitsPerBlock, terrain, tunnelThreshold, bridgeThreshold, fillMaterialId,
            maxClearY, surfaceY, centerlineResolver, bandContext, null);
    }

    /**
     * Full stamp path. When {@code hints} carries a pre-resolved widest edge/section, skip
     * per-voxel widest-road queries (SBC06).
     */
    public static Optional<RoadSolidLayer> fillCellResult(
            RoadSolidModel solids, Vec2d cellPoint, int junctionY, String nodeId,
            List<RoadEdge> edges, RoadNetwork network, RoadSystemConfig config, MaterialResolver materials,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver, double unitsPerBlock,
            TerrainSampler terrain, int tunnelThreshold, int bridgeThreshold, String fillMaterialId,
            Integer maxClearY, int surfaceY, Function<RoadEdge, List<Vec2d>> centerlineResolver,
            JunctionBandContext bandContext,
            JunctionBandContext.GenerationHints hints) {
        if (solids == null || cellPoint == null || nodeId == null || edges == null || edges.isEmpty()
                || network == null || config == null || materials == null || terrain == null) {
            return Optional.empty();
        }
        // fail-closed：禁止破坏性施工时不得先铺装再只停开挖，避免路面埋进未清天然山体却 stamped=true。
        if (maxClearY != null && maxClearY == JunctionConstructionContext.CLEAR_DENIED) {
            return Optional.empty();
        }
        int stampY = surfaceY;

        RoadEdge widestEdge = hints != null && hints.widestEdge() != null
            ? hints.widestEdge()
            : selectWidestEdge(edges, network, config, nodeId);
        ResolvedCrossSection widestSection = hints != null && hints.widestSection() != null
            ? hints.widestSection()
            : (widestEdge != null
                ? RoadModelUtils.resolveCrossSectionAtNode(network, widestEdge, nodeId, config)
                : null);
        BandOwnership ownership = resolveBandOwnership(
            cellPoint, nodeId, edges, network, config, unitsPerBlock, centerlineResolver,
            bandContext != null ? bandContext : JunctionBandContext.NONE);
        RoadSolidLayer stampedLayer;
        if (ownership == null || ownership.band().isEmpty()) {
            stampPlazaRoad(solids, cellPoint, stampY, widestSection, widestEdge, materials);
            stampedLayer = RoadSolidLayer.ROAD;
        } else {
            ResolvedCrossSection.SurfaceBandSpec spec = ownership.band().get();
            stampedLayer = spec.layer();
            // 行车道：路口统一用最宽道路材质；外侧条带跟候选进口断面
            if (spec.layer() == RoadSolidLayer.ROAD && widestSection != null) {
                stampPlazaRoad(solids, cellPoint, stampY, widestSection, widestEdge, materials);
            } else {
                stampSurfaceBand(
                    solids, cellPoint, stampY, spec, ownership.edge().getId(), materials);
            }
        }
        gradeColumn(
            solids, cellPoint, stampY, fillMaterialId, columnResolver, terrain, tunnelThreshold, bridgeThreshold,
            maxClearY);
        return Optional.of(stampedLayer);
    }

    public static RoadSolidLayer resolveSurfaceLayer(
            Vec2d cellPoint, String nodeId, List<RoadEdge> edges, RoadNetwork network,
            RoadSystemConfig config, double unitsPerBlock,
            Function<RoadEdge, List<Vec2d>> centerlineResolver) {
        return resolveSurfaceLayer(
            cellPoint, nodeId, edges, network, config, unitsPerBlock, centerlineResolver,
            JunctionBandContext.NONE);
    }

    public static RoadSolidLayer resolveSurfaceLayer(
            Vec2d cellPoint, String nodeId, List<RoadEdge> edges, RoadNetwork network,
            RoadSystemConfig config, double unitsPerBlock,
            Function<RoadEdge, List<Vec2d>> centerlineResolver,
            JunctionBandContext bandContext) {
        if (cellPoint == null || nodeId == null || edges == null || edges.isEmpty()
                || network == null || config == null) {
            return RoadSolidLayer.ROAD;
        }
        BandOwnership ownership = resolveBandOwnership(
            cellPoint, nodeId, edges, network, config, unitsPerBlock, centerlineResolver,
            bandContext != null ? bandContext : JunctionBandContext.NONE);
        if (ownership == null || ownership.band().isEmpty()) {
            return RoadSolidLayer.ROAD;
        }
        return ownership.band().get().layer();
    }

    public static BlockPos surfaceBlockPos(
            Vec2d cellPoint,
            int cellY,
            MaterialResolver materials) {
        if (materials == null) {
            return new BlockPos((int) Math.round(cellPoint.x), cellY, (int) Math.round(cellPoint.y));
        }
        return materials.canvasToBlockPos(cellPoint).withY(cellY);
    }

    /**
     * @param tunnelApproachEdgeIds 隧道进口边：禁止开敞路肩边坡；圆弧边坡仍按逐角覆土判定。
     */
    public static void stampApproachSlopeBatters(
            RoadSolidModel solids,
            Vec2d junctionCenter,
            int junctionY,
            String nodeId,
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            MaterialResolver materials,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver,
            double unitsPerBlock,
            TerrainSampler terrain,
            int bridgeThreshold,
            Integer maxClearY,
            List<JunctionGeometryResult.FilletCorner> fillets,
            JunctionElevationField elevationField,
            Set<String> tunnelApproachEdgeIds) {
        stampApproachSlopeBatters(
            solids, junctionCenter, junctionY, nodeId, edges, network, config, materials,
            columnResolver, unitsPerBlock, terrain, bridgeThreshold,
            constantClearCap(maxClearY), fillets,
            elevationField, tunnelApproachEdgeIds, Set.of());
    }

    /**
     * 路口边坡：仅从路缘圆角真实外弧向外生成，不再从交叉点中心打独立路肩射线
     * （中心+半宽会侵入邻路/圆角补铺）。{@code pavedColumns} 内世界列禁止写入边坡。
     * <p>
     * 整路口 {@code maxClearY} 仅作兼容；混合隧道路口请改用
     *  逐列决策。
     */
    public static void stampApproachSlopeBatters(
            RoadSolidModel solids,
            Vec2d junctionCenter,
            int junctionY,
            String nodeId,
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            MaterialResolver materials,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver,
            double unitsPerBlock,
            TerrainSampler terrain,
            int bridgeThreshold,
            Integer maxClearY,
            List<JunctionGeometryResult.FilletCorner> fillets,
            JunctionElevationField elevationField,
            Set<String> tunnelApproachEdgeIds,
            Set<ColumnKey> pavedColumns) {
        stampApproachSlopeBatters(
            solids, junctionCenter, junctionY, nodeId, edges, network, config, materials,
            columnResolver, unitsPerBlock, terrain, bridgeThreshold,
            constantClearCap(maxClearY), fillets, elevationField, tunnelApproachEdgeIds, pavedColumns);
    }

    /**
     * @param columnClearCap 逐列清障上限；混合隧道路口必须按列区分封闭/开敞，不得整路口共用洞顶 cap。
     */
    public static void stampApproachSlopeBatters(
            RoadSolidModel solids,
            Vec2d junctionCenter,
            int junctionY,
            String nodeId,
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            MaterialResolver materials,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver,
            double unitsPerBlock,
            TerrainSampler terrain,
            int bridgeThreshold,
            ColumnClearCapResolver columnClearCap,
            List<JunctionGeometryResult.FilletCorner> fillets,
            JunctionElevationField elevationField,
            Set<String> tunnelApproachEdgeIds,
            Set<ColumnKey> pavedColumns) {
        if (solids == null || junctionCenter == null || nodeId == null || edges == null || edges.isEmpty()
                || network == null || config == null || materials == null || terrain == null
                || columnResolver == null) {
            return;
        }
        // junctionCenter / tunnelApproachEdgeIds 保留于签名以兼容调用方；中心路肩已取消。
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        int maxHorizontalRun = RoadCorridorWidth.slopeBatterMaxRunBlocks(config);
        List<SlopeProfileSample> samples = new ArrayList<>(collectFilletArcBatterSamples(
            fillets, junctionY, edges, network, config, materials, scale, maxHorizontalRun,
            terrain, columnResolver, 0L, elevationField, tunnelApproachEdgeIds));

        Set<ColumnKey> forbidden = pavedColumns != null ? pavedColumns : Set.of();
        if (!forbidden.isEmpty()) {
            samples.removeIf(sample -> sample != null && forbidden.contains(sample.columnKey()));
        }
        if (samples.isEmpty()) {
            return;
        }
        RoadCorridorPlan slopePlan = new RoadCorridorPlan();
        SlopeSurfaceConsolidator.apply(slopePlan, samples, terrain);
        emitConsolidatedSlopeColumns(
            solids, slopePlan, terrain, columnResolver, bridgeThreshold,
            columnClearCap != null ? columnClearCap : constantClearCap(null), forbidden);
    }

    static ColumnClearCapResolver constantClearCap(Integer maxClearY) {
        return (column, planPoint, designSurfaceY) -> maxClearY;
    }

    /**
     * 沿路缘圆角短弧向外打边坡：圆心在草地侧，弧上点外法向指向草地（{@code center - arcPoint}）。
     * 相邻圆弧射线之间用 {@link SlopeBandRasterizer#fillBetweenRays} 补三角空隙。
     * 深覆土（隧道路角）跳过开敞放坡，交给隧道壳。
     */
    private static List<SlopeProfileSample> collectFilletArcBatterSamples(
            List<JunctionGeometryResult.FilletCorner> fillets,
            int junctionY,
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            MaterialResolver materials,
            double scale,
            int maxHorizontalRun,
            TerrainSampler terrain,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver,
            long rayIdBase,
            JunctionElevationField elevationField,
            Set<String> tunnelApproachEdgeIds) {
        if (fillets == null || fillets.isEmpty() || materials == null) {
            return List.of();
        }
        boolean hasTunnelApproaches = tunnelApproachEdgeIds != null && !tunnelApproachEdgeIds.isEmpty();
        int clearHeight = Math.max(1, RoadConstructionHeuristics.tunnelThreshold(config) + 1);
        int liningThickness = 1;
        Function<RoadEdge, List<Vec2d>> centerlines = RoadJunctionCenterlineResolver.forNetwork(network);
        List<SlopeProfileSample> samples = new ArrayList<>();
        long rayId = rayIdBase + 1_000L;
        for (int filletIndex = 0; filletIndex < fillets.size(); filletIndex++) {
            com.plot.plugin.road.pipeline.RoadEdgeCancellation.check();
            JunctionGeometryResult.FilletCorner fillet = fillets.get(filletIndex);
            if (fillet == null
                    || fillet.center() == null
                    || fillet.tangentStart() == null
                    || fillet.tangentEnd() == null
                    || fillet.radius() <= 1e-6) {
                continue;
            }
            ResolvedCrossSection crossSection = resolveFilletBatterCrossSection(
                fillet, edges, network, config, centerlines);
            if (crossSection == null || !crossSection.engagesRoadsideEarthwork()) {
                continue;
            }
            String fillBlockId = materials.resolve(crossSection.fillSlopeMaterial);
            String cutBlockId = crossSection.cutSlopeMaterial != null && !crossSection.cutSlopeMaterial.isBlank()
                ? materials.resolve(crossSection.cutSlopeMaterial)
                : null;
            double sweep = fillet.sweepRadians();
            if (!Double.isFinite(sweep) || Math.abs(sweep) < 1e-9) {
                sweep = FilletArcSweep.resolveShort(
                    fillet.center(), fillet.tangentStart(), fillet.tangentEnd());
            }
            if (Math.abs(sweep) < 1e-9 || Math.abs(sweep) > Math.PI + 1e-6) {
                continue;
            }
            double arcLengthBlocks = fillet.radius() * Math.abs(sweep) / Math.max(scale, 1e-9);
            int segs = Math.max(3, (int) Math.ceil(arcLengthBlocks));
            double startAngle = Math.atan2(
                fillet.tangentStart().y - fillet.center().y,
                fillet.tangentStart().x - fillet.center().x);
            // 单一连续剖面：起坡标高贯穿整段，跑距止于圆心前，禁止二段重置 arcY / 穿心。
            int batterRun = maxFilletBatterRunBlocks(fillet.radius(), scale, maxHorizontalRun);
            List<IndexedShoulderRay> arcRays = new ArrayList<>();
            for (int i = 0; i <= segs; i++) {
                double t = (double) i / segs;
                Vec2d onArc = FilletArcSweep.pointOnArc(
                    fillet.center(), fillet.radius(), startAngle + sweep * t);
                Vec2d outward = fillet.center().subtract(onArc);
                if (outward.lengthSquared() < 1e-12) {
                    continue;
                }
                outward = outward.normalize();
                int arcY = elevationField != null ? elevationField.surfaceY(onArc) : junctionY;
                if (!filletSampleAllowsOpenBatter(
                        onArc, arcY, terrain, hasTunnelApproaches, clearHeight, liningThickness)) {
                    continue;
                }
                ShoulderBatterBuild build = buildShoulderBatter(
                    onArc, outward, arcY, 0,
                    terrain, scale, outward, fillBlockId, cutBlockId,
                    crossSection.fillSlopeRatio, crossSection.cutSlopeRatio, batterRun,
                    columnResolver,
                    new SlopeRayId(rayId++, SlopeRayId.ShoulderSide.LEFT));
                samples.addAll(build.samples());
                if (build.ray() != null) {
                    arcRays.add(new IndexedShoulderRay(i, build.ray()));
                }
            }
            for (int i = 1; i < arcRays.size(); i++) {
                IndexedShoulderRay prev = arcRays.get(i - 1);
                IndexedShoulderRay curr = arcRays.get(i);
                if (curr.sampleIndex() != prev.sampleIndex() + 1) {
                    continue;
                }
                if (!SlopeBandRasterizer.canConnectBand(prev.ray(), curr.ray())) {
                    continue;
                }
                samples.addAll(SlopeBandRasterizer.fillBetweenRays(
                    prev.ray(), curr.ray(), terrain, columnResolver));
            }
        }
        return samples;
    }

    /**
     * 圆角外弧边坡最大水平跑距：不超过半径内侧一格，避免射线穿心；
     * 同时受走廊 {@code maxHorizontalRun} 上限。不再另开「续坡」段重置起坡标高。
     */
    static int maxFilletBatterRunBlocks(double radius, double scale, int maxHorizontalRun) {
        double safeScale = scale > 1e-9 ? scale : 1.0;
        int radiusBlocks = Math.max(1, (int) Math.floor(Math.max(0.0, radius) / safeScale));
        int beforeCenter = Math.max(1, radiusBlocks - 1);
        return Math.clamp(maxHorizontalRun, 1, beforeCenter);
    }

    private record IndexedShoulderRay(int sampleIndex, SlopeBandRasterizer.ShoulderRay ray) {
    }

    /**
     * 开敞边坡逐列判定：无隧道进口时允许；有隧道进口时仅非 {@link TunnelColumnConstruction.Mode#ENCLOSED} 列放坡。
     * 不再用自然覆土阈值把开敞路堑误判成隧道。
     */
    static boolean filletSampleAllowsOpenBatter(
            Vec2d planPoint,
            int roadY,
            TerrainSampler terrain,
            boolean hasTunnelApproaches,
            int clearHeight,
            int liningThickness) {
        if (planPoint == null || terrain == null) {
            return false;
        }
        if (!terrain.isChunkLoaded(planPoint)) {
            return false;
        }
        if (!hasTunnelApproaches) {
            return true;
        }
        int roofTop = roadY + Math.max(1, clearHeight) + Math.max(1, liningThickness) - 1;
        TunnelColumnConstruction.Mode mode = TunnelColumnConstruction.resolve(
            false, terrain, planPoint, roofTop);
        return mode != TunnelColumnConstruction.Mode.ENCLOSED;
    }

    static boolean filletCornerAllowsOpenBatter(
            JunctionGeometryResult.FilletCorner fillet,
            int junctionY,
            TerrainSampler terrain,
            int tunnelThreshold,
            double scale,
            boolean hasTunnelApproaches) {
        if (fillet == null || fillet.center() == null || terrain == null) {
            return false;
        }
        Vec2d probe = fillet.center();
        if (fillet.tangentStart() != null && fillet.tangentEnd() != null && fillet.radius() > 1e-6) {
            double sweep = fillet.sweepRadians();
            if (!Double.isFinite(sweep) || Math.abs(sweep) < 1e-9) {
                sweep = FilletArcSweep.resolveShort(
                    fillet.center(), fillet.tangentStart(), fillet.tangentEnd());
            }
            double startAngle = Math.atan2(
                fillet.tangentStart().y - fillet.center().y,
                fillet.tangentStart().x - fillet.center().x);
            probe = FilletArcSweep.pointOnArc(
                fillet.center(), fillet.radius(), startAngle + sweep * 0.5);
        }
        int clearHeight = Math.max(1, tunnelThreshold + 1);
        return filletSampleAllowsOpenBatter(probe, junctionY, terrain, hasTunnelApproaches, clearHeight, 1);
    }

    static ResolvedCrossSection resolveFilletBatterCrossSection(
            JunctionGeometryResult.FilletCorner fillet,
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            Function<RoadEdge, List<Vec2d>> centerlines) {
        if (fillet == null || edges == null || network == null || config == null) {
            return null;
        }
        // Prefer explicit fillet tangent owners (same as elevation loft); geometry only as fallback.
        RoadEdge startOwner = JunctionFilletElevationLoft.edgeById(fillet.ownerStartEdgeId(), edges);
        if (startOwner == null) {
            startOwner = JunctionFilletElevationLoft.resolveTangentOwner(
                fillet.tangentStart(), edges, centerlines);
        }
        RoadEdge endOwner = JunctionFilletElevationLoft.edgeById(fillet.ownerEndEdgeId(), edges);
        if (endOwner == null) {
            endOwner = JunctionFilletElevationLoft.resolveTangentOwner(
                fillet.tangentEnd(), edges, centerlines);
        }
        // Resolve at real tangent plan points — not Edge start sections.
        ResolvedCrossSection startCs = resolveCrossSectionAtPlanPoint(
            network, startOwner, fillet.tangentStart(), config, centerlines);
        ResolvedCrossSection endCs = resolveCrossSectionAtPlanPoint(
            network, endOwner, fillet.tangentEnd(), config, centerlines);
        boolean startOn = startCs != null && startCs.engagesRoadsideEarthwork();
        boolean endOn = endCs != null && endCs.engagesRoadsideEarthwork();
        if (!startOn && !endOn) {
            return startCs != null ? startCs : endCs;
        }
        if (startOn && !endOn) {
            return startCs;
        }
        if (endOn && !startOn) {
            return endCs;
        }
        // 两侧都开：取更宽者材料
        int startW = startCs != null ? startCs.totalHardSurfaceWidthBlocks() : 0;
        int endW = endCs != null ? endCs.totalHardSurfaceWidthBlocks() : 0;
        return endW > startW ? endCs : startCs;
    }

    /** Local section at a plan point on an edge (fillet tangent / approach sample). */
    static ResolvedCrossSection resolveCrossSectionAtPlanPoint(
            RoadNetwork network,
            RoadEdge edge,
            Vec2d planPoint,
            RoadSystemConfig config,
            Function<RoadEdge, List<Vec2d>> centerlines) {
        if (network == null || edge == null || config == null) {
            return null;
        }
        Road road = network.getRoad(edge.getRoadId());
        if (road == null || planPoint == null || centerlines == null) {
            return RoadModelUtils.resolveCrossSection(network, edge, config);
        }
        List<Vec2d> centerline = centerlines.apply(edge);
        double geometryLocal = RoadGeometryUtils.distanceAlongPolyline(centerline, planPoint);
        if (geometryLocal < 0.0) {
            return RoadModelUtils.resolveCrossSection(network, edge, config);
        }
        if (!VariableCrossSectionResolver.hasVariableSections(road)
                || !RoadStationing.isStationable(network, road)) {
            return RoadModelUtils.resolveCrossSection(network, edge, config);
        }
        // Reuse station authority (correct LOOP slice); do not rebuild slice selection here.
        var station = RoadStationing.resolveCanonicalStationAtEdgeLocal(
            network, road, edge.getId(), geometryLocal);
        if (station.isEmpty()) {
            return RoadModelUtils.resolveCrossSection(network, edge, config);
        }
        return VariableCrossSectionResolver.resolve(network, road, station.getAsDouble(), config);
    }

    private record ShoulderBatterBuild(
            List<SlopeProfileSample> samples,
            SlopeBandRasterizer.ShoulderRay ray) {
        private ShoulderBatterBuild {
            samples = samples != null ? List.copyOf(samples) : List.of();
        }
    }

    private static ShoulderBatterBuild buildShoulderBatter(
            Vec2d center,
            Vec2d corridorLeftNormal,
            int targetY,
            int signedOuterLateral,
            TerrainSampler terrain,
            double scale,
            Vec2d outwardNormal,
            String fillBlockId,
            String cutBlockId,
            float fillRatio,
            float cutRatio,
            int maxHorizontalRun,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver,
            SlopeRayId rayId) {
        List<SlopeProfileSample> samples = new ArrayList<>();
        Vec2d leftNormal = normalize(corridorLeftNormal);
        Vec2d normal = normalize(outwardNormal);
        Vec2d outerEdge = center.add(leftNormal.multiply(signedOuterLateral * scale));
        if (!terrain.isChunkLoaded(outerEdge)) {
            return new ShoulderBatterBuild(samples, null);
        }
        int groundAtEdge = terrain.sampleSurfaceY(outerEdge);
        if (targetY == groundAtEdge) {
            return new ShoulderBatterBuild(samples, null);
        }
        boolean isFill = targetY > groundAtEdge;
        int profileDirection = isFill ? -1 : 1;
        float slopeRatio = isFill ? fillRatio : cutRatio;
        if (slopeRatio <= 0f) {
            return new ShoulderBatterBuild(samples, null);
        }
        int usefulHorizontalRun = Math.max(1, maxHorizontalRun);
        String materialId = isFill ? fillBlockId : cutBlockId;
        if (materialId == null || materialId.isBlank()) {
            return new ShoulderBatterBuild(samples, null);
        }

        List<int[]> profile = RoadSlopeUtils.computeSlopeProfile(
            targetY,
            profileDirection,
            horizontalOffset -> {
                Vec2d samplePoint = outerEdge.add(normal.multiply(horizontalOffset * scale));
                if (!terrain.isChunkLoaded(samplePoint)) {
                    return targetY;
                }
                return terrain.sampleSurfaceY(samplePoint);
            },
            slopeRatio,
            usefulHorizontalRun);

        if (profile.size() <= 1) {
            return new ShoulderBatterBuild(samples, null);
        }

        boolean meetsTerrain = slopeProfileMeetsTerrain(profile, isFill, outerEdge, normal, scale, terrain);
        boolean widthCapped = !meetsTerrain && profile.getLast()[0] >= usefulHorizontalRun;
        SlopeConstructionOutcome outcome = SlopeConstructionOutcome.classify(meetsTerrain, widthCapped);
        boolean allowWaterEmbankment = false;

        for (int step = 0; step < profile.size(); step++) {
            int[] point = profile.get(step);
            int horizontalOffset = point[0];
            int slopeHeight = point[1];
            Vec2d samplePoint = outerEdge.add(normal.multiply(horizontalOffset * scale));
            if (!terrain.isChunkLoaded(samplePoint)) {
                continue;
            }
            if (RoadEarthworkPolicy.suppressFillOverWater(
                    isFill, allowWaterEmbankment, terrain.findExposedWaterSurface(samplePoint))) {
                continue;
            }
            ColumnKey key = new ColumnKey(columnResolver.worldX(samplePoint), columnResolver.worldZ(samplePoint));
            samples.add(new SlopeProfileSample(
                key, samplePoint, slopeHeight, isFill, materialId, rayId,
                horizontalOffset, slopeRatio, outcome, allowWaterEmbankment));
        }
        int maxProfileOffset = profile.stream().mapToInt(p -> p[0]).max().orElse(0);
        maxProfileOffset = Math.min(maxProfileOffset, maxHorizontalRun);
        SlopeBandRasterizer.ShoulderRay ray = new SlopeBandRasterizer.ShoulderRay(
            rayId,
            outerEdge,
            normal,
            SlopeBandRasterizer.heightTableFromProfile(profile, maxProfileOffset),
            isFill,
            materialId,
            slopeRatio,
            outcome,
            allowWaterEmbankment,
            false,
            scale);
        return new ShoulderBatterBuild(samples, ray);
    }

    private static boolean slopeProfileMeetsTerrain(
            List<int[]> profile,
            boolean isFill,
            Vec2d outerEdge,
            Vec2d outwardNormal,
            double scale,
            TerrainSampler terrain) {
        if (profile == null || profile.size() <= 1) {
            return true;
        }
        int[] last = profile.getLast();
        int horizontalOffset = last[0];
        int slopeHeight = last[1];
        Vec2d samplePoint = outerEdge.add(outwardNormal.multiply(horizontalOffset * scale));
        if (!terrain.isChunkLoaded(samplePoint)) {
            return false;
        }
        int groundHeight = terrain.sampleSurfaceY(samplePoint);
        if (isFill) {
            return slopeHeight <= groundHeight + 1;
        }
        return slopeHeight >= groundHeight - 1;
    }

    private static void emitConsolidatedSlopeColumns(
            RoadSolidModel solids,
            RoadCorridorPlan plan,
            TerrainSampler terrain,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver,
            int bridgeThreshold,
            ColumnClearCapResolver columnClearCap,
            Set<ColumnKey> pavedColumns) {
        Set<ColumnKey> forbidden = pavedColumns != null ? pavedColumns : Set.of();
        ColumnClearCapResolver clearCap = columnClearCap != null
            ? columnClearCap
            : constantClearCap(null);
        int slopeIter = 0;
        for (var entry : plan.slopeEntries()) {
            if ((++slopeIter & 63) == 0) {
                com.plot.plugin.road.pipeline.RoadEdgeCancellation.check();
            }
            ColumnKey key = entry.getKey();
            if (plan.isSlopeColumnIncomplete(key)) {
                continue;
            }
            if (forbidden.contains(key)) {
                continue;
            }
            SlopeColumnCell slope = entry.getValue();
            Vec2d planPoint = slope.planPoint();
            int worldX = columnResolver.worldX(planPoint);
            int worldZ = columnResolver.worldZ(planPoint);
            if (!terrain.isChunkLoaded(worldX, worldZ)) {
                continue;
            }
            int groundY = terrain.sampleSurfaceY(planPoint);
            int designY = slope.hasFill()
                ? slope.fillSurfaceY()
                : slope.hasCut() ? slope.cutSurfaceY() : groundY;
            Integer maxClearY = clearCap.resolve(key, planPoint, designY);
            boolean waterBlocksFill = RoadEarthworkPolicy.suppressFillOverWater(
                true,
                false,
                terrain.findExposedWaterSurface(planPoint));
            boolean retainingTip = slope.needsRetainingFinish();
            // 路口圆角边坡不授权水面堤道；与走廊 suppressFillOverWater 一致。
            if (slope.hasFill() && !waterBlocksFill) {
                int fillTop = slope.fillSurfaceY();
                if (maxClearY != null) {
                    fillTop = Math.min(fillTop, maxClearY);
                }
                if (fillTop - groundY <= bridgeThreshold && fillTop > groundY) {
                    String fillId = slope.fillMaterialId();
                    if (fillId != null && !fillId.isBlank()) {
                        for (int y = groundY + 1; y <= fillTop; y++) {
                            solids.add(planPoint, y, RoadSolidLayer.SUBGRADE, fillId);
                        }
                    }
                }
            }
            if (slope.hasCut() && groundY > slope.cutSurfaceY()) {
                // fail-closed：禁止破坏性清障的列不得开敞挖方（与 fillCell/gradeColumn 一致）。
                if (maxClearY != null && maxClearY == JunctionConstructionContext.CLEAR_DENIED) {
                    continue;
                }
                // 隧道净空上限下禁止开敞切坡挖穿地表；浅覆土直接跳过挖方。
                if (maxClearY != null && groundY <= maxClearY) {
                    continue;
                }
                // 开敞边坡：清除含自然地表顶层；封闭隧道仍走 resolveTunnelSolidPunchTop。
                int cutTop = maxClearY != null
                    ? JunctionTerrainClearance.resolveTunnelSolidPunchTop(
                        slope.cutSurfaceY(), groundY, maxClearY)
                    : groundY;
                int cutFaceY = maxClearY != null
                    ? Math.min(slope.cutSurfaceY(), maxClearY - 1)
                    : slope.cutSurfaceY();
                if (cutTop > cutFaceY) {
                    for (int y = cutFaceY + 1; y <= cutTop; y++) {
                        if (y > groundY) {
                            break;
                        }
                        // 挡墙将占据 faceY..groundY-1；同柱清障 AIR 不得抢占。
                        if (retainingTip && y >= cutFaceY && y < groundY) {
                            continue;
                        }
                        solids.add(
                            planPoint,
                            y,
                            RoadSolidLayer.TUNNEL,
                            "minecraft:air",
                            RoadSolidMaterialPriority.AIR);
                    }
                    String batterId = slope.cutMaterialId();
                    if (batterId != null && !batterId.isBlank() && cutFaceY < cutTop && cutFaceY < groundY) {
                        solids.add(planPoint, cutFaceY, RoadSolidLayer.SUBGRADE, batterId);
                    }
                    if (maxClearY == null) {
                        // 开敞街角边坡：摘装饰与悬空残留；不得按隧道覆土保护把自然实心留下。
                        JunctionTerrainClearance.clearFloatingAndDecorationsAbove(
                            solids, planPoint, terrain, worldX, worldZ, cutFaceY, groundY,
                            Math.max(terrain.sampleColumnTopY(planPoint), groundY + 24), false);
                    }
                }
            }
            // 宽度截断收尾：与走廊 emitRetainingFinish 同一竖向支撑，避免半坡悬空。
            if (retainingTip && !(slope.hasFill() && waterBlocksFill)) {
                String fallback = slope.hasCut()
                    ? slope.cutMaterialId()
                    : slope.fillMaterialId();
                RoadCorridorSolidEmitter.emitRetainingFinish(
                    solids, slope, planPoint, groundY, fallback, null);
            }
        }
    }

    private static void stampSurfaceBand(
            RoadSolidModel solids,
            Vec2d cellPoint,
            int junctionY,
            ResolvedCrossSection.SurfaceBandSpec spec,
            String seedKey,
            MaterialResolver materials) {
        String materialId;
        if (spec.materialMix() != null) {
            BlockPos pos = materials.canvasToBlockPos(cellPoint).withY(junctionY);
            materialId = MaterialMixResolver.resolve(
                spec.materialMix(), pos, seedKey, materials::resolve);
        } else {
            materialId = materials.resolve(spec.materialId());
        }
        solids.add(cellPoint, junctionY, spec.layer(), materialId);
    }

    /** 广场行车道：采用最宽进口道路的车行道材质。 */
    private static void stampPlazaRoad(
            RoadSolidModel solids,
            Vec2d cellPoint,
            int junctionY,
            ResolvedCrossSection widestSection,
            RoadEdge widestEdge,
            MaterialResolver materials) {
        if (widestSection != null && widestSection.carriagewayMaterial != null && materials != null) {
            BlockPos pos = materials.canvasToBlockPos(cellPoint).withY(junctionY);
            String seed = widestEdge != null ? widestEdge.getId() : "plaza";
            String materialId = MaterialMixResolver.resolve(
                widestSection.carriagewayMaterial, pos, seed, materials::resolve);
            solids.add(cellPoint, junctionY, RoadSolidLayer.ROAD, materialId);
            return;
        }
        solids.add(cellPoint, junctionY, RoadSolidLayer.ROAD);
    }

    static RoadEdge selectWidestEdge(
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            String nodeId) {
        return JunctionMaterialPolicy.selectMaterialOwner(
            edges, network, config, nodeId, edge -> true);
    }

    /** Generation-scoped widest approach (SBC06); same policy as plaza ROAD material owner. */
    public static RoadEdge selectWidestEdgePublic(
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            String nodeId) {
        return selectWidestEdge(edges, network, config, nodeId);
    }

    /**
     * Local section at the approach projection — same LOOP-safe station path as fillet tangents
     * ({@link RoadStationing#resolveCanonicalStationAtEdgeLocal}), not node+along slice guesswork.
     */
    private static ResolvedCrossSection resolveApproachCrossSection(
            RoadNetwork network,
            EdgeProjection projection,
            RoadSystemConfig config) {
        if (projection == null || projection.edge() == null || config == null) {
            return ResolvedCrossSection.fromConfig(config);
        }
        RoadEdge edge = projection.edge();
        Road road = network != null ? network.getRoad(edge.getRoadId()) : null;
        if (road == null
                || !VariableCrossSectionResolver.hasVariableSections(road)
                || !RoadStationing.isStationable(network, road)) {
            return RoadModelUtils.resolveCrossSection(network, edge, config);
        }
        var station = RoadStationing.resolveCanonicalStationAtEdgeLocal(
            network, road, edge.getId(), projection.geometryLocal());
        if (station.isEmpty()) {
            return RoadModelUtils.resolveCrossSection(network, edge, config);
        }
        return VariableCrossSectionResolver.resolve(network, road, station.getAsDouble(), config);
    }

    private static void gradeColumn(
            RoadSolidModel solids,
            Vec2d planPoint,
            int junctionY,
            String fillMaterialId,
            RoadTerrainClearanceUtils.BlockColumnResolver columnResolver,
            TerrainSampler terrain,
            int tunnelThreshold,
            int bridgeThreshold,
            Integer maxClearY) {
        if (columnResolver == null) {
            return;
        }
        int worldX = columnResolver.worldX(planPoint);
        int worldZ = columnResolver.worldZ(planPoint);
        if (!terrain.isChunkLoaded(worldX, worldZ)) {
            return;
        }
        int groundY = terrain.sampleSurfaceY(planPoint);
        // fail-closed：禁止破坏性清障（不得退化为露天挖到地表）。
        if (maxClearY != null
                && maxClearY == JunctionConstructionContext.CLEAR_DENIED) {
            return;
        }
        if (maxClearY != null) {
            // 与 clearOverhead / shell 共用 resolveTunnelSolidPunchTop：
            // 浅覆土 cutTop==junctionY → 不切穿覆土；深覆土止于洞顶下。
            int cutTop = JunctionTerrainClearance.resolveTunnelSolidPunchTop(
                junctionY, groundY, maxClearY);
            if (cutTop > junctionY) {
                JunctionTerrainClearance.punchColumnBelowSurface(
                    solids, planPoint, junctionY, cutTop, terrain);
            }
            int gradingGroundY = Math.min(groundY, maxClearY);
            if (gradingGroundY < junctionY && junctionY - gradingGroundY <= bridgeThreshold) {
                for (int y = gradingGroundY + 1; y <= junctionY; y++) {
                    solids.add(planPoint, y, RoadSolidLayer.SUBGRADE, fillMaterialId);
                }
            }
            return;
        }
        // 开敞平交：铺装列直接露天清到自然地表（CLEARANCE），不再走隧道阈值局部掏挖。
        // clearOverheadColumn 仍会再扫一遍装饰/柱顶；此处保证圆角铺装列即使漏进清障栅格也能去土。
        if (groundY > junctionY) {
            for (int y = junctionY + 1; y <= groundY; y++) {
                solids.add(
                    planPoint,
                    y,
                    RoadSolidLayer.TUNNEL,
                    "minecraft:air",
                    RoadSolidMaterialPriority.CLEARANCE);
            }
            int columnTop = terrain.sampleColumnTopY(planPoint);
            JunctionTerrainClearance.clearFloatingAndDecorationsAbove(
                solids,
                planPoint,
                terrain,
                worldX,
                worldZ,
                junctionY,
                groundY,
                Math.max(columnTop, groundY + 24),
                false);
        } else if (groundY < junctionY && junctionY - groundY <= bridgeThreshold) {
            if (fillMaterialId != null && !fillMaterialId.isBlank()) {
                for (int y = groundY + 1; y < junctionY; y++) {
                    solids.add(planPoint, y, RoadSolidLayer.SUBGRADE, fillMaterialId);
                }
            }
        }
    }

    /**
     * Chain-direction left normal at the projection segment — not the fixed node approach normal.
     */
    private static Vec2d projectionLeftNormal(
            RoadNetwork network,
            EdgeProjection projection) {
        if (projection == null || projection.tangent() == null) {
            return new Vec2d(0, 1);
        }
        boolean forward = true;
        if (network != null && projection.edge() != null) {
            Road road = network.getRoad(projection.edge().getRoadId());
            if (road != null) {
                forward = RoadStationing.segmentFlowsWithGeometry(
                    network, road, projection.edge().getId());
            }
        }
        Vec2d geometryLeft = projection.tangent().lengthSquared() > 1e-12
            ? projection.tangent().normalize().perpendicular()
            : new Vec2d(0, 1);
        return forward ? geometryLeft : geometryLeft.multiply(-1.0);
    }

    /**
     * Collect band candidates from all approaches.
     * Priority: real ROAD → real outer → inferred fillet-owner outer → plaza fallback.
     * Inferred beyond-hard bands require {@link JunctionBandContext#allowInferredOuter()} and
     * must come from a fillet owner edge — never from an unrelated approach.
     */
    private static BandOwnership resolveBandOwnership(
            Vec2d cellPoint,
            String nodeId,
            List<RoadEdge> edges,
            RoadNetwork network,
            RoadSystemConfig config,
            double unitsPerBlock,
            Function<RoadEdge, List<Vec2d>> centerlineResolver,
            JunctionBandContext bandContext) {
        if (cellPoint == null || edges == null || edges.isEmpty()) {
            return null;
        }
        JunctionBandContext context = bandContext != null ? bandContext : JunctionBandContext.NONE;
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        BandOwnership bestRoad = null;
        int bestRoadWidth = -1;
        BandOwnership bestRealOuter = null;
        BandOwnership bestInferredOuter = null;
        for (RoadEdge edge : edges) {
            EdgeProjection projection = projectOntoEdge(cellPoint, edge, centerlineResolver, scale);
            if (projection == null || !projection.longitudinallyOnSegment()) {
                continue;
            }
            ResolvedCrossSection crossSection = resolveApproachCrossSection(
                network, projection, config);
            Vec2d leftNormal = projectionLeftNormal(network, projection);
            double lateralDistance = cellPoint.subtract(projection.projectedCenter()).dot(leftNormal);
            int lateral = (int) Math.round(lateralDistance / scale);
            Optional<ResolvedCrossSection.SurfaceBandSpec> realBand =
                crossSection.surfaceBandAtLateral(lateral);
            if (realBand.isPresent()) {
                BandOwnership candidate = new BandOwnership(
                    edge, crossSection, realBand, projection.distance());
                if (realBand.get().layer() == RoadSolidLayer.ROAD) {
                    int width = crossSection.carriagewayWidth;
                    if (bestRoad == null
                            || width > bestRoadWidth
                            || (width == bestRoadWidth && preferStable(candidate, bestRoad))) {
                        bestRoad = candidate;
                        bestRoadWidth = width;
                    }
                } else if (bestRealOuter == null || preferStable(candidate, bestRealOuter)) {
                    bestRealOuter = candidate;
                }
                continue;
            }
            if (!context.allowInferredOuter() || context.filletSlackBlocks() <= 0) {
                continue;
            }
            String edgeId = edge.getId();
            if (edgeId == null || !context.filletOwnerEdgeIds().contains(edgeId)) {
                continue;
            }
            Optional<ResolvedCrossSection.SurfaceBandSpec> inferred =
                beyondHardOuterBand(crossSection, lateral, context.filletSlackBlocks());
            if (inferred.isEmpty()) {
                continue;
            }
            BandOwnership candidate = new BandOwnership(
                edge, crossSection, inferred, projection.distance());
            if (bestInferredOuter == null || preferStable(candidate, bestInferredOuter)) {
                bestInferredOuter = candidate;
            }
        }
        if (bestRoad != null) {
            return bestRoad;
        }
        if (bestRealOuter != null) {
            return bestRealOuter;
        }
        return bestInferredOuter;
    }

    /** Corner-radius blocks past the hard edge still eligible for outermost-band continuity. */
    public static int filletBeyondHardSlackBlocks(
            RoadNetwork network, String nodeId, RoadSystemConfig config) {
        if (network == null || nodeId == null) {
            return 0;
        }
        RoadNode node = network.getNode(nodeId);
        double radius = JunctionCornerRadius.resolve(node, network, config);
        if (radius <= 1e-9) {
            return 0;
        }
        // Orthogonal fillet gore extends up to ~R beyond the curb at tangent neighbourhoods.
        return Math.max(1, (int) Math.ceil(radius));
    }

    /**
     * When lateral is just outside the hard surface (fillet gore), claim the outermost band
     * so sidewalk/bike wrap the corner instead of falling back to plaza ROAD.
     */
    private static Optional<ResolvedCrossSection.SurfaceBandSpec> beyondHardOuterBand(
            ResolvedCrossSection crossSection, int lateral, int slackBlocks) {
        if (crossSection == null || slackBlocks <= 0) {
            return Optional.empty();
        }
        int hardMin = crossSection.minSurfaceLateral();
        int hardMax = crossSection.maxSurfaceLateral();
        int beyond;
        if (lateral > hardMax) {
            beyond = lateral - hardMax;
        } else if (lateral < hardMin) {
            beyond = hardMin - lateral;
        } else {
            return Optional.empty();
        }
        if (beyond <= 0 || beyond > slackBlocks) {
            return Optional.empty();
        }
        return crossSection.outermostSurfaceBand();
    }

    private static boolean preferStable(BandOwnership a, BandOwnership b) {
        if (a.distance() + 1e-9 < b.distance()) {
            return true;
        }
        if (b.distance() + 1e-9 < a.distance()) {
            return false;
        }
        String idA = a.edge() != null && a.edge().getId() != null ? a.edge().getId() : "";
        String idB = b.edge() != null && b.edge().getId() != null ? b.edge().getId() : "";
        return idA.compareTo(idB) < 0;
    }

    private static EdgeProjection projectOntoEdge(
            Vec2d point,
            RoadEdge edge,
            Function<RoadEdge, List<Vec2d>> centerlineResolver,
            double unitsPerBlock) {
        if (point == null || edge == null || centerlineResolver == null) {
            return null;
        }
        List<Vec2d> centerline = centerlineResolver.apply(edge);
        if (centerline == null || centerline.size() < 2) {
            return null;
        }
        // Tolerance is world-block distance; convert to canvas units when scale ≠ 1.
        double canvasTolerance = APPROACH_ENDPOINT_TOLERANCE
            * (unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0);
        EdgeProjection best = null;
        double along = 0.0;
        double totalLength = RoadGeometryUtils.calculatePathLength(centerline);
        for (int i = 0; i < centerline.size() - 1; i++) {
            Vec2d start = centerline.get(i);
            Vec2d end = centerline.get(i + 1);
            Vec2d delta = end.subtract(start);
            double len2 = delta.lengthSquared();
            double segLen = start.distance(end);
            if (len2 < 1e-12) {
                along += segLen;
                continue;
            }
            double tUnclamped = point.subtract(start).dot(delta) / len2;
            double t = Math.clamp(tUnclamped, 0.0, 1.0);
            Vec2d projected = start.lerp(end, t);
            double distance = projected.distance(point);
            double geometryLocal = along + start.distance(projected);
            // Fixed world overhang (not % of segment length) so densify cannot change ownership.
            double overhang = Math.max(0.0, Math.max(-tUnclamped, tUnclamped - 1.0)) * segLen;
            // Interior polyline vertices: allow a small along-chain slack for lateral samples at the
            // bend, but never an unlimited free pass (rejects far tangent-ray hits like (40,-1)).
            boolean atInteriorVertex =
                (t <= 1e-9 && i > 0)
                    || (t >= 1.0 - 1e-9 && i + 1 < centerline.size() - 1);
            double interiorAlongBudget = canvasTolerance
                + INTERIOR_VERTEX_ALONG_SLACK * (unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0);
            boolean onSegment = overhang <= canvasTolerance
                || (atInteriorVertex && overhang <= interiorAlongBudget);
            EdgeProjection candidate = new EdgeProjection(
                edge, projected, geometryLocal, delta, distance, totalLength, onSegment);
            if (best == null
                    || distance < best.distance() - 1e-9
                    || (Math.abs(distance - best.distance()) <= 1e-9
                        && preferProjectionTie(candidate, best))) {
                best = candidate;
            }
            along += segLen;
        }
        return refineVertexTangent(centerline, best, point);
    }

    /**
     * At a shared polyline vertex both adjacent segments project with equal distance but
     * different tangents. Prefer the adjacent tangent that yields the smaller |lateral| so the
     * point stays classified against the geometrically nearer strip — stable under reverse storage.
     */
    private static EdgeProjection refineVertexTangent(
            List<Vec2d> chain, EdgeProjection best, Vec2d point) {
        if (best == null || chain == null || chain.size() < 3 || point == null) {
            return best;
        }
        Vec2d projected = best.projectedCenter();
        if (projected == null) {
            return best;
        }
        for (int i = 1; i < chain.size() - 1; i++) {
            Vec2d vertex = chain.get(i);
            if (vertex == null || vertex.distanceSquared(projected) > 1e-12) {
                continue;
            }
            Vec2d tIn = vertex.subtract(chain.get(i - 1));
            Vec2d tOut = chain.get(i + 1).subtract(vertex);
            if (tIn.lengthSquared() < 1e-12 || tOut.lengthSquared() < 1e-12) {
                return best;
            }
            Vec2d offset = point.subtract(vertex);
            Vec2d uIn = normalize(tIn);
            Vec2d uOut = normalize(tOut);
            // Prefer the tangent for which the sample is more lateral than along-chain.
            // Smaller |lateral| alone is wrong: (30,-5) at a (0,0)→(30,0)→(30,30) bend has
            // |lat|=0 on the outgoing tangent (looks like centerline) but is sidewalk on AB.
            double alongIn = Math.abs(offset.dot(uIn));
            double alongOut = Math.abs(offset.dot(uOut));
            Vec2d chosen;
            if (alongIn < alongOut - 1e-9) {
                chosen = tIn;
            } else if (alongOut < alongIn - 1e-9) {
                chosen = tOut;
            } else {
                // Equal |along|: compare direction-canonical unit tangents so reverse storage
                // (u → −u) yields the same geometric pick after forward-flag lateral flip.
                Vec2d cIn = canonicalUnitDirection(uIn);
                Vec2d cOut = canonicalUnitDirection(uOut);
                boolean preferIn = cIn.x < cOut.x - 1e-9
                    || (Math.abs(cIn.x - cOut.x) <= 1e-9 && cIn.y < cOut.y - 1e-9);
                chosen = preferIn ? tIn : tOut;
            }
            return new EdgeProjection(
                best.edge(),
                best.projectedCenter(),
                best.geometryLocal(),
                chosen,
                best.distance(),
                best.centerlineLength(),
                best.longitudinallyOnSegment());
        }
        return best;
    }

    /**
     * Storage-direction-independent tie: on-segment first, then smaller world (x,y),
     * then edge id when the projection lands on the same vertex.
     */
    private static boolean preferProjectionTie(EdgeProjection candidate, EdgeProjection best) {
        if (candidate.longitudinallyOnSegment() != best.longitudinallyOnSegment()) {
            return candidate.longitudinallyOnSegment();
        }
        Vec2d a = candidate.projectedCenter();
        Vec2d b = best.projectedCenter();
        if (a.x < b.x - 1e-9) {
            return true;
        }
        if (b.x < a.x - 1e-9) {
            return false;
        }
        if (a.y < b.y - 1e-9) {
            return true;
        }
        if (b.y < a.y - 1e-9) {
            return false;
        }
        String idA = candidate.edge() != null && candidate.edge().getId() != null
            ? candidate.edge().getId() : "";
        String idB = best.edge() != null && best.edge().getId() != null
            ? best.edge().getId() : "";
        return idA.compareTo(idB) < 0;
    }

    private static Vec2d normalize(Vec2d vector) {
        return vector != null && vector.lengthSquared() > 1e-12
            ? vector.normalize()
            : new Vec2d(0, 1);
    }

    /** Flip unit direction so the first non-zero component is non-negative (u ≡ −u). */
    private static Vec2d canonicalUnitDirection(Vec2d unit) {
        Vec2d u = normalize(unit);
        if (u.x < -1e-9 || (Math.abs(u.x) <= 1e-9 && u.y < 0.0)) {
            return u.multiply(-1.0);
        }
        return u;
    }

    private record BandOwnership(
            RoadEdge edge,
            ResolvedCrossSection crossSection,
            Optional<ResolvedCrossSection.SurfaceBandSpec> band,
            double distance) {
    }

    private record EdgeProjection(
            RoadEdge edge,
            Vec2d projectedCenter,
            double geometryLocal,
            Vec2d tangent,
            double distance,
            double centerlineLength,
            boolean longitudinallyOnSegment) {

        double alongFromNode(String nodeId) {
            if (edge == null) {
                return geometryLocal;
            }
            boolean fromStart = nodeId != null && nodeId.equals(edge.getStartNodeId());
            if (fromStart) {
                return Math.max(0.0, geometryLocal);
            }
            double total = centerlineLength > 1e-9 ? centerlineLength : geometryLocal;
            return Math.max(0.0, total - geometryLocal);
        }
    }
}
