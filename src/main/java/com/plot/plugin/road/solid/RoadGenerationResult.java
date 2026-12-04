package com.plot.plugin.road.solid;

import com.plot.plugin.road.lamp.RoadLampPlanner;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.BuildHeightSample;
import com.plot.plugin.road.profile.ConstructionRunChartMarker;
import com.plot.plugin.road.profile.WaterCrossingChartMarker;
import net.minecraft.util.math.BlockPos;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 道路生成落地结果：按层分类的 BlockPos 与放置记录（与几何生成解耦）。
 */
public class RoadGenerationResult {
    public final List<BlockPos> roadBlocks = new ArrayList<>();
    public final List<BlockPos> sidewalkBlocks = new ArrayList<>();
    public final List<BlockPos> bridgeBlocks = new ArrayList<>();
    /**
     * Tunnel placement membership set. LinkedHashSet keeps stable order for golden diffs
     * while making {@code contains} O(1) — ArrayList.contains on large tunnels was O(n²)
     * during shell/connectivity passes.
     */
    public final java.util.Set<BlockPos> tunnelBlocks = new java.util.LinkedHashSet<>();
    public final List<BlockPos> streetlightBlocks = new ArrayList<>();
    public final List<RoadLampPlanner.Candidate> roadLampCandidates = new ArrayList<>();
    public final List<RoadLampPlanner.Candidate> acceptedRoadLamps = new ArrayList<>();
    public final Map<BlockPos, BlockRecord> placementRecords = new LinkedHashMap<>();
    /** 与 {@link #placementRecords} 同步：记录各 BlockPos 当前生效的图层优先级。 */
    public final Map<BlockPos, RoadSolidLayer> placementLayers = new LinkedHashMap<>();
    /** 与 {@link #placementRecords} 同步：记录各 BlockPos 当前生效的同层材质优先级。 */
    public final Map<BlockPos, Integer> placementMaterialPriorities = new LinkedHashMap<>();
    /** 与 {@link #placementRecords} 同步：AIR 清障用途（挡墙仅可覆盖边坡开挖）。 */
    public final Map<BlockPos, ClearancePurpose> placementClearancePurposes = new LinkedHashMap<>();
    /** Sparse reserved headroom above open-road surfaces; no air records for already-empty terrain. */
    public final Map<BlockPos, Integer> openRoadClearanceTops = new LinkedHashMap<>();
    /**
     * 设计路面期望（走廊 surfaceMask / 路口铺装）。最终封口按此逐格校验，
     * 不得从 placementRecords 反推。
     */
    public final Map<BlockPos, ExpectedRoadSurface> expectedRoadSurfaces = new LinkedHashMap<>();
    /**
     * 设计授权的结构面覆盖（标线/轨枕/护栏）。仅设施规划落地写入，不得由终态方块反推。
     */
    public final Map<BlockPos, SurfaceOverlayAuthorization> surfaceOverlayAuthorizations =
        new LinkedHashMap<>();
    /**
     * 计划隧道洞腔世界格（与最终 AIR 用途表脱钩；实体覆盖后仍保留）。
     */
    public final java.util.Set<BlockPos> expectedTunnelCavity = new java.util.LinkedHashSet<>();
    /**
     * 计划隧道衬砌世界格（与最终放置胜出结果脱钩）。
     */
    public final java.util.Set<BlockPos> expectedTunnelLining = new java.util.LinkedHashSet<>();
    /**
     * TFB03: 合法嵌入式隧道灯具替代衬砌的设计依据（绑定归属、灯具材质与原衬砌材质）。
     */
    public final java.util.Map<BlockPos, com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign> embeddedTunnelLightDesigns =
        new java.util.LinkedHashMap<>();
    /**
     * TFA04/TFB02: 隧道期望的来源边归属，用于区分同道路/同路口合法整合与互不相干独立道路的三维空间冲突。
     */
    public final java.util.Map<BlockPos, java.util.Set<String>> expectedTunnelCavityOwners = new java.util.HashMap<>();
    public final java.util.Map<BlockPos, java.util.Set<String>> expectedTunnelLiningOwners = new java.util.HashMap<>();
    /** TFB01: 路口广场每个铺装格对应的同层参与边 ID 集合（不再将空 roadId 当作全局授权）。 */
    public final java.util.Map<BlockPos, java.util.Set<String>> junctionPlazaParticipantEdges = new java.util.HashMap<>();

    @FunctionalInterface
    public interface TunnelTopologyScope {
        boolean sharesLocalAtGradeScope(BlockPos pos, String surfaceEdgeId, String tunnelEdgeId);
    }

    /** 同道路/局部同层共享路口边关系判定（由聚合器注入）。 */
    public transient TunnelTopologyScope sameTopologyScope;
    /**
     * Aggregate-network stage timings in nanoseconds (0 when not recorded).
     * Used for large-network profiling; safe to ignore in normal gameplay paths.
     */
    public long assembleMergeEdgesNanos;
    public long assembleMergeJunctionsNanos;
    /** 接缝修整（含设计标高规划消费）。 */
    public long assembleSeamNanos;
    /** 侵入填方清理。 */
    public long assembleClearIntrudingFillNanos;
    /** 立交路面封口。 */
    public long assembleUnderpassSealNanos;
    /** PGA02: 仅铁轨放置与铁轨连通校验耗时（不再混入路灯/隧道灯/清障用途表 scrub）。 */
    public long assembleRailPassNanos;
    /** PGA02: 路灯落地耗时。 */
    public long assembleLampPassNanos;
    /** PGA02: 隧道灯具挂载面消毒耗时。 */
    public long assembleTunnelLightSanitizeNanos;
    /** PGA02: 过期清障用途表 scrub 耗时。 */
    public long assembleClearanceScrubNanos;
    /** 终态路面验收（可在预览 MERGE 跳过，由 VALIDATE 阶段执行）。 */
    public long assembleAcceptanceNanos;
    public int cutVolume;
    public int fillVolume;
    public int bridgeCount;
    public int tunnelCount;
    /** Feasible tunnel portal stations found during structure generation. */
    public int portalFoundCount;
    /** Tunnel-run boundaries where portal search exhausted without cover. */
    public int portalNotFoundCount;
    public int streetlightCount;
    /** 因实体图元硬顶上限而丢弃的方块数（>0 表示结果不完整） */
    public int droppedSolidCount;
    public double pathLength;
    public final List<RoadConstructionType> constructionTypes = new ArrayList<>();
    public double bridgeLength;
    public double tunnelLength;
    public double normalRoadLength;

    public String edgeId;
    public List<Double> profileDistances = new ArrayList<>();
    public List<Integer> profileGroundHeights = new ArrayList<>();
    public List<Integer> profileGuideLine = new ArrayList<>();
    public List<Double> profileDesignElevations = new ArrayList<>();
    public List<Integer> profileBuildHeights = new ArrayList<>();
    public BuildHeightProfile buildProfile = BuildHeightProfile.inactive();
    public List<BuildHeightSample> profileBuildSamples = new ArrayList<>();
    public List<Integer> profileWaterHeights = new ArrayList<>();
    public List<WaterCrossingChartMarker> profileWaterCrossingMarkers = new ArrayList<>();
    public List<ConstructionRunChartMarker> profileConstructionRuns = new ArrayList<>();
    /** False when a pinned start/end elevation cannot be reached within max slope. */
    public boolean manualEndpointConstraintFeasible = true;
    /** False when a fixed flat or manual elevation cannot clear water minimums. */
    public boolean waterConstraintFeasible = true;
    /** {@link com.plot.plugin.road.pipeline.corridor.RoadGenerationIntegrityValidator} 指标。 */
    public int missingRoadSurfaceCount;
    public int unclearedObstructionCount;
    public int orphanSlopePillarCount;
    /** Batter horizontal run capped at corridor max; deep cut/fill may be incomplete. */
    public int slopeBatterWidthCapCount;
    /** Slope mask columns that do not connect smoothly to adjacent batter columns. */
    public int brokenSlopeSurfaceCount;
    /** Batter profile stopped before meeting natural ground. */
    public int unresolvedSlopeConstructionCount;
    /** Width-capped batter that did not reach terrain; partial slope may still be placed. */
    public int needsRetainingWallCount;
    /** ROAD columns missing expected adjacent shoulder coverage. */
    public int roadShoulderSeamGapCount;
    /** Outward shoulder trace found a missing slope column while cut/fill still required. */
    public int shoulderTraceGapCount;
    /** Corridor slope cells under bridge/tunnel interior (must stay zero). */
    public int structureInteriorSlopeCellCount;
    /** 开放走廊路面下方无地形/填方支撑（桥隧列不计）。 */
    public int unsupportedPavementCount;
    public final Set<ExpectedRoadSurface> expectedBridgeDeckSurfaces = new HashSet<>();
    public int missingFinalBridgeSupportCount;
    public int lowClearanceBridgeSupportExemptionCount;
    public int finalBridgeSupportConflictCount;
    public int finalMedianMismatchCount;
    public int unsupportedFinalMedianColumnCount;
    public int finalMedianClearanceConflictCount;
    /** 隧道洞腔计划为 AIR 但仍残留实体障碍。 */
    public int unclearedTunnelCavityCount;
    /** 隧道灯具缺少相邻衬砌安装面。 */
    public int floatingTunnelLightCount;
    /** 期望衬砌世界格缺失 STRUCTURAL/ACCENT 实体（严格逐格）。 */
    public int missingTunnelLiningCount;
    /** 落地铁轨格数（含普通/动力/探测轨）。 */
    public int railBlockCount;
    /** 无四邻同层/±1 邻轨的孤立铁轨格。 */
    public int railOrphanCount;
    /** 邻格存在但 shape 未双向连接的边数。 */
    public int railShapeDiscontinuityCount;
    /** 生成记录中已确认轨下为空气的铁轨格。 */
    public int railUnsupportedCount;
    /** 生成记录未覆盖轨下格（世界可能已有支撑）的铁轨数。 */
    public int railSupportUnknownCount;
    /** 按实际轨向连接得到的连通分量数。 */
    public int railComponentCount;
    /** 端点相对、中间空一格的短缺口数。 */
    public int railShortGapCount;
    /** 端点相对、中间空 2–8 格的运行断轨数（更长间隔视为独立线路）。 */
    public int railRunBreakCount;
    /** 设计预期连续的铁路区间中，最终未端到端连通的数量。 */
    public int railExpectedRunBreakCount;
    /**
     * PIC02: 不可变铁路设计运行线记录（将来源边 ID 与不可变世界坐标序列绑定，防止平行列表错位与跨结果共享）。
     */
    public record RailDesignRun(String ownerEdgeId, java.util.List<BlockPos> positions) {
        public RailDesignRun {
            ownerEdgeId = ownerEdgeId != null ? ownerEdgeId : "";
            if (positions == null || positions.isEmpty()) {
                positions = java.util.List.of();
            } else {
                java.util.List<BlockPos> copy = new java.util.ArrayList<>(positions.size());
                for (BlockPos p : positions) {
                    if (p != null) {
                        copy.add(p.toImmutable());
                    }
                }
                positions = java.util.List.copyOf(copy);
            }
        }
    }

    /**
     * 生成阶段记录的预期连续铁轨世界格序列（有序）。用于区分独立线路与意外断轨。
     * PHB01/PIC01/PIC02: 版本追踪集合；每条运行线内部冻结为不可变 {@code BlockPos} 列表，
     * 禁止跨结果共享可变集合及 {@code BlockPos.Mutable} 静默漂移。
     */
    public final java.util.List<java.util.List<BlockPos>> expectedRailRuns = new RailVersionedRunList();
    /**
     * RFB01/PHB01/PIC02: 与 {@link #expectedRailRuns} 按索引对齐的来源边 ID（空字符串表示未绑定边）。
     */
    public final java.util.List<String> expectedRailRunEdgeIds = new RailVersionedList<>();
    /**
     * RFB02/RFB03/PHB01/PIC02: 路口标线/道岔显式授权的铁轨世界格集合（严格绑定胜出放置记录与不可变坐标）。
     */
    public final java.util.Set<BlockPos> authorizedJunctionRails = new RailVersionedPosSet();
    /**
     * PHA01/PHA02/PHB01/PIC01/PIC02: 路口授权铁轨格对应的同层参与边 ID 集合（值均为不可变 Set，禁止跨结果共享）。
     */
    public final java.util.Map<BlockPos, java.util.Set<String>> authorizedJunctionRailParticipants =
        new RailVersionedParticipantMap();
    /**
     * 可选：生成阶段写入的期望贯通轴线（世界 BlockPos → {@link com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.AxisHint}）。
     */
    public final Map<BlockPos, com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.AxisHint> railAxisHints =
        new LinkedHashMap<>();

    private transient com.plot.plugin.road.pipeline.marking.RailDesignIndex cachedRailDesignIndex;
    private transient int railDesignVersion;
    private transient int cachedRailDesignVersion = -1;
    private transient int railDesignIndexBuildCount;

    private void bumpRailDesignVersion() {
        railDesignVersion++;
        cachedRailDesignIndex = null;
    }

    private static java.util.List<BlockPos> freezeImmutableRun(java.util.List<BlockPos> run) {
        if (run == null) {
            return java.util.List.of();
        }
        java.util.List<BlockPos> copy = new java.util.ArrayList<>(run.size());
        for (BlockPos p : run) {
            if (p != null) {
                copy.add(p.toImmutable());
            }
        }
        return java.util.List.copyOf(copy);
    }

    private final class RailVersionedList<E> extends java.util.ArrayList<E> {
        RailVersionedList() {
            super();
        }

        RailVersionedList(java.util.Collection<? extends E> c) {
            super(c);
        }

        @Override
        public E set(int index, E element) {
            E prev = super.set(index, element);
            bumpRailDesignVersion();
            return prev;
        }

        @Override
        public boolean add(E e) {
            boolean r = super.add(e);
            bumpRailDesignVersion();
            return r;
        }

        @Override
        public void add(int index, E element) {
            super.add(index, element);
            bumpRailDesignVersion();
        }

        @Override
        public E remove(int index) {
            E r = super.remove(index);
            bumpRailDesignVersion();
            return r;
        }

        @Override
        public boolean remove(Object o) {
            boolean r = super.remove(o);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public void clear() {
            if (!isEmpty()) {
                super.clear();
                bumpRailDesignVersion();
            }
        }

        @Override
        public boolean addAll(java.util.Collection<? extends E> c) {
            boolean r = super.addAll(c);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public boolean addAll(int index, java.util.Collection<? extends E> c) {
            boolean r = super.addAll(index, c);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public boolean removeAll(java.util.Collection<?> c) {
            boolean r = super.removeAll(c);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public boolean retainAll(java.util.Collection<?> c) {
            boolean r = super.retainAll(c);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public boolean removeIf(java.util.function.Predicate<? super E> filter) {
            boolean r = super.removeIf(filter);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public void replaceAll(java.util.function.UnaryOperator<E> operator) {
            super.replaceAll(operator);
            bumpRailDesignVersion();
        }

        @Override
        public void sort(java.util.Comparator<? super E> c) {
            super.sort(c);
            bumpRailDesignVersion();
        }

        @Override
        public java.util.List<E> subList(int fromIndex, int toIndex) {
            return java.util.Collections.unmodifiableList(super.subList(fromIndex, toIndex));
        }

        @Override
        public java.util.Iterator<E> iterator() {
            java.util.Iterator<E> delegate = super.iterator();
            return new java.util.Iterator<>() {
                @Override
                public boolean hasNext() {
                    return delegate.hasNext();
                }

                @Override
                public E next() {
                    return delegate.next();
                }

                @Override
                public void remove() {
                    delegate.remove();
                    bumpRailDesignVersion();
                }
            };
        }

        @Override
        public java.util.ListIterator<E> listIterator(int index) {
            java.util.ListIterator<E> delegate = super.listIterator(index);
            return new java.util.ListIterator<>() {
                @Override public boolean hasNext() { return delegate.hasNext(); }
                @Override public E next() { return delegate.next(); }
                @Override public boolean hasPrevious() { return delegate.hasPrevious(); }
                @Override public E previous() { return delegate.previous(); }
                @Override public int nextIndex() { return delegate.nextIndex(); }
                @Override public int previousIndex() { return delegate.previousIndex(); }
                @Override public void remove() { throw new UnsupportedOperationException(); }
                @Override public void set(E e) { throw new UnsupportedOperationException(); }
                @Override public void add(E e) { throw new UnsupportedOperationException(); }
            };
        }

        @Override
        public java.util.ListIterator<E> listIterator() {
            return listIterator(0);
        }
    }

    private final class RailVersionedRunList extends java.util.ArrayList<java.util.List<BlockPos>> {
        @Override
        public java.util.List<BlockPos> set(int index, java.util.List<BlockPos> element) {
            var prev = super.set(index, freezeImmutableRun(element));
            bumpRailDesignVersion();
            return prev;
        }

        @Override
        public boolean add(java.util.List<BlockPos> e) {
            boolean r = super.add(freezeImmutableRun(e));
            bumpRailDesignVersion();
            return r;
        }

        @Override
        public void add(int index, java.util.List<BlockPos> element) {
            super.add(index, freezeImmutableRun(element));
            bumpRailDesignVersion();
        }

        @Override
        public java.util.List<BlockPos> remove(int index) {
            var r = super.remove(index);
            bumpRailDesignVersion();
            return r;
        }

        @Override
        public boolean remove(Object o) {
            boolean r = super.remove(o);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public void clear() {
            if (!isEmpty()) {
                super.clear();
                bumpRailDesignVersion();
            }
        }

        @Override
        public boolean addAll(java.util.Collection<? extends java.util.List<BlockPos>> c) {
            boolean changed = false;
            for (var run : c) {
                super.add(freezeImmutableRun(run));
                changed = true;
            }
            if (changed) {
                bumpRailDesignVersion();
            }
            return changed;
        }

        @Override
        public boolean addAll(int index, java.util.Collection<? extends java.util.List<BlockPos>> c) {
            java.util.List<java.util.List<BlockPos>> frozen = new java.util.ArrayList<>(c.size());
            for (var run : c) {
                frozen.add(freezeImmutableRun(run));
            }
            boolean changed = super.addAll(index, frozen);
            if (changed) {
                bumpRailDesignVersion();
            }
            return changed;
        }

        @Override
        public boolean removeAll(java.util.Collection<?> c) {
            boolean r = super.removeAll(c);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public boolean retainAll(java.util.Collection<?> c) {
            boolean r = super.retainAll(c);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public boolean removeIf(java.util.function.Predicate<? super java.util.List<BlockPos>> filter) {
            boolean r = super.removeIf(filter);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public void replaceAll(java.util.function.UnaryOperator<java.util.List<BlockPos>> operator) {
            super.replaceAll(run -> freezeImmutableRun(operator.apply(run)));
            bumpRailDesignVersion();
        }

        @Override
        public void sort(java.util.Comparator<? super java.util.List<BlockPos>> c) {
            super.sort(c);
            bumpRailDesignVersion();
        }

        @Override
        public java.util.List<java.util.List<BlockPos>> subList(int fromIndex, int toIndex) {
            return java.util.Collections.unmodifiableList(super.subList(fromIndex, toIndex));
        }

        @Override
        public java.util.Iterator<java.util.List<BlockPos>> iterator() {
            java.util.Iterator<java.util.List<BlockPos>> delegate = super.iterator();
            return new java.util.Iterator<>() {
                @Override
                public boolean hasNext() {
                    return delegate.hasNext();
                }

                @Override
                public java.util.List<BlockPos> next() {
                    return delegate.next();
                }

                @Override
                public void remove() {
                    delegate.remove();
                    bumpRailDesignVersion();
                }
            };
        }

        @Override
        public java.util.ListIterator<java.util.List<BlockPos>> listIterator(int index) {
            java.util.ListIterator<java.util.List<BlockPos>> delegate = super.listIterator(index);
            return new java.util.ListIterator<>() {
                @Override public boolean hasNext() { return delegate.hasNext(); }
                @Override public java.util.List<BlockPos> next() { return delegate.next(); }
                @Override public boolean hasPrevious() { return delegate.hasPrevious(); }
                @Override public java.util.List<BlockPos> previous() { return delegate.previous(); }
                @Override public int nextIndex() { return delegate.nextIndex(); }
                @Override public int previousIndex() { return delegate.previousIndex(); }
                @Override public void remove() { throw new UnsupportedOperationException(); }
                @Override public void set(java.util.List<BlockPos> e) { throw new UnsupportedOperationException(); }
                @Override public void add(java.util.List<BlockPos> e) { throw new UnsupportedOperationException(); }
            };
        }

        @Override
        public java.util.ListIterator<java.util.List<BlockPos>> listIterator() {
            return listIterator(0);
        }
    }

    private final class RailVersionedPosSet extends java.util.LinkedHashSet<BlockPos> {
        @Override
        public boolean add(BlockPos e) {
            if (e == null) {
                return false;
            }
            boolean r = super.add(e.toImmutable());
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public boolean remove(Object o) {
            Object key = o instanceof BlockPos bp ? bp.toImmutable() : o;
            boolean r = super.remove(key);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public void clear() {
            if (!isEmpty()) {
                super.clear();
                bumpRailDesignVersion();
            }
        }

        @Override
        public boolean addAll(java.util.@NotNull Collection<? extends BlockPos> c) {
            boolean changed = false;
            for (BlockPos p : c) {
                if (p != null && super.add(p.toImmutable())) {
                    changed = true;
                }
            }
            if (changed) {
                bumpRailDesignVersion();
            }
            return changed;
        }

        @Override
        public boolean removeAll(java.util.Collection<?> c) {
            boolean r = super.removeAll(c);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public boolean retainAll(java.util.@NotNull Collection<?> c) {
            boolean r = super.retainAll(c);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public boolean removeIf(java.util.function.@NotNull Predicate<? super BlockPos> filter) {
            boolean r = super.removeIf(filter);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public java.util.Iterator<BlockPos> iterator() {
            java.util.Iterator<BlockPos> delegate = super.iterator();
            return new java.util.Iterator<>() {
                @Override
                public boolean hasNext() {
                    return delegate.hasNext();
                }

                @Override
                public BlockPos next() {
                    return delegate.next();
                }

                @Override
                public void remove() {
                    delegate.remove();
                    bumpRailDesignVersion();
                }
            };
        }
    }

    private final class RailVersionedParticipantMap extends java.util.HashMap<BlockPos, java.util.Set<String>> {
        private java.util.Set<String> freeze(java.util.Set<String> set) {
            return set == null ? null : java.util.Set.copyOf(set);
        }

        @Override
        public java.util.Set<String> put(BlockPos key, java.util.Set<String> value) {
            BlockPos k = key != null ? key.toImmutable() : null;
            var prev = super.put(k, freeze(value));
            bumpRailDesignVersion();
            return prev;
        }

        @Override
        public void putAll(Map<? extends BlockPos, ? extends java.util.Set<String>> m) {
            if (m == null || m.isEmpty()) {
                return;
            }
            for (var e : m.entrySet()) {
                BlockPos k = e.getKey() != null ? e.getKey().toImmutable() : null;
                super.put(k, freeze(e.getValue()));
            }
            bumpRailDesignVersion();
        }

        @Override
        public java.util.Set<String> putIfAbsent(BlockPos key, java.util.Set<String> value) {
            BlockPos k = key != null ? key.toImmutable() : null;
            if (containsKey(k)) {
                return get(k);
            }
            super.put(k, freeze(value));
            bumpRailDesignVersion();
            return null;
        }

        @Override
        public java.util.Set<String> remove(Object key) {
            Object k = key instanceof BlockPos bp ? bp.toImmutable() : key;
            var prev = super.remove(k);
            if (prev != null) {
                bumpRailDesignVersion();
            }
            return prev;
        }

        @Override
        public boolean remove(Object key, Object value) {
            Object k = key instanceof BlockPos bp ? bp.toImmutable() : key;
            boolean r = super.remove(k, value);
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public java.util.Set<String> replace(BlockPos key, java.util.Set<String> value) {
            BlockPos k = key != null ? key.toImmutable() : null;
            var prev = super.replace(k, freeze(value));
            if (prev != null) {
                bumpRailDesignVersion();
            }
            return prev;
        }

        @Override
        public boolean replace(BlockPos key, java.util.Set<String> oldValue, java.util.Set<String> newValue) {
            BlockPos k = key != null ? key.toImmutable() : null;
            boolean r = super.replace(k, oldValue, freeze(newValue));
            if (r) {
                bumpRailDesignVersion();
            }
            return r;
        }

        @Override
        public void replaceAll(
                java.util.function.BiFunction<? super BlockPos, ? super java.util.Set<String>, ? extends java.util.Set<String>> fn) {
            super.replaceAll((k, v) -> freeze(fn.apply(k, v)));
            bumpRailDesignVersion();
        }

        @Override
        public java.util.Set<String> computeIfAbsent(
                BlockPos key,
                java.util.function.@NotNull Function<? super BlockPos, ? extends java.util.Set<String>> mappingFunction) {
            BlockPos k = key != null ? key.toImmutable() : null;
            java.util.Set<String> existing = get(k);
            if (existing != null) {
                return existing;
            }
            java.util.Set<String> created = mappingFunction.apply(k);
            if (created == null) {
                return null;
            }
            java.util.Set<String> frozen = freeze(created);
            super.put(k, frozen);
            bumpRailDesignVersion();
            return frozen;
        }

        @Override
        public java.util.Set<String> computeIfPresent(
                BlockPos key,
                java.util.function.BiFunction<? super BlockPos, ? super java.util.Set<String>, ? extends java.util.Set<String>> rf) {
            BlockPos k = key != null ? key.toImmutable() : null;
            java.util.Set<String> res = super.computeIfPresent(k, (kk, vv) -> freeze(rf.apply(kk, vv)));
            bumpRailDesignVersion();
            return res;
        }

        @Override
        public java.util.Set<String> compute(
                BlockPos key,
                java.util.function.BiFunction<? super BlockPos, ? super java.util.Set<String>, ? extends java.util.Set<String>> rf) {
            BlockPos k = key != null ? key.toImmutable() : null;
            java.util.Set<String> res = super.compute(k, (kk, vv) -> freeze(rf.apply(kk, vv)));
            bumpRailDesignVersion();
            return res;
        }

        @Override
        public java.util.Set<String> merge(
                BlockPos key,
                java.util.Set<String> value,
                java.util.function.BiFunction<? super java.util.Set<String>, ? super java.util.Set<String>, ? extends java.util.Set<String>> rf) {
            BlockPos k = key != null ? key.toImmutable() : null;
            java.util.Set<String> res = super.merge(k, freeze(value), (o, n) -> freeze(rf.apply(o, n)));
            bumpRailDesignVersion();
            return res;
        }

        @Override
        public void clear() {
            if (!isEmpty()) {
                super.clear();
                bumpRailDesignVersion();
            }
        }

        @Override
        public java.util.Set<Map.Entry<BlockPos, java.util.Set<String>>> entrySet() {
            java.util.Set<Map.Entry<BlockPos, java.util.Set<String>>> copy =
                new java.util.LinkedHashSet<>(size());
            for (Map.Entry<BlockPos, java.util.Set<String>> e : super.entrySet()) {
                copy.add(Map.entry(e.getKey(), e.getValue()));
            }
            return java.util.Collections.unmodifiableSet(copy);
        }

        @Override
        public java.util.Set<BlockPos> keySet() {
            return java.util.Collections.unmodifiableSet(super.keySet());
        }

        @Override
        public java.util.Collection<java.util.Set<String>> values() {
            return java.util.Collections.unmodifiableCollection(super.values());
        }
    }

    public void addExpectedRailRun(RailDesignRun run) {
        if (run == null || run.positions().isEmpty()) {
            return;
        }
        addExpectedRailRun(run.positions(), run.ownerEdgeId());
    }

    public void addExpectedRailRun(java.util.List<BlockPos> run, String ownerEdgeId) {
        if (run == null || run.isEmpty()) {
            return;
        }
        // Keep parallel list aligned even if a caller previously appended directly to expectedRailRuns.
        while (expectedRailRunEdgeIds.size() < expectedRailRuns.size()) {
            expectedRailRunEdgeIds.add(edgeId != null ? edgeId : "");
        }
        expectedRailRuns.add(freezeImmutableRun(run));
        expectedRailRunEdgeIds.add(ownerEdgeId != null ? ownerEdgeId : "");
    }

    /**
     * PIC02: 原子替换指定运行线及来源边 ID，避免平行列表错位。
     */
    public void replaceExpectedRailRun(int index, java.util.List<BlockPos> run, String ownerEdgeId) {
        while (expectedRailRunEdgeIds.size() < expectedRailRuns.size()) {
            expectedRailRunEdgeIds.add(edgeId != null ? edgeId : "");
        }
        expectedRailRuns.set(index, freezeImmutableRun(run));
        expectedRailRunEdgeIds.set(index, ownerEdgeId != null ? ownerEdgeId : "");
    }

    /**
     * PIC02: 返回运行线与来源边对齐的不可变快照视图。
     */
    public java.util.List<RailDesignRun> railDesignRuns() {
        if (expectedRailRuns.isEmpty()) {
            return java.util.List.of();
        }
        java.util.List<RailDesignRun> out = new java.util.ArrayList<>(expectedRailRuns.size());
        for (int i = 0; i < expectedRailRuns.size(); i++) {
            out.add(new RailDesignRun(expectedRailRunEdgeId(i), expectedRailRuns.get(i)));
        }
        return java.util.List.copyOf(out);
    }

    /**
     * PHB02/PIC01/PIC02: 记录胜出路口铁轨授权及其不可变参与边集合（覆盖而非并集）。
     */
    public void recordAuthorizedJunctionRail(BlockPos pos, java.util.Set<String> participantEdgeIds) {
        if (pos == null) {
            return;
        }
        BlockPos key = pos.toImmutable();
        authorizedJunctionRails.add(key);
        if (participantEdgeIds != null && !participantEdgeIds.isEmpty()) {
            authorizedJunctionRailParticipants.put(key, java.util.Set.copyOf(participantEdgeIds));
        } else {
            authorizedJunctionRailParticipants.remove(key);
        }
    }

    public void revokeAuthorizedJunctionRail(BlockPos pos) {
        if (pos == null) {
            return;
        }
        BlockPos key = pos.toImmutable();
        authorizedJunctionRails.remove(key);
        authorizedJunctionRailParticipants.remove(key);
    }

    public void invalidateRailDesignIndex() {
        bumpRailDesignVersion();
    }

    public int railDesignIndexBuildCount() {
        return railDesignIndexBuildCount;
    }

    /**
     * PHA01/PHB01: 获取阶段级不可变铁路设计查询索引；仅依赖 O(1) 版本号判定，无逐次线性扫描。
     */
    public com.plot.plugin.road.pipeline.marking.RailDesignIndex railDesignIndex() {
        if (cachedRailDesignIndex != null && cachedRailDesignVersion == railDesignVersion) {
            return cachedRailDesignIndex;
        }
        com.plot.plugin.road.pipeline.marking.RailDesignIndex built =
            com.plot.plugin.road.pipeline.marking.RailDesignIndex.build(this);
        cachedRailDesignIndex = built;
        cachedRailDesignVersion = railDesignVersion;
        railDesignIndexBuildCount++;
        return built;
    }

    public String expectedRailRunEdgeId(int runIndex) {
        if (runIndex >= 0 && runIndex < expectedRailRunEdgeIds.size()) {
            String id = expectedRailRunEdgeIds.get(runIndex);
            if (id != null && !id.isBlank()) {
                return id;
            }
        }
        return "";
    }

    public RoadGenerationResult(double pathLength) {
        this.pathLength = pathLength;
    }

    public void recordExpectedRoadSurface(ExpectedRoadSurface expected) {
        if (expected == null) {
            return;
        }
        expectedRoadSurfaces.put(expected.position(), expected);
    }

    public void recordExpectedTunnelCavity(BlockPos pos) {
        if (pos != null) {
            BlockPos key = pos.toImmutable();
            expectedTunnelCavity.add(key);
            if (edgeId != null && !edgeId.isBlank()) {
                expectedTunnelCavityOwners.computeIfAbsent(key, k -> new java.util.LinkedHashSet<>()).add(edgeId);
            }
        }
    }

    public void recordExpectedTunnelLining(BlockPos pos) {
        if (pos != null) {
            BlockPos key = pos.toImmutable();
            expectedTunnelLining.add(key);
            if (edgeId != null && !edgeId.isBlank()) {
                expectedTunnelLiningOwners.computeIfAbsent(key, k -> new java.util.LinkedHashSet<>()).add(edgeId);
            }
        }
    }

    public void recordJunctionPlazaParticipants(BlockPos pos, java.util.Set<String> participantEdgeIds) {
        if (pos == null || participantEdgeIds == null || participantEdgeIds.isEmpty()) {
            return;
        }
        junctionPlazaParticipantEdges
            .computeIfAbsent(pos.toImmutable(), k -> new java.util.LinkedHashSet<>())
            .addAll(participantEdgeIds);
    }

    /**
     * TFB01/TFB02: 多所有者精确撤销——仅移除已获授权的隧道所有者声明；
     * 只有当该位置全部所有者均已获授权移除后，才从 expectedTunnelCavity / expectedTunnelLining 移除该格。
     * 从而确保道路 A 的合法铺装整合不会连带抹除独立隧道 B 的空间冲突期望。
     */
    public boolean revokeTunnelExpectationIfAuthorized(
            BlockPos pos,
            String surfaceOwnerId,
            java.util.Set<String> explicitJunctionParticipants,
            boolean cavity) {
        if (pos == null) {
            return false;
        }
        BlockPos key = pos.toImmutable();
        var expectedSet = cavity ? expectedTunnelCavity : expectedTunnelLining;
        if (!expectedSet.contains(key)) {
            return true;
        }
        var ownerMap = cavity ? expectedTunnelCavityOwners : expectedTunnelLiningOwners;
        var owners = ownerMap.get(key);
        if (owners == null || owners.isEmpty()) {
            expectedSet.remove(key);
            ownerMap.remove(key);
            if (!cavity) {
                embeddedTunnelLightDesigns.remove(key);
            }
            return true;
        }
        java.util.Set<String> participants = resolveParticipantsForSurface(key, surfaceOwnerId, explicitJunctionParticipants);
        owners.removeIf(tunnelOwner -> isSingleTunnelOwnerAuthorized(key, surfaceOwnerId, participants, tunnelOwner));
        if (owners.isEmpty()) {
            expectedSet.remove(key);
            ownerMap.remove(key);
            if (!cavity) {
                embeddedTunnelLightDesigns.remove(key);
            }
            return true;
        }
        return false;
    }

    public boolean revokeTunnelExpectationIfAuthorized(BlockPos pos, String surfaceOwnerId, boolean cavity) {
        return revokeTunnelExpectationIfAuthorized(pos, surfaceOwnerId, null, cavity);
    }

    /**
     * TFB01/TFB02: 判断某路面设计是否获授权替代指定位置的全部隧道期望（要求全部现存所有者均匹配，
     * 不再采用“任意一个所有者匹配即放行”或“空 owner 全局放行”）。
     */
    public boolean canSurfaceSupersedeTunnelExpectation(BlockPos pos, String surfaceOwnerId, boolean cavity) {
        return canSurfaceSupersedeTunnelExpectation(pos, surfaceOwnerId, null, cavity);
    }

    public boolean canSurfaceSupersedeTunnelExpectation(
            BlockPos pos,
            String surfaceOwnerId,
            java.util.Set<String> explicitJunctionParticipants,
            boolean cavity) {
        if (pos == null) {
            return false;
        }
        BlockPos key = pos.toImmutable();
        var ownerMap = cavity ? expectedTunnelCavityOwners : expectedTunnelLiningOwners;
        var owners = ownerMap.get(key);
        if (owners == null || owners.isEmpty()) {
            return true;
        }
        java.util.Set<String> participants = resolveParticipantsForSurface(key, surfaceOwnerId, explicitJunctionParticipants);
        for (String tunnelOwner : owners) {
            if (!isSingleTunnelOwnerAuthorized(key, surfaceOwnerId, participants, tunnelOwner)) {
                return false;
            }
        }
        return true;
    }

    private java.util.Set<String> resolveParticipantsForSurface(
            BlockPos key,
            String surfaceOwnerId,
            java.util.Set<String> explicitJunctionParticipants) {
        if (explicitJunctionParticipants != null && !explicitJunctionParticipants.isEmpty()) {
            return explicitJunctionParticipants;
        }
        if (surfaceOwnerId == null || surfaceOwnerId.isBlank()) {
            return junctionPlazaParticipantEdges.get(key);
        }
        return null;
    }

    private boolean isSingleTunnelOwnerAuthorized(
            BlockPos pos,
            String surfaceOwnerId,
            java.util.Set<String> junctionParticipants,
            String tunnelOwner) {
        if (tunnelOwner == null || tunnelOwner.isBlank()) {
            return true;
        }
        if (junctionParticipants != null && !junctionParticipants.isEmpty()) {
            if (junctionParticipants.contains(tunnelOwner)) {
                return true;
            }
            if (sameTopologyScope != null) {
                for (String participant : junctionParticipants) {
                    if (sameTopologyScope.sharesLocalAtGradeScope(pos, participant, tunnelOwner)) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (surfaceOwnerId == null || surfaceOwnerId.isBlank()) {
            return false;
        }
        if (surfaceOwnerId.equals(tunnelOwner)) {
            return true;
        }
        return sameTopologyScope != null
            && sameTopologyScope.sharesLocalAtGradeScope(pos, surfaceOwnerId, tunnelOwner);
    }

    public void recordEmbeddedTunnelLight(
            BlockPos pos,
            com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign design) {
        if (pos != null && design != null && !design.lightMaterial().isBlank()) {
            embeddedTunnelLightDesigns.put(pos.toImmutable(), design);
        }
    }

    /** 作废该格路面设计期望（净空/清障已取代铺装）。 */
    public void revokeSurfaceExpectation(BlockPos pos) {
        if (pos == null) {
            return;
        }
        expectedRoadSurfaces.remove(pos);
        expectedRoadSurfaces.remove(pos.toImmutable());
    }

    /**
     * 记录设计授权的结构面覆盖。铁轨不得作为结构面覆盖授权。
     * 仅设施规划路径可调用；图层竞争胜出不得签发。
     */
    public void recordSurfaceOverlayAuthorization(SurfaceOverlayAuthorization authorization) {
        if (authorization == null || authorization.position() == null) {
            return;
        }
        String material = SurfaceOverlayAuthorization.normalize(authorization.materialId());
        if (com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.isRailBlockId(material)) {
            return;
        }
        surfaceOverlayAuthorizations.put(authorization.position(), authorization);
    }

    public void revokeSurfaceOverlayAuthorization(BlockPos pos) {
        if (pos == null) {
            return;
        }
        surfaceOverlayAuthorizations.remove(pos);
        surfaceOverlayAuthorizations.remove(pos.toImmutable());
    }

    public SurfaceOverlayAuthorization surfaceOverlayAuthorizationAt(BlockPos pos) {
        if (pos == null) {
            return null;
        }
        SurfaceOverlayAuthorization auth = surfaceOverlayAuthorizations.get(pos);
        return auth != null ? auth : surfaceOverlayAuthorizations.get(pos.toImmutable());
    }

    /**
     * TFC01: 合并净空空气胜出后，按多所有者机制精确撤销获授权的 lining 期望，
     * 避免独立道路 A 的洞腔无条件抹除独立隧道 B 的顶衬期望。
     */
    public void adoptClearanceAsTunnelCavity(BlockPos pos, ClearancePurpose purpose) {
        adoptClearanceAsTunnelCavity(pos, purpose, this.edgeId);
    }

    public void adoptClearanceAsTunnelCavity(BlockPos pos, ClearancePurpose purpose, String clearanceOwnerId) {
        if (pos == null) {
            return;
        }
        BlockPos key = pos.toImmutable();
        // Construction cannot create or revoke tunnel design. Only a previously
        // planned cavity may supersede lining at this location.
        if (purpose == ClearancePurpose.SLOPE_EXCAVATION || !expectedTunnelCavity.contains(key)) {
            return;
        }
        if (clearanceOwnerId != null && !clearanceOwnerId.isBlank()) {
            revokeTunnelExpectationIfAuthorized(key, clearanceOwnerId, null, false);
            return;
        }
        var cavityOwners = expectedTunnelCavityOwners.get(key);
        if (cavityOwners == null || cavityOwners.isEmpty()) {
            expectedTunnelLining.remove(key);
            expectedTunnelLiningOwners.remove(key);
            embeddedTunnelLightDesigns.remove(key);
            return;
        }
        for (String owner : java.util.List.copyOf(cavityOwners)) {
            revokeTunnelExpectationIfAuthorized(key, owner, null, false);
        }
    }

    /**
     * TFC01: 判断某位置的洞腔期望是否有权豁免该位置的衬砌缺失（要求全部现存衬砌 owner 均被洞腔 owner 授权）。
     */
    public boolean canCavitySupersedeLining(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        BlockPos key = pos.toImmutable();
        if (!expectedTunnelCavity.contains(key)) {
            return false;
        }
        var liningOwners = expectedTunnelLiningOwners.get(key);
        var cavityOwners = expectedTunnelCavityOwners.get(key);
        if (liningOwners == null || liningOwners.isEmpty()
                || cavityOwners == null || cavityOwners.isEmpty()) {
            return true;
        }
        for (String liningOwner : liningOwners) {
            boolean authorized = false;
            for (String cavityOwner : cavityOwners) {
                if (isSingleTunnelOwnerAuthorized(key, cavityOwner, null, liningOwner)) {
                    authorized = true;
                    break;
                }
            }
            if (!authorized) {
                return false;
            }
        }
        return true;
    }

    /**
     * TFC01: 判断某位置的衬砌期望是否有权占据该位置的洞腔（要求全部现存洞腔 owner 均被衬砌 owner 授权）。
     */
    public boolean canLiningOccupyCavity(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        BlockPos key = pos.toImmutable();
        if (!expectedTunnelLining.contains(key)) {
            return false;
        }
        var cavityOwners = expectedTunnelCavityOwners.get(key);
        var liningOwners = expectedTunnelLiningOwners.get(key);
        if (cavityOwners == null || cavityOwners.isEmpty()
                || liningOwners == null || liningOwners.isEmpty()) {
            return true;
        }
        for (String cavityOwner : cavityOwners) {
            boolean authorized = false;
            for (String liningOwner : liningOwners) {
                if (isSingleTunnelOwnerAuthorized(key, liningOwner, null, cavityOwner)) {
                    authorized = true;
                    break;
                }
            }
            if (!authorized) {
                return false;
            }
        }
        return true;
    }

    public void recordPlacementIfAbsent(BlockPos pos, String previousBlockId, String newBlockId) {
        RoadPlacementRecorder.recordIfAbsent(placementRecords, pos, previousBlockId, newBlockId);
    }

    public void recordPlacementOverride(BlockPos pos, String previousBlockId, String newBlockId) {
        RoadPlacementRecorder.recordOverride(placementRecords, pos, previousBlockId, newBlockId);
        // PHB02: overriding a cell invalidates any prior junction rail authorization at this position.
        if (pos != null) {
            revokeAuthorizedJunctionRail(pos);
        }
        // Solid fill replaces any prior clearance claim at this cell; stale purposes must not linger.
        if (pos != null && newBlockId != null && !"minecraft:air".equals(newBlockId)) {
            placementClearancePurposes.remove(pos.toImmutable());
            placementClearancePurposes.remove(pos);
        }
    }

    /**
     * 撤销某格的实际施工落点（保留天然方块与独立设计预期）。
     * 用于覆土保护剔除非法清障空气；不得顺带 scrub 合法结构期望。
     */
    public void clearPlacement(BlockPos pos) {
        clearPlacement(pos, false);
    }

    /**
     * @param revokeDesignExpectations true 时同时清除设计期望（仅全量清空等授权路径）
     */
    public void clearPlacement(BlockPos pos, boolean revokeDesignExpectations) {
        if (pos == null) {
            return;
        }
        BlockPos key = pos.toImmutable();
        placementRecords.remove(key);
        placementLayers.remove(key);
        placementMaterialPriorities.remove(key);
        placementClearancePurposes.remove(key);
        openRoadClearanceTops.remove(key);
        surfaceOverlayAuthorizations.remove(key);
        revokeAuthorizedJunctionRail(key);
        if (revokeDesignExpectations) {
            expectedRoadSurfaces.remove(key);
            expectedTunnelCavity.remove(key);
            expectedTunnelLining.remove(key);
        }
        tunnelBlocks.remove(key);
        roadBlocks.remove(key);
        sidewalkBlocks.remove(key);
        bridgeBlocks.remove(key);
        streetlightBlocks.remove(key);
    }

    public boolean recordPlacementByLayerPriority(
            BlockPos pos,
            String previousBlockId,
            String newBlockId,
            RoadSolidLayer layer,
            int materialPriority) {
        return recordPlacementByLayerPriority(
            pos, previousBlockId, newBlockId, layer, materialPriority, null);
    }

    public boolean recordPlacementByLayerPriority(
            BlockPos pos,
            String previousBlockId,
            String newBlockId,
            RoadSolidLayer layer,
            int materialPriority,
            ClearancePurpose clearancePurpose) {
        return recordPlacementByLayerPriority(pos, previousBlockId, newBlockId, layer,
            materialPriority, clearancePurpose, null);
    }

    public boolean recordPlacementByLayerPriority(
            BlockPos pos, String previousBlockId, String newBlockId, RoadSolidLayer layer,
            int materialPriority, ClearancePurpose clearancePurpose,
            SurfaceOverlayAuthorization authorization) {
        boolean won = RoadPlacementRecorder.recordByLayerPriority(
            placementRecords,
            placementLayers,
            placementMaterialPriorities,
            placementClearancePurposes,
            pos,
            previousBlockId,
            newBlockId,
            layer,
            materialPriority,
            clearancePurpose);
        if (!won || pos == null) {
            return false;
        }
        // PHB02: any new winning placement replaces prior junction rail authorization at this pos;
        // if the winner itself is an authorized junction rail, the caller re-records its own participants.
        revokeAuthorizedJunctionRail(pos);
        // Only the winning clearance may revoke design expectations / adopt cavity.
        if (layer == RoadSolidLayer.TUNNEL && "minecraft:air".equals(newBlockId)) {
            BlockRecord wonRecord = placementRecords.get(pos.toImmutable());
            if (wonRecord == null) {
                wonRecord = placementRecords.get(pos);
            }
            RoadSolidLayer wonLayer = placementLayers.get(pos);
            if (wonLayer == null) {
                wonLayer = placementLayers.get(pos.toImmutable());
            }
            if (wonRecord != null
                    && "minecraft:air".equals(wonRecord.newBlockId)
                    && wonLayer == RoadSolidLayer.TUNNEL) {
                ClearancePurpose wonPurpose = placementClearancePurposes.get(pos.toImmutable());
                if (wonPurpose == null) {
                    wonPurpose = placementClearancePurposes.get(pos);
                }
                // FVD04: ClearancePurpose alone cannot revoke independent pavement design.
                if (designedClearanceAuthorizesSurfaceRevoke(pos, wonPurpose)) {
                    revokeSurfaceExpectation(pos);
                }
                adoptClearanceAsTunnelCavity(pos, wonPurpose);
            }
        }
        // A winner can activate a pre-existing planner credential, never create one.
        if (authorization != null && authorization.position().equals(pos)
                && authorization.overlayLayer() == layer && authorization.matchesMaterial(newBlockId)) {
            revokeSurfaceOverlayAuthorization(pos);
            SurfaceOverlayAuthorization adapted = adaptOverlayAuthorization(authorization, pos);
            // FVD01: drop credentials that cannot bind to the winning surface — never keep
            // a stale owner bind and never widen the permit set.
            if (adapted != null) {
                recordSurfaceOverlayAuthorization(adapted);
            }
        } else {
            SurfaceOverlayAuthorization existing = surfaceOverlayAuthorizationAt(pos);
            if (existing == null
                    || existing.overlayLayer() != layer
                    || !existing.matchesMaterial(newBlockId)) {
                revokeSurfaceOverlayAuthorization(pos);
            } else {
                SurfaceOverlayAuthorization adapted = adaptOverlayAuthorization(existing, pos);
                if (adapted != null) {
                    recordSurfaceOverlayAuthorization(adapted);
                } else {
                    revokeSurfaceOverlayAuthorization(pos);
                }
            }
        }
        return true;
    }

    public void mergeFrom(RoadGenerationResult source) {
        if (source == null) {
            return;
        }
        source.openRoadClearanceTops.forEach((pos, top) -> openRoadClearanceTops.merge(pos, top, Math::max));
        // 期望与 placement 同用 first-claim：已有受保护铺装时，不得被后到的异层期望覆盖
        //（否则验收会把「路肩期望 + 保留的车行道实体」判成层冲突假阳性）。
        mergeExpectedSurfacesRespectingExistingPlacements(source);
        expectedBridgeDeckSurfaces.addAll(source.expectedBridgeDeckSurfaces);
        expectedTunnelCavity.addAll(source.expectedTunnelCavity);
        expectedTunnelLining.addAll(source.expectedTunnelLining);
        for (var entry : source.junctionPlazaParticipantEdges.entrySet()) {
            recordJunctionPlazaParticipants(entry.getKey(), entry.getValue());
        }
        mergeTunnelOwners(expectedTunnelCavityOwners, source.expectedTunnelCavityOwners,
            source.expectedTunnelCavity, source.edgeId);
        mergeTunnelOwners(expectedTunnelLiningOwners, source.expectedTunnelLiningOwners,
            source.expectedTunnelLining, source.edgeId);
        roadBlocks.addAll(source.roadBlocks);
        sidewalkBlocks.addAll(source.sidewalkBlocks);
        bridgeBlocks.addAll(source.bridgeBlocks);
        tunnelBlocks.addAll(source.tunnelBlocks);
        streetlightBlocks.addAll(source.streetlightBlocks);
        roadLampCandidates.addAll(source.roadLampCandidates);
        acceptedRoadLamps.addAll(source.acceptedRoadLamps);
        // Keep each winning record, layer and material priority consistent so junction
        // rasterization can correctly resolve remaining structural/clearance conflicts.
        // FVD02: overlay credentials travel only with cells this source actually won —
        // never attach a losing candidate's auth because materials happen to match.
        java.util.HashSet<BlockPos> adoptedPlacementFromSource = new java.util.HashSet<>();
        for (Map.Entry<BlockPos, BlockRecord> entry : source.placementRecords.entrySet()) {
            BlockPos pos = entry.getKey();
            BlockRecord incoming = entry.getValue();
            BlockRecord existing = placementRecords.get(pos);
            boolean incomingAir = incoming != null && "minecraft:air".equals(incoming.newBlockId);
            boolean existingSurface = isProtectedSurface(placementLayers.get(pos));
            ClearancePurpose incomingPurpose = source.placementClearancePurposes.get(pos);
            if (incomingAir && existing != null && "minecraft:air".equals(existing.newBlockId)) {
                // AIR↔AIR：方块与清障用途一并裁决，避免用途丢失或残留。
                boolean airWon = recordPlacementByLayerPriority(
                    pos,
                    incoming.previousBlockId,
                    incoming.newBlockId,
                    source.placementLayers.get(pos),
                    source.placementMaterialPriorities.getOrDefault(
                        pos, RoadSolidMaterialPriority.DEFAULT),
                    incomingPurpose,
                    source.surfaceOverlayAuthorizationAt(pos));
                if (airWon) {
                    adoptedPlacementFromSource.add(pos.toImmutable());
                }
                continue;
            }
            RoadSolidLayer incomingLayer = source.placementLayers.get(pos);
            RoadSolidLayer existingLayer = placementLayers.get(pos);
            boolean existingRetaining = isRetainingWallSolid(existingLayer, existing);
            boolean incomingRetaining = isRetainingWallSolid(incomingLayer, incoming);
            // Excavation, subgrade and tunnel lining from another edge must not
            // replace designed pavement. Copy the winning record and metadata together.
            boolean replaceWithSurface = existing != null
                    && ("minecraft:air".equals(existing.newBlockId)
                        || !existingSurface)
                    && incoming != null && !incomingAir
                    && isProtectedSurface(incomingLayer);
            // 下层先写入 AIR 后，上层底板（SUBGRADE/BRIDGE）仍须能覆盖同柱空气，保证合并顺序无关。
            boolean replaceWithDeckSupport = existing != null
                    && "minecraft:air".equals(existing.newBlockId)
                    && incoming != null && !incomingAir
                    && (isElevatedDeckSupport(incomingLayer, pos, source)
                        || isElevatedDeckSupport(incomingLayer, pos, this));
            ClearancePurpose existingPurpose = placementClearancePurposes.get(pos);
            // 挡墙仅可覆盖边坡开挖 AIR；隧道/行车/立交净空保持空气。
            boolean replaceWithRetaining = existing != null
                    && "minecraft:air".equals(existing.newBlockId)
                    && incomingRetaining
                    && isSlopeExcavationAir(existingPurpose);
            // The union of approach clearance volumes opens tunnel junctions;
            // first-claim would retain another approach's wall across the lane.
            // Do not let underpass AIR erase elevated deck underside (SUBGRADE/BRIDGE under ROAD).
            // 边坡开挖 AIR 不得抹掉挡墙；真正的行车/隧道净空 AIR 可以。
            boolean existingDeckSupport = existing != null
                    && !existingSurface
                    && isElevatedDeckSupport(existingLayer, pos, this);
            boolean existingAuthorizedLining = existing != null
                    && expectedTunnelLining != null
                    && expectedTunnelLining.contains(pos)
                    && !"minecraft:air".equals(existing.newBlockId);
            // 合法壳层顶衬/侧墙：禁止被边坡开挖空气抹掉。
            // 覆土保护主路径是清障 cap（Phase 1）；洞腔/立交/行车净空仍可打开误入行驶包络的衬砌。
            boolean authorizedLiningBlocksClearance = existingAuthorizedLining
                    && incomingPurpose == ClearancePurpose.SLOPE_EXCAVATION;
            boolean replaceWithClearance = existing != null && incomingAir && !existingSurface
                    && !existingDeckSupport
                    && !authorizedLiningBlocksClearance
                    && (!existingRetaining || !isSlopeExcavationAir(incomingPurpose));
            if (replaceWithSurface || replaceWithDeckSupport || replaceWithRetaining || replaceWithClearance) {
                if (incoming != null) {
                    recordPlacementOverride(pos, incoming.previousBlockId, incoming.newBlockId);
                }
                placementLayers.put(pos, incomingLayer);
                placementMaterialPriorities.put(pos, source.placementMaterialPriorities.getOrDefault(
                    pos, RoadSolidMaterialPriority.DEFAULT));
                // 用途只描述最终获胜的 AIR；实体方块覆盖后必须清除。
                syncClearancePurposeAfterMerge(pos, incomingAir, existingPurpose, incomingPurpose);
                revokeSurfaceOverlayAuthorization(pos);
                SurfaceOverlayAuthorization incomingAuthorization = source.surfaceOverlayAuthorizationAt(pos);
                if (incoming != null && incomingAuthorization != null && incomingAuthorization.overlayLayer() == incomingLayer
                        && incomingAuthorization.matchesMaterial(incoming.newBlockId)) {
                    SurfaceOverlayAuthorization adapted =
                            adaptOverlayAuthorization(incomingAuthorization, pos);
                    if (adapted != null) {
                        recordSurfaceOverlayAuthorization(adapted);
                    }
                }
                adoptedPlacementFromSource.add(pos.toImmutable());
                if (replaceWithClearance) {
                    // FVD04: design cavity / designed shaft must authorize pavement revoke.
                    if (designedClearanceAuthorizesSurfaceRevoke(pos, incomingPurpose)) {
                        revokeSurfaceExpectation(pos);
                    }
                    adoptClearanceAsTunnelCavity(pos, incomingPurpose, source.edgeId);
                } else if (replaceWithSurface || replaceWithDeckSupport) {
                    // TFB02: 铺装/底板胜出时按多所有者精确撤销，仅移除获授权的声明，保留独立道路冲突。
                    ExpectedRoadSurface design = expectedRoadSurfaces.get(pos);
                    if (design != null && design.isStructuralSurface()) {
                        BlockPos key = pos.toImmutable();
                        revokeTunnelExpectationIfAuthorized(key, design.roadId(), false);
                        revokeTunnelExpectationIfAuthorized(key, design.roadId(), true);
                    }
                }
            } else if (!placementRecords.containsKey(pos)) {
                placementRecords.put(pos, incoming);
                if (incomingAir && incomingPurpose != null) {
                    placementClearancePurposes.put(pos, incomingPurpose);
                }
                adoptedPlacementFromSource.add(pos.toImmutable());
                SurfaceOverlayAuthorization incomingAuthorization = source.surfaceOverlayAuthorizationAt(pos);
                RoadSolidLayer layer = source.placementLayers.get(pos);
                if (incomingAuthorization != null && layer != null
                        && incomingAuthorization.overlayLayer() == layer
                        && incoming != null
                        && incomingAuthorization.matchesMaterial(incoming.newBlockId)) {
                    SurfaceOverlayAuthorization adapted =
                        adaptOverlayAuthorization(incomingAuthorization, pos);
                    if (adapted != null) {
                        recordSurfaceOverlayAuthorization(adapted);
                    }
                }
                if (incomingAir) {
                    if (designedClearanceAuthorizesSurfaceRevoke(pos, incomingPurpose)) {
                        revokeSurfaceExpectation(pos);
                    }
                    adoptClearanceAsTunnelCavity(pos, incomingPurpose, source.edgeId);
                } else if (layer != null && layer != RoadSolidLayer.TUNNEL) {
                    ExpectedRoadSurface design = expectedRoadSurfaces.get(pos);
                    if (design != null && design.isStructuralSurface()) {
                        BlockPos key = pos.toImmutable();
                        revokeTunnelExpectationIfAuthorized(key, design.roadId(), false);
                        revokeTunnelExpectationIfAuthorized(key, design.roadId(), true);
                    }
                }
            }
        }
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : source.placementLayers.entrySet()) {
            placementLayers.putIfAbsent(entry.getKey(), entry.getValue());
        }
        for (Map.Entry<BlockPos, Integer> entry : source.placementMaterialPriorities.entrySet()) {
            placementMaterialPriorities.putIfAbsent(entry.getKey(), entry.getValue());
        }
        // TFC03: bind embedded tunnel light design strictly to the winning placement record.
        for (BlockPos adopted : adoptedPlacementFromSource) {
            embeddedTunnelLightDesigns.remove(adopted);
            var incomingLightDesign = source.embeddedTunnelLightDesigns.get(adopted);
            if (incomingLightDesign != null
                    && expectedTunnelLining.contains(adopted)
                    && source.expectedTunnelLining.contains(adopted)) {
                var bound = (incomingLightDesign.ownerId().isBlank() && source.edgeId != null && !source.edgeId.isBlank())
                    ? new com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign(
                        source.edgeId,
                        incomingLightDesign.lightMaterial(),
                        incomingLightDesign.fallbackLiningMaterial())
                    : incomingLightDesign;
                embeddedTunnelLightDesigns.put(adopted, bound);
            }
        }
        scrubStaleOverlayAuthorizations(adoptedPlacementFromSource);
        scrubStaleOverlayAuthorizations(source.placementRecords.keySet());
        scrubStaleOverlayAuthorizations(source.surfaceOverlayAuthorizations.keySet());
        // 只 scrub 本源写入涉及的格：全表扫描会在逐边合并时变成 O(n²)，大型路网预览可卡数十分钟。
        scrubStaleClearancePurposes(source.placementRecords.keySet());
        if (!source.placementClearancePurposes.isEmpty()) {
            scrubStaleClearancePurposes(source.placementClearancePurposes.keySet());
        }
        cutVolume += source.cutVolume;
        fillVolume += source.fillVolume;
        bridgeCount += source.bridgeCount;
        tunnelCount += source.tunnelCount;
        streetlightCount += source.streetlightCount;
        droppedSolidCount += source.droppedSolidCount;
        missingRoadSurfaceCount += source.missingRoadSurfaceCount;
        unclearedObstructionCount += source.unclearedObstructionCount;
        orphanSlopePillarCount += source.orphanSlopePillarCount;
        slopeBatterWidthCapCount += source.slopeBatterWidthCapCount;
        brokenSlopeSurfaceCount += source.brokenSlopeSurfaceCount;
        unresolvedSlopeConstructionCount += source.unresolvedSlopeConstructionCount;
        needsRetainingWallCount += source.needsRetainingWallCount;
        roadShoulderSeamGapCount += source.roadShoulderSeamGapCount;
        shoulderTraceGapCount += source.shoulderTraceGapCount;
        structureInteriorSlopeCellCount += source.structureInteriorSlopeCellCount;
        unsupportedPavementCount += source.unsupportedPavementCount;
        unclearedTunnelCavityCount += source.unclearedTunnelCavityCount;
        floatingTunnelLightCount += source.floatingTunnelLightCount;
        missingTunnelLiningCount += source.missingTunnelLiningCount;
        railBlockCount += source.railBlockCount;
        railOrphanCount += source.railOrphanCount;
        railShapeDiscontinuityCount += source.railShapeDiscontinuityCount;
        railUnsupportedCount += source.railUnsupportedCount;
        railSupportUnknownCount += source.railSupportUnknownCount;
        railComponentCount += source.railComponentCount;
        railShortGapCount += source.railShortGapCount;
        railRunBreakCount += source.railRunBreakCount;
        railExpectedRunBreakCount += source.railExpectedRunBreakCount;
        if (source.expectedRailRuns != null && !source.expectedRailRuns.isEmpty()) {
            while (expectedRailRunEdgeIds.size() < expectedRailRuns.size()) {
                expectedRailRunEdgeIds.add(edgeId != null ? edgeId : "");
            }
            for (int i = 0; i < source.expectedRailRuns.size(); i++) {
                java.util.List<BlockPos> run = source.expectedRailRuns.get(i);
                String runOwner = i < source.expectedRailRunEdgeIds.size()
                    ? source.expectedRailRunEdgeIds.get(i)
                    : (source.edgeId != null ? source.edgeId : "");
                expectedRailRuns.add(run);
                expectedRailRunEdgeIds.add(runOwner != null ? runOwner : "");
            }
        }
        // PHB02: bind authorizedJunctionRails & participants strictly to the winning placement record.
        for (BlockPos adopted : adoptedPlacementFromSource) {
            revokeAuthorizedJunctionRail(adopted);
            if (source.authorizedJunctionRails != null && source.authorizedJunctionRails.contains(adopted)) {
                BlockRecord won = placementRecords.get(adopted);
                RoadSolidLayer wonLayer = placementLayers.get(adopted);
                if (won != null && won.newBlockId != null
                        && com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.isRailBlockId(won.newBlockId)
                        && (wonLayer == null || wonLayer == RoadSolidLayer.MARKING)) {
                    recordAuthorizedJunctionRail(
                        adopted,
                        source.authorizedJunctionRailParticipants != null
                            ? source.authorizedJunctionRailParticipants.get(adopted)
                            : null);
                }
            }
        }
        // Preserve synthetic/unplaced junction rail authorizations only when source carried no placement records.
        if (source.placementRecords.isEmpty()
                && source.authorizedJunctionRails != null
                && !source.authorizedJunctionRails.isEmpty()) {
            for (BlockPos pos : source.authorizedJunctionRails) {
                if (pos != null && !placementRecords.containsKey(pos)) {
                    recordAuthorizedJunctionRail(
                        pos,
                        source.authorizedJunctionRailParticipants != null
                            ? source.authorizedJunctionRailParticipants.get(pos)
                            : null);
                }
            }
        }
        railAxisHints.putAll(source.railAxisHints);
        pathLength += source.pathLength;
        constructionTypes.addAll(source.constructionTypes);
        bridgeLength += source.bridgeLength;
        tunnelLength += source.tunnelLength;
        normalRoadLength += source.normalRoadLength;
    }

    private static boolean isProtectedSurface(RoadSolidLayer layer) {
        return layer == RoadSolidLayer.ROAD || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.SIDEWALK || layer == RoadSolidLayer.BIKE_LANE
            || layer == RoadSolidLayer.MEDIAN || layer == RoadSolidLayer.MARKING
            || layer == RoadSolidLayer.BRIDGE;
    }

    /**
     * 合并设计期望时与 placement first-claim 对齐：若目标格已有受保护实体铺装，
     * 后到的结构期望（含同层不同材质）不得覆盖，避免终态验收假阳性。
     * 路口广场等授权覆盖走 {@code recordExpectedRoadSurface} 直写，不经此路径。
     */
    private void mergeExpectedSurfacesRespectingExistingPlacements(RoadGenerationResult source) {
        if (source == null || source.expectedRoadSurfaces.isEmpty()) {
            return;
        }
        for (Map.Entry<BlockPos, ExpectedRoadSurface> entry : source.expectedRoadSurfaces.entrySet()) {
            BlockPos pos = entry.getKey();
            ExpectedRoadSurface incoming = entry.getValue();
            if (pos == null || incoming == null) {
                continue;
            }
            BlockRecord existingRecord = placementRecords.get(pos);
            RoadSolidLayer existingLayer = placementLayers.get(pos);
            boolean existingSolid = existingRecord != null
                && existingRecord.newBlockId != null
                && !"minecraft:air".equals(existingRecord.newBlockId);
            boolean existingProtectedSolid = existingSolid
                && isProtectedSurface(existingLayer)
                && existingLayer != RoadSolidLayer.MARKING;
            // FVD02: MARKING winners still protect the pavement expectation underneath from
            // later edge redefinition; junction plaza writes go through recordExpectedRoadSurface.
            if (existingSolid && existingLayer == RoadSolidLayer.MARKING && incoming.isStructuralSurface()) {
                ExpectedRoadSurface existingExpected = expectedRoadSurfaces.get(pos);
                if (existingExpected == null) {
                    existingExpected = expectedRoadSurfaces.get(pos.toImmutable());
                }
                if (existingExpected != null && existingExpected.isStructuralSurface()) {
                    continue;
                }
            }
            // first-claim：已有受保护实体时保留其期望，同层不同材质也不被后到边覆盖。
            if (existingProtectedSolid && incoming.isStructuralSurface()) {
                continue;
            }
            expectedRoadSurfaces.put(pos, incoming);
        }
    }

    /**
     * FVD04: air purpose describes construction intent only. Independent pavement design
     * is revoked only when this cell is already a designed tunnel cavity.
     */
    private boolean designedClearanceAuthorizesSurfaceRevoke(BlockPos pos, ClearancePurpose purpose) {
        if (!ClearancePurpose.authorizesSurfaceExpectationRevoke(purpose) || pos == null) {
            return false;
        }
        return expectedTunnelCavity.contains(pos) || expectedTunnelCavity.contains(pos.toImmutable());
    }

    /** 截断挡墙实体（非空气）：跨边合并时保护，不被普通清障 AIR 覆盖。 */
    private static boolean isRetainingWallSolid(RoadSolidLayer layer, BlockRecord record) {
        return layer == RoadSolidLayer.RETAINING_WALL
            && record != null
            && record.newBlockId != null
            && !"minecraft:air".equals(record.newBlockId);
    }

    /** 未标注用途的 AIR 按边坡开挖处理，保持同边生成兼容；显式净空用途则拒绝挡墙覆盖。 */
    private static boolean isSlopeExcavationAir(ClearancePurpose purpose) {
        return purpose == null || purpose.allowsRetainingWallOverride();
    }

    /**
     * 合并裁决后同步清障用途：获胜 AIR 写入/强化用途，实体方块清除用途。
     */
    private void syncClearancePurposeAfterMerge(
            BlockPos pos,
            boolean incomingAir,
            ClearancePurpose existingPurpose,
            ClearancePurpose incomingPurpose) {
        if (!incomingAir) {
            placementClearancePurposes.remove(pos);
            return;
        }
        ClearancePurpose merged = ClearancePurpose.preferProtected(existingPurpose, incomingPurpose);
        if (merged != null) {
            placementClearancePurposes.put(pos, merged);
        } else {
            placementClearancePurposes.remove(pos);
        }
    }

    /** 用途表不变量：仅最终仍为 AIR 的方块可保留 ClearancePurpose。 */
    public void scrubStaleClearancePurposes() {
        placementClearancePurposes.entrySet().removeIf(entry -> {
            BlockRecord record = placementRecords.get(entry.getKey());
            return record == null || !"minecraft:air".equals(record.newBlockId);
        });
    }

    /** 仅检查候选格，避免合并阶段反复全表扫描。 */
    public void scrubStaleClearancePurposes(java.util.Collection<BlockPos> candidates) {
        if (candidates == null || candidates.isEmpty() || placementClearancePurposes.isEmpty()) {
            return;
        }
        ArrayList<BlockPos> stale = null;
        for (BlockPos pos : candidates) {
            if (pos == null || !placementClearancePurposes.containsKey(pos)) {
                continue;
            }
            BlockRecord record = placementRecords.get(pos);
            if (record == null || !"minecraft:air".equals(record.newBlockId)) {
                if (stale == null) {
                    stale = new ArrayList<>();
                }
                stale.add(pos);
            }
        }
        if (stale != null) {
            for (BlockPos pos : stale) {
                placementClearancePurposes.remove(pos);
            }
        }
    }

    /**
     * Align overlay credentials with the winning expected surface after first-claim merge.
     * Returns null when the winning surface owner is outside the design-time permit set.
     */
    private SurfaceOverlayAuthorization adaptOverlayAuthorization(
            SurfaceOverlayAuthorization authorization,
            BlockPos pos) {
        if (authorization == null || pos == null) {
            return authorization;
        }
        ExpectedRoadSurface expected = expectedRoadSurfaces.get(pos);
        if (expected == null) {
            expected = expectedRoadSurfaces.get(pos.toImmutable());
        }
        if (expected == null) {
            return authorization;
        }
        return authorization.retargetedTo(expected);
    }

    /** Drop overlay authorizations that no longer match the winning placement. */
    public void scrubStaleOverlayAuthorizations(java.util.Collection<BlockPos> candidates) {
        if (candidates == null || candidates.isEmpty() || surfaceOverlayAuthorizations.isEmpty()) {
            return;
        }
        ArrayList<BlockPos> stale = null;
        for (BlockPos pos : candidates) {
            if (pos == null) {
                continue;
            }
            SurfaceOverlayAuthorization auth = surfaceOverlayAuthorizationAt(pos);
            if (auth == null) {
                continue;
            }
            RoadSolidLayer layer = placementLayers.get(pos);
            if (layer == null) {
                layer = placementLayers.get(pos.toImmutable());
            }
            BlockRecord record = placementRecords.get(pos);
            if (record == null) {
                record = placementRecords.get(pos.toImmutable());
            }
            if (layer != auth.overlayLayer()
                    || record == null
                    || "minecraft:air".equals(record.newBlockId)
                    || !auth.matchesMaterial(record.newBlockId)) {
                if (stale == null) {
                    stale = new ArrayList<>();
                }
                stale.add(pos.toImmutable());
            }
        }
        if (stale != null) {
            for (BlockPos pos : stale) {
                surfaceOverlayAuthorizations.remove(pos);
            }
        }
    }

    /**
     * BRIDGE shell immediately under pavement in the same column.
     * 不含 SUBGRADE：立交净空里残留的泥土/草方路基不得当作上层底板保护。
     * Looks up pavement in {@code owner} so incoming deck support can replace prior AIR
     * even when this aggregate does not yet hold the elevated ROAD.
     */
    private static boolean isElevatedDeckSupport(
            RoadSolidLayer layer,
            BlockPos pos,
            RoadGenerationResult owner) {
        if (pos == null || owner == null || layer != RoadSolidLayer.BRIDGE) {
            return false;
        }
        for (int dy = 1; dy <= 2; dy++) {
            BlockPos above = pos.up(dy);
            if (!isProtectedSurface(owner.placementLayers.get(above))) {
                continue;
            }
            BlockRecord aboveRecord = owner.placementRecords.get(above);
            if (aboveRecord != null && !"minecraft:air".equals(aboveRecord.newBlockId)) {
                return true;
            }
        }
        return false;
    }

    public void copyProfileFrom(RoadGenerationResult source) {
        if (source == null) {
            return;
        }
        edgeId = source.edgeId;
        profileDistances = new ArrayList<>(source.profileDistances);
        profileGroundHeights = new ArrayList<>(source.profileGroundHeights);
        profileGuideLine = new ArrayList<>(source.profileGuideLine);
        profileDesignElevations = new ArrayList<>(source.profileDesignElevations);
        profileBuildHeights = new ArrayList<>(source.profileBuildHeights);
        buildProfile = source.buildProfile;
        profileBuildSamples = new ArrayList<>(source.profileBuildSamples);
        profileWaterHeights = new ArrayList<>(source.profileWaterHeights);
        profileWaterCrossingMarkers = new ArrayList<>(source.profileWaterCrossingMarkers);
        profileConstructionRuns = new ArrayList<>(source.profileConstructionRuns);
        manualEndpointConstraintFeasible = source.manualEndpointConstraintFeasible;
        waterConstraintFeasible = source.waterConstraintFeasible;
    }

    public boolean hasProfileData() {
        if (profileDistances.isEmpty()
                || profileDistances.size() != profileGroundHeights.size()
                || profileDistances.size() != profileGuideLine.size()) {
            return false;
        }
        int sampleCount = profileDistances.size();
        return profileBuildHeights.size() == sampleCount
            && profileDesignElevations.size() == sampleCount;
    }

    private static void mergeTunnelOwners(
            java.util.Map<BlockPos, java.util.Set<String>> target,
            java.util.Map<BlockPos, java.util.Set<String>> sourceOwners,
            java.util.Set<BlockPos> sourcePositions,
            String sourceEdgeId) {
        if (sourcePositions == null || sourcePositions.isEmpty()) {
            return;
        }
        // TFB02: only merge owners for positions that still hold a live expectation in sourcePositions,
        // preventing stale revoked owners from leaking back during mergeFrom.
        if (sourceOwners != null) {
            for (var entry : sourceOwners.entrySet()) {
                BlockPos key = entry.getKey() != null ? entry.getKey().toImmutable() : null;
                if (key != null && sourcePositions.contains(key)
                        && entry.getValue() != null && !entry.getValue().isEmpty()) {
                    target.computeIfAbsent(key, k -> new java.util.LinkedHashSet<>())
                        .addAll(entry.getValue());
                }
            }
        }
        if (sourceEdgeId != null && !sourceEdgeId.isBlank()) {
            for (BlockPos pos : sourcePositions) {
                if (pos == null) {
                    continue;
                }
                BlockPos key = pos.toImmutable();
                if (sourceOwners == null || !sourceOwners.containsKey(key)) {
                    target.computeIfAbsent(key, k -> new java.util.LinkedHashSet<>()).add(sourceEdgeId);
                }
            }
        }
    }
}
